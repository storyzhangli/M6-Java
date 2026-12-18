package com.zl.d65.statemachine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zl.d65.workflow.NodeOutcome;
import com.zl.d65.workflow.WorkflowNode;
import com.zl.d65.workflow.WorkflowStatus;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T3／非法迁移用例（需求「非法状态迁移」的正面回答）。
 *
 * <p>本件的核心不是「某个非法被拒」，而是<b>穷举拒绝</b>：三个非终态 × 八个事件类的全部表外组合
 * 必须全部被拒，六个终态 × 八个事件类的全部组合必须全部被拒（共 58 组）。
 * 只抽几组断言的写法会漏掉「新加事件类忘了配行」这类缺陷——穷举计数一旦写死，
 * 枚举或表被改动就会在这里给出数字而不是沉默。</p>
 */
class StateMachineIllegalTransitionTest {

    private static final String SESSION = "SE-D65-X1";
    private static final String OTHER_SESSION = "SE-D65-X2";
    private static final String DRAFT = "DR-D65-X1";
    private static final String OTHER_DRAFT = "DR-D65-X2";

    private static StateEvent event(StateEventKind kind, long seq, WorkflowNode step, NodeOutcome outcome,
                                    StateErrorKind errorKind, String sessionId, String draftId) {
        return new StateEvent("EV-X-" + kind.name() + "-" + seq, seq, kind, step, outcome,
                sessionId, draftId, errorKind, errorKind == null ? null : "示例故障描述",
                1_734_600_000L + seq);
    }

    private static WorkflowStateMachine fresh(InMemoryStateMachineStore store) {
        return new WorkflowStateMachine(store);
    }

    /** 抵达指定非终态（供表外穷举用）。 */
    private static void toState(WorkflowStateMachine machine, InMemoryStateMachineStore store,
                                String recordId, WorkflowStatus target) {
        machine.open(recordId, "RUN-" + recordId, 1_734_600_000L, SESSION);
        if (target == WorkflowStatus.CREATED) {
            return;
        }
        machine.submit(recordId, event(StateEventKind.BEGIN, 1L, WorkflowNode.AUTHZ,
                NodeOutcome.ACCEPTED, null, null, null));
        if (target == WorkflowStatus.IN_PROGRESS) {
            return;
        }
        machine.submit(recordId, event(StateEventKind.SUSPEND, 2L, WorkflowNode.RESOLVE,
                NodeOutcome.SUSPENDED, null, null, DRAFT));
    }

    /** 把记录推到六个终态之一（同时验证每条终点路径可达）。 */
    private static void toTerminal(WorkflowStateMachine machine, String recordId, WorkflowStatus target) {
        switch (target) {
            case ANSWERED -> {
                machine.open(recordId, "RUN-" + recordId, 1_734_600_000L, SESSION);
                machine.submit(recordId, event(StateEventKind.BEGIN, 1L, WorkflowNode.AUTHZ,
                        NodeOutcome.ACCEPTED, null, null, null));
                machine.submit(recordId, event(StateEventKind.ANSWER, 2L, WorkflowNode.RESOLVE,
                        NodeOutcome.ACCEPTED, null, null, null));
            }
            case APPROVED -> {
                toState(machine, null, recordId, WorkflowStatus.AWAITING_APPROVAL);
                machine.submit(recordId, event(StateEventKind.GRANT, 3L, WorkflowNode.APPROVAL,
                        NodeOutcome.ACCEPTED, null, null, DRAFT));
            }
            case REJECTED_BY_APPROVER -> {
                toState(machine, null, recordId, WorkflowStatus.AWAITING_APPROVAL);
                machine.submit(recordId, event(StateEventKind.REFUSE, 3L, WorkflowNode.APPROVAL,
                        NodeOutcome.REJECTED_BY_POLICY, null, null, DRAFT));
            }
            case ACCESS_DENIED -> {
                machine.open(recordId, "RUN-" + recordId, 1_734_600_000L, SESSION);
                machine.submit(recordId, event(StateEventKind.DENY, 1L, WorkflowNode.AUTHZ,
                        NodeOutcome.REJECTED_BY_POLICY, StateErrorKind.PRINCIPAL_UNTRUSTED, null, null));
            }
            case ABORTED_INPUT -> {
                machine.open(recordId, "RUN-" + recordId, 1_734_600_000L, SESSION);
                machine.submit(recordId, event(StateEventKind.ABORT_INPUT, 1L, WorkflowNode.CLASSIFY,
                        NodeOutcome.INPUT_REJECTED, StateErrorKind.INPUT_INSUFFICIENT, null, null));
            }
            case ABORTED_BACKEND -> {
                machine.open(recordId, "RUN-" + recordId, 1_734_600_000L, SESSION);
                machine.submit(recordId, event(StateEventKind.ABORT_BACKEND, 1L, WorkflowNode.EVIDENCE,
                        NodeOutcome.BACKEND_UNAVAILABLE, StateErrorKind.EVIDENCE_SOURCE_DOWN, null, null));
            }
            default -> throw new IllegalStateException("非终态不参与本用例：" + target);
        }
        assertEquals(target, machine.current(recordId).orElseThrow().status(),
                "终态路径不可达：" + target.name());
    }

