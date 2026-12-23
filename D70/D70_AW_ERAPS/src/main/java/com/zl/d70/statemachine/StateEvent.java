package com.zl.d70.statemachine;

import com.zl.d70.statemachine.ErrorSummary;
import com.zl.d70.statemachine.StateErrorKind;
import com.zl.d70.statemachine.StateEventKind;
import com.zl.d70.statemachine.TransitionTable;
import com.zl.d70.workflow.NodeOutcome;
import com.zl.d70.workflow.WorkflowNode;
/**
 * 状态机的<b>输入事件</b>（不可变 record，禁 Map，沿本线既有硬契约）。
 *
 * <p>事件描述「发生了什么＋带哪些关联位」，<b>不描述目标状态</b>：目标一律由
 * {@link TransitionTable} 按 {@code (当前态, 事件类)} 查表得出。若允许事件自带目标态，
 * 调用方就能凭入参把记录推到任意状态——表沦为装饰品。这条约束是 D64 遗留口子的正面回答：
 * 迁入的 {@code WorkflowRun#transition} 只判终态、不查 {@code nextStates()}，
 * 本代状态机把查表变成唯一入口（{@code WorkflowStateMachineTest} 有专门用例证伪自带目标的写法）。</p>
 *
 * @param eventId     事件标识，非空；同值重复投递按幂等处理
 * @param seq         事件序号（&gt;=1），单调递增；小于已记录序号即判为乱序
 * @param kind        事件类，不可为空
 * @param step        本次事件对应的节点（可空＝不更新步骤位）
 * @param outcome     本次事件的节点结果（可空＝不更新步果位）
 * @param sessionId   会话关联位（可空＝不绑定；已绑定时只允许同值，禁改绑）
 * @param draftId     工单草稿关联位（可空＝不绑定；已绑定时只允许同值，禁改绑）
 * @param errorKind   失败类别（{@link StateEventKind#requiresErrorSummary()} 为真时必填）
 * @param errorDetail 失败原始描述；<b>仅作为 {@link ErrorSummary} 的构造入参，原文不进记录</b>
 * @param epochSecond 事件时刻（由调用方注入时钟，禁引擎自取，否则重放结果不可复现）
 */
public record StateEvent(String eventId,
                         long seq,
                         StateEventKind kind,
                         WorkflowNode step,
                         NodeOutcome outcome,
                         String sessionId,
                         String draftId,
                         StateErrorKind errorKind,
                         String errorDetail,
                         long epochSecond) {

    public StateEvent {
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("eventId 不可为空（重复事件判定依赖它）");
        }
        if (kind == null) {
            // 与其余入参校验同型（一律 IAE），避免调用方要同时准备接 NPE 与 IAE 两套口径
            throw new IllegalArgumentException("kind 不可为空（事件类是查表键的一半）");
        }
        if (seq < 1L) {
            throw new IllegalArgumentException("seq 须 >= 1: " + seq);
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + epochSecond);
        }
        eventId = eventId.trim();
    }

    /**
     * 事件携带的错误摘要（按需构造）。
     *
     * <p>{@code errorKind} 为空时返回 {@code null}；非空时经 {@link ErrorSummary#of} 脱敏，
     * 因此本类同样不保存 {@code errorDetail} 之外的可读原文——{@link #errorDetail()} 只是入参载体，
     * 状态记录里落的是 {@link ErrorSummary}，不是它。</p>
     */
    public ErrorSummary errorSummaryOrNull() {
        return errorKind == null ? null : ErrorSummary.of(errorKind, errorDetail);
    }
}
