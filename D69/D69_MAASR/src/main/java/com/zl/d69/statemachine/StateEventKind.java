package com.zl.d69.statemachine;

import com.zl.d69.statemachine.StateErrorKind;
import com.zl.d69.statemachine.TransitionTable;

/**
 * 状态机的<b>事件</b>词表（增量：把「谁能把记录推到哪」从散落的判断收敛为一张表）。
 *
 * <p>本枚举只描述「发生了什么」，<b>不携带目标状态</b>：同一事件在不同当前态下可能非法，
 * 目标态一律由 {@link TransitionTable} 的 {@code (from, kind) -> to} 行给出。
 * 把 {@code to} 塞进事件值里会形成第二套迁移表，两处可以分家——这正是 D64 段的
 * {@code WorkflowRun#transition} 只做终态判断、不查 {@code nextStates()} 所留下的口子。</p>
 *
 * <p><b>状态词表不新建</b>：状态取值一律用迁入的 {@code com.zl.d69.workflow.WorkflowStatus}
 * （9 值），步骤一律用 {@code WorkflowNode}（6 值），步果一律用 {@code NodeOutcome}（8 值）。
 * 本代新增的只有事件维度与持久形态（版本／关联／摘要），避免出现第二套状态语言。</p>
 */
public enum StateEventKind {

    /** 开始推进节点遍历：仅自 {@code CREATED} 有效（其余态已推进过，重开属越表）。 */
    BEGIN("开始推进"),

    /** 给出最终回答并结单（低风险分支）。 */
    ANSWER("直接回答结单"),

    /** 高风险：草稿已落，挂起待人工裁决（必须携带工单草稿关联位）。 */
    SUSPEND("挂起待人工"),

    /** 鉴权或可见域不成立（终态；不产生业务写副作用）。 */
    DENY("权限拒绝"),

    /** 入参违规（终态；未触达后端）。 */
    ABORT_INPUT("入参中止"),

    /** 后端不可用导致的中止（终态；可在新请求下重试，故刻意允许自挂起态发生）。 */
    ABORT_BACKEND("后端中止"),

    /** 人工裁决：准许（终态；必须携带工单草稿关联位）。 */
    GRANT("裁决准许"),

    /** 人工裁决：驳回（终态；必须携带工单草稿关联位）。 */
    REFUSE("裁决驳回");

    private final String label;

    StateEventKind(String label) {
        this.label = label;
    }

    /** 中文事件名（状态表与文档同源取值位，禁在文档另写字面）。 */
    public String label() {
        return label;
    }

    /**
     * 该事件是否属「失败类转换」——若是，投递时必须携带 {@link StateErrorKind}，
     * 否则状态机拒收。理由：失败结论没有原因类别，事后就无法区分「被拒」与「故障」，
     * 而这两者的运维动作完全相反（一个查授权，一个查依赖）。
     */
    public boolean requiresErrorSummary() {
        return this == DENY || this == ABORT_INPUT || this == ABORT_BACKEND;
    }

    /**
     * 该事件是否必须携带工单草稿关联位。
     *
     * <p>挂起与裁决都直接作用在草稿上；缺该位就把「待办属于哪张草稿」变成口头约定，
     * 后续人工通道只能靠猜——因此这是结构性前置条件，不是文档建议。</p>
     */
    public boolean requiresDraftCorrelation() {
        return this == SUSPEND || this == GRANT || this == REFUSE;
    }
}
