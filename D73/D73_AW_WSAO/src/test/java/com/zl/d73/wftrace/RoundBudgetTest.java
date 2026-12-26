package com.zl.d73.wftrace;

import com.zl.d73.workflow.NodeContracts;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 执行轮数用例（B 组）。
 *
 * <p>本组证三件事：阈值<b>来自既有节点契约</b>而非本代新造；越界后<b>端口真的没被调用</b>
 * （只返回拒绝形态）；以及「行数封顶」与「轮数封顶」是两道独立的闸——
 * 前者保护内存，后者保护世界不被反复写。</p>
 */
@DisplayName("执行轮数预算与终止（B）")
class RoundBudgetTest {

    private static WorkflowPorts.EvidenceQuery query() {
        return new WorkflowPorts.EvidenceQuery("E-9", "硬件", "fault:E-9", 5);
    }

    @Test
    @DisplayName("B-01 轮数阈值与节点契约同源，且在册值逐项可核")
    void thresholdsComeFromContracts() {
        for (TracedStep step : TracedStep.values()) {
            assertEquals(NodeContracts.of(step.node()).maxAttempts(), step.maxRounds(),
                    "阈值不得自造：" + step);
        }
        assertEquals(1, TracedStep.PRINCIPAL.maxRounds());
        assertEquals(1, TracedStep.SCOPE.maxRounds());
        assertEquals(2, TracedStep.EVIDENCE.maxRounds(), "检索节点在册允许两次（改写检索词）");
        assertEquals(1, TracedStep.DRAFT.maxRounds());
        assertEquals(1, TracedStep.APPROVAL.maxRounds());
        for (TracedStep step : TracedStep.values()) {
            assertTrue(step.maxRounds() >= 1, "上限必须为正，否则链路一步都走不动：" + step);
        }
    }

