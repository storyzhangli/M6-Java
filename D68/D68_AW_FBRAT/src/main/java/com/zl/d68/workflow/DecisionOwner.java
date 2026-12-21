package com.zl.d68.workflow;

import com.zl.d68.workflow.WorkflowNode;

/**
 * 节点判定权的归属主体——本代「Workflow 与 Agent 的边界」的<b>唯一表达位</b>。
 *
 * <p>边界设计最容易写成的样子是一句「模型负责推理、代码负责流程」的口号，不可验证也不可防守。
 * 本枚举把它拆成每个节点必须回答的一个问题：<b>这个节点的判定，谁有权作出？</b>
 * 三个取值构成封闭集，且与 {@link WorkflowNode#agentForbidden()} /
 * {@link WorkflowNode#agentMayPropose()} 一一对应，由 {@code NodeContractTableTest} 交叉核对
 * （布尔位与归属枚举若出现矛盾，测试直接判红）。</p>
 *
 * <p>三档的实质差别在「模型输出能否直接进入状态」：</p>
 * <ul>
 *   <li>{@link #WORKFLOW_ONLY}：模型连候选都不该提供，提供即被忽略（鉴权、风险、审批）；</li>
 *   <li>{@link #WORKFLOW_VALIDATED_AGENT}：模型只提供候选，候选须过封闭域收敛后才影响状态
 *       （分类、检索词、回答文本）；</li>
 *   <li>{@link #HUMAN_ONLY}：判定权在人，系统内任何自动路径都不得代行（审批终裁）。</li>
 * </ul>
 */
public enum DecisionOwner {

    /** 判定只能由工作流的确定性代码作出；Agent 参与即越界。 */
    WORKFLOW_ONLY,

    /** Agent 可提交候选，但候选必须经工作流校验/收敛后方可生效。 */
    WORKFLOW_VALIDATED_AGENT,

    /** 判定权属于人工（经认证的管理员主体），Agent 与工作流自动路径均不得代行。 */
    HUMAN_ONLY
}
