package com.zl.d74.wftrace.lifecycle;

import com.zl.d74.wftrace.TraceIds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 执行标识形状与运行上下文（用例编号 RC-01～RC-08，对应任务单 P0-03 与 P1-01）。
 *
 * <p><b>本件锁的是「两个标识各管各的轴」这件事</b>。TraceId 是外部关联号（一次请求，
 * 由请求层过滤器发放并负责清理），WorkflowRunId 是本地执行主键（一次工作流执行，
 * 由本层发放）。R2 把前者当后者用，于是同一次请求里的第二次执行会覆写第一次的轨迹。</p>
 *
 * <p><b>为什么要给「前缀」立一条硬闸</b>：如果本地主键允许任意形状，
 * 调用方把 TraceId 传进来在语法上完全合法，缺陷只在并发时暴露——
 * 那种错误要等到线上两次重放串在一起才会被发现。让 {@code WR-} 成为形状的一部分，
 * 误传会在建件当场就与闸门不符（{@code registry.begin} 换发并计数，
 * 见 {@code WfTraceAssemblyGuardTest} AS-08）。</p>
 *
 * <p><b>线程复用是另一条战线</b>：Tomcat 线程不是一次性的，MDC 键若漏清，
 * 下一个请求会拿到上一个请求的执行标识（日志与轨迹串号）。RC-06 用同一线程跑两轮来复现这个面。</p>
 */
@DisplayName("执行标识与运行上下文（P0-03／P1-01）")
class WfRunContextTest {

    @AfterEach
    void cleanUp() {
        WfRunContext.clear();
        org.slf4j.MDC.remove(TraceIds.MDC_KEY);
    }

    @Test
    @DisplayName("RC-01 标识形状闸门：前缀封闭、大小写不放宽、宽度与执行记录同上限")
    void shapeGate() {
        assertEquals("WR-", WorkflowRunIds.PREFIX);
        assertEquals(64, WorkflowRunIds.MAX_LENGTH);
        assertEquals(TraceIds.MAX_LENGTH, WorkflowRunIds.MAX_LENGTH,
                "两标识若要同表存放，宽度必须同上限，否则落库被截成残值");
        assertTrue(WorkflowRunIds.isValid("WR-a"));
        assertTrue(WorkflowRunIds.isValid("WR-" + "x".repeat(61)), "恰达上限必须合法");
        assertFalse(WorkflowRunIds.isValid("WR-" + "x".repeat(62)), "超一格即非法");
        assertFalse(WorkflowRunIds.isValid(null));
        assertFalse(WorkflowRunIds.isValid(""));
        assertFalse(WorkflowRunIds.isValid("WR-"));
        assertFalse(WorkflowRunIds.isValid("wr-a"), "前缀大小写不放宽：形状即契约");
        assertFalse(WorkflowRunIds.isValid("WR-a.b"), "点号不在形状内（日志与 URL 里都省事）");
        assertFalse(WorkflowRunIds.isValid(TraceIds.newTraceId()),
                "外部 TraceId 必须落在本闸门之外，否则两条轴无法区分");
    }

    @Test
    @DisplayName("RC-02 发号不重复且与 TraceId 不同源（同一 TraceId 可挂多次执行）")
    void newRunIdsAreDistinct() {
        List<String> ids = java.util.stream.IntStream.range(0, 500)
                .mapToObj(i -> WorkflowRunIds.newRunId()).distinct().toList();
        assertEquals(500, ids.size(), "500 次发号出现重复：随机源或位数不足");
        assertTrue(ids.stream().allMatch(WorkflowRunIds::isValid));
        assertEquals("WR-".length() + 32, ids.get(0).length());
        // normalize 只接受合法值，非法一律 null（不抛，交由上层换发）。
        assertEquals("WR-a", WorkflowRunIds.normalize("  WR-a  "));
        assertNull(WorkflowRunIds.normalize("nope"));
        assertNull(WorkflowRunIds.normalize(null));
    }

