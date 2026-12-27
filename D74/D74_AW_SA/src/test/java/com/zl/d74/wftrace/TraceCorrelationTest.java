package com.zl.d74.wftrace;

import com.zl.d74.wftrace.WfTraceFixtures;
import com.zl.d74.workflow.WorkflowPorts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 跨请求关联用例（C 组）。
 *
 * <p>本组要证的是：<b>一次用户请求在服务端只应有一个标识</b>，并且流程实例的轨迹行共享它。
 * 关联失效不会让任何功能变红，只会让排障时「按请求查链路」这件事彻底做不成——
 * 所以必须用断言把它钉住，而不是靠约定。</p>
 */
@DisplayName("跨请求关联与标识形状（C）")
class TraceCorrelationTest {

    @AfterEach
    void clearMdc() {
        MDC.remove(TraceIds.MDC_KEY);
    }

    @Test
    @DisplayName("C-01 MDC 往返可用：请求层的键名被本层复用，未另立第二个键")
    void mdcRoundTrip() {
        assertEquals("requestId", TraceIds.MDC_KEY, "键名必须与请求层常量同源，否则日志与轨迹各说各话");
        MDC.put(TraceIds.MDC_KEY, "req-abc-123");
        assertEquals("req-abc-123", TraceIds.current());
        MDC.remove(TraceIds.MDC_KEY);
        assertNull(TraceIds.current(), "清理后不得残留（线程复用会串号）");
    }

    @Test
    @DisplayName("C-02 请求上下文优先：已有标识时 bind 复用，不自发新号")
    void reusesRequestContext() {
        MDC.put(TraceIds.MDC_KEY, "req-outer-0001");
        try (TraceIds.Scope scope = TraceIds.bind(null)) {
            assertEquals("req-outer-0001", scope.traceId());
            assertTrue(scope.reusedRequestContext(), "复用即关联成立；这里若为假说明本层在另发号");
        }
        assertEquals("req-outer-0001", MDC.get(TraceIds.MDC_KEY), "关闭后必须还原请求层标识，不得清掉");
    }

    @Test
    @DisplayName("C-03 外传标识不得覆盖请求上下文（防把当前请求换成别人的号）")
    void requestContextWinsOverPreferred() {
        MDC.put(TraceIds.MDC_KEY, "req-outer-0002");
        try (TraceIds.Scope scope = TraceIds.bind("req-hijack-9999")) {
            assertEquals("req-outer-0002", scope.traceId(), "带外标识不得改写当前请求的关联号");
        }
    }

    @Test
    @DisplayName("C-04 无请求上下文时发新号，并把 MDC 恢复为空缺")
    void generatesWhenAbsent() {
        assertNull(TraceIds.current());
        String issued;
        try (TraceIds.Scope scope = TraceIds.bind(null)) {
            issued = scope.traceId();
            assertFalse(scope.reusedRequestContext());
            assertTrue(TraceIds.isValid(issued), "发号必须过自己的形状闸门");
            assertEquals(32, issued.length(), "发号形态与请求层一致：32 位十六进制");
            assertEquals(issued, TraceIds.current(), "绑定期间采集器要能从 MDC 读回同一个号");
        }
        assertNull(TraceIds.current(), "previous 为空时关闭应清键，不得把号留在复用线程上");
    }

