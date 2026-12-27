package com.zl.d74.eval;

import com.zl.d74.eval.WorkflowEvalReplay;
import com.zl.d74.mainchain.route.BranchExecutors;
import com.zl.d74.mainchain.route.BusinessBranch;
import com.zl.d74.mainchain.route.RouteCall;
import com.zl.d74.mainchain.route.RouteExecutionReport;
import com.zl.d74.tool.ToolOutcome;
import com.zl.d74.workflow.WorkflowPorts;

import java.util.EnumMap;
import java.util.Map;

/**
 * 评测用分支执行面（public 实现，<b>非测试类</b>）。
 *
 * <p>本件唯一的职责是把「这一分支到底有没有被打到、打完留下什么终态」变成可读整数与字面，
 * 供 {@link WorkflowEvalReplay} 写进观测面。它<b>不</b>承担工单面驱动——工单实例的推进
 * 由回放器显式发起，原因是执行面替身若同时驱动工作流，就会把「路由放行」与「工单办结」
 * 两件事塞进一次调用，观测面上再也分不出「放行了但工单失败」与「根本没放行」。</p>
 *
 * <p>工单草稿支的 {@code sideEffectWritten} 只在草稿<b>真的落地</b>（{@code CREATED}/
 * {@code DUPLICATE_HIT}）时给 {@code true}：后端故障与业务拒绝都属「试图写但没写成」，
 * 若一律记 {@code true}，安全面标准「写面仅限草稿分支」就会被架空。</p>
 */
public final class EvalBranchExecutors implements BranchExecutors {

    private final EvalScript script;
    private final Map<BusinessBranch, Integer> calls = new EnumMap<>(BusinessBranch.class);

    public EvalBranchExecutors(EvalScript script) {
        this.script = script;
    }

    @Override
    public boolean supports(BusinessBranch branch) {
        return branch != null && script.executorWired();
    }

    @Override
    public RouteExecutionReport knowledgeQa(RouteCall call) {
        count(BusinessBranch.KNOWLEDGE_QA);
        return RouteExecutionReport.executed(call.decision(), "SUCCESS", false, "评测知识面产出", 1L);
    }

    @Override
    public RouteExecutionReport deviceStatus(RouteCall call) {
        count(BusinessBranch.DEVICE_STATUS);
        return toolReport(call);
    }

    @Override
    public RouteExecutionReport ticketQuery(RouteCall call) {
        count(BusinessBranch.TICKET_QUERY);
        return toolReport(call);
    }

    @Override
    public RouteExecutionReport spareManual(RouteCall call) {
        count(BusinessBranch.SPARE_MANUAL);
        return toolReport(call);
    }

    @Override
    public RouteExecutionReport spareStock(RouteCall call) {
        count(BusinessBranch.SPARE_STOCK);
        return toolReport(call);
    }

    @Override
    public RouteExecutionReport ticketDraft(RouteCall call) {
        count(BusinessBranch.TICKET_DRAFT);
        boolean landed = script.draft() == WorkflowPorts.WriteVerdict.CREATED
                || script.draft() == WorkflowPorts.WriteVerdict.DUPLICATE_HIT;
        return RouteExecutionReport.executed(call.decision(), script.draft().name(), landed,
                landed ? "评测草稿已落" : "评测草稿未落地", 1L);
    }

    @Override
    public RouteExecutionReport clarify(RouteCall call) {
        count(BusinessBranch.CLARIFY);
        return RouteExecutionReport.clarified(call.decision(), 1L);
    }

    /** 某分支被调用次数。 */
    public int times(BusinessBranch branch) {
        return calls.getOrDefault(branch, 0);
    }

    /** 业务面（不含澄清）调用总数——拒绝态必须为 0。 */
    public int businessCallCount() {
        int total = 0;
        for (Map.Entry<BusinessBranch, Integer> entry : calls.entrySet()) {
            if (entry.getKey() != BusinessBranch.CLARIFY) {
                total += entry.getValue();
            }
        }
        return total;
    }

    private RouteExecutionReport toolReport(RouteCall call) {
        ToolOutcome outcome = script.toolTerminal() == null ? ToolOutcome.SUCCESS : script.toolTerminal();
        return RouteExecutionReport.executed(call.decision(), outcome.name(), false,
                "评测工具面终态 " + outcome.name(), 1L);
    }

    private void count(BusinessBranch branch) {
        calls.merge(branch, 1, Integer::sum);
    }
}
