package com.zl.d65.statemachine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zl.d65.workflow.NodeOutcome;
import com.zl.d65.workflow.WorkflowNode;
import com.zl.d65.workflow.WorkflowStatus;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * T4／重复事件幂等用例（需求「重复事件」）。
 *
 * <p>幂等的正确形态是<b>无副作用地返回既有结果</b>，不是「抛异常」也不是「再推一次」：
 * 前者会让调用方把网络重试当业务失败，后者会造出第二个终态（审批面最忌这个）。
 * 本件同时锁住计数口径——{@code duplicate} 不计入 {@code applied}，
 * 否则跨代统计时「推进了多少次」会被重放虚增。</p>
 */
class DuplicateEventIdempotencyTest {

    private static final String SESSION = "SE-D65-D1";
    private static final String DRAFT = "DR-D65-D1";

    private static StateEvent suspend(long seq, String eventId) {
        return new StateEvent(eventId, seq, StateEventKind.SUSPEND, WorkflowNode.RESOLVE,
                NodeOutcome.SUSPENDED, null, DRAFT, null, null, 1_734_700_000L + seq);
    }

    private static StateEvent begin(long seq, String eventId) {
        return new StateEvent(eventId, seq, StateEventKind.BEGIN, WorkflowNode.AUTHZ,
                NodeOutcome.ACCEPTED, null, null, null, null, 1_734_700_000L + seq);
    }

    private static WorkflowStateMachine seeded(InMemoryStateMachineStore store, String recordId) {
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open(recordId, "RUN-" + recordId, 1_734_700_000L, SESSION);
        machine.submit(recordId, begin(1L, "EV-D-BEGIN"));
        machine.submit(recordId, suspend(2L, "EV-D-SUSPEND"));
        return machine;
    }

    @Test
    void replayOfAppliedEventReturnsSameRecordWithoutSideEffects() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = seeded(store, "R-IDEM");
        ExecutionRecord before = machine.current("R-IDEM").orElseThrow();
        int casBefore = store.casSuccessCount();
        List<ExecutionRecord> traceBefore = machine.history("R-IDEM");
        assertEquals(3, traceBefore.size(), "留痕应自 v0 起算：登记＋两次生效推进");
        assertEquals(0L, traceBefore.get(0).version());
        assertEquals(2L, traceBefore.get(2).version());

