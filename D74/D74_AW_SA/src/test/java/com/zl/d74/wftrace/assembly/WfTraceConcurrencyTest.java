package com.zl.d74.wftrace.assembly;

import com.zl.d74.access.AuthContext;
import com.zl.d74.access.AuthRole;
import com.zl.d74.wftrace.FlowTraceRecord;
import com.zl.d74.wftrace.FlowTraceRecorder;
import com.zl.d74.wftrace.TraceIds;
import com.zl.d74.wftrace.WfTraceBudget;
import com.zl.d74.wftrace.lifecycle.WfRunContext;
import com.zl.d74.wftrace.lifecycle.WorkflowRunIds;
import com.zl.d74.wfentry.WorkflowEntrySupport;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 并发安全与上下文隔离（用例编号 CC-01～CC-07，对应任务单 P0-02）。
 *
 * <p><b>被修的到底是什么</b>：R2 的 {@code WfTraceScopedPorts.bound} 是普通
 * {@code LinkedHashMap}，而 {@code view()}（热路径，每次端口调用都走）与 {@code evictSealed()}
 * <b>没有同步</b>；同一个类的 {@code release/boundCount/bypassed} 却带 {@code synchronized}。
 * 后果不是「慢」，而是三类真实故障：并发 {@code put} 触发 resize 时丢项或抛
 * {@code ConcurrentModificationException}；淘汰遍历与另一线程的写入交错；
 * 以及带 {@code synchronized} 的方法与不带的方法并发读写同一 Map——锁形同虚设，
 * 因为热路径根本没进那把锁。</p>
 *
 * <p><b>本件的取证方式</b>：并发用例不用「跑一次没炸就算过」的写法。
 * 每个线程持有自己的执行标识，断言的是<b>归属</b>：某条执行的行只能出现在那条执行的采集器里，
 * 行上的 {@code instanceRef} 只能是它自己的标识。这类断言在容器换实现（HashMap →
 * ConcurrentHashMap）时会全部退化为通过，但反过来不成立——只要有一次跨线程覆写，
 * 归属断言必红。「没炸」只是必要条件，不是结论。</p>
 *
 * <p><b>为什么用缺席端口而不是 Mockito 桩</b>：本件要压的是缓存与登记处的并发面，
 * 委托返回什么都无所谓；缺席端口给确定值，反而让「行数＝调用次数」这条尺干净。
 * 真链并发形状在 {@code WfTraceWiredFlowTest}（同 TraceId 双执行）与 {@code DeviceIssueWorkflowRunnerTest}
 * 里另有覆盖。</p>
 */
@DisplayName("观测层并发安全与上下文隔离（P0-02）")
class WfTraceConcurrencyTest {

    private static final int THREADS = 24;

    private ExecutorService pool;

    @AfterEach
    void shutDown() {
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
        WfRunContext.clear();
    }

    private static WfTraceRegistry registry(int capacity) {
        return new WfTraceRegistry(capacity, WfTraceBudget.defaults());
    }

    private static WfTraceScopedPorts shell(WorkflowPorts production, WfTraceRegistry registry) {
        return new WfTraceScopedPorts(production, registry, () -> 0L);
    }

    /** 缺席端口：五个方法都给确定值，便于「行数＝调用次数」的闭合核对。 */
    private static WorkflowPorts stubProduction() {
        return WorkflowEntrySupport.unavailablePorts("CC-STUB");
    }

    private static WorkflowRequest request(String runId) {
        return new WorkflowRequest(runId, "SN-CC-0001", "X9", "E-42", "并发用例症状", runId, 1_760_000_000L);
    }

    /** 一次调用打满五个端口方法。 */
    private static void driveAllPorts(WorkflowPorts ports) {
        AuthContext actor = new AuthContext("u-cc", "t-cc", "d-cc", Set.of("SN-CC-0001"), AuthRole.USER);
        ports.resolvePrincipal(request("r"));
        ports.scopeOf(actor);
        ports.retrieveEvidence(new WorkflowPorts.EvidenceQuery("E-42", "SAFETY", "安全联锁告警怎么处理", 5), actor);
        ports.writeDraft(new WorkflowPorts.DraftCommand("u-cc", "E-42", "X9", "症状摘要", "SAFETY",
                "cc-key-1", 1_760_000_000L), actor);
        ports.decideApproval(new WorkflowPorts.ApprovalCommand("d-cc",
                com.zl.d74.approval.TicketApprovalService.ApprovalAction.APPROVE, actor, 1_760_000_000L));
    }