    @Test
    @DisplayName("RC-03 绑定后可读，关闭时恢复原值而不是删键")
    void bindRestoresPreviousValue() {
        assertNull(WfRunContext.current());
        String outer = WorkflowRunIds.newRunId();
        try (WfRunContext.Scope o = WfRunContext.bind(outer)) {
            assertTrue(o.isActive());
            assertEquals(outer, WfRunContext.current());
            String inner = WorkflowRunIds.newRunId();
            try (WfRunContext.Scope i = WfRunContext.bind(inner)) {
                assertEquals(inner, WfRunContext.current());
            }
            assertEquals(outer, WfRunContext.current(), "内层关闭必须回滚到外层值，而不是清空");
        }
        assertNull(WfRunContext.current(), "最外层关闭后应回到未绑定");
    }

    @Test
    @DisplayName("RC-04 非法值不绑定、不抛，且不会污染既有上下文")
    void invalidBindIsInert() {
        String valid = WorkflowRunIds.newRunId();
        try (WfRunContext.Scope ignored = WfRunContext.bind(valid)) {
            try (WfRunContext.Scope bad = WfRunContext.bind("trace-looking-value")) {
                assertFalse(bad.isActive(), "非法值不得声称已建立上下文");
                assertEquals(valid, WfRunContext.current(), "非法绑定不得覆盖在册标识");
            }
            assertEquals(valid, WfRunContext.current(), "非法作用域关闭不得动在册值");
        }
        assertNull(WfRunContext.current());
    }

    @Test
    @DisplayName("RC-05 两标识独立存取：只缺一个时另一个仍可用")
    void twoAxesAreIndependent() {
        String trace = TraceIds.newTraceId();
        String runId = WorkflowRunIds.newRunId();
        try (TraceIds.Scope t = TraceIds.bind(trace)) {
            WfRunContext.Snapshot onlyTrace = WfRunContext.snapshot();
            assertTrue(onlyTrace.usable());
            assertNull(onlyTrace.workflowRunId());
            assertEquals(trace, onlyTrace.traceId());
            try (WfRunContext.Scope r = WfRunContext.bind(runId)) {
                WfRunContext.Snapshot both = WfRunContext.snapshot();
                assertEquals(runId, both.workflowRunId());
                assertEquals(trace, both.traceId());
            }
        }
        try (WfRunContext.Scope installed = WfRunContext.install(
                new WfRunContext.Snapshot(runId, null))) {
            assertTrue(installed.isActive());
            assertEquals(runId, WfRunContext.current());
            assertNull(TraceIds.current(), "快照里缺 TraceId 时不得凭空造一个");
        }
        assertFalse(WfRunContext.install(null).isActive(), "空快照应返回惰性作用域而非抛");
        assertFalse(new WfRunContext.Snapshot(null, null).usable());
    }

    /**
     * RC-06（P1-01 的核心面）线程复用不得串号。
     *
     * <p>复现的是真实事故形状：同一个容器线程连续处理两个请求，
     * 第一个请求的作用域关闭后线程回到「未绑定」，第二个请求才不会拿到别人的执行标识。
     * 这里刻意<b>不使用</b> try-with-resources 的正常路径，而是显式 close 后再查，
     * 因为线上漏清通常出现在异常分支。</p>
     */
    @Test
    @DisplayName("RC-06 同一线程连续两轮：第二轮不得拿到第一轮的执行标识")
    void threadReuseDoesNotLeakAcrossTurns() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            AtomicReference<String> firstSeen = new AtomicReference<>();
            AtomicReference<String> leakedAfterClose = new AtomicReference<>();
            AtomicReference<String> secondSeen = new AtomicReference<>();
            String runA = WorkflowRunIds.newRunId();
            String runB = WorkflowRunIds.newRunId();

