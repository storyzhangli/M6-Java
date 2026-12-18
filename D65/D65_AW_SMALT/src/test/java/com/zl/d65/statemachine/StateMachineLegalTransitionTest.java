package com.zl.d65.statemachine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zl.d65.workflow.NodeOutcome;
import com.zl.d65.workflow.WorkflowNode;
import com.zl.d65.workflow.WorkflowStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T2／合法迁移用例：迁移表的 14 条边<b>逐条真跑</b>，并核对推进后的记录形态。
 *
 * <p>覆盖口径：每条边一组断言（起点态由真实前置事件抵达，不用反射或手工构造绕道），
 * 因此这里通过＝「表内合法边在引擎里确实可走」，而不是「枚举允许」。</p>
 *
 * <p><b>步骤位语义</b>（本代明确定义，非实现巧合）：{@code currentStep} 记的是
 * <b>最后一次改变链态的节点</b>，不是「当前正在执行到第几节点」。节点级的逐点推进由迁入件
 * {@code WorkflowRun#trace()} 承担，链态记录刻意<b>不含</b> {@code IN_PROGRESS -> IN_PROGRESS}
 * 自环事件——自环不属 {@code nextStates()}，加了就等于另立一套与枚举分家的表。</p>
 */
class StateMachineLegalTransitionTest {

    private static final String DRAFT = "DR-D65-0001";
    private static final String SESSION = "SE-D65-0001";

    private static StateErrorKind errorFor(WorkflowStatus target) {
        return switch (target) {
            case ACCESS_DENIED -> StateErrorKind.PRINCIPAL_UNTRUSTED;
            case ABORTED_INPUT -> StateErrorKind.INPUT_INSUFFICIENT;
            case ABORTED_BACKEND -> StateErrorKind.EVIDENCE_SOURCE_DOWN;
            default -> null;
        };
    }

    /** 按行生成合法事件（步／果取行允许集首位；仅在行要求时带失败类别与草稿位）。 */
    private static StateEvent legalEvent(TransitionRow row, long seq, String idSuffix) {
        WorkflowNode step = row.allowedSteps().iterator().next();
        NodeOutcome outcome = row.allowedOutcomes().iterator().next();
        StateErrorKind errorKind = row.requiresError() ? errorFor(row.to()) : null;
        String draft = row.requiresDraft() ? DRAFT : null;
        return new StateEvent("EV-" + row.from().name() + "-" + row.kind().name() + "-" + idSuffix,
                seq, row.kind(), step, outcome, null, draft, errorKind,
                errorKind == null ? null : "证据源不可用：连接被拒绝（示例描述）", 1_734_500_000L + seq);
    }

    /** 把记录推到指定链态（只走表内边；抵达不了即抛，用例随即失败而非静默跳过）。 */
    private static ExecutionRecord reach(WorkflowStateMachine machine, String recordId,
                                         WorkflowStatus target) {
        machine.open(recordId, "RUN-" + recordId, 1_734_500_000L, SESSION);
        if (target == WorkflowStatus.CREATED) {
            return machine.current(recordId).orElseThrow();
        }
        machine.submit(recordId, new StateEvent("EV-BEGIN-" + recordId, 1L, StateEventKind.BEGIN,
                WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null, null, null, 1_734_500_001L));
        if (target == WorkflowStatus.IN_PROGRESS) {
            return machine.current(recordId).orElseThrow();
        }
        if (target == WorkflowStatus.AWAITING_APPROVAL) {
            return machine.submit(recordId, new StateEvent("EV-SUSPEND-" + recordId, 2L,
                    StateEventKind.SUSPEND, WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED,
                    null, DRAFT, null, null, 1_734_500_002L)).record();
        }
        throw new IllegalStateException("无法经表内边抵达：" + target);
    }

    @Test
    void allFourteenEdgesAreExecutableAndLandOnTheirTarget() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        int executed = 0;
        for (TransitionRow row : TransitionTable.rows()) {
            String recordId = "R-EDGE-" + (++executed);
            ExecutionRecord base = reach(machine, recordId, row.from());
            long nextSeq = base.lastEventSeq() + 1L;
            WorkflowStateMachine.SubmitResult result =
                    machine.submit(recordId, legalEvent(row, nextSeq, String.valueOf(executed)));
            assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, result.outcome(), row.toString());
            assertEquals(row.to(), result.record().status(), "落点与表不符：" + row);
            assertEquals(base.version() + 1L, result.record().version(), "版本未 +1：" + row);
            assertEquals(row.kind().name(), result.note(), row.toString());
            assertEquals("EV-" + row.from().name() + "-" + row.kind().name() + "-" + executed,
                    result.record().lastEventId(), "事件标识未落记录（重复判定与审计回溯会失去锚点）：" + row);
            if (row.requiresError()) {
                assertNotNull(result.record().errorSummary(), "失败类行未落摘要：" + row);
                assertEquals(errorFor(row.to()), result.record().errorSummary().kind(), row.toString());
            }
            if (row.requiresDraft()) {
                assertEquals(DRAFT, result.record().ticketDraftId(), "草稿关联位未落：" + row);
            }
        }
        assertEquals(TransitionTable.EDGE_COUNT, executed, "实际执行的边数与表行数不符");
        assertEquals(TransitionTable.EDGE_COUNT, store.size(), "每条边各自一条记录");
    }

    @Test
    void lowRiskHappyPathProducesAnsweredRecordWithFullShape() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open("R-LOW", "RUN-LOW", 1_734_500_000L, SESSION);
        ExecutionRecord created = machine.current("R-LOW").orElseThrow();
        assertEquals(WorkflowStatus.CREATED, created.status());
        assertEquals(0L, created.version());
        assertEquals(SESSION, created.sessionId());
        assertNull(created.currentStep(), "刚登记的记录不得已有步骤位");
        assertNull(created.lastEventId(), "版本 0 不得带事件标识");

        machine.submit("R-LOW", new StateEvent("EV-LOW-1", 1L, StateEventKind.BEGIN,
                WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null, null, null, 1_734_500_001L));
        WorkflowStateMachine.SubmitResult answered = machine.submit("R-LOW",
                new StateEvent("EV-LOW-2", 2L, StateEventKind.ANSWER,
                        WorkflowNode.RESOLVE, NodeOutcome.ACCEPTED, null, null, null, null,
                        1_734_500_002L));

        ExecutionRecord record = answered.record();
        assertEquals(WorkflowStatus.ANSWERED, record.status());
        assertEquals(2L, record.version(), "两次推进应到 v2");
        assertEquals(WorkflowNode.RESOLVE, record.currentStep(), "步骤位应记「改变链态的那个节点」");
        assertEquals(NodeOutcome.ACCEPTED, record.lastOutcome());
        assertEquals(SESSION, record.sessionId(), "会话位应贯穿全链");
        assertNull(record.ticketDraftId(), "低风险分支不应出现工单位");
        assertNull(record.errorSummary(), "成功链不应有错误摘要");
        assertTrue(record.isTerminal());
        assertEquals(2L, record.lastEventSeq());
        assertEquals("EV-LOW-2", record.lastEventId());
        assertEquals(3, machine.appliedCount(), "1 次登记＋2 次推进");
        List<ExecutionRecord> trace = machine.history("R-LOW");
        assertEquals(3, trace.size(), "留痕三格：v0／v1／v2");
        assertEquals(List.of(0L, 1L, 2L),
                List.of(trace.get(0).version(), trace.get(1).version(), trace.get(2).version()));
        assertEquals(List.of(WorkflowStatus.CREATED, WorkflowStatus.IN_PROGRESS, WorkflowStatus.ANSWERED),
                List.of(trace.get(0).status(), trace.get(1).status(), trace.get(2).status()));
        assertEquals(0, machine.rejectedCount());
        assertEquals(1, store.size());
    }

    @Test
    void highRiskPathSuspendsThenApprovesKeepingDraftCorrelation() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        ExecutionRecord awaiting = reach(machine, "R-HIGH-A", WorkflowStatus.AWAITING_APPROVAL);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, awaiting.status());
        assertFalse(awaiting.isTerminal(), "挂起态不是终态，否则待办会变死单");
        assertTrue(awaiting.awaitingHuman());
        assertEquals(DRAFT, awaiting.ticketDraftId());
        assertNull(awaiting.errorSummary(), "I-5：挂起态不得带失败摘要");
        assertEquals(2L, awaiting.version());

        machine.submit("R-HIGH-A", new StateEvent("EV-H-GRANT", 3L, StateEventKind.GRANT,
                WorkflowNode.APPROVAL, NodeOutcome.ACCEPTED, null, DRAFT, null, null, 1_734_500_010L));
        ExecutionRecord approved = machine.current("R-HIGH-A").orElseThrow();
        assertEquals(WorkflowStatus.APPROVED, approved.status());
        assertEquals(WorkflowNode.APPROVAL, approved.currentStep());
        assertEquals(DRAFT, approved.ticketDraftId(), "批准后草稿关联位必须保留（审计回溯入口）");
        assertEquals(3L, approved.version());
        assertTrue(approved.isTerminal());
        assertEquals("SUCCESS", approved.status().mappedToolOutcome(), "链态到工具层的单向映射应可读回");
        assertEquals(3, store.casSuccessCount(), "登记不计入 CAS：BEGIN／SUSPEND／GRANT 三次条件写");
        assertEquals(0, store.casConflictCount(), "单线程不应出现版本冲突");
    }

    @Test
    void refusePathLandsOnRejectedByApproverWithoutErrorSummary() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        reach(machine, "R-REFUSE", WorkflowStatus.AWAITING_APPROVAL);
        machine.submit("R-REFUSE", new StateEvent("EV-R-REFUSE", 3L, StateEventKind.REFUSE,
                WorkflowNode.APPROVAL, NodeOutcome.REJECTED_BY_POLICY, null, DRAFT, null, null,
                1_734_500_020L));
        ExecutionRecord record = machine.current("R-REFUSE").orElseThrow();
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, record.status());
        assertNull(record.errorSummary(), "人工驳回属业务结论，不落故障摘要");
        assertEquals("DENIED", record.status().mappedToolOutcome());
        // 同一记录再投拒绝：终态不可逆
        assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("R-REFUSE", new StateEvent("EV-R-REFUSE-2", 4L, StateEventKind.REFUSE,
                        WorkflowNode.APPROVAL, NodeOutcome.REJECTED_BY_POLICY, null, DRAFT, null, null,
                        1_734_500_021L)));
        assertEquals(3L, record.version(), "被拒提交不得改版本");
    }

    @Test
    void denyAtChainHeadKeepsFailureCategoryVisible() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open("R-DENY", "RUN-DENY", 1_734_500_000L, null);
        WorkflowStateMachine.SubmitResult denied = machine.submit("R-DENY",
                new StateEvent("EV-D-DENY", 1L, StateEventKind.DENY, WorkflowNode.AUTHZ,
                        NodeOutcome.REJECTED_BY_POLICY, SESSION, null,
                        StateErrorKind.SCOPE_NOT_DERIVED, "可见域与主体不同主", 1_734_500_030L));
        ExecutionRecord record = denied.record();
        assertEquals(WorkflowStatus.ACCESS_DENIED, record.status());
        assertEquals(1L, record.version(), "链首即拒也应记账（版本 1，非未登记）");
        assertNotNull(record.errorSummary());
        assertEquals(StateErrorKind.SCOPE_NOT_DERIVED, record.errorSummary().kind());
        assertFalse(record.errorSummary().redacted(), "短句不应被误脱敏");
        assertEquals(SESSION, record.sessionId(), "拒绝路径同样要保留会话关联位以供追溯");
        assertEquals(WorkflowStatus.ACCESS_DENIED, machine.current("R-DENY").orElseThrow().status());
    }

    @Test
    void versionChainIsStrictlyMonotonicAcrossEveryEvent() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open("R-VER", "RUN-VER", 1_734_500_000L, SESSION);
        machine.submit("R-VER", new StateEvent("EV-V-1", 1L, StateEventKind.BEGIN,
                WorkflowNode.RISK, NodeOutcome.ACCEPTED, null, null, null, null, 1_734_500_100L));
        machine.submit("R-VER", new StateEvent("EV-V-2", 2L, StateEventKind.SUSPEND,
                WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED, null, DRAFT, null, null, 1_734_500_101L));
        machine.submit("R-VER", new StateEvent("EV-V-3", 3L, StateEventKind.ABORT_BACKEND,
                WorkflowNode.APPROVAL, NodeOutcome.BACKEND_UNAVAILABLE, null, null,
                StateErrorKind.APPROVAL_AUDIT_FAILED, "审计写入失败", 1_734_500_102L));
        ExecutionRecord last = machine.current("R-VER").orElseThrow();
        assertEquals(3L, last.version());
        assertEquals(WorkflowStatus.ABORTED_BACKEND, last.status());
        assertEquals(2, last.boundCorrelationCount(), "会话位＋草稿位都应绑定");
        assertEquals("BACKEND_FAIL", last.status().mappedToolOutcome());
        List<String> dump = store.describeAll();
        assertEquals(1, dump.size());
        assertTrue(dump.get(0).contains("v3"), "describeAll 应显示最新版本：" + dump.get(0));
    }

    @Test
    void vocabularySizesMatchMigratedEnums() {
        assertEquals(9, WorkflowStateMachine.statusVocabularySize(), "链态词表应仍为迁入的 9 值");
        assertEquals(6, WorkflowStateMachine.nodeVocabularySize(), "节点词表应仍为迁入的 6 值");
        assertEquals(8, WorkflowStateMachine.outcomeVocabularySize(), "节点结果词表应仍为迁入的 8 值");
        assertEquals(8, WorkflowStateMachine.eventVocabularySize(), "本代事件类应为 8 值");
        assertEquals(11, WorkflowStateMachine.errorKindVocabularySize(), "失败类别应读回既有 11 个 ResultCode");
        assertEquals(23, ExecutionRecord.vocabularySize(), "状态词表合计 9＋6＋8＝23（导出口径位）");
    }

    @Test
    void recordConstructorRejectsEveryInconsistentShape() {
        // I-1：有版本无事件标识
        assertThrows(IllegalArgumentException.class, () -> new ExecutionRecord("R", "RUN",
                WorkflowStatus.IN_PROGRESS, WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null,
                1L, null, 1L, null, 1_734_500_000L));
        // I-1：版本 0 却带事件标识
        assertThrows(IllegalArgumentException.class, () -> new ExecutionRecord("R", "RUN",
                WorkflowStatus.CREATED, null, null, null, null, 0L, "EV-X", 0L, null, 1_734_500_000L));
        // I-2：CREATED 却带步骤位
        assertThrows(IllegalArgumentException.class, () -> new ExecutionRecord("R", "RUN",
                WorkflowStatus.CREATED, WorkflowNode.AUTHZ, null, null, null, 0L, null, 0L, null,
                1_734_500_000L));
        // I-3：失败终态缺摘要
        assertThrows(IllegalArgumentException.class, () -> new ExecutionRecord("R", "RUN",
                WorkflowStatus.ABORTED_INPUT, WorkflowNode.RESOLVE, NodeOutcome.INPUT_REJECTED,
                null, null, 1L, "EV-X", 1L, null, 1_734_500_000L));
        // I-4：挂起态缺草稿关联位
        assertThrows(IllegalArgumentException.class, () -> new ExecutionRecord("R", "RUN",
                WorkflowStatus.AWAITING_APPROVAL, WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED,
                null, null, 2L, "EV-X", 2L, null, 1_734_500_000L));
        // I-5：挂起态带失败摘要
        assertThrows(IllegalArgumentException.class, () -> new ExecutionRecord("R", "RUN",
                WorkflowStatus.AWAITING_APPROVAL, WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED,
                null, DRAFT, 2L, "EV-X", 2L,
                ErrorSummary.of(StateErrorKind.SYSTEM_FAILURE, "不该出现"), 1_734_500_000L));
        // 关联位形态：空白串／超长／含换行一律拒（防把正文塞进标识位）
        assertThrows(IllegalArgumentException.class,
                () -> ExecutionRecord.open("R", "RUN", 1_734_500_000L, "   "));
        assertThrows(IllegalArgumentException.class, () -> ExecutionRecord.open("R", "RUN",
                1_734_500_000L, "S".repeat(ExecutionRecord.MAX_CORRELATION_LENGTH + 1)));
        assertThrows(IllegalArgumentException.class,
                () -> ExecutionRecord.open("R", "RUN", 1_734_500_000L, "S1\nS2"));
        // 合法形态：失败终态带摘要可手工构造（记录是值对象，不要求一定由引擎产生）
        ExecutionRecord manual = new ExecutionRecord("R-M", "RUN-M", WorkflowStatus.ABORTED_BACKEND,
                WorkflowNode.EVIDENCE, NodeOutcome.BACKEND_UNAVAILABLE, SESSION, null, 2L, "EV-M", 2L,
                ErrorSummary.of(StateErrorKind.EVIDENCE_SOURCE_DOWN, "检索库超时"), 1_734_500_000L);
        assertEquals(WorkflowStatus.ABORTED_BACKEND, manual.status());
        assertEquals(1, manual.boundCorrelationCount());
        assertFalse(manual.awaitingHuman());
    }
}
