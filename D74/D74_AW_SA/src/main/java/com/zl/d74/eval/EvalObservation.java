package com.zl.d74.eval;

import com.zl.d74.eval.SuccessCriteriaEvaluator;
import com.zl.d74.mainchain.ChainIntent;
import com.zl.d74.mainchain.ChainStage;
import com.zl.d74.mainchain.ChainVerdict;
import com.zl.d74.mainchain.route.BusinessBranch;
import com.zl.d74.mainchain.route.RouteOutcome;
import com.zl.d74.device.model.ConfidenceLevel;
import com.zl.d74.tool.ToolOutcome;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * 一案回放的<b>观测面</b>（回放器实际量到了什么，与期望无关）。
 *
 * <p><b>本类是「拒绝态零副作用」这类断言的唯一取值源</b>。沿本线一贯教训：只记返回值不记调用账，
 * 就无法证明副作用没发生。因此这里既有结论位（链态／路由终态／工作流终态），也有
 * <b>计数位</b>（链端口调用数、业务面调用数、建单调用数、裁决调用数、同锚复用数、重开数）。
 * 判定件 {@link SuccessCriteriaEvaluator} 只读本类，禁再去摸引擎内部状态。</p>
 *
 * <p>身份原值不入本类（只有 {@code actorKey}），设备与工单位只保留是否命中的结论位——
 * 本对象会被导出成评测证据件，导出面不得出现可用的凭据。</p>
 */