    @Test
    @DisplayName("CC-01 24 线程各自执行：行只落在自己的采集器，无一绕行、无一串号")
    void concurrentExecutionsStayIsolated() throws Exception {
        WfTraceRegistry registry = registry(64);
        WfTraceScopedPorts ports = shell(stubProduction(), registry);
        pool = Executors.newFixedThreadPool(THREADS);
        CyclicBarrier barrier = new CyclicBarrier(THREADS);
        Set<String> runIds = ConcurrentHashMap.newKeySet();
        List<Future<String>> futures = new ArrayList<>();

        for (int i = 0; i < THREADS; i++) {
            futures.add(pool.submit(() -> {
                String runId = WorkflowRunIds.newRunId();
                String trace = TraceIds.newTraceId();
                runIds.add(runId);
                try (TraceIds.Scope t = TraceIds.bind(trace);
                     WfRunContext.Scope r = WfRunContext.bind(runId)) {
                    WfTraceRegistry.BeginResult begun = registry.begin(runId);
                    barrier.await(10, TimeUnit.SECONDS);   // 全部就位后再同时开打，制造真实交错
                    driveAllPorts(ports);
                    registry.finish(runId, false, null);
                    ports.release(runId);
                    List<FlowTraceRecord> rows = begun.recorder().rows();
                    if (rows.size() != 5) {
                        return "行数=" + rows.size();
                    }
                    for (FlowTraceRecord row : rows) {
                        if (!runId.equals(row.instanceRef()) || !trace.equals(row.traceId())) {
                            return "行串到了别的执行";
                        }
                    }
                    return null;
                }
            }));
        }

        List<String> problems = new ArrayList<>();
        for (Future<String> f : futures) {
            String problem = f.get(30, TimeUnit.SECONDS);
            if (problem != null) {
                problems.add(problem);
            }
        }
        assertEquals(List.of(), problems, "并发执行出现归属错乱：" + problems);
        assertEquals(THREADS, runIds.size());
        assertEquals(0, ports.bypassed(), "登记齐全却出现绕行计数，说明腾位逻辑走错了分支");
        assertEquals(THREADS, registry.beginCount());
        assertEquals(THREADS, registry.finished());
        assertTrue(ports.boundCount() <= registry.capacity(),
                "装饰器缓存不受容量约束，长期运行必成内存泄漏");
        // 封存后不得再有新行：任何一次跨线程复用都会在这里露出来。
        for (String runId : runIds) {
            FlowTraceRecorder recorder = registry.find(runId);
            if (recorder != null) {
                assertTrue(recorder.isSealed(), "finish 后未封存：" + runId);
                assertEquals(0, recorder.droppedAfterSeal(), "封存后仍有写入被丢弃：" + runId);
            }
        }
    }