    @Test
    @DisplayName("B-02 检索步第 2 次放行、第 3 次拦下，且端口调用数停在 2")
    void evidenceAllowsDeclaredAttemptsOnly() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder,
                0L, 100L, 200L, 300L, 400L, 500L, 600L, 700L, 800L, 900L);

        ports.retrieveEvidence(query(), null);
        ports.retrieveEvidence(query(), null);
        ports.retrieveEvidence(query(), null);

        assertEquals(2, scripted.calls(TracedStep.EVIDENCE), "第三次不得穿透闸门触达端口");
        assertEquals(3, recorder.size(), "两次放行一行一条，拦下的一行也必须留痕");
        FlowTraceRecord blocked = recorder.rows().get(2);
        assertEquals(TracingWorkflowPorts.ROUND_BUDGET_EXCEEDED, blocked.reasonCode());
        assertEquals(0L, blocked.elapsedMicros(), "被拦下的调用没有发生，禁记耗时");
    }

    @Test
    @DisplayName("B-03 越界返回的是既有封闭形态，且链层可据此正常走失败分支")
    void refusalUsesExistingVocabulary() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 10L, 20L, 30L);

        ports.retrieveEvidence(query(), null);
        WorkflowPorts.EvidenceResolution second = ports.retrieveEvidence(query(), null);
        WorkflowPorts.EvidenceResolution third = ports.retrieveEvidence(query(), null);

        assertEquals(WorkflowPorts.EvidenceStatus.DENIED, third.status());
        assertEquals(0, third.hitCount());
        assertTrue(third.refs().isEmpty(), "拒绝形态不得带引用清单");
        assertEquals(TracingWorkflowPorts.ROUND_BUDGET_EXCEEDED, third.note());
        assertEquals(WorkflowPorts.EvidenceStatus.HIT, second.status(), "第 2 次仍在预算内");
    }

    @Test
    @DisplayName("B-04 身份步二次调用被拦，落 INVALID 而非放行")
    void principalStepIsSingleShot() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 10L, 20L, 30L);

        assertEquals(WorkflowPorts.PrincipalStatus.RESOLVED,
                ports.resolvePrincipal(WfTraceFixtures.request()).status());
        WorkflowPorts.PrincipalResolution second = ports.resolvePrincipal(WfTraceFixtures.request());

        assertEquals(WorkflowPorts.PrincipalStatus.INVALID, second.status());
        assertNull(second.context(), "被拦下时不得再交出一个可信主体");
        assertEquals(TracingWorkflowPorts.ROUND_BUDGET_EXCEEDED, second.reasonCode());
        assertEquals(1, scripted.calls(TracedStep.PRINCIPAL));
    }

    @Test
    @DisplayName("B-05 可见域步不参与闸门（只记不拦），连调三次全部透传")
    void scopeStepIsRecordOnly() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 1L, 2L, 3L, 4L, 5L);

        assertNotNull(ports.scopeOf(WfTraceFixtures.context()));
        assertNotNull(ports.scopeOf(WfTraceFixtures.context()));
        assertNotNull(ports.scopeOf(WfTraceFixtures.context()));

        assertEquals(3, scripted.calls(TracedStep.SCOPE), "本步无副作用，拦它只会把拒绝变成空指针");
        assertEquals(3, recorder.size());
        assertTrue(recorder.rows().stream().allMatch(r -> r.step() == TracedStep.SCOPE));
    }

    @Test
    @DisplayName("B-06 写步与裁决步各只放行一次（第二次必须是拒绝）")
    void writeAndDecisionStepsRefuseSecondAttempt() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 1L, 2L, 3L, 4L, 5L);

        assertEquals(WorkflowPorts.WriteVerdict.CREATED,
                ports.writeDraft(draftCommand(), null).verdict());
        WorkflowPorts.DraftResult again = ports.writeDraft(draftCommand(), null);
        assertEquals(WorkflowPorts.WriteVerdict.REJECTED, again.verdict());
        assertNull(again.draftId(), "越界时不得给出草稿标识");

        assertEquals(WorkflowPorts.ApprovalVerdict.ALLOWED, ports.decideApproval(null).verdict());
        assertEquals(WorkflowPorts.ApprovalVerdict.DENIED, ports.decideApproval(null).verdict());

        assertEquals(1, scripted.calls(TracedStep.DRAFT));
        assertEquals(1, scripted.calls(TracedStep.APPROVAL));
        assertEquals(4, recorder.writeStepCount(), "写步与改判步各两行留痕（放行一次、拦下一次）");
    }

    private static WorkflowPorts.DraftCommand draftCommand() {
        return new WorkflowPorts.DraftCommand(WfTraceFixtures.USER_ID, "E-9", "MX-100",
                "异响", "硬件", null, 1_700_000_000L);
    }

    @Test
    @DisplayName("B-07 行数封顶只丢行不抛错（观测件禁成为业务故障源）")
    void recordCapDropsSilently() {
        FlowTraceRecorder recorder = WfTraceFixtures.recorder(3);
        for (int i = 0; i < 10; i++) {
            recorder.status(WorkflowStatus.IN_PROGRESS);
            FlowTraceRecord row = recorder.record(TracedStep.EVIDENCE, StepVerdict.PROCEED, "HIT",
                    5L, "RESOLVED", 0, false, 1, true, null);
            if (i >= 3) {
                assertNull(row, "超预算必须返回 null，而不是抛异常打断调用方");
            } else {
                assertNotNull(row);
            }
        }
        assertEquals(3, recorder.size());
        assertEquals(7, recorder.droppedByBudget());
        assertTrue(recorder.isBudgetExhausted());
        assertEquals(0, recorder.droppedAfterSeal());
    }

    @Test
    @DisplayName("B-08 封存后禁追加：终态不可逆在观测面的投影")
    void sealStopsAppend() {
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        recorder.record(TracedStep.PRINCIPAL, StepVerdict.PROCEED, "RESOLVED", 5L,
                "RESOLVED", 0, false, 0, true, null);
        recorder.status(WorkflowStatus.APPROVED);
        recorder.seal();

        assertNull(recorder.record(TracedStep.DRAFT, StepVerdict.PROCEED, "CREATED", 9L,
                "RESOLVED", 0, false, 1, true, null));
        assertEquals(1, recorder.size(), "封存后不得补记，否则轨迹可被事后改写");
        assertEquals(1, recorder.droppedAfterSeal());
        assertTrue(recorder.isSealed());
        assertTrue(recorder.summaryLine().contains("sealed=true"));
    }

    @Test
    @DisplayName("B-09 两道闸独立生效：100 次重入下端口只被调 2 次、行数封顶在预算内")
    void twoGatesAreIndependent() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder(8);
        TracingWorkflowPorts ports = new TracingWorkflowPorts(scripted, recorder, () -> 1L);

        for (int i = 0; i < 100; i++) {
            ports.retrieveEvidence(query(), null);
        }

        assertEquals(TracedStep.EVIDENCE.maxRounds(), scripted.calls(TracedStep.EVIDENCE),
                "轮数闸必须把重入压到契约上限");
        assertEquals(8, recorder.size(), "行数闸必须独立生效（否则被拦行会把堆吃穿）");
        assertEquals(92, recorder.droppedByBudget());
        assertEquals(0, recorder.attentionCount(), "拒绝行属安全闸生效，不得计入告警");
    }

    @Test
    @DisplayName("B-10 慢步判定与累计耗时按注入时钟计算，不读系统时间")
    void elapsedUsesInjectedClock() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = new FlowTraceRecorder(WfTraceFixtures.TRACE,
                WfTraceFixtures.INSTANCE, new WfTraceBudget(16, 100L));
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 1_500L, 1_500L, 1_500L);

        ports.resolvePrincipal(WfTraceFixtures.request());
        ports.scopeOf(WfTraceFixtures.context());

        assertEquals(1_500L, recorder.rows().get(0).elapsedMicros());
        assertEquals(0L, recorder.rows().get(1).elapsedMicros(), "时钟不动则耗时为 0，不得凭空造数");
        assertEquals(1, recorder.slowCount(), "阈值 100 微秒，只有第一步算慢");
        assertEquals(recorder.rows().get(0), recorder.slowest());
        assertEquals(1_500L, recorder.totalElapsedMicros());
        assertTrue(recorder.summaryLine().contains("slow=1"));
    }
}
