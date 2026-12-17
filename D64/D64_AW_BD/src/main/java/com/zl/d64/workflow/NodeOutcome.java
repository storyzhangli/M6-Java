package com.zl.d64.workflow;

/**
 * 节点级终态（D64 状态枚举草案的<b>节点层</b>）。
 *
 * <p><b>为什么不复用 {@code ToolOutcome}</b>：{@code ToolOutcome} 是 D45 audit schema B 系的
 * 封闭七值，语义锚在「一次工具调用的结果」，且本线明令禁扩。工作流节点面的取值域与之
 * <b>不同构</b>——节点需要表达「被上游阻断而未执行」（{@link #NOT_REACHED}）与
 * 「合法挂起等待人工」（{@link #SUSPENDED}），这两值在工具面上根本没有对应物；
 * 反过来工具面的 {@code TIMEOUT/DISABLED} 在节点契约里属 {@link #BACKEND_UNAVAILABLE} 的成因细分，
 * 不该出现在节点层。把两套合并计数会同时破坏两个封闭集，故分枚举、分口径，
 * 由 {@code WorkflowStateLayerGuardTest} 锁定「本代未扩 {@code ToolOutcome}、未新增错误码」。</p>
 *
 * <p>本枚举属<b>草案</b>：值为封闭集、序数不入册（无 DB 列、无对外码位），
 * 后续代际若需增删值，按任务书授权演进，不需回改本代断言（本代只锁当前集合）。</p>
 */
public enum NodeOutcome {

    /** 节点完成职责并产出被契约接受的输出。 */
    ACCEPTED,

    /** 合法空结果——<b>空不等于失败</b>（对齐 {@code ToolOutcome.EMPTY} 的既有语义口径，非引用该类型）。 */
    EMPTY,

    /** 权限判定拒绝：主体缺失、越权、可见域不含目标（对应本链 fail-closed 路径）。 */
    REJECTED_BY_POLICY,

    /** 合法挂起：产出已落但职责未终结，须等人工裁决（仅 {@code RESOLVE} 建单分支使用）。 */
    SUSPENDED,

    /** 降级：输入不完整或未识别，节点仍给出保守结果（如类别收敛为 {@code UNKNOWN}）。 */
    DEGRADED,

    /** 入参违反节点契约（必填缺失、格式非法），<b>调用方缺陷</b>，禁重试同一入参。 */
    INPUT_REJECTED,

    /** 上游节点已拒绝或失败，本节点<b>未被执行</b>（与 {@link #REJECTED_BY_POLICY} 区别：无自主判定发生）。 */
    NOT_REACHED,

    /** 依赖不可用：数据源、检索面或裁决面故障，本节点无法给出可信结论。 */
    BACKEND_UNAVAILABLE;

    /** 是否为「本节点未产生有效判定」的终止类结果（引擎据此停止推进）。 */
    public boolean isTerminalFailure() {
        return this == INPUT_REJECTED || this == REJECTED_BY_POLICY || this == BACKEND_UNAVAILABLE;
    }

    /** 是否表示节点确实被执行过（{@link #NOT_REACHED} 之外的值均为已执行）。 */
    public boolean isExecuted() {
        return this != NOT_REACHED;
    }
}
