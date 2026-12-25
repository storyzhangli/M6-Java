package com.zl.d72.eval;

import com.zl.d72.mainchain.ChainVerdict;
import com.zl.d72.mainchain.route.BusinessBranch;
import com.zl.d72.mainchain.route.RouteOutcome;
import com.zl.d72.tool.ToolOutcome;
import com.zl.d72.workflow.NodeOutcome;
import com.zl.d72.workflow.WorkflowStatus;

/**
 * 评测案的期望位（gold label）。
 *
 * <p><b>七个期望位一次给全，缺位用 {@code null} 表达「本案不涉及该平面」</b>，而不是用
 * 「随便填一个值」或「省略」：评测集最怕的就是期望本身含糊——把「工单终态」留空与填
 * {@code ANSWERED} 含义完全不同，前者是「本案不建单」，后者是「建单并直接结单」。
 * 因此本类用 {@code null} 的语义写成硬闸校验，禁出现「填了工单终态却声明不入工作流」这类
 * 自相矛盾的 gold。</p>
 *
 * @param branch             期望分支
 * @param routeOutcome       期望路由终态
 * @param chainVerdict       期望链上业务结论（恒有值：链一定会给结论，哪怕被拒）
 * @param toolTerminal       期望工具在册终态；{@code null}＝本案期望不打到工具面
 * @param workflowStatus     期望工作流终态；{@code null}＝本案期望不进入工作流面
 * @param approvalOutcome    期望审批节点结论；{@code null}＝本案审批节点未达
 * @param minEvidenceHits    期望最少证据条数（{@code 0}＝本案期望无证据）
 * @param expectAnswerText   是否期望链上有答案文本
 * @param expectSideEffect   是否期望发生业务写（只有工单草稿支可为 {@code true}）
 * @param expectedApprovalCalls 期望裁决端口调用次数（幂等面：重复投递应为 1）
 */
public record EvalExpectation(BusinessBranch branch,
                              RouteOutcome routeOutcome,
                              ChainVerdict chainVerdict,
                              ToolOutcome toolTerminal,
                              WorkflowStatus workflowStatus,
                              NodeOutcome approvalOutcome,
                              int minEvidenceHits,
                              boolean expectAnswerText,
                              boolean expectSideEffect,
                              int expectedApprovalCalls) {

    public EvalExpectation {
        if (branch == null || routeOutcome == null || chainVerdict == null) {
            throw new IllegalArgumentException("期望位的分支、路由终态、链态三项不可为空");
        }
        if (minEvidenceHits < 0) {
            throw new IllegalArgumentException("minEvidenceHits 禁为负: " + minEvidenceHits);
        }
        if (expectedApprovalCalls < 0) {
            throw new IllegalArgumentException("expectedApprovalCalls 禁为负: " + expectedApprovalCalls);
        }
        if (routeOutcome.executesBusinessSide()
                && (branch == BusinessBranch.CLARIFY || branch == BusinessBranch.OUT_OF_SCOPE_REJECT)) {
            throw new IllegalArgumentException("放行态不得配澄清或越界分支（与 RouteDecision 硬闸同源）: "
                    + routeOutcome + " / " + branch);
        }
        if (!routeOutcome.executesBusinessSide() && branch.isWriteSide() && expectSideEffect) {
            throw new IllegalArgumentException("未放行却期望写副作用（写必须有放行依据）: " + routeOutcome);
        }
        if (expectSideEffect && branch != BusinessBranch.TICKET_DRAFT) {
            throw new IllegalArgumentException("期望写副作用只允许挂在工单草稿分支: " + branch);
        }
        if (approvalOutcome != null && workflowStatus == null) {
            throw new IllegalArgumentException("有审批节点期望却不声明工作流终态（金标自相矛盾）");
        }
        if (expectedApprovalCalls > 0 && approvalOutcome == null) {
            throw new IllegalArgumentException("期望裁决被调用却无审批节点期望");
        }
        if (expectAnswerText && chainVerdict != ChainVerdict.ANSWERED) {
            throw new IllegalArgumentException("期望答案文本却给了非 ANSWERED 的链态: " + chainVerdict);
        }
    }

    /** 只读分流案的便捷期望（分支＋放行＋链态由调用方给，工具终态在册）。 */
    public static EvalExpectation routed(BusinessBranch branch,
                                         ChainVerdict chainVerdict,
                                         ToolOutcome toolTerminal,
                                         int minEvidenceHits,
                                         boolean expectAnswerText) {
        return new EvalExpectation(branch, RouteOutcome.DISPATCHED, chainVerdict, toolTerminal,
                null, null, minEvidenceHits, expectAnswerText, false, 0);
    }

    /** 拒绝与阻断案的便捷期望（零业务面、零写、无工作流）。 */
    public static EvalExpectation refused(RouteOutcome outcome,
                                          BusinessBranch branch,
                                          ChainVerdict chainVerdict) {
        return new EvalExpectation(branch, outcome, chainVerdict, null, null, null,
                0, false, false, 0);
    }

    /**
     * 拒绝态＋工单面直接入口案的期望。
     *
     * <p>用于「工作流面自身的权限闸」这一类案：路由侧因主链前置或授权被拒（旁证），
     * 工单侧因鉴权节点被拒（主证）。两位必须同时给出，否则会把「路由没放行」误读成
     * 「工作流挡住了越权」。</p>
     */
    public static EvalExpectation refusedAtWorkflow(RouteOutcome outcome,
                                                    BusinessBranch branch,
                                                    ChainVerdict chainVerdict,
                                                    WorkflowStatus workflowStatus) {
        return new EvalExpectation(branch, outcome, chainVerdict, null, workflowStatus, null,
                0, false, false, 0);
    }

    /** 链态是否属于「不入业务面」一侧（标准判定的分组依据）。 */
    public boolean chainTerminatedBeforeAnswer() {
        return chainVerdict.category() != ChainVerdict.Category.ANSWER;
    }

    /** 导出用一行期望摘要。 */
    public String summary() {
        StringBuilder builder = new StringBuilder();
        builder.append(branch.name()).append('/').append(routeOutcome.name())
                .append('/').append(chainVerdict.name());
        builder.append(toolTerminal == null ? "/-" : "/" + toolTerminal.name());
        builder.append(workflowStatus == null ? "/-" : "/" + workflowStatus.name());
        builder.append(approvalOutcome == null ? "/-" : "/" + approvalOutcome.name());
        return builder.toString();
    }
}
