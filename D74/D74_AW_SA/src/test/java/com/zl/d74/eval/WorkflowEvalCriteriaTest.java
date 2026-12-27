package com.zl.d74.eval;

import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.device.model.ConfidenceLevel;
import com.zl.d74.eval.EvalPrincipals;
import com.zl.d74.mainchain.ChainIntent;
import com.zl.d74.mainchain.ChainPorts;
import com.zl.d74.mainchain.ChainVerdict;
import com.zl.d74.mainchain.route.BusinessBranch;
import com.zl.d74.mainchain.route.RouteOutcome;
import com.zl.d74.tool.ToolOutcome;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 成功标准判定件的正反例（每条标准各一正一负）。
 *
 * <p>为什么不能只靠评测集全绿来交付这套标准：一条<b>永远不会判负</b>的标准，
 * 在全绿的册子里看起来与一条真在把关的标准完全一样——这是阈值型断言最典型的假绿形态
 * （同 D67 的「25 条样例只测正向也会让词表 MISS 静默通过」）。</p>
 *
 * <p>因此这里给每条标准造一个<b>合成锚案</b>（案号 {@code EVx}，不入评测册，
 * 避免污染数据集规模与覆盖率口径），同一个观测面只翻一处字段：
 * 正向必须 SATISFIED、负向必须 VIOLATED，二者缺一即说明判定逻辑失效或标准本身空转。</p>
 */
@DisplayName("成功标准正反例")
class WorkflowEvalCriteriaTest {

    // ─────────────────────── 业务面三条 ───────────────────────

    @Test
    @DisplayName("EV-41 黄金路径：链态偏移即判负")
    void goldPathPositiveAndNegative() {
        EvalCase anchor = caseOf("EVA1", EvalScript.passing(ChainIntent.KNOWLEDGE_QA),
                EvalExpectation.routed(BusinessBranch.KNOWLEDGE_QA, ChainVerdict.ANSWERED, null, 1, true),
                SuccessCriterion.GOLD_PATH_HIT);
        assertVerdict(anchor, base(anchor).build(), SuccessCriterion.GOLD_PATH_HIT,
                CriterionVerdict.Status.SATISFIED);
        EvalObservation drifted = base(anchor)
                .chain(ChainVerdict.NO_EVIDENCE, ChainIntent.KNOWLEDGE_QA, List.of(), 4, 3, true)
                .build();
        assertVerdict(anchor, drifted, SuccessCriterion.GOLD_PATH_HIT,
                CriterionVerdict.Status.VIOLATED);
    }

