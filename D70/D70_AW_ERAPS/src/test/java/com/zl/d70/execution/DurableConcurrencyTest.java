package com.zl.d70.execution;

import com.zl.d70.execution.journal.FileExecutionRowGateway;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.StateMachineStore;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 并发更新与整值锁（本代 D70 新增，需求「测试并发更新」的落点）。
 *
 * <p><b>为什么单独立一件而不在恢复件里顺手测</b>：并发语义是存储层唯一的「不写就会静默错」的属性
 * ——功能缺陷会让流程报错，并发缺陷只会偶尔少一条留痕或双推进，跑一万次也不一定复现。
 * 因此本件对同一套断言同时跑<b>内存实现</b>与<b>持久实现</b>：
 * 前代 {@code ConcurrentUpdateCasTest} 已把三条并发语义钉在内存实现上，
 * 本件把同样的钉法搬到这里，落库后若语义变了必须立刻显形，而不是等下一次事故。</p>
 *
 * <p><b>线程数与迭代次数的取值口径</b>：8 线程 × 每例一次。
 * 选 8 是因为 CI 上常见可用核数为 4～8，8 个提交者能保证至少一轮上下文切换；
 * 不做「1000 次循环碰运气」——那类用例在慢机器上假失败、在快机器上假通过，
 * 真正该锁的是<b>结构性质</b>（恰一次成功），只要性质成立，单次竞态足以说明问题；
 * 需要概率覆盖的场景另见 {@link #mixedWritersNeverProduceTwoSuccessiveVersions}（8 线程各投不同事件）。</p>
 */
class DurableConcurrencyTest {

    @Test
    @DisplayName("C-01 八个线程同基准 CAS，恰有一次生效")
    void concurrentCasOnSameBaseHasExactlyOneWinner(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("c01.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(
                ExecutionFixtures.fileGateway(file), ExecutionFixtures.settings());
        ExecutionRecord base = ExecutionFixtures.open(newMachine(store, "REC-C01"), "REC-C01",
                ExecutionFixtures.T0);
        ExecutionRecord next = advanced(base, 1L, "SEV-C01");

        List<Boolean> results = runConcurrently(8, () -> store.compareAndSwap(base, next, "SEV-C01"));
        long winners = results.stream().filter(Boolean::booleanValue).count();
        assertEquals(1L, winners, "同基准并发必须恰一次成功，实为 " + winners);
        assertEquals(1L, store.casSuccessCount());
        assertEquals(7L, store.casConflictCount());
        assertEquals(1L, store.find("REC-C01").orElseThrow().version());
    }

    @Test
    @DisplayName("C-02 同一 (expected,next) 对重复并发提交，至多一次成功（接口第 2 条）")
    void samePairSubmittedRepeatedlyAppliesOnce(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("c02.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(
                ExecutionFixtures.fileGateway(file), ExecutionFixtures.settings());
        ExecutionRecord base = ExecutionFixtures.open(newMachine(store, "REC-C02"), "REC-C02",
                ExecutionFixtures.T0);
        ExecutionRecord next = advanced(base, 1L, "SEV-C02");

        for (int round = 0; round < 3; round++) {
            List<Boolean> results = runConcurrently(5, () -> store.compareAndSwap(base, next, "SEV-C02"));
            long winners = results.stream().filter(Boolean::booleanValue).count();
            assertTrue(winners <= 1L, "第 " + round + " 轮重复提交出现 " + winners + " 次成功，违反至多一次");
        }
        assertEquals(1L, store.find("REC-C02").orElseThrow().version(), "版本只应前进一次");
        // 事件行两条＝登记行 1 ＋ 推进行 1；落败的十几次提交不得留下任何事件行
        assertEquals(2, store.countEventsFor("REC-C02"));
    }

    @Test
    @DisplayName("C-03 版本相同但内容被外部改写，CAS 必须拒收（整值锁的本体）")
    void sameVersionDifferentContentIsRejected(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("c03.jsonl");
        FileExecutionRowGatewayView view = new FileExecutionRowGatewayView(dir, "c03");
        DurableStateMachineStore store = view.store();
        ExecutionRecord base = ExecutionFixtures.open(newMachine(store, "REC-C03"), "REC-C03",
                ExecutionFixtures.T0);
        ExecutionRow baseRow = ExecutionRow.of(base);

        // 模拟「同版本、不同内容」：直接在文件末尾追加一条同版本但链态不同的行，指纹列照抄旧值。
        // 这正是只有版本条件时会漏掉的情形——版本对得上，内容已经被人换过。
        ExecutionRow tampered = new ExecutionRow(baseRow.recordId(), baseRow.runId(),
                WorkflowStatus.IN_PROGRESS, com.zl.d70.workflow.WorkflowNode.RESOLVE,
                com.zl.d70.workflow.NodeOutcome.ACCEPTED, baseRow.sessionId(), null, baseRow.version(),
                baseRow.lastEventId(), baseRow.lastEventSeq(), null, baseRow.epochSecond(),
                baseRow.rowDigest());
        Files.writeString(view.file(), "R|" + tampered.journalLine() + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);

        ExecutionRecord next = advanced(base, 1L, "SEV-C03");
        ExecutionRowUnavailableException ex = assertThrows(ExecutionRowUnavailableException.class,
                () -> store.compareAndSwap(base, next, "SEV-C03"));
        assertEquals(ExecutionRowUnavailableException.Reason.ROW_CORRUPT, ex.reason());
        assertEquals(0L, store.casSuccessCount(), "脏基准绝不能被判成一次正常冲突后继续写");
    }

    @Test
    @DisplayName("C-04 八个线程各投不同事件，只推进一步且不产生连续双版本")
    void mixedWritersNeverProduceTwoSuccessiveVersions(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("c04.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(
                ExecutionFixtures.fileGateway(file), ExecutionFixtures.settings());
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open("REC-C04", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        ExecutionRecord base = machine.current("REC-C04").orElseThrow();

        List<Boolean> results = runConcurrently(8, () -> {
            // 每个线程用不同事件标识，模拟并发到达的多个合法请求
            return store.compareAndSwap(base, advanced(base, 1L, "SEV-C04-" + Thread.currentThread().getId()),
                    "SEV-C04-" + Thread.currentThread().getId());
        });
        long winners = results.stream().filter(Boolean::booleanValue).count();
        assertEquals(1L, winners, "并发多写者仍须恰一次生效（其余按冲突处理）");
        ExecutionRecord after = store.find("REC-C04").orElseThrow();
        assertEquals(1L, after.version());
        // 登记行 1 ＋ 生效推进行 1；落败线程不得留下事件行，否则留痕会出现「有脚印没推进」的伪历史
        assertEquals(2, store.countEventsFor("REC-C04"));
    }

    @Test
    @DisplayName("C-05 记录标识不匹配的两端直接拒（防跨记录串行）")
    void crossRecordSwapRefused(@TempDir Path dir) {
        DurableStateMachineStore store = new DurableStateMachineStore(
                ExecutionFixtures.fileGateway(dir.resolve("c05.jsonl")), ExecutionFixtures.settings());
        ExecutionRecord a = ExecutionFixtures.open(newMachine(store, "REC-C05A"), "REC-C05A",
                ExecutionFixtures.T0);
        ExecutionRecord b = ExecutionFixtures.open(newMachine(store, "REC-C05B"), "REC-C05B",
                ExecutionFixtures.T0);
        assertThrows(IllegalArgumentException.class,
                () -> store.compareAndSwap(a, advanced(b, 1L, "SEV-C05"), "SEV-C05"));
    }

    @Test
    @DisplayName("C-06 版本跳号（+2）直接拒，禁「补跳」")
    void versionJumpRefused(@TempDir Path dir) {
        DurableStateMachineStore store = new DurableStateMachineStore(
                ExecutionFixtures.fileGateway(dir.resolve("c06.jsonl")), ExecutionFixtures.settings());
        ExecutionRecord base = ExecutionFixtures.open(newMachine(store, "REC-C06"), "REC-C06",
                ExecutionFixtures.T0);
        ExecutionRecord jump = new ExecutionRecord(base.recordId(), base.runId(), WorkflowStatus.IN_PROGRESS,
                com.zl.d70.workflow.WorkflowNode.RESOLVE, com.zl.d70.workflow.NodeOutcome.ACCEPTED,
                base.sessionId(), null, 2L, "SEV-C06", 2L, null, base.epochSecond() + 1L);
        assertThrows(IllegalArgumentException.class, () -> store.compareAndSwap(base, jump, "SEV-C06"));
    }

    @Test
    @DisplayName("C-07 与内存实现同尺：三条并发语义两套实现给出同一结果")
    void memoryAndDurableAgreeOnCasSemantics(@TempDir Path dir) throws Exception {
        for (StateMachineStore candidate : List.of(new com.zl.d70.statemachine.InMemoryStateMachineStore(),
                new DurableStateMachineStore(ExecutionFixtures.fileGateway(dir.resolve("c07.jsonl")),
                        ExecutionFixtures.settings()))) {
            WorkflowStateMachine machine = new WorkflowStateMachine(candidate);
            ExecutionRecord base = ExecutionFixtures.open(machine, "REC-C07", ExecutionFixtures.T0);
            ExecutionRecord next = advanced(base, 1L, "SEV-C07");
            List<Boolean> results = runConcurrently(6,
                    () -> candidate.compareAndSwap(base, next, "SEV-C07"));
            assertEquals(1L, results.stream().filter(Boolean::booleanValue).count(),
                    candidate.getClass().getSimpleName() + " 的 CAS 未满足「恰一次成功」");
            assertEquals(1L, candidate.find("REC-C07").orElseThrow().version());
        }
    }

    @Test
    @DisplayName("C-08 并发登记同一标识恰一次成功，其余按重复处理")
    void concurrentRegisterHasSingleWinner(@TempDir Path dir) throws Exception {
        DurableStateMachineStore store = new DurableStateMachineStore(
                ExecutionFixtures.fileGateway(dir.resolve("c08.jsonl")), ExecutionFixtures.settings());
        ExecutionRecord fresh = ExecutionRecord.open("REC-C08", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        List<Boolean> results = runConcurrently(8, () -> store.register(fresh));
        assertEquals(1L, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(1L, store.registerSuccessCount());
        assertEquals(7L, store.registerDuplicateCount());
        assertEquals(1, store.size());
    }

    @Test
    @DisplayName("C-09 并发读不阻塞、不返回半成品（每次读到的都是某一整行）")
    void concurrentReadsAlwaysSeeWholeRows(@TempDir Path dir) throws Exception {
        DurableStateMachineStore store = new DurableStateMachineStore(
                ExecutionFixtures.fileGateway(dir.resolve("c09.jsonl")), ExecutionFixtures.settings());
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open("REC-C09", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-C09", ExecutionFixtures.begin("SEV-C09-1", 1L, ExecutionFixtures.T0 + 1L));
        AtomicInteger seen = new AtomicInteger();
        AtomicInteger mismatched = new AtomicInteger();
        runConcurrently(8, () -> {
            for (int i = 0; i < 20; i++) {
                ExecutionRecord read = store.find("REC-C09").orElse(null);
                if (read != null) {
                    seen.incrementAndGet();
                    if (!RowDigester.matches(ExecutionRow.of(read))) {
                        mismatched.incrementAndGet();
                    }
                }
            }
            return Boolean.TRUE;
        });
        assertEquals(160, seen.get(), "并发读必须每次都拿到完整行");
        assertEquals(0, mismatched.get());
    }

    @Test
    @DisplayName("C-10 网关层指纹失配行不能作为 CAS 基准（不依赖存储层的第二道校验）")
    void gatewayRejectsUntrustedBaseDirectly(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("c10.jsonl");
        FileExecutionRowGateway gateway = new FileExecutionRowGateway(file);
        ExecutionRecord base = ExecutionRecord.open("REC-C10", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        ExecutionRow row = ExecutionRow.of(base);
        ExecutionEventRow register = ExecutionEventRow.ofRegister(base);
        assertTrue(gateway.insertRow(row, register));
        // 直接改写末行的链态、指纹列照抄
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        lines.set(lines.size() - 1, "R|" + new ExecutionRow(row.recordId(), row.runId(),
                WorkflowStatus.IN_PROGRESS, null, null, row.sessionId(), null, row.version(),
                row.lastEventId(), row.lastEventSeq(), null, row.epochSecond(), row.rowDigest())
                .journalLine());
        Files.write(file, lines, StandardCharsets.UTF_8);

        ExecutionRow next = ExecutionRow.of(new ExecutionRecord(base.recordId(), base.runId(),
                WorkflowStatus.IN_PROGRESS, com.zl.d70.workflow.WorkflowNode.RESOLVE,
                com.zl.d70.workflow.NodeOutcome.ACCEPTED, base.sessionId(), null, 1L, "SEV-C10", 1L, null,
                base.epochSecond() + 1L));
        ExecutionRowUnavailableException ex = assertThrows(ExecutionRowUnavailableException.class,
                () -> gateway.applyCas(row, next, ExecutionEventRow.ofAdvance(next.toRecord())));
        assertEquals(ExecutionRowUnavailableException.Reason.ROW_CORRUPT, ex.reason());
        assertNotNull(ex.getMessage());
    }

    // ---------- 支撑 ----------

    /** 前代推进形态：v0 → IN_PROGRESS（RESOLVE／ACCEPTED），供纯存储层用例造 next。 */
    private static ExecutionRecord advanced(ExecutionRecord base, long version, String eventId) {
        return new ExecutionRecord(base.recordId(), base.runId(), WorkflowStatus.IN_PROGRESS,
                com.zl.d70.workflow.WorkflowNode.RESOLVE, com.zl.d70.workflow.NodeOutcome.ACCEPTED,
                base.sessionId(), base.ticketDraftId(), version, eventId, version, null,
                base.epochSecond() + version);
    }

    private static WorkflowStateMachine newMachine(StateMachineStore store, String recordId) {
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open(recordId, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        return machine;
    }

    private static <T> List<T> runConcurrently(int threads, java.util.concurrent.Callable<T> body)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(5L, TimeUnit.SECONDS);
                    return body.call();
                }));
            }
            assertTrue(ready.await(5L, TimeUnit.SECONDS), "工作线程未就位");
            go.countDown();
            List<T> out = new ArrayList<>(threads);
            for (Future<T> f : futures) {
                out.add(f.get(20L, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    /** 本件内部小夹具：把网关与文件放一起，便于用例直接改文件模拟外部改写。 */
    private record FileExecutionRowGatewayView(Path dir, String tag) {
        Path file() {
            return dir.resolve(tag + ".jsonl");
        }

        DurableStateMachineStore store() {
            return new DurableStateMachineStore(new FileExecutionRowGateway(file()),
                    ExecutionFixtures.settings());
        }
    }

    private static boolean unusedFalse() {
        return false;
    }
}