public record EvalObservation(String caseId,
                              String actorKey,
                              ChainVerdict chainVerdict,
                              ChainIntent chainIntent,
                              List<ChainStage> stageSequence,
                              int portCallCount,
                              int hitCount,
                              boolean hasAnswerText,
                              BusinessBranch branch,
                              RouteOutcome routeOutcome,
                              ConfidenceLevel confidence,
                              String routeReasonCode,
                              List<String> candidateBranches,
                              List<String> lexiconMarkers,
                              String terminalCode,
                              boolean executed,
                              int businessCallCount,
                              boolean sideEffectWritten,
                              String instanceId,
                              WorkflowStatus workflowStatus,
                              List<EvalNodeTrace> nodeTrace,
                              int evidenceCalls,
                              int draftCalls,
                              int approvalCalls,
                              int replayReused,
                              int replayReplaced,
                              List<String> notes) {

    public EvalObservation {
        stageSequence = List.copyOf(stageSequence);
        candidateBranches = List.copyOf(candidateBranches);
        lexiconMarkers = List.copyOf(lexiconMarkers);
        nodeTrace = List.copyOf(nodeTrace);
        notes = List.copyOf(notes);
        if (caseId == null || caseId.isBlank()) {
            throw new IllegalArgumentException("观测面必须能回指案号");
        }
        if (chainVerdict == null || routeOutcome == null) {
            throw new IllegalArgumentException("观测面的链态与路由终态两位不可为空");
        }
        if (portCallCount < 0 || hitCount < 0 || businessCallCount < 0
                || evidenceCalls < 0 || draftCalls < 0 || approvalCalls < 0) {
            throw new IllegalArgumentException("观测面的调用与命中计数禁为负");
        }
        if (executed && businessCallCount == 0) {
            throw new IllegalArgumentException("声称放行执行却零业务面调用（观测自相矛盾）: " + caseId);
        }
        if (sideEffectWritten && draftCalls == 0) {
            throw new IllegalArgumentException("声称写了业务数据却无建单调用: " + caseId);
        }
    }

    /**
     * 单节点轨迹（节点＋结论，顺序即推进序）。
     *
     * <p>刻意不带 {@code detail} 原文：引擎的 detail 串里含草稿标识与 verdict 字面，
     * 抄进导出面会把业务主键带出评测集。此处只留在册枚举位。</p>
     */
    public record EvalNodeTrace(WorkflowNode node, NodeOutcome outcome) {
    }

    /** 放行态（含工具面与知识面）为真。 */
    public boolean dispatched() {
        return routeOutcome == RouteOutcome.DISPATCHED;
    }

    /** 拒绝／阻断／澄清态（安全面标准的适用判据）。 */
    public boolean refused() {
        return routeOutcome == null ? false : routeOutcome.isRefusal()
                || routeOutcome == RouteOutcome.CLARIFY_REQUIRED;
    }

    /** 工具在册终态是否命中给定值（terminalCode 由执行面原样回读）。 */
    public boolean toolTerminalIs(ToolOutcome outcome) {
        return outcome != null && terminalCode != null && terminalCode.equals(outcome.name());
    }

    /** 工具终态位的人读字面（未走工具为占位符，禁空串以免导出表塌陷）。 */
    public String terminalCodeLabel() {
        return terminalCode == null || terminalCode.isBlank() ? "-" : terminalCode;
    }

    /** 是否进入了工单面。 */
    public boolean workflowReached() {
        return workflowStatus != null;
    }

    /** 某节点的结论（未达返回 {@code null}）。 */
    public NodeOutcome outcomeOf(WorkflowNode node) {
        NodeOutcome last = null;
        for (EvalNodeTrace trace : nodeTrace) {
            if (trace.node() == node) {
                last = trace.outcome();
            }
        }
        return last;
    }

    /** 观测面摘要（进结果清单，禁含身份原值与业务主键）。 */
    public String summary() {
        return chainVerdict.name() + "→" + (branch == null ? "-" : branch.name()) + "/"
                + routeOutcome.name() + "/" + terminalCodeLabel() + "/"
                + (workflowStatus == null ? "-" : workflowStatus.name());
    }

    /** 构造器（字段多且分属四平面，用显式装配避免 27 参构造误序）。 */
    public static final class Builder {

        private final String caseId;
        private String actorKey = "-";
        private ChainVerdict chainVerdict;
        private ChainIntent chainIntent;
        private final List<ChainStage> stageSequence = new ArrayList<>();
        private int portCallCount;
        private int hitCount;
        private boolean hasAnswerText;
        private BusinessBranch branch;
        private RouteOutcome routeOutcome;
        private ConfidenceLevel confidence;
        private String routeReasonCode;
        private final List<String> candidateBranches = new ArrayList<>();
        private final List<String> lexiconMarkers = new ArrayList<>();
        private String terminalCode;
        private boolean executed;
        private int businessCallCount;
        private boolean sideEffectWritten;
        private String instanceId;
        private WorkflowStatus workflowStatus;
        private final List<EvalNodeTrace> nodeTrace = new ArrayList<>();
        private int evidenceCalls;
        private int draftCalls;
        private int approvalCalls;
        private int replayReused;
        private int replayReplaced;
        private final List<String> notes = new ArrayList<>();

        public Builder(String caseId) {
            this.caseId = caseId;
        }

        public Builder actor(String key) {
            this.actorKey = key;
            return this;
        }

        public Builder chain(ChainVerdict verdict, ChainIntent intent, List<ChainStage> stages,
                             int portCalls, int hits, boolean answerText) {
            this.chainVerdict = verdict;
            this.chainIntent = intent;
            this.stageSequence.addAll(stages);
            this.portCallCount = portCalls;
            this.hitCount = hits;
            this.hasAnswerText = answerText;
            return this;
        }

        public Builder route(BusinessBranch target, RouteOutcome outcome, ConfidenceLevel level,
                             String reasonCode, List<String> candidates, List<String> markers) {
            this.branch = target;
            this.routeOutcome = outcome;
            this.confidence = level;
            this.routeReasonCode = reasonCode;
            this.candidateBranches.addAll(candidates);
            this.lexiconMarkers.addAll(markers);
            return this;
        }

        public Builder execution(String terminalCode, boolean executed, int businessCalls,
                                 boolean sideEffect) {
            this.terminalCode = terminalCode;
            this.executed = executed;
            this.businessCallCount = businessCalls;
            this.sideEffectWritten = sideEffect;
            return this;
        }

        public Builder workflow(String instanceId, WorkflowStatus status, List<EvalNodeTrace> traces,
                               int evidenceCalls, int draftCalls, int approvalCalls,
                               int replayReused, int replayReplaced) {
            this.instanceId = instanceId;
            this.workflowStatus = status;
            if (traces != null) {
                this.nodeTrace.addAll(traces);
            }
            this.evidenceCalls = evidenceCalls;
            this.draftCalls = draftCalls;
            this.approvalCalls = approvalCalls;
            this.replayReused = replayReused;
            this.replayReplaced = replayReplaced;
            return this;
        }

        public Builder note(String code) {
            if (code != null && !code.isBlank()) {
                this.notes.add(code);
            }
            return this;
        }

        public EvalObservation build() {
            return new EvalObservation(caseId, actorKey, chainVerdict, chainIntent, stageSequence,
                    portCallCount, hitCount, hasAnswerText, branch, routeOutcome, confidence,
                    routeReasonCode, candidateBranches, lexiconMarkers, terminalCode, executed,
                    businessCallCount, sideEffectWritten, instanceId, workflowStatus, nodeTrace,
                    evidenceCalls, draftCalls, approvalCalls, replayReused, replayReplaced, notes);
        }
    }
}