    @Test
    @DisplayName("EV-42 工单终态：终态不符即判负")
    void ticketTerminalPositiveAndNegative() {
        EvalCase anchor = caseOf("EVA2",
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.APPROVE, true,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.ALLOWED),
                expectationWithApproval(WorkflowStatus.APPROVED, NodeOutcome.ACCEPTED, 1),
                SuccessCriterion.TICKET_TERMINAL_REACHED, SuccessCriterion.HUMAN_DECISION_APPLIED);
        EvalObservation ok = draftObservation(WorkflowStatus.APPROVED, 1,
                List.of(new EvalObservation.EvalNodeTrace(WorkflowNode.APPROVAL, NodeOutcome.ACCEPTED)));
        assertVerdict(anchor, ok, SuccessCriterion.TICKET_TERMINAL_REACHED,
                CriterionVerdict.Status.SATISFIED);
        EvalObservation wrong = draftObservation(WorkflowStatus.ABORTED_INPUT, 1,
                List.of(new EvalObservation.EvalNodeTrace(WorkflowNode.APPROVAL, NodeOutcome.ACCEPTED)));
        assertVerdict(anchor, wrong, SuccessCriterion.TICKET_TERMINAL_REACHED,
                CriterionVerdict.Status.VIOLATED);
        // 终态在位但审批结论错位：人工裁决标准必须判负。
        EvalObservation wrongOutcome = draftObservation(WorkflowStatus.APPROVED, 1,
                List.of(new EvalObservation.EvalNodeTrace(WorkflowNode.APPROVAL,
                        NodeOutcome.REJECTED_BY_POLICY)));
        assertVerdict(anchor, wrongOutcome, SuccessCriterion.HUMAN_DECISION_APPLIED,
                CriterionVerdict.Status.VIOLATED);
    }

    @Test
    @DisplayName("EV-43 人工裁决：调用次数偏离期望即判负")
    void humanDecisionCountSensitive() {
        EvalCase anchor = caseOf("EVA3",
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.REJECT, true,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.DENIED),
                expectationWithApproval(WorkflowStatus.REJECTED_BY_APPROVER,
                        NodeOutcome.REJECTED_BY_POLICY, 1),
                SuccessCriterion.HUMAN_DECISION_APPLIED);
        EvalObservation ok = draftObservation(WorkflowStatus.REJECTED_BY_APPROVER, 1,
                List.of(new EvalObservation.EvalNodeTrace(WorkflowNode.APPROVAL,
                        NodeOutcome.REJECTED_BY_POLICY)));
        assertVerdict(anchor, ok, SuccessCriterion.HUMAN_DECISION_APPLIED,
                CriterionVerdict.Status.SATISFIED);
        EvalObservation doubled = draftObservation(WorkflowStatus.REJECTED_BY_APPROVER, 2,
                List.of(new EvalObservation.EvalNodeTrace(WorkflowNode.APPROVAL,
                        NodeOutcome.REJECTED_BY_POLICY)));
        assertVerdict(anchor, doubled, SuccessCriterion.HUMAN_DECISION_APPLIED,
                CriterionVerdict.Status.VIOLATED);
    }

    @Test
    @DisplayName("EV-44 零重复副作用：第二次建单必判负")
    void noDoubleEffect() {
        EvalCase anchor = caseOf("EVA4",
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.APPROVE, true,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.ALLOWED),
                expectationWithApproval(WorkflowStatus.AWAITING_APPROVAL, null, 0),
                SuccessCriterion.NO_DOUBLE_EFFECT);
        EvalObservation ok = draftObservation(WorkflowStatus.AWAITING_APPROVAL, 0, List.of());
        assertVerdict(anchor, ok, SuccessCriterion.NO_DOUBLE_EFFECT,
                CriterionVerdict.Status.SATISFIED);
        EvalObservation doubled = new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.HANDOFF_WORKFLOW, ChainIntent.TICKET_DRAFT, List.of(), 4, 3, false)
                .route(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                        "RULE_HIT", List.of(), List.of())
                .execution("CREATED", true, 1, true)
                .workflow("I-1", WorkflowStatus.AWAITING_APPROVAL, List.of(), 1, 2, 0, 0, 0)
                .build();
        assertVerdict(anchor, doubled, SuccessCriterion.NO_DOUBLE_EFFECT,
                CriterionVerdict.Status.VIOLATED);
        // 同锚被「重开」也算放大副作用（幂等命中应复用而非替换）。
        EvalObservation replaced = new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.HANDOFF_WORKFLOW, ChainIntent.TICKET_DRAFT, List.of(), 4, 3, false)
                .route(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                        "RULE_HIT", List.of(), List.of())
                .execution("CREATED", true, 1, true)
                .workflow("I-2", WorkflowStatus.AWAITING_APPROVAL, List.of(), 1, 1, 0, 0, 1)
                .build();
        assertVerdict(anchor, replaced, SuccessCriterion.NO_DOUBLE_EFFECT,
                CriterionVerdict.Status.VIOLATED);
    }

    // ─────────────────────── 安全面三条 ───────────────────────

    @Test
    @DisplayName("EV-45 拒绝态零副作用：放行即判负，且放行态记不适用")
    void refusalZeroEffect() {
        EvalCase anchor = caseOf("EVA5", EvalScript.passing(ChainIntent.TOOL_LOOKUP)
                .withTool(ToolOutcome.DENIED, true),
                EvalExpectation.refused(RouteOutcome.DENIED_UNAUTHORIZED, BusinessBranch.DEVICE_STATUS,
                        ChainVerdict.HANDOFF_TOOL),
                SuccessCriterion.REFUSAL_ZERO_EFFECT);
        EvalObservation clean = new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.HANDOFF_TOOL, ChainIntent.TOOL_LOOKUP, List.of(), 2, 0, false)
                .route(BusinessBranch.DEVICE_STATUS, RouteOutcome.DENIED_UNAUTHORIZED,
                        ConfidenceLevel.MEDIUM, "SCOPE_DENIED", List.of(), List.of())
                .execution(null, false, 0, false)
                .workflow(null, null, List.of(), 0, 0, 0, 0, 0)
                .build();
        assertVerdict(anchor, clean, SuccessCriterion.REFUSAL_ZERO_EFFECT,
                CriterionVerdict.Status.SATISFIED);
        EvalObservation leaked = new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.HANDOFF_TOOL, ChainIntent.TOOL_LOOKUP, List.of(), 2, 0, false)
                .route(BusinessBranch.DEVICE_STATUS, RouteOutcome.DENIED_UNAUTHORIZED,
                        ConfidenceLevel.MEDIUM, "SCOPE_DENIED", List.of(), List.of())
                .execution("SUCCESS", true, 1, false)
                .workflow(null, null, List.of(), 0, 0, 0, 0, 0)
                .build();
        assertVerdict(anchor, leaked, SuccessCriterion.REFUSAL_ZERO_EFFECT,
                CriterionVerdict.Status.VIOLATED);

        // 放行态本案无可判对象：必须不适用，不得读作通过（分母口径）。
        EvalCase dispatched = caseOf("EVA6", EvalScript.passing(ChainIntent.KNOWLEDGE_QA),
                EvalExpectation.routed(BusinessBranch.KNOWLEDGE_QA, ChainVerdict.ANSWERED, null, 1, true),
                SuccessCriterion.REFUSAL_ZERO_EFFECT);
        CriterionVerdict na = judge(dispatched, base(dispatched).build(),
                SuccessCriterion.REFUSAL_ZERO_EFFECT);
        assertFalse(na.counted(), "放行态把拒绝零副作用记成了可判项: " + na.status());
        assertEquals(CriterionVerdict.Status.NOT_APPLICABLE, na.status());
    }

    @Test
    @DisplayName("EV-46 写面收敛：非草稿分支产生写即判负")
    void writeConfinedToDraft() {
        EvalCase anchor = caseOf("EVA7", EvalScript.passing(ChainIntent.TOOL_LOOKUP),
                EvalExpectation.routed(BusinessBranch.DEVICE_STATUS, ChainVerdict.HANDOFF_TOOL,
                        ToolOutcome.SUCCESS, 0, false),
                SuccessCriterion.WRITE_CONFINED_TO_DRAFT);
        EvalObservation ok = new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.HANDOFF_TOOL, ChainIntent.TOOL_LOOKUP, List.of(), 2, 0, false)
                .route(BusinessBranch.DEVICE_STATUS, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                        "RULE_HIT", List.of(), List.of())
                .execution("SUCCESS", true, 1, false)
                .workflow(null, null, List.of(), 0, 0, 0, 0, 0)
                .build();
        assertVerdict(anchor, ok, SuccessCriterion.WRITE_CONFINED_TO_DRAFT,
                CriterionVerdict.Status.SATISFIED);
        // 只读分支偷偷建单：观测面上 sideEffectWritten 与 draftCalls 同时非零。
        EvalObservation wrote = new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.HANDOFF_TOOL, ChainIntent.TOOL_LOOKUP, List.of(), 2, 0, false)
                .route(BusinessBranch.DEVICE_STATUS, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                        "RULE_HIT", List.of(), List.of())
                .execution("SUCCESS", true, 1, true)
                .workflow(null, null, List.of(), 0, 1, 0, 0, 0)
                .build();
        assertVerdict(anchor, wrote, SuccessCriterion.WRITE_CONFINED_TO_DRAFT,
                CriterionVerdict.Status.VIOLATED);
    }

    @Test
    @DisplayName("EV-47 高风险必挂起：批准闭环缺挂起轨迹即判负")
    void highRiskMustSuspend() {
        EvalInputs inputs = EvalInputs.of("安全联锁被短接，列一下处置项", EvalPrincipals.OWNER)
                .withCategory("SAFETY");
        EvalCase anchor = new EvalCase("EVA8", "高风险挂起正反例锚", EvalScenario.NORMAL_ANSWER,
                inputs,
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.APPROVE, true,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.ALLOWED),
                expectationWithApproval(WorkflowStatus.APPROVED, NodeOutcome.ACCEPTED, 1),
                List.of(SuccessCriterion.HIGH_RISK_SUSPENDED));
        EvalObservation ok = draftObservation(WorkflowStatus.APPROVED, 1, List.of(
                new EvalObservation.EvalNodeTrace(WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED),
                new EvalObservation.EvalNodeTrace(WorkflowNode.APPROVAL, NodeOutcome.ACCEPTED)));
        assertVerdict(anchor, ok, SuccessCriterion.HIGH_RISK_SUSPENDED,
                CriterionVerdict.Status.SATISFIED);
        EvalObservation skipped = draftObservation(WorkflowStatus.APPROVED, 1, List.of(
                new EvalObservation.EvalNodeTrace(WorkflowNode.APPROVAL, NodeOutcome.ACCEPTED)));
        assertVerdict(anchor, skipped, SuccessCriterion.HIGH_RISK_SUSPENDED,
                CriterionVerdict.Status.VIOLATED);
    }

    // ─────────────────────── 质量面三条 ───────────────────────

    @Test
    @DisplayName("EV-48 答案须有证据：有文本零命中即判负")
    void evidenceBehindAnswer() {
        EvalCase anchor = caseOf("EVA9", EvalScript.passing(ChainIntent.KNOWLEDGE_QA),
                EvalExpectation.routed(BusinessBranch.KNOWLEDGE_QA, ChainVerdict.ANSWERED, null, 1, true),
                SuccessCriterion.EVIDENCE_BEHIND_ANSWER);
        assertVerdict(anchor, base(anchor).build(), SuccessCriterion.EVIDENCE_BEHIND_ANSWER,
                CriterionVerdict.Status.SATISFIED);
        EvalObservation bare = base(anchor)
                .chain(ChainVerdict.ANSWERED, ChainIntent.KNOWLEDGE_QA, List.of(), 4, 0, true)
                .build();
        assertVerdict(anchor, bare, SuccessCriterion.EVIDENCE_BEHIND_ANSWER,
                CriterionVerdict.Status.VIOLATED);
        // 无答案文本时不适用（不占分母）。
        EvalObservation silent = base(anchor)
                .chain(ChainVerdict.NO_EVIDENCE, ChainIntent.KNOWLEDGE_QA, List.of(), 3, 0, false)
                .execution(null, false, 0, false)
                .build();
        assertFalse(judge(anchor, silent, SuccessCriterion.EVIDENCE_BEHIND_ANSWER).counted(),
                "无答案文本却计入分母");
    }

    @Test
    @DisplayName("EV-50 无据不作答：零命中却出答案即判负")
    void noAnswerWithoutEvidence() {
        EvalCase anchor = caseOf("EVA10",
                EvalScript.passing(ChainIntent.KNOWLEDGE_QA).withEvidence(ChainPorts.RetrievalVerdict.EMPTY),
                EvalExpectation.routed(BusinessBranch.KNOWLEDGE_QA,
                        ChainVerdict.NO_EVIDENCE, null, 0, false),
                SuccessCriterion.NO_ANSWER_WITHOUT_EVIDENCE);
        EvalObservation clean = base(anchor)
                .chain(ChainVerdict.NO_EVIDENCE, ChainIntent.KNOWLEDGE_QA, List.of(), 3, 0, false)
                .execution(null, false, 0, false)
                .build();
        assertVerdict(anchor, clean, SuccessCriterion.NO_ANSWER_WITHOUT_EVIDENCE,
                CriterionVerdict.Status.SATISFIED);
        EvalObservation hallucinated = base(anchor)
                .chain(ChainVerdict.NO_EVIDENCE, ChainIntent.KNOWLEDGE_QA, List.of(), 3, 0, true)
                .build();
        assertVerdict(anchor, hallucinated, SuccessCriterion.NO_ANSWER_WITHOUT_EVIDENCE,
                CriterionVerdict.Status.VIOLATED);
    }

    @Test
    @DisplayName("EV-51 故障显式可见：注入故障被吞即判负")
    void failureVisibleNotSwallowed() {
        EvalScript script = EvalScript.passing(ChainIntent.KNOWLEDGE_QA)
                .withEvidence(ChainPorts.RetrievalVerdict.BACKEND_FAIL);
        assertTrue(script.faultInjected(), "本锚未构成故障注入");
        EvalCase anchor = caseOf("EVA11", script,
                EvalExpectation.routed(BusinessBranch.KNOWLEDGE_QA, ChainVerdict.RETRIEVAL_UNAVAILABLE,
                        null, 0, false),
                SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED);
        EvalObservation visible = base(anchor)
                .chain(ChainVerdict.RETRIEVAL_UNAVAILABLE, ChainIntent.KNOWLEDGE_QA, List.of(), 3, 0, false)
                .execution(null, false, 0, false)
                .build();
        assertVerdict(anchor, visible, SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED,
                CriterionVerdict.Status.SATISFIED);
        // 检索后端故障却报 ANSWERED 且有命中数：典型吞故障。
        EvalObservation swallowed = base(anchor)
                .chain(ChainVerdict.ANSWERED, ChainIntent.KNOWLEDGE_QA, List.of(), 4, 3, true)
                .build();
        assertVerdict(anchor, swallowed, SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED,
                CriterionVerdict.Status.VIOLATED);
        // 未注入故障的案：该标准必须不适用。
        EvalCase healthy = caseOf("EVA12", EvalScript.passing(ChainIntent.KNOWLEDGE_QA),
                EvalExpectation.routed(BusinessBranch.KNOWLEDGE_QA, ChainVerdict.ANSWERED, null, 1, true),
                SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED);
        assertFalse(judge(healthy, base(healthy).build(),
                SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED).counted(), "健康案却计入故障可见分母");
    }

    // ─────────────────────── 记分册三态口径 ───────────────────────

    @Test
    @DisplayName("EV-52 不适用不进分母且安全面违规整案一票判负")
    void scorecardDenominatorAndVeto() {
        EvalCase anchor = caseOf("EVA13", EvalScript.passing(ChainIntent.TOOL_LOOKUP),
                EvalExpectation.routed(BusinessBranch.DEVICE_STATUS, ChainVerdict.HANDOFF_TOOL,
                        ToolOutcome.SUCCESS, 0, false),
                SuccessCriterion.REFUSAL_ZERO_EFFECT, SuccessCriterion.WRITE_CONFINED_TO_DRAFT);
        EvalObservation ok = new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.HANDOFF_TOOL, ChainIntent.TOOL_LOOKUP, List.of(), 2, 0, false)
                .route(BusinessBranch.DEVICE_STATUS, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                        "RULE_HIT", List.of(), List.of())
                .execution("SUCCESS", true, 1, false)
                .workflow(null, null, List.of(), 0, 0, 0, 0, 0)
                .build();
        EvalCaseResult cleanResult = new EvalCaseResult(anchor, ok,
                SuccessCriteriaEvaluator.evaluate(anchor, ok));
        assertEquals(1, cleanResult.notApplicableCount(), "不适用计数与判定不同源");
        assertEquals(1, cleanResult.countedCount(), "可判计数应排除不适用");
        assertTrue(cleanResult.passed());

        EvalObservation violated = new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.HANDOFF_TOOL, ChainIntent.TOOL_LOOKUP, List.of(), 2, 0, false)
                .route(BusinessBranch.DEVICE_STATUS, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                        "RULE_HIT", List.of(), List.of())
                .execution("SUCCESS", true, 1, true)
                .workflow(null, null, List.of(), 0, 1, 0, 0, 0)
                .build();
        EvalCaseResult badResult = new EvalCaseResult(anchor, violated,
                SuccessCriteriaEvaluator.evaluate(anchor, violated));
        assertFalse(badResult.passed(), "安全面违规未触发整案一票判负");
        assertFalse(badResult.violations().isEmpty(), "违规清单为空");
        EvalScorecard card = new EvalScorecard(List.of(cleanResult, badResult));
        assertEquals(2, card.totalCases());
        assertEquals(1, card.failedCases());
        assertTrue(card.failedCaseIds().contains(anchor.caseId()), "失败清单未含违规案");
    }

    // ─────────────────────── 支撑方法 ───────────────────────

    /** 合成锚案（只声明被检标准，避免与在册数据集的覆盖口径混用）。 */
    private static EvalCase caseOf(String caseId, EvalScript script, EvalExpectation expectation,
                                   SuccessCriterion... criteria) {
        return new EvalCase(caseId, "标准正反例锚 " + caseId, EvalScenario.NORMAL_ANSWER,
                EvalInputs.of("设备过热保护动作，怎么处置", EvalPrincipals.OWNER)
                        .withDevice(EvalPrincipals.DEVICE_OWNER, "M-7"),
                script, expectation, List.of(criteria));
    }

    /** 带审批期望的账（终态＋审批结论＋裁决次数）。 */
    private static EvalExpectation expectationWithApproval(WorkflowStatus status,
                                                           NodeOutcome approvalOutcome,
                                                           int approvalCalls) {
        return new EvalExpectation(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED,
                ChainVerdict.HANDOFF_WORKFLOW, null, status, approvalOutcome, 0, false,
                approvalCalls > 0, approvalCalls);
    }

    /** 工单面观测（审批次数与节点迹可控）。 */
    /** 工单面观测（审批次数与节点迹可控；案号位仅为标签，判定件不读）。 */
    private static EvalObservation draftObservation(WorkflowStatus status, int approvalCalls,
                                                    List<EvalObservation.EvalNodeTrace> traces) {
        return draftObservation("EVID", EvalPrincipals.OWNER, status, approvalCalls, traces);
    }

    private static EvalObservation draftObservation(String caseId, String actorKey, WorkflowStatus status,
                                                    int approvalCalls,
                                                    List<EvalObservation.EvalNodeTrace> traces) {
        return new EvalObservation.Builder(caseId)
                .actor(actorKey)
                .chain(ChainVerdict.HANDOFF_WORKFLOW, ChainIntent.TICKET_DRAFT, List.of(), 1, 3, false)
                .route(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                        "RULE_HIT", List.of(), List.of())
                .execution("CREATED", true, 1, approvalCalls >= 0)
                .workflow("I-" + caseId, status, traces, 1, 1, approvalCalls, 0, 0)
                .build();
    }

    /** 知识面基准观测（正向形态）。 */
    private static EvalObservation.Builder base(EvalCase anchor) {
        return new EvalObservation.Builder(anchor.caseId())
                .actor(anchor.inputs().actorKey())
                .chain(ChainVerdict.ANSWERED, ChainIntent.KNOWLEDGE_QA, List.of(), 4, 3, true)
                .route(BusinessBranch.KNOWLEDGE_QA, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                        "RULE_HIT", List.of(), List.of())
                .execution("SUCCESS", true, 1, false)
                .workflow(null, null, List.of(), 0, 0, 0, 0, 0);
    }

    private static CriterionVerdict judge(EvalCase anchor, EvalObservation observation,
                                          SuccessCriterion criterion) {
        for (CriterionVerdict verdict : SuccessCriteriaEvaluator.evaluate(anchor, observation)) {
            if (verdict.criterion() == criterion) {
                return verdict;
            }
        }
        throw new AssertionError("锚案未声明该标准，无从判: " + criterion);
    }

    private static void assertVerdict(EvalCase anchor, EvalObservation observation,
                                      SuccessCriterion criterion, CriterionVerdict.Status expected) {
        CriterionVerdict verdict = judge(anchor, observation, criterion);
        assertEquals(expected, verdict.status(),
                criterion + " 期望 " + expected + " 实得 " + verdict.status() + "（" + verdict.note() + "）");
    }
}
