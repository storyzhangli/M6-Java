package com.zl.d72.recovery;

import com.zl.d72.common.ResultCode;
import com.zl.d72.mainchain.ChainStage;
import com.zl.d72.mainchain.ChainVerdict;
import com.zl.d72.mainchain.StageOutcome;
import com.zl.d72.mainchain.route.RouteOutcome;
import com.zl.d72.recovery.RecoveryFixtures;
import com.zl.d72.resilience.ModelErrorCategory;
import com.zl.d72.statemachine.StateErrorKind;
import com.zl.d72.tool.ToolOutcome;
import com.zl.d72.workflow.NodeOutcome;
import com.zl.d72.workflow.WorkflowNode;
import com.zl.d72.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 四类故障注入单测（I 面）——当日交付物「可恢复／终止状态」定义的验收件。
 *
 * <p>每一例都从<b>前代真实结论枚举</b>出发（不是手造信号），经 {@link FailureClassifier}
 * 翻译成信号，再进 {@link RecoveryLedger} 判定，因此同时验到三件事：翻译是否一对一、
 * 表是否落在预期行、收口状态与前代错误语义是否一致。</p>
 */
@DisplayName("四类故障注入（I）")
class RecoveryFaultInjectionTest {

    private static RecoveryDecision decide(FailureSignal signal) {
        return RecoveryFixtures.ledger().decide(signal);
    }

    // ── 检索为空 ──
    @Test
    @DisplayName("I-01 检索空（节点面）首次给改写重放")
    void retrievalEmptyFirstReplay() {
        FailureSignal s = FailureClassifier.fromNodeOutcome(FailureSite.EVIDENCE_RETRIEVAL,
                NodeOutcome.EMPTY, 1);
        assertNotNull(s);
        assertEquals(FailureFamily.RETRIEVAL_EMPTY, s.family());
        assertEquals(FailureNature.TRANSIENT, s.nature());
        RecoveryDecision d = decide(s);
        assertEquals(RecoveryAction.REPLAY_ALTERNATIVE, d.action());
        assertEquals(RecoveryPolicy.rowOf(FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT)
                .replayAction(), d.action());
    }