    @Test
    @DisplayName("C-05 同实例多步骤共享一个 traceId（跨步骤关联）")
    void rowsShareOneTrace() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 100L, 200L, 900L);

        ports.resolvePrincipal(WfTraceFixtures.request());
        ports.scopeOf(WfTraceFixtures.context());
        ports.retrieveEvidence(new WorkflowPorts.EvidenceQuery("E-9", "硬件", QUERY(), 5), null);

        assertEquals(3, recorder.size());
        assertEquals(1, recorder.rows().stream().map(FlowTraceRecord::traceId).distinct().count(),
                "三步必须同一标识");
        assertEquals(WfTraceFixtures.TRACE, recorder.rows().get(2).traceId());
    }

    private static String QUERY() {
        return "fault:E-9";
    }

    @Test
    @DisplayName("C-06 两个请求互不串号（模拟线程复用）")
    void twoRequestsDoNotCollide() {
        FlowTraceRecorder first;
        try (TraceIds.Scope scope = TraceIds.bind(null)) {
            first = new FlowTraceRecorder(scope.traceId(), "REQ-ONE", WfTraceBudget.defaults());
            first.record(TracedStep.PRINCIPAL, StepVerdict.PROCEED, "RESOLVED", 10L,
                    "RESOLVED", 0, false, 0, true, null);
        }
        assertNull(TraceIds.current(), "第一个请求结束后线程必须干净");

        FlowTraceRecorder second;
        try (TraceIds.Scope scope = TraceIds.bind(null)) {
            second = new FlowTraceRecorder(scope.traceId(), "REQ-TWO", WfTraceBudget.defaults());
            second.record(TracedStep.PRINCIPAL, StepVerdict.PROCEED, "RESOLVED", 12L,
                    "RESOLVED", 0, false, 0, true, null);
        }

        assertNotEquals(first.traceId(), second.traceId(), "两次发号不得相同");
        assertEquals(first.traceId(), first.rows().get(0).traceId());
        assertEquals(second.traceId(), second.rows().get(0).traceId());
    }

    @Test
    @DisplayName("C-07 非法与超长标识一律拒收，且采集器构造同样拒收")
    void rejectsBadShapes() {
        assertFalse(TraceIds.isValid(null));
        assertFalse(TraceIds.isValid(""));
        assertFalse(TraceIds.isValid("has space"));
        assertFalse(TraceIds.isValid("中文标识"));
        assertFalse(TraceIds.isValid("quote\"inside"));
        assertFalse(TraceIds.isValid("a".repeat(TraceIds.MAX_LENGTH + 1)));
        assertTrue(TraceIds.isValid("a".repeat(TraceIds.MAX_LENGTH)));

        assertThrows(IllegalArgumentException.class,
                () -> new FlowTraceRecorder("bad id!", WfTraceFixtures.INSTANCE, WfTraceBudget.defaults()));
        assertThrows(IllegalArgumentException.class,
                () -> new FlowTraceRecorder(WfTraceFixtures.TRACE, "bad instance", WfTraceBudget.defaults()));
    }

    @Test
    @DisplayName("C-08 入站规整与请求层脱敏件同源（同一批输入两侧结论一致）")
    void normalizationIsSameSource() {
        String[] inputs = {"ok-1_2", "  spaced  ", "中文标识", "quote\"inside", "line\nbreak", "", "UPPER-case_9"};
        com.zl.d74.logging.AccessLogProperties props = new com.zl.d74.logging.AccessLogProperties();
        com.zl.d74.logging.LogMaskingUtils masking = new com.zl.d74.logging.LogMaskingUtils(props);
        for (String in : inputs) {
            String masked = masking.sanitizeInboundRequestId(in);
            String ours = TraceIds.normalize(in);
            assertEquals(ours == null, masked == null, "同一输入两侧必须同时合格或同时拒收：" + in);
            if (ours != null) {
                assertEquals(masked, ours, "字符集分叉会让过滤器放过、审计面拒收：" + in);
            }
        }
        // 超长只在审计面拒收：请求层不设长度上界，这是两侧唯一的刻意差异，单独钉住防误改。
        String long64 = "x".repeat(TraceIds.MAX_LENGTH);
        assertEquals(long64, masking.sanitizeInboundRequestId(long64));
        assertEquals(long64, TraceIds.normalize(long64));
        assertNull(TraceIds.normalize("x".repeat(TraceIds.MAX_LENGTH + 1)));
    }

    @Test
    @DisplayName("C-09 记录行必须自带关联号，构造期即拒空号")
    void recordCannotDropTrace() {
        assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(1, null,
                WfTraceFixtures.INSTANCE, TracedStep.PRINCIPAL, StepVerdict.PROCEED, "RESOLVED",
                com.zl.d74.workflow.WorkflowStatus.IN_PROGRESS, 5L, DataAccessKind.NONE,
                "RESOLVED", 0, false, 0, true, null));
        assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(1, "bad id",
                WfTraceFixtures.INSTANCE, TracedStep.PRINCIPAL, StepVerdict.PROCEED, "RESOLVED",
                com.zl.d74.workflow.WorkflowStatus.IN_PROGRESS, 5L, DataAccessKind.NONE,
                "RESOLVED", 0, false, 0, true, null));
    }
}
