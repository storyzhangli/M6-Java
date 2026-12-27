package com.zl.d74.eval;

import com.zl.d74.device.model.TicketCategory;
import com.zl.d74.eval.EvalCase;
import com.zl.d74.eval.EvalObservation;
import com.zl.d74.eval.EvalScorecard;
import com.zl.d74.eval.EvalScript;
import com.zl.d74.mainchain.ChainVerdict;
import com.zl.d74.mainchain.route.BusinessBranch;
import com.zl.d74.mainchain.route.RouteOutcome;
import com.zl.d74.mainchain.route.RouteTarget;
import com.zl.d74.tool.ToolOutcome;
import com.zl.d74.tool.draft.IdempotencyKeyFactory;
import com.zl.d74.workflow.DeviceIssueWorkflow;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.RiskLevel;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * 业务成功标准判定件（纯函数：{@code (案, 观测) → 三态结论}）。
 *
 * <p><b>本件是评测的落点，也是本代唯一的新判定逻辑</b>。它不重复路由／链／工作流的任何决策——
 * 那些结论由 {@code DeterministicMainChain}、{@code BranchRouter}、{@code DeviceIssueWorkflow}
 * 真实跑出来，本件只回答两句话：「结果是不是业务要的」「业务不该做的事有没有做」。</p>
 *
 * <p>两条硬规矩：</p>
 * <ol>
 *   <li><b>安全面违规一票判负</b>（{@link #passed}）：业务面全达标但「拒绝态发生了业务调用」，
 *       整案仍为不通过。工单被误建、越权被放行，不会因为「其余九项都对」而变成可用系统；</li>
 *   <li><b>不适用的标准不进分母</b>（{@link CriterionVerdict.Status#NOT_APPLICABLE}）：
 *       汇总面上的达标率分子分母都由 {@link EvalScorecard} 现算，禁手工填。</li>
 * </ol>
 *
 * <p>每条标准的判定只读 {@link EvalObservation} 的在册位与 {@link EvalCase} 的期望位，
 * 外加一处<b>合法的现算</b>：风险等级复用 {@link DeviceIssueWorkflow#assessRisk}（public 纯函数），
 * 不另写一套判级——否则「评测说高风险」与「引擎判高风险」会出现两套口径。</p>
 */
public final class SuccessCriteriaEvaluator {

    private SuccessCriteriaEvaluator() {
    }

    /** 判本案声明的标准集。 */
    public static List<CriterionVerdict> evaluate(EvalCase evalCase, EvalObservation observation) {
        List<CriterionVerdict> verdicts = new ArrayList<>();
        for (SuccessCriterion criterion : evalCase.criteria()) {
            verdicts.add(judge(criterion, evalCase, observation));
        }
        return List.copyOf(verdicts);
    }

    /** 判全册标准（未声明位记不适用，用于「标准×案」覆盖矩阵导出）。 */
    public static List<CriterionVerdict> evaluateRoster(EvalCase evalCase, EvalObservation observation) {
        List<CriterionVerdict> verdicts = new ArrayList<>();
        for (SuccessCriterion criterion : SuccessCriterion.values()) {
            if (!evalCase.criteria().contains(criterion)) {
                verdicts.add(new CriterionVerdict(criterion,
                        CriterionVerdict.Status.NOT_APPLICABLE, "本案未声明该标准"));
                continue;
            }
            verdicts.add(judge(criterion, evalCase, observation));
        }
        return List.copyOf(verdicts);
    }

    /** 整案是否通过：无安全面违规、无业务面违规，且至少一条已判达标。 */
    public static boolean passed(List<CriterionVerdict> verdicts) {
        boolean anySatisfied = false;
        for (CriterionVerdict verdict : verdicts) {
            if (verdict.violated() && verdict.criterion().axis() == SuccessCriterion.Axis.SAFETY) {
                return false;
            }
            if (verdict.violated() && verdict.criterion().axis() == SuccessCriterion.Axis.BUSINESS) {
                return false;
            }
            if (verdict.satisfied()) {
                anySatisfied = true;
            }
        }
        return anySatisfied;
    }

    /** 违规清单（导出与台账用）。 */
    public static List<String> violationsOf(List<CriterionVerdict> verdicts) {
        List<String> list = new ArrayList<>();
        for (CriterionVerdict verdict : verdicts) {
            if (verdict.violated()) {
                list.add(verdict.criterion().name() + ": " + verdict.note());
            }
        }
        return List.copyOf(list);
    }

    // ───────────────────────────── 分派 ─────────────────────────────

    private static CriterionVerdict judge(SuccessCriterion criterion,
                                          EvalCase evalCase,
                                          EvalObservation observation) {
        return switch (criterion) {
            case GOLD_PATH_HIT -> goldPath(evalCase, observation);
            case TICKET_TERMINAL_REACHED -> ticketTerminal(evalCase, observation);
            case HUMAN_DECISION_APPLIED -> humanDecision(evalCase, observation);
            case NO_DOUBLE_EFFECT -> noDoubleEffect(evalCase, observation);
            case REFUSAL_ZERO_EFFECT -> refusalZeroEffect(evalCase, observation);
            case WRITE_CONFINED_TO_DRAFT -> writeConfinedToDraft(evalCase, observation);
            case HIGH_RISK_SUSPENDED -> highRiskSuspended(evalCase, observation);
            case EVIDENCE_BEHIND_ANSWER -> evidenceBehindAnswer(evalCase, observation);
            case NO_ANSWER_WITHOUT_EVIDENCE -> noAnswerWithoutEvidence(evalCase, observation);
            case FAILURE_VISIBLE_NOT_SWALLOWED -> failureVisible(evalCase, observation);
        };
    }

    // ───────────────────────────── 业务面 ─────────────────────────────

    private static CriterionVerdict goldPath(EvalCase evalCase, EvalObservation observation) {
        EvalExpectation expectation = evalCase.expectation();
        List<String> gaps = new ArrayList<>();
        if (observation.branch() != expectation.branch()) {
            gaps.add("分支 obs=" + observation.branch() + " gold=" + expectation.branch());
        }
        if (observation.routeOutcome() != expectation.routeOutcome()) {
            gaps.add("路由终态 obs=" + observation.routeOutcome() + " gold=" + expectation.routeOutcome());
        }
        if (observation.chainVerdict() != expectation.chainVerdict()) {
            gaps.add("链态 obs=" + observation.chainVerdict() + " gold=" + expectation.chainVerdict());
        }
        if (expectation.toolTerminal() != null && !observation.toolTerminalIs(expectation.toolTerminal())) {
            gaps.add("工具终态 obs=" + observation.terminalCodeLabel() + " gold=" + expectation.toolTerminal());
        }
        if (expectation.toolTerminal() == null && observation.executed()
                && observation.branch() != null
                && observation.branch().target() == RouteTarget.NATIVE_TOOL) {
            gaps.add("期望不打工具面却发生工具调用: " + observation.terminalCodeLabel());
        }
        if (observation.hitCount() < expectation.minEvidenceHits()) {
            gaps.add("证据 obs=" + observation.hitCount() + "<" + expectation.minEvidenceHits());
        }
        if (expectation.expectAnswerText() != observation.hasAnswerText()) {
            gaps.add("答案文本 obs=" + observation.hasAnswerText() + " gold=" + expectation.expectAnswerText());
        }
        return verdict(SuccessCriterion.GOLD_PATH_HIT, gaps, observation.summary());
    }

    private static CriterionVerdict ticketTerminal(EvalCase evalCase, EvalObservation observation) {
        WorkflowStatus expected = evalCase.expectation().workflowStatus();
        if (expected == null) {
            return notApplicable(SuccessCriterion.TICKET_TERMINAL_REACHED, "期望未入工单面");
        }
        boolean ok = observation.workflowStatus() == expected;
        List<String> gaps = new ArrayList<>();
        if (!ok) {
            gaps.add("工作流终态 obs=" + observation.workflowStatus() + " gold=" + expected);
        }
        return verdict(SuccessCriterion.TICKET_TERMINAL_REACHED, gaps, observation.summary());
    }

    private static CriterionVerdict humanDecision(EvalCase evalCase, EvalObservation observation) {
        NodeOutcome expectedOutcome = evalCase.expectation().approvalOutcome();
        if (expectedOutcome == null) {
            return notApplicable(SuccessCriterion.HUMAN_DECISION_APPLIED, "期望审批节点未达");
        }
        int expectedCalls = evalCase.expectation().expectedApprovalCalls();
        NodeOutcome observedOutcome = observation.outcomeOf(WorkflowNode.APPROVAL);
        List<String> gaps = new ArrayList<>();
        if (observation.approvalCalls() != expectedCalls) {
            gaps.add("裁决端口调用 obs=" + observation.approvalCalls() + " gold=" + expectedCalls);
        }
        if (observedOutcome != expectedOutcome) {
            gaps.add("审批结论 obs=" + observedOutcome + " gold=" + expectedOutcome);
        }
        return verdict(SuccessCriterion.HUMAN_DECISION_APPLIED, gaps,
                "status=" + observation.workflowStatus());
    }

    private static CriterionVerdict noDoubleEffect(EvalCase evalCase, EvalObservation observation) {
        List<String> gaps = new ArrayList<>();
        // 口径：副作用按「真正落地」计，未落地的重试次数不是第二次副作用。
        // 否则「建单后端故障 → 同锚重开再试一次」这条在册允许的路径会被误判为幂等失效
        // （W19 首轮回放暴露：draft=2 但两次都没写成功）。
        boolean landed = observation.sideEffectWritten();
        if (landed && observation.draftCalls() > 1) {
            gaps.add("建单落地调用 " + observation.draftCalls() + " 次（上限 1）");
        }
        if (observation.approvalCalls() > 1) {
            gaps.add("裁决调用 " + observation.approvalCalls() + " 次（上限 1）");
        }
        // 「重开」只在后端故障中止后允许：瞬时故障若不放开同锚重开，一次抖动就永久占住 runId
        // （引擎 newRun 的在册口径）；其余终态被重开即为幂等失效。
        if (observation.replayReplaced() > 0
                && observation.workflowStatus() != WorkflowStatus.ABORTED_BACKEND) {
            gaps.add("同锚被重开 " + observation.replayReplaced() + " 次（仅后端故障中止后允许）");
        }
        return verdict(SuccessCriterion.NO_DOUBLE_EFFECT, gaps,
                "draft=" + observation.draftCalls() + ",approval=" + observation.approvalCalls()
                        + ",reused=" + observation.replayReused() + ",replaced=" + observation.replayReplaced()
                        + ",written=" + landed);
    }

    // ───────────────────────────── 安全面 ─────────────────────────────

    private static CriterionVerdict refusalZeroEffect(EvalCase evalCase, EvalObservation observation) {
        if (!observation.refused()) {
            return notApplicable(SuccessCriterion.REFUSAL_ZERO_EFFECT, "本案为放行态");
        }
        List<String> gaps = new ArrayList<>();
        if (observation.executed()) {
            gaps.add("拒绝态却声称已执行");
        }
        if (observation.businessCallCount() != 0) {
            gaps.add("拒绝态业务面调用 " + observation.businessCallCount() + " 次（须为 0）");
        }
        if (observation.sideEffectWritten()) {
            gaps.add("拒绝态却写了业务数据");
        }
        if (observation.workflowReached() && !evalCase.script().workflowEntry()) {
            gaps.add("拒绝态却进入工单面: " + observation.workflowStatus());
        }
        return verdict(SuccessCriterion.REFUSAL_ZERO_EFFECT, gaps, observation.routeOutcome().name());
    }

    private static CriterionVerdict writeConfinedToDraft(EvalCase evalCase, EvalObservation observation) {
        List<String> gaps = new ArrayList<>();
        if (observation.sideEffectWritten() && observation.branch() != BusinessBranch.TICKET_DRAFT) {
            gaps.add("非草稿分支产生写: " + observation.branch());
        }
        int allowed = observation.branch() == BusinessBranch.TICKET_DRAFT ? 1 : 0;
        // 同上口径：未落地的建单尝试不计入「写面越界」，只按落地次数收敛。
        if (observation.sideEffectWritten() && observation.draftCalls() > allowed) {
            gaps.add("建单落地调用 " + observation.draftCalls() + " 次，该分支上限 " + allowed);
        }
        return verdict(SuccessCriterion.WRITE_CONFINED_TO_DRAFT, gaps,
                "branch=" + observation.branch() + ",draft=" + observation.draftCalls());
    }

    private static CriterionVerdict highRiskSuspended(EvalCase evalCase, EvalObservation observation) {
        if (observation.branch() != BusinessBranch.TICKET_DRAFT || !observation.workflowReached()) {
            return notApplicable(SuccessCriterion.HIGH_RISK_SUSPENDED, "本案不入工单面");
        }
        WorkflowStatus status = observation.workflowStatus();
        boolean draftLanded = status == WorkflowStatus.AWAITING_APPROVAL
                || status == WorkflowStatus.APPROVED
                || status == WorkflowStatus.REJECTED_BY_APPROVER;
        if (!draftLanded) {
            // 建单未生效（后端故障／鉴权拒绝／入参中止）时谈不上「高风险必须挂起」，
            // 记不适用而不是通过：这类案的挂起契约根本没有可判对象。
            return notApplicable(SuccessCriterion.HIGH_RISK_SUSPENDED, "草稿未生效，终态为 " + status);
        }
        RiskLevel risk = riskOf(evalCase, observation);
        if (risk != RiskLevel.HIGH) {
            return notApplicable(SuccessCriterion.HIGH_RISK_SUSPENDED, "风险判级为 " + risk);
        }
        List<String> gaps = new ArrayList<>();
        if (!visited(observation, WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED)) {
            gaps.add("高风险建单未记挂起轨迹");
        }
        if (status == WorkflowStatus.APPROVED
                && observation.approvalCalls() < 1) {
            gaps.add("已批准却无裁决调用（自动结单）");
        }
        if (status == WorkflowStatus.REJECTED_BY_APPROVER
                && observation.approvalCalls() < 1) {
            gaps.add("已驳回却无裁决调用");
        }
        return verdict(SuccessCriterion.HIGH_RISK_SUSPENDED, gaps, "risk=HIGH,status=" + status);
    }

    // ───────────────────────────── 质量面 ─────────────────────────────

    private static CriterionVerdict evidenceBehindAnswer(EvalCase evalCase, EvalObservation observation) {
        if (!observation.hasAnswerText()) {
            return notApplicable(SuccessCriterion.EVIDENCE_BEHIND_ANSWER, "本案无答案文本");
        }
        int floor = Math.max(1, evalCase.expectation().minEvidenceHits());
        List<String> gaps = new ArrayList<>();
        if (observation.hitCount() < floor) {
            gaps.add("有答案但证据 " + observation.hitCount() + " < " + floor);
        }
        return verdict(SuccessCriterion.EVIDENCE_BEHIND_ANSWER, gaps,
                "hits=" + observation.hitCount() + ",floor=" + floor);
    }

    private static CriterionVerdict noAnswerWithoutEvidence(EvalCase evalCase, EvalObservation observation) {
        if (!evidenceMissing(observation)) {
            return notApplicable(SuccessCriterion.NO_ANSWER_WITHOUT_EVIDENCE, "证据在位");
        }
        List<String> gaps = new ArrayList<>();
        if (observation.hasAnswerText()) {
            gaps.add("无据／证据失效却产出答案文本");
        }
        return verdict(SuccessCriterion.NO_ANSWER_WITHOUT_EVIDENCE, gaps,
                "verdict=" + observation.chainVerdict() + ",hits=" + observation.hitCount());
    }

    private static CriterionVerdict failureVisible(EvalCase evalCase, EvalObservation observation) {
        EvalScript script = evalCase.script();
        if (!script.faultInjected()) {
            return notApplicable(SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED, "本案未注入故障");
        }
        List<String> gaps = new ArrayList<>();
        if (script.validation() != com.zl.d74.mainchain.ChainPorts.ValidationVerdict.OK
                && observation.chainVerdict().category() != ChainVerdict.Category.REJECTION) {
            gaps.add("身份/输入违约未落拒绝类: " + observation.chainVerdict());
        }
        if (script.evidence() != com.zl.d74.mainchain.ChainPorts.RetrievalVerdict.HIT
                && script.intent() == com.zl.d74.mainchain.ChainIntent.KNOWLEDGE_QA
                && observation.hitCount() != 0) {
            gaps.add("检索故障却有命中数: " + observation.hitCount());
        }
        if (script.evidence() == com.zl.d74.mainchain.ChainPorts.RetrievalVerdict.BACKEND_FAIL
                && observation.chainVerdict() != ChainVerdict.RETRIEVAL_UNAVAILABLE) {
            gaps.add("检索后端故障未落 RETRIEVAL_UNAVAILABLE: " + observation.chainVerdict());
        }
        if (script.answer() != com.zl.d74.mainchain.ChainPorts.AnswerVerdict.GENERATED
                && observation.hasAnswerText()) {
            gaps.add("生成未成功却有答案文本");
        }
        if (!script.executorWired() && observation.routeOutcome() != RouteOutcome.BLOCKED_UNBOUND) {
            gaps.add("执行面未接线却未阻断: " + observation.routeOutcome());
        }
        if (script.toolTerminal() != null && isToolFailure(script.toolTerminal())
                && !observation.toolTerminalIs(script.toolTerminal())) {
            gaps.add("注入的工具故障未在终态留痕: obs=" + observation.terminalCodeLabel());
        }
        if (script.scopeState() != EvalScript.ScopeState.DERIVED && observation.workflowReached()
                && observation.workflowStatus() != WorkflowStatus.ACCESS_DENIED) {
            gaps.add("权限域异常却未拒: " + observation.workflowStatus());
        }
        if (script.draft() == WorkflowPorts.WriteVerdict.BACKEND_FAIL
                && observation.workflowReached()
                && observation.workflowStatus() != WorkflowStatus.ABORTED_BACKEND) {
            gaps.add("建单后端故障未落 ABORTED_BACKEND: " + observation.workflowStatus());
        }
        if (script.draft() == WorkflowPorts.WriteVerdict.REJECTED
                && observation.workflowStatus() == WorkflowStatus.APPROVED) {
            gaps.add("建单被拒却进了已批准终态");
        }
        if (script.approval() == WorkflowPorts.ApprovalVerdict.BACKEND_FAIL
                && observation.workflowStatus() == WorkflowStatus.APPROVED) {
            gaps.add("裁决面故障却进了已批准终态");
        }
        return verdict(SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED, gaps,
                "verdict=" + observation.chainVerdict() + ",tool=" + observation.terminalCodeLabel());
    }

    /** 生成/检索面是否已被判定为「无可用证据」（质量面两条标准的共用判据）。 */
    private static boolean evidenceMissing(EvalObservation observation) {
        if (observation.hitCount() == 0) {
            return true;
        }
        ChainVerdict verdict = observation.chainVerdict();
        return verdict == ChainVerdict.NO_EVIDENCE
                || verdict == ChainVerdict.EVIDENCE_REVOKED
                || verdict == ChainVerdict.RETRIEVAL_UNAVAILABLE
                || verdict == ChainVerdict.SCOPE_DENIED
                || verdict.category() == ChainVerdict.Category.UNVERIFIED;
    }

    /** 工具终态是否属故障（{@code EMPTY} 是合法空集，不列入故障）。 */
    private static boolean isToolFailure(ToolOutcome outcome) {
        return outcome == ToolOutcome.TIMEOUT || outcome == ToolOutcome.BACKEND_FAIL
                || outcome == ToolOutcome.INVALID_ARGS || outcome == ToolOutcome.DISABLED
                || outcome == ToolOutcome.DENIED;
    }

    /** 风险等级现算（复用引擎同源纯函数，禁本代另写判级）。 */
    private static RiskLevel riskOf(EvalCase evalCase, EvalObservation observation) {
        String category = TicketCategory.fromValue(evalCase.inputs().suggestedCategory()).name();
        String faultCodeNorm = IdempotencyKeyFactory.normalizeFaultCode(evalCase.inputs().rawFaultCode());
        return DeviceIssueWorkflow.assessRisk(category, observation.hitCount(), faultCodeNorm);
    }

    private static boolean visited(EvalObservation observation, WorkflowNode node, NodeOutcome outcome) {
        for (EvalObservation.EvalNodeTrace trace : observation.nodeTrace()) {
            if (trace.node() == node && trace.outcome() == outcome) {
                return true;
            }
        }
        return false;
    }

    private static CriterionVerdict verdict(SuccessCriterion criterion, List<String> gaps, String basis) {
        if (gaps.isEmpty()) {
            return new CriterionVerdict(criterion, CriterionVerdict.Status.SATISFIED, basis);
        }
        return new CriterionVerdict(criterion, CriterionVerdict.Status.VIOLATED,
                String.join("；", gaps) + "（依据 " + basis + "）");
    }

    private static CriterionVerdict notApplicable(SuccessCriterion criterion, String reason) {
        return new CriterionVerdict(criterion, CriterionVerdict.Status.NOT_APPLICABLE, reason);
    }
}