    @Test
    @DisplayName("CC-02 同一执行标识并发 begin：只有一个采集器，其余全部计为复用")
    void concurrentBeginOnSameRunIdYieldsOneRecorder() throws Exception {
        WfTraceRegistry registry = registry(8);
        String runId = WorkflowRunIds.newRunId();
        pool = Executors.newFixedThreadPool(THREADS);
        CyclicBarrier barrier = new CyclicBarrier(THREADS);
        Set<FlowTraceRecorder> seen = ConcurrentHashMap.newKeySet();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < THREADS; i++) {
            futures.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                seen.add(registry.begin(runId).recorder());
                return null;
            }));
        }
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        assertEquals(1, seen.size(), "同标识并发 begin 造出了多个采集器：主键语义已破");
        assertEquals(THREADS, registry.beginCount());
        assertEquals(THREADS - 1, registry.reusedBegin(), "复用未逐个计数，事后无法解释行数为什么比调用次数少");
        assertEquals(1, registry.size());
    }

    /**
     * CC-03 缓存槽位被回收后不得继续用旧装饰器。
     *
     * <p>这是 R2 改并发时会引入的新故障形状：淘汰与写入不再原子，
     * 若缓存项只按 runId 判等，被换发的新采集器会被旧装饰器吃掉，
     * 新轨迹全部记成 {@code droppedAfterSeal}——看起来「有记录」，实际一行不进。</p>
     */
    @Test
    @DisplayName("CC-03 淘汰后同标识重建：旧装饰器按对象身份判失效并计数，新行正常入表")
    void staleCacheEntryIsReplacedNotReused() {
        WfTraceRegistry registry = registry(2);
        WfTraceScopedPorts ports = shell(stubProduction(), registry);
        String first = WorkflowRunIds.newRunId();
        FlowTraceRecorder original;
        try (WfRunContext.Scope r = WfRunContext.bind(first)) {
            original = registry.begin(first).recorder();
            driveAllPorts(ports);
            assertEquals(5, original.size());
            assertEquals(0, ports.staleReplacements());
        }
        registry.finish(first, false, null);
        // 连开两个新执行把容量 2 的登记处挤掉第一个。
        // D74-R1 修：filler 只 begin/finish 占登记处容量，不再 driveAllPorts——
        // 原写法让 filler 顺路写入壳缓存（bound 与 registry 共用容量尺），触发
        // evictSealed 按插入序先淘汰 first 的旧槽，第六步走 fresh 而非 stale 分支，
        // 「换发必计数」的前置被挤占污染（登记册 D238，与 CC-01 生命周期形制对齐）。
        for (int i = 0; i < 2; i++) {
            String filler = WorkflowRunIds.newRunId();
            try (WfRunContext.Scope r = WfRunContext.bind(filler)) {
                registry.begin(filler);
            }
            registry.finish(filler, false, null);
        }
        assertNull(registry.find(first), "前置条件不成立：旧实例未被淘汰，本用例无法验证换发");
        WfTraceRegistry.BeginResult rebuilt = registry.begin(first);
        assertNotSame(original, rebuilt.recorder(), "换发未产生新采集器，下面的 stale 计数无从谈起");
        try (WfRunContext.Scope r = WfRunContext.bind(first)) {
            driveAllPorts(ports);
        }
        assertEquals(5, rebuilt.recorder().size(), "新采集器没收到行：旧装饰器仍在被复用");
        assertEquals(0, rebuilt.recorder().droppedAfterSeal());
        assertTrue(ports.staleReplacements() >= 1, "陈旧缓存未计数，线上无法解释行数缺口");
        registry.finish(first, false, null);
    }

    @Test
    @DisplayName("CC-04 无执行上下文的调用透传：一行不记、结果与未接线一致")
    void unboundCallsBypassWithoutError() {
        WfTraceRegistry registry = registry(4);
        WfTraceScopedPorts ports = shell(stubProduction(), registry);
        WfTraceScopedPorts plain = shell(stubProduction(), registry(4));
        assertNull(WfRunContext.current(), "前置条件：线程上不得残留执行标识");
        WorkflowPorts.PrincipalResolution shellResult = ports.resolvePrincipal(request("r"));
        WorkflowPorts.PrincipalResolution plainResult = plain.resolvePrincipal(request("r"));
        assertEquals(plainResult.status(), shellResult.status(),
                "无上下文时壳改变了业务结论，观测面不再是透传");
        assertEquals(plainResult.reasonCode(), shellResult.reasonCode());
        assertEquals(0, registry.beginCount());
        assertEquals(0, ports.boundCount());
    }

    @Test
    @DisplayName("CC-05 并发 release 与并发端口调用互不炸，释放后仍可再登记")
    void releaseRacesWithCalls() throws Exception {
        WfTraceRegistry registry = registry(32);
        WfTraceScopedPorts ports = shell(stubProduction(), registry);
        pool = Executors.newFixedThreadPool(16);
        String runId = WorkflowRunIds.newRunId();
        CountDownLatch started = new CountDownLatch(15);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId());
             WfRunContext.Scope r = WfRunContext.bind(runId)) {
            FlowTraceRecorder recorder = registry.begin(runId).recorder();
            for (int i = 0; i < 15; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    started.countDown();
                    try {
                        go.await(10, TimeUnit.SECONDS);
                        // 同一执行的并发调用（多线程共用一条链的形状）。
                        for (int k = 0; k < 6; k++) {
                            driveAllPorts(ports);
                        }
                    } catch (Exception e) {
                        failures.incrementAndGet();
                    } finally {
                        if (index % 5 == 0) {
                            ports.release(runId);   // 一半线程在释放，一半还在写
                        }
                    }
                    return null;
                }));
            }
            assertTrue(started.await(10, TimeUnit.SECONDS));
            go.countDown();
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
            assertEquals(0, failures.get(), "并发路径抛异常");
            registry.finish(runId, false, null);
            // 行只增不乱：每行 seq 唯一，封存后不再入行。
            List<Integer> sequences = recorder.rows().stream().map(FlowTraceRecord::sequence)
                    .distinct().toList();
            assertEquals(recorder.size(), sequences.size(), "seq 出现重复，说明并发写破坏了序号分配");
            assertTrue(recorder.isSealed());
        }
    }

    @Test
    @DisplayName("CC-06 汇总导出与并发封存交错：表头列数稳定，行只属于已封存的执行")
    void aggregateWhileOthersFinish() throws Exception {
        WfTraceRegistry registry = registry(64);
        WfTraceScopedPorts ports = shell(stubProduction(), registry);
        pool = Executors.newFixedThreadPool(THREADS);
        CyclicBarrier barrier = new CyclicBarrier(THREADS);
        AtomicReference<String> problem = new AtomicReference<>();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            futures.add(pool.submit(() -> {
                String runId = WorkflowRunIds.newRunId();
                try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId());
                     WfRunContext.Scope r = WfRunContext.bind(runId)) {
                    registry.begin(runId);
                    barrier.await(10, TimeUnit.SECONDS);
                    driveAllPorts(ports);
                    registry.finish(runId, false, null);
                }
                return null;
            }));
        }
        // 主线程同时读汇总面（R2 的 LinkedHashMap 在这一步就会 CME）。
        for (int round = 0; round < 40 && problem.get() == null; round++) {
            try {
                String table = registry.aggregateTable();
                int columns = table.split("\n", -1)[0].split("\\|", -1).length;
                if (columns != FlowTraceRecord.EXPORT_COLUMNS) {
                    problem.set("表头列数漂移：" + columns);
                }
                assertNotNull(registry.aggregateJsonl());
                assertNotNull(registry.runIds());
                assertNotNull(registry.traceIds());
                assertTrue(registry.size() <= registry.capacity());
            } catch (RuntimeException e) {
                problem.set(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        assertNull(problem.get(), "并发读取汇总面失败：" + problem.get());
        assertEquals(0, registry.exportFailures());
        assertEquals("NONE", registry.lastExportFailure());
    }

    @Test
    @DisplayName("CC-07 缓存腾位只清已封存项：在册未封存的执行不被挤掉")
    void evictionNeverDropsLiveRun() {
        WfTraceRegistry registry = registry(2);
        WfTraceScopedPorts ports = shell(stubProduction(), registry);
        String live = WorkflowRunIds.newRunId();
        try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId());
             WfRunContext.Scope r = WfRunContext.bind(live)) {
            FlowTraceRecorder recorder = registry.begin(live).recorder();
            driveAllPorts(ports);
            // 另开三个已封存的执行，把缓存挤到腾位分支。
            for (int i = 0; i < 3; i++) {
                String other = WorkflowRunIds.newRunId();
                try (WfRunContext.Scope o = WfRunContext.bind(other)) {
                    registry.begin(other);
                    driveAllPorts(ports);
                }
                registry.finish(other, false, null);
            }
            driveAllPorts(ports);
            assertEquals(10, recorder.size(), "未封存执行的行被腾位挤掉了：" + recorder.size());
            assertFalse(recorder.isSealed());
            assertEquals(0, recorder.droppedAfterSeal());
            registry.finish(live, false, null);
        }
    }
}