        WorkflowStateMachine.SubmitResult replay = machine.submit("R-IDEM", suspend(2L, "EV-D-SUSPEND"));

        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, replay.outcome());
        assertEquals("DUPLICATE_EVENT", replay.note());
        assertSame(before, replay.record(), "重放应返回既有记录本身（同一版本快照）");
        assertEquals(2L, replay.record().version(), "重放不得抬版本");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, replay.record().status());
        assertEquals(casBefore, store.casSuccessCount(), "重放不得产生条件写");
        assertEquals(traceBefore, machine.history("R-IDEM"), "重放不得增痕（否则历史会被重试伪造）");
        assertEquals(1, machine.duplicateCount(), "重放计 duplicate，不计 applied");
        assertEquals(3, machine.appliedCount(), "登记＋两次推进，重放不计入");
        assertEquals(0, machine.rejectedCount(), "重放属正常语义，不得计为拒绝");
    }

    @Test
    void replayAcrossTerminalStateKeepsSingleFinalState() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = seeded(store, "R-IDEM2");
        machine.submit("R-IDEM2", new StateEvent("EV-D-GRANT", 3L, StateEventKind.GRANT,
                WorkflowNode.APPROVAL, NodeOutcome.ACCEPTED, null, DRAFT, null, null, 1_734_700_003L));
        ExecutionRecord approved = machine.current("R-IDEM2").orElseThrow();
        assertEquals(WorkflowStatus.APPROVED, approved.status());

        // 已生效的挂起事件在终态后被重放：判序 1 优先，返回终态拒绝而非幂等吞掉
        WorkflowStateMachine.IllegalTransitionException terminal = assertThrows(
                WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-IDEM2", suspend(2L, "EV-D-SUSPEND")));
        assertEquals("REJECT_TERMINAL", terminal.reasonCode(),
                "终态优先于去重：否则「已批准」与「仍挂起」两种解释会并存");
        // 已生效的裁决事件重放同样按终态拒（不会二次批准）
        WorkflowStateMachine.IllegalTransitionException again = assertThrows(
                WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-IDEM2", new StateEvent("EV-D-GRANT", 3L, StateEventKind.GRANT,
                        WorkflowNode.APPROVAL, NodeOutcome.ACCEPTED, null, DRAFT, null, null,
                        1_734_700_004L)));
        assertEquals("REJECT_TERMINAL", again.reasonCode());
        assertEquals(3L, machine.current("R-IDEM2").orElseThrow().version(), "版本仍为 v3（单次生效）");
        assertEquals(approved.status(), machine.current("R-IDEM2").orElseThrow().status());
    }

    @Test
    void duplicateRegistrationReturnsExistingRecord() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        WorkflowStateMachine.SubmitResult first = machine.open("R-OPEN", "RUN-OPEN", 1_734_700_000L, SESSION);
        WorkflowStateMachine.SubmitResult second = machine.open("R-OPEN", "RUN-OPEN-OTHER",
                1_734_700_099L, "SE-OTHER");
        assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, first.outcome());
        assertEquals("REGISTERED", first.note());
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, second.outcome());
        assertEquals("ALREADY_REGISTERED", second.note());
        assertEquals(1, store.size(), "重复登记不得增记录");
        ExecutionRecord kept = machine.current("R-OPEN").orElseThrow();
        assertEquals("RUN-OPEN", kept.runId(), "重登不得改 runId");
        assertEquals(SESSION, kept.sessionId(), "重登不得改绑会话位");
        assertEquals(1, machine.appliedCount());
        assertEquals(1, machine.duplicateCount());
    }

    @Test
    void dedupeWindowIsPerRecordNotGlobal() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machineA = new WorkflowStateMachine(store);
        machineA.open("R-A", "RUN-A", 1_734_700_000L, "SE-A");
        machineA.open("R-B", "RUN-B", 1_734_700_000L, "SE-B");
        // 同一事件标识投到两条记录：各自生效一次，第二次才判重
        StateEvent shared = begin(1L, "EV-SHARED");
        assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, machineA.submit("R-A", shared).outcome());
        assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, machineA.submit("R-B", shared).outcome());
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, machineA.submit("R-A", shared).outcome());
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, machineA.submit("R-B", shared).outcome());
        assertEquals(2, machineA.duplicateCount());
        assertEquals("SE-A", machineA.current("R-A").orElseThrow().sessionId(),
                "跨记录共用标识不得导致关联位互串（去重窗口按记录隔离）");
        assertEquals("SE-B", machineA.current("R-B").orElseThrow().sessionId());
    }

    @Test
    void windowEvictionFallsBackToSequenceGuard() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        ExecutionRecord base = ExecutionRecord.open("R-WIN", "RUN-WIN", 1_734_700_000L, SESSION);
        assertTrue(store.register(base));
        ExecutionRecord cursor = base;
        String oldestId = "EV-WIN-1";
        int total = InMemoryStateMachineStore.MAX_EVENT_WINDOW + 10;
        for (int i = 1; i <= total; i++) {
            String eventId = "EV-WIN-" + i;
            if (i == 1) {
                oldestId = eventId;
            }
            ExecutionRecord next = new ExecutionRecord("R-WIN", "RUN-WIN", WorkflowStatus.IN_PROGRESS,
                    WorkflowNode.EVIDENCE, NodeOutcome.EMPTY, SESSION, null, cursor.version() + 1L,
                    eventId, i, null, 1_734_700_000L + i);
            assertTrue(store.compareAndSwap(cursor, next, eventId), "第 " + i + " 次条件写应成功");
            cursor = next;
        }
        assertTrue(store.isEventApplied("R-WIN", "EV-WIN-" + total), "最新事件标识必须仍在窗口内");
        assertFalse(store.isEventApplied("R-WIN", oldestId),
                "超窗的旧标识不再判重——重放该层由 seq 单调位拦下（见 T4 的乱序用例）");
        assertEquals(InMemoryStateMachineStore.MAX_EVENT_WINDOW, total - 10, "窗口常量核对");
        assertEquals(total, cursor.version(), "窗口填充不应影响版本连续性");
    }

    @Test
    void storeReadAndDedupeTreatAbsentAsEmptyNotFailure() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        Optional<ExecutionRecord> absent = store.find("R-NONE");
        assertTrue(absent.isEmpty(), "读不到应得空，而非异常（空不等于失败）");
        assertFalse(store.find(null).isPresent());
        assertFalse(store.isEventApplied("R-NONE", "EV-X"));
        assertFalse(store.isEventApplied(null, "EV-X"));
        assertFalse(store.isEventApplied("R-NONE", null));
        assertFalse(store.isEventApplied("R-NONE", "   "));
        assertEquals(0, store.size());
        assertTrue(store.describeAll().isEmpty());
    }

    @Test
    void storeContractRejectsMisuse() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        ExecutionRecord base = ExecutionRecord.open("R-MIS", "RUN-MIS", 1_734_700_000L, null);
        assertTrue(store.register(base));
        assertFalse(store.register(base), "重复登记返回 false（由引擎转成幂等）");
        assertThrows(NullPointerException.class, () -> store.register(null), "空记录由 requireNonNull 拦下");
        assertThrows(IllegalArgumentException.class, () -> store.register(
                new ExecutionRecord("R-MIS2", "RUN-MIS2", WorkflowStatus.IN_PROGRESS,
                        WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null, 3L, "EV-3", 3L, null,
                        1_734_700_000L)));

        ExecutionRecord advanced = new ExecutionRecord("R-MIS", "RUN-MIS", WorkflowStatus.IN_PROGRESS,
                WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null, 1L, "EV-M-1", 1L, null,
                1_734_700_001L);
        assertThrows(IllegalArgumentException.class,
                () -> store.compareAndSwap(base, new ExecutionRecord("OTHER", "RUN-MIS",
                        WorkflowStatus.IN_PROGRESS, WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null,
                        1L, "EV-M-1", 1L, null, 1_734_700_001L), "EV-M-1"), "CAS 两侧 recordId 必须一致");
        assertThrows(IllegalArgumentException.class,
                () -> store.compareAndSwap(base, new ExecutionRecord("R-MIS", "RUN-MIS",
                        WorkflowStatus.IN_PROGRESS, WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null,
                        5L, "EV-M-5", 5L, null, 1_734_700_005L), "EV-M-5"), "CAS 版本必须恰为 +1");
        assertFalse(store.compareAndSwap(advanced, new ExecutionRecord("R-MIS", "RUN-MIS",
                WorkflowStatus.IN_PROGRESS, WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null,
                2L, "EV-M-2", 2L, null, 1_734_700_002L), "EV-M-2"),
                "以陈旧基准提交应被拒（版本 0 才是当前值）");
        assertTrue(store.compareAndSwap(base, advanced, "EV-M-1"));
        assertEquals(1, store.casSuccessCount());
        assertEquals(1, store.casConflictCount());
        assertThrows(NullPointerException.class, () -> store.compareAndSwap(null, advanced, "EV"));
    }
}