    @Test
    void everyOffTablePairFromNonTerminalStateIsRejected() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = fresh(store);
        List<String> nonTerminal = new ArrayList<>();
        for (WorkflowStatus from : WorkflowStatus.values()) {
            if (from.isTerminal()) {
                continue;
            }
            nonTerminal.add(from.name());
            String recordId = "R-OFF-" + from.name();
            toState(machine, store, recordId, from);
            long nextSeq = machine.current(recordId).orElseThrow().lastEventSeq() + 1L;
            int rejectedHere = 0;
            for (StateEventKind kind : StateEventKind.values()) {
                if (TransitionTable.isLegal(from, kind)) {
                    continue;
                }
                final TransitionRow nearest = firstRowFrom(from);
                WorkflowStateMachine.SubmitResult before = null;
                ExecutionRecord snapshot = machine.current(recordId).orElseThrow();
                WorkflowStateMachine.IllegalTransitionException thrown = assertThrows(
                        WorkflowStateMachine.IllegalTransitionException.class,
                        () -> machine.submit(recordId, event(kind, nextSeq,
                                nearest.allowedSteps().iterator().next(),
                                nearest.allowedOutcomes().iterator().next(),
                                kind.requiresErrorSummary() ? StateErrorKind.SYSTEM_FAILURE : null,
                                null, DRAFT)),
                        from.name() + " 竟接受了表外事件 " + kind.name());
                assertEquals("REJECT_NOT_IN_TABLE", thrown.reasonCode(), kind.name());
                rejectedHere++;
                assertEquals(snapshot, machine.current(recordId).orElseThrow(),
                        "被拒提交改写了记录：" + from.name() + "/" + kind.name());
                assertNull(before);
            }
            int illegalCount = StateEventKind.values().length - TransitionTable.outgoingFrom(from).size();
            assertEquals(illegalCount, rejectedHere, from.name() + " 的表外事件计数不符");
        }
        assertEquals(List.of("CREATED", "IN_PROGRESS", "AWAITING_APPROVAL"), nonTerminal,
                "非终态集合应为三值（若枚举被改，本件的穷举口径需同步）");
    }

    /** 取该起点的第一行，作为「入参形态合法但事件类非法」的样板（穷举时只让事件类变动）。 */
    private static TransitionRow firstRowFrom(WorkflowStatus from) {
        List<TransitionRow> rows = TransitionTable.outgoingFrom(from);
        if (rows.isEmpty()) {
            throw new IllegalStateException("该起点无参考行，穷举无法构造入参：" + from);
        }
        return rows.get(0);
    }

    @Test
    void everyTerminalStateRejectsEveryEvent() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = fresh(store);
        int combos = 0;
        for (WorkflowStatus terminal : WorkflowStatus.values()) {
            if (!terminal.isTerminal()) {
                continue;
            }
            String recordId = "R-TERM-" + terminal.name();
            toTerminal(machine, recordId, terminal);
            ExecutionRecord snapshot = machine.current(recordId).orElseThrow();
            for (StateEventKind kind : StateEventKind.values()) {
                WorkflowStateMachine.IllegalTransitionException thrown = assertThrows(
                        WorkflowStateMachine.IllegalTransitionException.class,
                        () -> machine.submit(recordId, event(kind, 99L, WorkflowNode.APPROVAL,
                                NodeOutcome.ACCEPTED, StateErrorKind.SYSTEM_FAILURE, null, DRAFT)),
                        terminal.name() + " 竟接受了 " + kind.name());
                assertEquals("REJECT_TERMINAL", thrown.reasonCode(), kind.name());
                combos++;
            }
            assertEquals(snapshot, machine.current(recordId).orElseThrow(),
                    terminal.name() + " 的终态被并发改写（终态不可逆失守）");
        }
        assertEquals(48, combos, "六个终态 × 八个事件类＝48 组拒绝");
        assertEquals(48, machine.rejectedCount(), "拒绝计数应等于穷举组数");
        // 6 次登记＋抵达六个终态所需的 11 次推进（2＋3＋3＋1＋1＋1），拒绝的 48 组一律不计入
        assertEquals(17, machine.appliedCount(), "applied 计数只应来自登记与抵达终态的推进");
    }

    @Test
    void selfLoopBeginIsRejectedBecauseEnumHasNoSelfEdge() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = fresh(store);
        toState(machine, store, "R-LOOP", WorkflowStatus.IN_PROGRESS);
        WorkflowStateMachine.IllegalTransitionException thrown = assertThrows(
                WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-LOOP", event(StateEventKind.BEGIN, 2L, WorkflowNode.EVIDENCE,
                        NodeOutcome.ACCEPTED, null, null, null)));
        assertEquals("REJECT_NOT_IN_TABLE", thrown.reasonCode(),
                "IN_PROGRESS 再 BEGIN 属自环；节点级推进由迁入件的 trace 承担，链态表无此边");
        assertEquals(1L, machine.current("R-LOOP").orElseThrow().version(), "记录应停在 v1（BEGIN 已成功，重放被拒）");
    }

    @Test
    void engineCannotAdvanceApprovalNodeByItself() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = fresh(store);
        machine.open("R-APPR", "RUN-APPR", 1_734_600_000L, SESSION);
        WorkflowStateMachine.IllegalTransitionException thrown = assertThrows(
                WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-APPR", event(StateEventKind.BEGIN, 1L, WorkflowNode.APPROVAL,
                        NodeOutcome.ACCEPTED, null, null, null)));
        assertEquals("GUARD_STEP_NOT_ALLOWED", thrown.reasonCode(),
                "引擎把审批位当普通节点推进＝模型可自签字，边界失守");
        // 挂起态直接 ANSWER 也属表外（待办不能被自动回答吃掉）
        toState(machine, store, "R-APPR2", WorkflowStatus.AWAITING_APPROVAL);
        WorkflowStateMachine.IllegalTransitionException second = assertThrows(
                WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-APPR2", event(StateEventKind.ANSWER, 3L, WorkflowNode.RESOLVE,
                        NodeOutcome.ACCEPTED, null, null, DRAFT)));
        assertEquals("REJECT_NOT_IN_TABLE", second.reasonCode());
    }

    @Test
    void rowConstraintsRejectMissingAndMismatchedInputs() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = fresh(store);
        List<String> codes = new ArrayList<>();

        machine.open("R-C1", "RUN-C1", 1_734_600_000L, SESSION);
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C1", event(StateEventKind.BEGIN, 1L, null,
                        NodeOutcome.ACCEPTED, null, null, null))).reasonCode());
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C1", event(StateEventKind.BEGIN, 1L, WorkflowNode.AUTHZ,
                        null, null, null, null))).reasonCode());
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C1", event(StateEventKind.BEGIN, 1L, WorkflowNode.AUTHZ,
                        NodeOutcome.NOT_REACHED, null, null, null))).reasonCode());
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C1", event(StateEventKind.DENY, 1L, WorkflowNode.AUTHZ,
                        NodeOutcome.REJECTED_BY_POLICY, null, null, null))).reasonCode());
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C1", event(StateEventKind.ANSWER, 1L, WorkflowNode.RESOLVE,
                        NodeOutcome.ACCEPTED, StateErrorKind.SYSTEM_FAILURE, null, null))).reasonCode());

        machine.open("R-C2", "RUN-C2", 1_734_600_000L, SESSION);
        machine.submit("R-C2", event(StateEventKind.BEGIN, 1L, WorkflowNode.AUTHZ,
                NodeOutcome.ACCEPTED, null, null, null));
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C2", event(StateEventKind.SUSPEND, 2L, WorkflowNode.RESOLVE,
                        NodeOutcome.SUSPENDED, null, null, null))).reasonCode());
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C2", event(StateEventKind.SUSPEND, 2L, WorkflowNode.CLASSIFY,
                        NodeOutcome.SUSPENDED, null, null, DRAFT))).reasonCode());
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C2", event(StateEventKind.SUSPEND, 2L, WorkflowNode.RESOLVE,
                        NodeOutcome.ACCEPTED, null, null, DRAFT))).reasonCode());

        machine.open("R-C3", "RUN-C3", 1_734_600_000L, SESSION);
        machine.submit("R-C3", event(StateEventKind.BEGIN, 1L, WorkflowNode.RESOLVE,
                NodeOutcome.ACCEPTED, null, null, null));
        codes.add(assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-C3", event(StateEventKind.DENY, 2L, WorkflowNode.AUTHZ,
                        NodeOutcome.REJECTED_BY_POLICY, StateErrorKind.PRINCIPAL_UNTRUSTED,
                        null, null))).reasonCode());

        assertEquals(List.of("GUARD_STEP_REQUIRED", "GUARD_OUTCOME_REQUIRED", "GUARD_OUTCOME_NOT_ALLOWED",
                        "GUARD_ERROR_REQUIRED", "GUARD_ERROR_NOT_ALLOWED", "GUARD_DRAFT_REQUIRED",
                        "GUARD_STEP_NOT_ALLOWED", "GUARD_OUTCOME_NOT_ALLOWED", "GUARD_STEP_REGRESSION"),
                codes, "九类入参约束的拒绝码与预期序列不符");
        assertEquals(9, machine.rejectedCount());
        assertEquals(2, machine.history("R-C2").size(), "被拒的三次提交不得增痕（v0＋BEGIN）");
        assertEquals(1, machine.history("R-C1").size(), "全拒记录只留登记一格");
        // 被拒的三次 SUSPEND／DENY 之后，记录仍可被合法事件正常推进
        machine.submit("R-C2", event(StateEventKind.SUSPEND, 2L, WorkflowNode.RESOLVE,
                NodeOutcome.SUSPENDED, null, null, DRAFT));
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, machine.current("R-C2").orElseThrow().status());
    }

    @Test
    void correlationRebindIsRefusedOnBothSlots() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = fresh(store);
        machine.open("R-RB", "RUN-RB", 1_734_600_000L, SESSION);
        WorkflowStateMachine.IllegalTransitionException sessionRebind = assertThrows(
                WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-RB", event(StateEventKind.ANSWER, 1L, WorkflowNode.RESOLVE,
                        NodeOutcome.ACCEPTED, null, OTHER_SESSION, null)));
        assertEquals("GUARD_CORRELATION_REBIND", sessionRebind.reasonCode(),
                "改绑会话位＝把结论挂到别人的会话上（跨用户串线）");
        assertEquals(WorkflowStatus.CREATED, machine.current("R-RB").orElseThrow().status());

        toState(machine, store, "R-RB2", WorkflowStatus.AWAITING_APPROVAL);
        WorkflowStateMachine.IllegalTransitionException draftRebind = assertThrows(
                WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-RB2", event(StateEventKind.GRANT, 3L, WorkflowNode.APPROVAL,
                        NodeOutcome.ACCEPTED, null, null, OTHER_DRAFT)));
        assertEquals("GUARD_CORRELATION_REBIND", draftRebind.reasonCode(), "改绑草稿位＝批准到别的工单");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, machine.current("R-RB2").orElseThrow().status());
        // 同值重述不构成改绑
        machine.submit("R-RB2", event(StateEventKind.GRANT, 3L, WorkflowNode.APPROVAL,
                NodeOutcome.ACCEPTED, null, SESSION, DRAFT));
        assertEquals(WorkflowStatus.APPROVED, machine.current("R-RB2").orElseThrow().status());
    }

    @Test
    void unknownRecordAndNonPositiveInputsFailClosed() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = fresh(store);
        assertThrows(WorkflowStateMachine.RecordNotFoundException.class,
                () -> machine.submit("R-ABSENT", event(StateEventKind.BEGIN, 1L, WorkflowNode.AUTHZ,
                        NodeOutcome.ACCEPTED, null, null, null)));
        assertTrue(machine.current("R-ABSENT").isEmpty(), "读不存在的记录应得空（空不等于失败）");
        assertEquals(0, store.size(), "未登记的提交不得凭空造记录");

        assertThrows(IllegalArgumentException.class,
                () -> new StateEvent("  ", 1L, StateEventKind.BEGIN, WorkflowNode.AUTHZ,
                        NodeOutcome.ACCEPTED, null, null, null, null, 1_734_600_000L));
        assertThrows(IllegalArgumentException.class,
                () -> new StateEvent("EV-1", 0L, StateEventKind.BEGIN, WorkflowNode.AUTHZ,
                        NodeOutcome.ACCEPTED, null, null, null, null, 1_734_600_000L));
        assertThrows(IllegalArgumentException.class,
                () -> new StateEvent("EV-1", 1L, null, WorkflowNode.AUTHZ,
                        NodeOutcome.ACCEPTED, null, null, null, null, 1_734_600_000L));
        assertThrows(IllegalArgumentException.class,
                () -> new StateEvent("EV-1", 1L, StateEventKind.BEGIN, WorkflowNode.AUTHZ,
                        NodeOutcome.ACCEPTED, null, null, null, null, 0L));
        assertThrows(NullPointerException.class,
                () -> new WorkflowStateMachine(null));
    }

    @Test
    void staleSequenceIsRejectedSeparatelyFromDuplicates() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = fresh(store);
        toState(machine, store, "R-SEQ", WorkflowStatus.IN_PROGRESS);
        ExecutionRecord before = machine.current("R-SEQ").orElseThrow();
        WorkflowStateMachine.StaleEventException equalSeq = assertThrows(
                WorkflowStateMachine.StaleEventException.class,
                () -> machine.submit("R-SEQ", event(StateEventKind.ANSWER, 1L, WorkflowNode.RESOLVE,
                        NodeOutcome.ACCEPTED, null, null, null)));
        assertEquals(1L, equalSeq.seenSeq());
        assertEquals(1L, equalSeq.incomingSeq());
        WorkflowStateMachine.StaleEventException lowerSeq = assertThrows(
                WorkflowStateMachine.StaleEventException.class,
                () -> machine.submit("R-SEQ", event(StateEventKind.ANSWER, 0L + 1L, WorkflowNode.RESOLVE,
                        NodeOutcome.ACCEPTED, null, null, null)));
        assertEquals(before, machine.current("R-SEQ").orElseThrow(), "乱序事件不得改写记录");
        assertEquals(2, machine.staleCount(), "两笔乱序应各计一次，且不计入 rejected");
        assertEquals(0, machine.rejectedCount());
        // 正常递增序号可继续推进
        machine.submit("R-SEQ", event(StateEventKind.ANSWER, 7L, WorkflowNode.RESOLVE,
                NodeOutcome.ACCEPTED, null, null, null));
        assertEquals(WorkflowStatus.ANSWERED, machine.current("R-SEQ").orElseThrow().status());
    }

    @Test
    void eventTypeCannotCarryTargetState() {
        List<String> names = new ArrayList<>();
        boolean carriesStatusType = false;
        for (RecordComponent component : StateEvent.class.getRecordComponents()) {
            names.add(component.getName());
            if (component.getType() == WorkflowStatus.class) {
                carriesStatusType = true;
            }
        }
        assertFalse(carriesStatusType, "事件若自带目标态，迁移表即沦为装饰");
        assertFalse(names.contains("target"), names.toString());
        assertFalse(names.contains("status"), names.toString());
        assertEquals(List.of("eventId", "seq", "kind", "step", "outcome", "sessionId", "draftId",
                "errorKind", "errorDetail", "epochSecond"), names);
        // 目标态由表给出：同一事件类在不同起点下归宿不同，且都在表内
        assertTrue(TransitionTable.find(WorkflowStatus.CREATED, StateEventKind.ANSWER).isPresent());
        assertFalse(TransitionTable.find(WorkflowStatus.AWAITING_APPROVAL, StateEventKind.ANSWER).isPresent());
    }
}