            CountDownLatch done = new CountDownLatch(1);
            pool.submit(() -> {
                WfRunContext.Scope scopeA = WfRunContext.bind(runA);
                firstSeen.set(WfRunContext.current());
                scopeA.close();
                leakedAfterClose.set(WfRunContext.current());
                WfRunContext.bind(runB).close();
                secondSeen.set(WfRunContext.current());
                // 异常分支：绑定后不显式关闭，靠 clear() 兜底（模拟过滤器 finally）。
                WfRunContext.bind("WR-boom");
                WfRunContext.clear();
                done.countDown();
            });
            assertTrue(done.await(10, TimeUnit.SECONDS), "工作线程未在时限内完成");
            assertEquals(runA, firstSeen.get());
            assertNull(leakedAfterClose.get(), "关闭后线程上仍挂着上一轮标识：这就是串号");
            assertNull(secondSeen.get(), "第二轮关闭后同样必须归零");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("RC-07 跨线程搬运必须显式：新线程默认无上下文，装快照后可取回两个标识")
    void snapshotRoundTripAcrossThreads() throws Exception {
        String trace = TraceIds.newTraceId();
        String runId = WorkflowRunIds.newRunId();
        WfRunContext.Snapshot snapshot;
        try (TraceIds.Scope t = TraceIds.bind(trace); WfRunContext.Scope r = WfRunContext.bind(runId)) {
            snapshot = WfRunContext.snapshot();
        }
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            AtomicReference<String> rawCurrent = new AtomicReference<>("UNSET");
            AtomicReference<String> carriedRun = new AtomicReference<>();
            AtomicReference<String> carriedTrace = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            pool.submit(() -> {
                rawCurrent.set(WfRunContext.current());
                try (WfRunContext.Scope installed = WfRunContext.install(snapshot)) {
                    carriedRun.set(WfRunContext.current());
                    carriedTrace.set(TraceIds.current());
                }
                done.countDown();
            });
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertNull(rawCurrent.get(), "上下文不得自动跟到别的线程：MDC 是线程内的");
            assertEquals(runId, carriedRun.get(), "显式搬运后应能取回执行标识");
            assertEquals(trace, carriedTrace.get(), "显式搬运后应能取回关联号");
            assertNull(WfRunContext.current(), "本线程不受工作线程影响");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("RC-08 clear 只清执行标识键，请求层的关联号键归请求层")
    void clearTouchesOnlyOwnKey() {
        String trace = TraceIds.newTraceId();
        try (TraceIds.Scope t = TraceIds.bind(trace)) {
            WfRunContext.bind(WorkflowRunIds.newRunId());
            assertNotNull(WfRunContext.current());
            WfRunContext.clear();
            assertNull(WfRunContext.current(), "本层键必须被清掉");
            assertEquals(trace, TraceIds.current(), "本层无权清理请求层的键：越权清会把访问日志打成 unknown");
        }
    }

    @Test
    @DisplayName("RC-09 并发绑定各线程互不可见（20 线程各自标识全部读回原值）")
    void concurrentBindsAreThreadLocal() throws Exception {
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<java.util.concurrent.Future<Boolean>> results = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                String runId = WorkflowRunIds.newRunId();
                results.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try (WfRunContext.Scope scope = WfRunContext.bind(runId)) {
                        Thread.sleep(5L);
                        return scope.isActive() && runId.equals(WfRunContext.current());
                    }
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            for (var f : results) {
                assertTrue(f.get(20, TimeUnit.SECONDS), "并发绑定出现互相覆盖或读回空值");
            }
        } finally {
            pool.shutdownNow();
        }
        assertNull(WfRunContext.current());
    }

    @Test
    @DisplayName("RC-10 作用域对象可重复关闭且不报错（业务在 catch 与 finally 两处关闭的形状）")
    void scopeCloseIsIdempotent() {
        WfRunContext.Scope scope = WfRunContext.bind(WorkflowRunIds.newRunId());
        assertTrue(scope.isActive());
        scope.close();
        scope.close();
        scope.close();
        assertNull(WfRunContext.current());
        assertFalse(WfRunContext.bind("bad").isActive());
    }
}
