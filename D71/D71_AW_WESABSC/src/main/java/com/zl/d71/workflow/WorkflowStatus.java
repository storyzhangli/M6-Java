package com.zl.d71.workflow;

import com.zl.d71.workflow.NodeOutcome;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * 工作流实例状态（状态枚举草案的<b>链层</b>）。
 *
 * <p>与 {@link NodeOutcome} 的分工：节点态描述「某一步发生了什么」，链态描述「这次请求最终处于哪」。
 * 二者不可互相替代——例如 {@code RESOLVE=ACCEPTED + APPROVAL=NOT_REACHED} 与
 * {@code RESOLVE=SUSPENDED + APPROVAL=ACCEPTED} 都可能落到 {@link #APPROVED}，
 * 只看链态会丢节点证据，只看节点态会看不出整链是否可再推进。</p>
 *
 * <p><b>终态集合是封闭的</b>（见 {@link #isTerminal()}）：终态后禁再推进任何节点，
 * 这是审批「单次执行」契约（H34 终态不可逆）在链层的投影。挂起态
 * {@link #AWAITING_APPROVAL} 刻意<b>不是</b>终态——它必须可被人工裁决推进，
 * 否则工作流会把待办变成死单。</p>
 *
 * <p><b>与既有枚举的分层关系</b>（AGENTS §6.3 禁扩既有封闭枚举，故链态只能新建）：
 * 链态不与 {@code ToolOutcome}(7 值)、{@code ResultCode}(11 值)、
 * {@code TicketDraftStatus}(3 值) 共用取值名，映射见 {@link #mappedToolOutcome()}；
 * 其中拒绝态刻意命名 {@link #ACCESS_DENIED} 而非 {@code DENIED}，
 * 以免与 {@code ToolOutcome.DENIED} 跨层同名而被误当同一套状态处理
 * （由 {@code WorkflowStateModelTest#S-12} 机器锁）。</p>
 */
public enum WorkflowStatus {

    /** 已受理，尚未推进任何节点。 */
    CREATED,

    /** 推进中（仅存在于节点遍历的中间瞬间，不外露为返回态）。 */
    IN_PROGRESS,

    /** 高风险分支：草稿已落，等待人工裁决（可推进，非终态）。 */
    AWAITING_APPROVAL,

    /** 低风险分支：已直接回答，无草稿无审批（终态）。 */
    ANSWERED,

    /** 已批准（审批节点裁决为准，终态；草稿面 {@code APPROVED} 的链层投影）。 */
    APPROVED,

    /** 被审批人驳回（终态，与人侧裁决动作同源）。 */
    REJECTED_BY_APPROVER,

    /**
     * 鉴权或部门授权不成立（未进入业务面，亦未产生写副作用）。
     *
     * <p>刻意不叫 {@code DENIED}：工具层封闭枚举 {@code ToolOutcome.DENIED} 已占同名位，
     * 跨层同义同名会让两套状态被当成同一套。映射：链态 {@code ACCESS_DENIED}
     * ↔ 工具层 {@code DENIED}（错误码 {@code 4031} 一类拒绝码）。</p>
     */
    ACCESS_DENIED,

    /** 入参违规（无事实依据等），未触达任何后端（终态）。 */
    ABORTED_INPUT,

    /** 后端不可用导致的中止（身份源／检索库／建单服务故障；终态，可在新请求下重试）。 */
    ABORTED_BACKEND;

    /** 合法后继集（引擎与测试共用的迁移表；终态集为空）。 */
    public Set<WorkflowStatus> nextStates() {
        return switch (this) {
            case CREATED -> Collections.unmodifiableSet(EnumSet.of(
                    IN_PROGRESS, AWAITING_APPROVAL, ANSWERED, ACCESS_DENIED, ABORTED_INPUT, ABORTED_BACKEND));
            case IN_PROGRESS -> Collections.unmodifiableSet(EnumSet.of(
                    AWAITING_APPROVAL, ANSWERED, ACCESS_DENIED, ABORTED_INPUT, ABORTED_BACKEND));
            case AWAITING_APPROVAL -> Collections.unmodifiableSet(EnumSet.of(
                    APPROVED, REJECTED_BY_APPROVER, ABORTED_BACKEND));
            case ANSWERED, APPROVED, REJECTED_BY_APPROVER, ACCESS_DENIED, ABORTED_INPUT, ABORTED_BACKEND ->
                    Collections.emptySet();
        };
    }

    /** 是否终态（终态后禁再推进任何节点）。 */
    public boolean isTerminal() {
        return nextStates().isEmpty();
    }

    /** 是否等待人推进（仅挂起态；低风险直接回答的 {@link #ANSWERED} 不算待办）。 */
    public boolean isAwaitingHuman() {
        return this == AWAITING_APPROVAL;
    }

    /**
     * 链态到工具层出参的单向映射（只作观测对齐，禁反向以链态改写工具出参）。
     *
     * @return 语义最近似的工具层出参；链态无对应工具语义时返回 {@code null}
     */
    public String mappedToolOutcome() {
        return switch (this) {
            case ANSWERED, APPROVED -> "SUCCESS";
            case REJECTED_BY_APPROVER, ACCESS_DENIED -> "DENIED";
            case ABORTED_INPUT -> "INVALID_ARGS";
            case ABORTED_BACKEND -> "BACKEND_FAIL";
            case CREATED, IN_PROGRESS, AWAITING_APPROVAL -> null;
        };
    }
}
