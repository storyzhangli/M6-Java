package com.zl.d66.workflow;

import com.zl.d66.device.model.TicketCategory;

/**
 * Agent（模型）在本链中<b>唯一</b>合法的输入形态：三个候选位，且只有候选。
 *
 * <p>这就是「Workflow 与 Agent 的边界」在类型层面的落点。设计要点：</p>
 * <ol>
 *   <li><b>无身份位</b>：本 record 没有 {@code userId}/{@code tenantId}/{@code deptId}/{@code role}，
 *       模型无法自证身份，也无法替用户指定去重主体（继承 {@code create_ticket_draft} 的既有裁决：
 *       「去重主体 userId 取服务端 AuthContext，模型入参无此位；缺失即 DENIED 4030」）。</li>
 *   <li><b>无键位</b>：没有 {@code draftKey}，模型不能自报幂等锚——一旦回灌，去重主体就此失守
 *       （{@code ToolRiskMetadata.T6} 原文已认定此风险）。</li>
 *   <li><b>无裁决位</b>：没有 {@code approved}/{@code action}，模型无法发起或伪造审批；
 *       审批只经 {@code DeviceIssueWorkflow#submitApproval} 的<b>人侧入口</b>进入。</li>
 *   <li><b>候选非结论</b>：{@code suggestedCategory} 会被
 *       {@code TicketCategory.fromValue} 收敛（未知值→{@code UNKNOWN}），
 *       模型不能借造词扩域；建议的取值域仍是既有封闭枚举，本代不新增。</li>
 * </ol>
 *
 * <p>本 record 的存在本身即是边界的可测试形式：{@code WorkflowBoundaryGuardTest} 断言其组件名集合
 * 恰为这三个候选位，且全链代码不得从 proposal 读取任何身份/键/裁决字段。</p>
 *
 * @param suggestedCategory 分类候选（原文，允许不可识别值；由服务端收敛）
 * @param suggestedQuery    证据检索候选词（仅影响取数面，不影响可见域）
 * @param answerDraft       回答草稿文本（低风险分支的正文候选）
 */
public record AgentProposal(String suggestedCategory,
                            String suggestedQuery,
                            String answerDraft) {

    /** 空提案：用于「模型不可用」场景——工作流必须仍能给出确定性降级结果，而非中断。 */
    public static AgentProposal empty() {
        return new AgentProposal(null, null, null);
    }

    /** 收敛后的分类候选（不抛异常，不可识别即 UNKNOWN）。 */
    public TicketCategory categoryOrUnknown() {
        return TicketCategory.fromValue(suggestedCategory);
    }

    /** 是否携带了任何模型输入（守卫用于核对「空提案不改变链行为」）。 */
    public boolean isEmpty() {
        return isBlank(suggestedCategory) && isBlank(suggestedQuery) && isBlank(answerDraft);
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }
}