    @Test
    @DisplayName("I-02 检索空二次仍空：收口是降级回答而非失败")
    void retrievalEmptySecondDegrades() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        ledger.decide(FailureClassifier.fromNodeOutcome(FailureSite.EVIDENCE_RETRIEVAL, NodeOutcome.EMPTY, 1));
        RecoveryDecision d = ledger.decide(FailureClassifier.fromNodeOutcome(
                FailureSite.EVIDENCE_RETRIEVAL, NodeOutcome.EMPTY, 2));
        assertEquals(RecoveryAction.DEGRADE_ANSWER, d.action());
        assertEquals(WorkflowStatus.ANSWERED, d.terminalStatus());
        assertEquals(ResultCode.SUCCESS, d.resultCode(), "空证据出受限定回答，不得报后端故障");
        assertTrue(d.terminatesRun());
    }

    @Test
    @DisplayName("I-03 工具面空结果与链面 NO_EVIDENCE 归同一族")
    void emptyAcrossSources() {
        FailureSignal byTool = FailureClassifier.fromToolOutcome(FailureSite.TOOL_QUERY, ToolOutcome.EMPTY, 1);
        FailureSignal byVerdict = FailureClassifier.fromChainVerdict(FailureSite.EVIDENCE_RETRIEVAL,
                ChainVerdict.NO_EVIDENCE, 1);
        assertNotNull(byTool);
        assertNotNull(byVerdict);
        assertEquals(byTool.family(), byVerdict.family());
        assertEquals(byTool.nature(), byVerdict.nature());
        assertEquals(FailureSite.TOOL_QUERY, byTool.site());
    }

    @Test
    @DisplayName("I-04 主链 EMPTY 不算失败（与前代判定同源，本层不得翻案）")
    void stageEmptyIsNotFailure() {
        assertNull(FailureClassifier.fromStageOutcome(FailureSite.EVIDENCE_RETRIEVAL, StageOutcome.EMPTY, 1));
        assertNull(FailureClassifier.fromStageOutcome(FailureSite.ANSWER_GENERATION, StageOutcome.DEGRADED, 1));
        assertNull(FailureClassifier.fromNodeOutcome(FailureSite.EVIDENCE_RETRIEVAL, NodeOutcome.NOT_REACHED, 1));
    }

    // ── 工具失败 ──
    @Test
    @DisplayName("I-05 后端失败在单预算读位一步即止，落数据源不可用")
    void toolFailureSingleBudgetStops() {
        RecoveryDecision d = decide(FailureClassifier.fromToolOutcome(FailureSite.TOOL_QUERY,
                ToolOutcome.BACKEND_FAIL, 1));
        assertEquals(TerminationCause.BUDGET_EXHAUSTED, d.cause());
        assertEquals(WorkflowStatus.ABORTED_BACKEND, d.terminalStatus());
        assertEquals(ResultCode.DATA_SOURCE_UNAVAILABLE, d.resultCode());
    }

    @Test
    @DisplayName("I-06 后端失败在双预算证据位先重放一次")
    void toolFailureReplaysOnce() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        RecoveryDecision d1 = ledger.decide(FailureClassifier.fromNodeOutcome(
                FailureSite.EVIDENCE_RETRIEVAL, NodeOutcome.BACKEND_UNAVAILABLE, 1));
        assertEquals(RecoveryAction.REPLAY_SAME, d1.action());
        RecoveryDecision d2 = ledger.decide(FailureClassifier.fromNodeOutcome(
                FailureSite.EVIDENCE_RETRIEVAL, NodeOutcome.BACKEND_UNAVAILABLE, 2));
        assertEquals(TerminationCause.NO_PROGRESS, d2.cause());
        assertEquals(WorkflowStatus.ABORTED_BACKEND, d2.terminalStatus());
        assertEquals(2, ledger.decisions());
    }

    @Test
    @DisplayName("I-07 工具禁用位属配置面：禁重放也禁降级")
    void disabledToolIsConfigFailure() {
        RecoveryDecision d = decide(FailureClassifier.fromToolOutcome(FailureSite.TOOL_QUERY,
                ToolOutcome.DISABLED, 1));
        assertEquals(FailureNature.POLICY, d.signal().nature());
        assertEquals(TerminationCause.REPLAY_FORBIDDEN, d.cause());
        assertEquals(ResultCode.AI_CONFIG_ERROR, d.resultCode());
        assertEquals(RecoveryAction.TERMINATE, d.action());
        assertTrue(d.note().contains("本层只判收口") || d.note().contains("重放必同果"), d.note());
        assertTrue(RecoveryPolicy.rowOf(FailureFamily.TOOL_FAILURE, FailureNature.POLICY)
                .note().contains("BLOCKED_UNBOUND"), "行注须点明与路由层同源");
    }

    @Test
    @DisplayName("I-08 状态机后端类错误携带前代结果码，不被表内兜底码覆盖")
    void auditFailureKeepsPredecessorCode() {
        RecoveryDecision d = decide(FailureClassifier.fromStateErrorKind(FailureSite.DRAFT_WRITE,
                StateErrorKind.APPROVAL_AUDIT_FAILED, 1));
        assertEquals(FailureFamily.TOOL_FAILURE, d.signal().family());
        assertEquals(ResultCode.APPROVAL_AUDIT_UNAVAILABLE, d.resultCode(),
                "前代已给出 5003，本层不得改报 5030");
        assertTrue(d.note().contains("码取前代提示"), d.note());
    }

    // ── 模型超时 ──
    @Test
    @DisplayName("I-09 读超时不重放：重试权在韧性层")
    void readTimeoutNotReplayed() {
        FailureSignal s = FailureClassifier.fromModelErrorCategory(FailureSite.ANSWER_GENERATION,
                ModelErrorCategory.READ_TIMEOUT, 1);
        assertEquals(FailureFamily.MODEL_TIMEOUT, s.family());
        assertEquals(FailureNature.PERMANENT, s.nature(), "前代 isRetryable()=false 原样继承");
        RecoveryDecision d = decide(s);
        assertEquals(TerminationCause.REPLAY_FORBIDDEN, d.cause());
        assertEquals(RecoveryAction.TERMINATE, d.action());
        assertEquals(ResultCode.AI_UNAVAILABLE, d.resultCode());
    }

    @Test
    @DisplayName("I-10 链面 ANSWER_TIMEOUT 与限流同为超时族，均零重放")
    void answerTimeoutAndRateLimit() {
        RecoveryDecision byVerdict = decide(FailureClassifier.fromChainVerdict(FailureSite.ANSWER_GENERATION,
                ChainVerdict.ANSWER_TIMEOUT, 1));
        RecoveryDecision byRate = decide(FailureClassifier.fromModelErrorCategory(FailureSite.EVIDENCE_RETRIEVAL,
                ModelErrorCategory.RATE_LIMIT_RECOVERABLE, 1));
        assertEquals(FailureFamily.MODEL_TIMEOUT, byVerdict.signal().family());
        assertEquals(FailureFamily.MODEL_TIMEOUT, byRate.signal().family());
        assertEquals(FailureNature.TRANSIENT, byRate.signal().nature());
        assertEquals(TerminationCause.REPLAY_FORBIDDEN, byRate.cause(),
                "即便瞬时，本层也不得叠加第二次重试（否则变 2×2）");
    }

    @Test
    @DisplayName("I-11 未知错误按后端失败兜底（fail-closed，不当成可自愈超时）")
    void unknownCategoryFailsClosed() {
        FailureSignal s = FailureClassifier.fromModelErrorCategory(FailureSite.TOOL_QUERY,
                ModelErrorCategory.UNKNOWN, 1);
        assertEquals(FailureFamily.TOOL_FAILURE, s.family());
        assertEquals(FailureNature.PERMANENT, s.nature());
        RecoveryDecision d = decide(s);
        assertEquals(TerminationCause.REPLAY_FORBIDDEN, d.cause());
        assertEquals(WorkflowStatus.ABORTED_BACKEND, d.terminalStatus());
    }

    @Test
    @DisplayName("I-12 用户取消不是故障")
    void clientCancelledIsNotFailure() {
        assertNull(FailureClassifier.fromModelErrorCategory(FailureSite.ANSWER_GENERATION,
                ModelErrorCategory.CLIENT_CANCELLED, 1));
    }

    // ── 业务冲突 ──
    @Test
    @DisplayName("I-13 裁决超时落 4091 而非 4090，收口态仍为前代终态")
    void expiredDraftKeepsExpiryCode() {
        RecoveryDecision d = decide(FailureClassifier.fromStateErrorKind(FailureSite.DRAFT_WRITE,
                StateErrorKind.APPROVAL_EXPIRED, 1));
        assertEquals(FailureFamily.BUSINESS_CONFLICT, d.signal().family());
        assertEquals(ResultCode.TICKET_DRAFT_EXPIRED, d.resultCode());
        assertEquals(WorkflowStatus.ABORTED_BACKEND, d.terminalStatus());
        assertTrue(d.terminalStatus().isTerminal());
    }

    @Test
    @DisplayName("I-14 裁决冲突转人工挂起，不落终态")
    void conflictSuspendsForHuman() {
        RecoveryDecision d = decide(FailureClassifier.fromStateErrorKind(FailureSite.HUMAN_APPROVAL,
                StateErrorKind.APPROVAL_CONFLICT, 1));
        assertEquals(RecoveryAction.SUSPEND_HUMAN, d.action());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, d.terminalStatus());
        assertFalse(d.terminalStatus().isTerminal(), "挂起态必须可被人工推进，不得当终态收掉");
        assertTrue(d.action().needsHuman());
        assertEquals(ResultCode.TICKET_DRAFT_CONFLICT, d.resultCode());
    }

    @Test
    @DisplayName("I-15 多分支同现走澄清，与前代 NEEDS_CLARIFICATION 同构")
    void clarifyRouteBranch() {
        RecoveryDecision d = decide(FailureClassifier.fromRouteOutcome(FailureSite.CLASSIFICATION,
                RouteOutcome.CLARIFY_REQUIRED, 1));
        assertEquals(RecoveryAction.CLARIFY_USER, d.action());
        assertTrue(d.action().needsUser());
        assertEquals(WorkflowStatus.ANSWERED, d.terminalStatus());
        assertEquals(ResultCode.SUCCESS, d.resultCode());
    }

    @Test
    @DisplayName("I-16 越权与不可信身份一律 ACCESS_DENIED，绝不因重放改变")
    void deniedAlwaysDenies() {
        for (FailureSignal s : new FailureSignal[] {
                FailureClassifier.fromToolOutcome(FailureSite.TOOL_QUERY, ToolOutcome.DENIED, 1),
                FailureClassifier.fromNodeOutcome(FailureSite.INPUT_VALIDATION, NodeOutcome.REJECTED_BY_POLICY, 1),
                FailureClassifier.fromRouteOutcome(FailureSite.CLASSIFICATION, RouteOutcome.DENIED_UNAUTHORIZED, 1),
                FailureClassifier.fromStateErrorKind(FailureSite.INPUT_VALIDATION,
                        StateErrorKind.PRINCIPAL_UNTRUSTED, 1),
                FailureClassifier.fromChainVerdict(FailureSite.INPUT_VALIDATION, ChainVerdict.SCOPE_DENIED, 1)}) {
            assertNotNull(s);
            RecoveryDecision d = decide(s);
            assertEquals(WorkflowStatus.ACCESS_DENIED, d.terminalStatus(), s.sourceEnum());
            assertEquals(RecoveryAction.TERMINATE, d.action(), s.sourceEnum());
            assertFalse(d.action().isReplay());
        }
    }

    @Test
    @DisplayName("I-17 非故障位不得进恢复层（含未接线与移交结论）")
    void nonFailuresStayOutside() {
        assertNull(FailureClassifier.fromRouteOutcome(FailureSite.CLASSIFICATION, RouteOutcome.DISPATCHED, 1));
        assertNull(FailureClassifier.fromRouteOutcome(FailureSite.CLASSIFICATION,
                RouteOutcome.BLOCKED_CHAIN_PRECONDITION, 1));
        assertNull(FailureClassifier.fromChainVerdict(FailureSite.ANSWER_GENERATION, ChainVerdict.ANSWERED, 1));
        assertNull(FailureClassifier.fromChainVerdict(FailureSite.ANSWER_GENERATION,
                ChainVerdict.ANSWER_UNVERIFIED, 1));
        assertNull(FailureClassifier.fromChainVerdict(FailureSite.ANSWER_GENERATION,
                ChainVerdict.ANSWER_FABRICATED_URL, 1));
        assertNull(FailureClassifier.fromChainVerdict(FailureSite.EVIDENCE_RETRIEVAL,
                ChainVerdict.EVIDENCE_REVOKED, 1));
        assertNull(FailureClassifier.fromChainVerdict(FailureSite.INPUT_VALIDATION,
                ChainVerdict.HANDOFF_WORKFLOW, 1));
    }

    @Test
    @DisplayName("I-18 位映射双向一致：RESOLVE 拆两义，其余一位一节点")
    void siteMappingRoundTrip() {
        assertEquals(FailureSite.ANSWER_GENERATION, FailureClassifier.siteOf(WorkflowNode.RESOLVE, false));
        assertEquals(FailureSite.DRAFT_WRITE, FailureClassifier.siteOf(WorkflowNode.RESOLVE, true));
        assertEquals(FailureSite.EVIDENCE_RETRIEVAL, FailureClassifier.siteOf(WorkflowNode.EVIDENCE, false));
        assertEquals(WorkflowNode.RESOLVE, FailureBranchGraph.siteToNode().get(FailureSite.DRAFT_WRITE));
        assertEquals(WorkflowNode.EVIDENCE, FailureBranchGraph.siteToNode().get(FailureSite.TOOL_QUERY));
        assertEquals(FailureSite.INPUT_VALIDATION, FailureClassifier.siteOf(ChainStage.INPUT_VALIDATE));
        assertEquals(FailureSite.CLASSIFICATION, FailureClassifier.siteOf(ChainStage.INTENT_CLASSIFY));
        assertEquals(FailureSite.EVIDENCE_RETRIEVAL, FailureClassifier.siteOf(ChainStage.RAG_RETRIEVE));
        assertEquals(FailureSite.ANSWER_GENERATION, FailureClassifier.siteOf(ChainStage.ANSWER_GENERATE));
        assertThrows(IllegalArgumentException.class, () -> FailureClassifier.siteOf((ChainStage) null));
        assertThrows(IllegalArgumentException.class, () -> FailureClassifier.siteOf(null, false));
    }
}