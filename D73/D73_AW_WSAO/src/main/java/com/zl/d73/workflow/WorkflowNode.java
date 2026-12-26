package com.zl.d73.workflow;

import com.zl.d73.workflow.NodeContract;

/**
 * 设备问题处理工作流的节点标识（需求：鉴权 → 问题分类 → 证据检索 → 风险判断 → 回答/工单草稿 → 审批）。
 *
 * <p><b>值序即执行序</b>：{@code values()} 必须恒为
 * {@code AUTHZ → CLASSIFY → EVIDENCE → RISK → RESOLVE → APPROVAL}，且 {@code length == 6}。
 * ordinal 参与引擎推进与守卫断言，禁重排、禁插值（同 {@code TicketDraftStatus} 的 H34 范式：
 * 序数一旦入册，重排就等于改契约）。</p>
 *
 * <p><b>两个布尔位是本代边界设计的核心表达</b>，它们不是注释里的约定，而是被
 * {@link NodeContract} 逐节点登记、被 {@code WorkflowBoundaryGuardTest} 机器锁住的结构性事实：</p>
 * <ul>
 *   <li>{@code agentForbidden}——该节点的<b>判定</b>禁止由 Agent（模型）作出，只能由工作流的确定性代码裁决；</li>
 *   <li>{@code agentMayPropose}——该节点<b>允许</b> Agent 提交候选内容（分类码、检索词、回答草稿），
 *       但候选必须经工作流校验后才能影响状态。</li>
 * </ul>
 *
 * <p>不变式：{@code agentForbidden} 与 {@code agentMayPropose} <b>互斥</b>——一个节点不可能
 * 「禁止模型判定」同时「允许模型判定」。二者同时为真会让守卫失去可判定性（见
 * {@link #isBoundaryCoherent()}）。</p>
 */
public enum WorkflowNode {

    /**
     * 鉴权。身份与权限域只能由服务端产出：模型入参无此位（继承 T6 既有裁决「去重主体 userId
     * 取服务端 AuthContext，模型入参无此位；缺失即 DENIED 4030」）。
     */
    AUTHZ("鉴权", true, false),

    /** 问题分类。模型可给出类别候选，最终值由 {@code TicketCategory.fromValue} 收敛，不可识别即 UNKNOWN。 */
    CLASSIFY("问题分类", false, true),

    /** 证据检索。模型可改写检索词，但可见域过滤（{@code PermissionScope}）由服务端下推，先于取数。 */
    EVIDENCE("证据检索", false, true),

    /**
     * 风险判断。<b>禁止模型定级</b>：风险级决定「是否必须走人工审批」，若可由模型自评，
     * 则模型可通过低估风险自行绕过审批位——这是本代边界上最硬的一条线。
     */
    RISK("风险判断", true, false),

    /** 回答 / 工单草稿。回答文本可由 Agent 起草；路由（答还是建单）与幂等键由工作流持有。 */
    RESOLVE("回答/工单草稿", false, true),

    /**
     * 审批。<b>禁止模型参与</b>，且入口在人侧通道（{@code DeviceIssueWorkflow#submitApproval}）：
     * 草稿终态不可逆（H34），裁决权外溢给模型等于让被审批对象自己签字。
     */
    APPROVAL("审批", true, false);

    private final String label;
    private final boolean agentForbidden;
    private final boolean agentMayPropose;

    WorkflowNode(String label, boolean agentForbidden, boolean agentMayPropose) {
        this.label = label;
        this.agentForbidden = agentForbidden;
        this.agentMayPropose = agentMayPropose;
    }

    /** 中文节点名（工作流图与文档同源取值位，禁在文档里另写一套字面）。 */
    public String label() {
        return label;
    }

    /** 该节点判定是否禁止 Agent 参与。 */
    public boolean agentForbidden() {
        return agentForbidden;
    }

    /** 该节点是否允许 Agent 提交候选内容。 */
    public boolean agentMayPropose() {
        return agentMayPropose;
    }

    /** 边界位自洽性：禁判定与允许提案不得同真。 */
    public boolean isBoundaryCoherent() {
        return !(agentForbidden && agentMayPropose);
    }

    /** 全链首节点（引擎自此起步，鉴权失败即整链未达）。 */
    public static WorkflowNode first() {
        return values()[0];
    }

    /** 全链末节点（审批位，仅在有草稿待裁决时到达）。 */
    public static WorkflowNode last() {
        return values()[values().length - 1];
    }
}
