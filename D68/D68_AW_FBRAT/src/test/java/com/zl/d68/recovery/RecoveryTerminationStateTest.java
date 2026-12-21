package com.zl.d68.recovery;

import com.zl.d68.common.ResultCode;
import com.zl.d68.mainchain.ChainVerdict;
import com.zl.d68.mainchain.StageOutcome;
import com.zl.d68.resilience.ModelErrorCategory;
import com.zl.d68.statemachine.StateErrorKind;
import com.zl.d68.tool.ToolOutcome;
import com.zl.d68.workflow.NodeOutcome;
import com.zl.d68.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 终止与收口状态单测（T 面）——「可恢复状态／终止状态」这套定义的闭环件。
 *
 * <p>前代 D65 状态机已把「终态优先、挂起态非终态」钉死，本层只是<b>把运行送进</b>那些状态，
 * 因此本类的核心判据是：收口态必须能被前代状态机原样接受（可推进或已闭合），
 * 且报告口径与实际决策一致，不存在「恢复了个寂寞」的第三条路。</p>
 */
@DisplayName("终止与收口状态（T）")
class RecoveryTerminationStateTest {

    @Test
    @DisplayName("T-01 表内每行都有完整收口形状（动作＋状态＋码，无半截结论）")
    void everyRowHasFullTerminationShape() {
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            assertFalse(r.terminalAction().isReplay(), r.key());
            assertTrue(r.terminalAction().terminatesRun(), r.key());
            assertNotNull(r.terminalStatus(), r.key());
            assertNotNull(r.resultCode(), r.key());
        }
    }

    @Test
    @DisplayName("T-02 转人工：落挂起态且可被人工推进，不算终止")
    void suspendHumanIsSuspendable() {
        List<RecoveryPolicy.Row> rows = RecoveryPolicy.rows().stream()
                .filter(r -> r.terminalAction() == RecoveryAction.SUSPEND_HUMAN).toList();
        assertEquals(2, rows.size(), "业务冲突的瞬时与策略拒两行转人工");
        for (RecoveryPolicy.Row r : rows) {
            assertEquals(WorkflowStatus.AWAITING_APPROVAL, r.terminalStatus());
            assertTrue(r.terminalStatus().isAwaitingHuman());
            assertFalse(r.terminalStatus().isTerminal());
            assertTrue(r.terminalAction().needsHuman());
            assertFalse(r.terminalAction().needsUser());
        }
    }

    @Test
    @DisplayName("T-03 澄清用户分两型：补事实算答出，补入参按拒单")
    void clarifyShape() {
        int answered = 0;
        int rejected = 0;
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            if (r.terminalAction() != RecoveryAction.CLARIFY_USER) {
                continue;
            }
            assertTrue(r.terminalAction().needsUser(), r.key());
            assertFalse(r.terminalAction().needsHuman(), r.key());
            if (r.terminalStatus() == WorkflowStatus.ANSWERED) {
                assertEquals(ResultCode.SUCCESS, r.resultCode(), r.key());
                answered++;
            } else {
                assertEquals(WorkflowStatus.ABORTED_INPUT, r.terminalStatus(), r.key());
                assertEquals(ResultCode.PARAM_INVALID, r.resultCode(), r.key());
                rejected++;
            }
        }
        assertEquals(5, answered, "越权空／缺关键词／缺业务事实／缺料／入参形状 中算答出的部分");
        assertEquals(2, rejected, "模型侧与工具侧缺参按非法入参收口");
        long clarifyRows = RecoveryPolicy.rows().stream()
                .filter(r -> r.terminalAction() == RecoveryAction.CLARIFY_USER).count();
        assertEquals(7, clarifyRows);
    }

    @Test
    @DisplayName("T-04 降级回答：仍算答出，不得报后端故障码")
    void degradeKeepsSuccessCode() {
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            if (r.terminalAction() != RecoveryAction.DEGRADE_ANSWER) {
                continue;
            }
            assertEquals(WorkflowStatus.ANSWERED, r.terminalStatus(), r.key());
            assertEquals(ResultCode.SUCCESS, r.resultCode(), r.key());
        }
        long degrade = RecoveryPolicy.rows().stream()
                .filter(r -> r.terminalAction() == RecoveryAction.DEGRADE_ANSWER).count();
        assertEquals(2, degrade, "只有检索为空族的瞬时与永久两行走降级");
    }

    @Test
    @DisplayName("T-05 硬终止只落三种失败终态，绝不落 ANSWERED")
    void hardTerminateStates() {
        Set<WorkflowStatus> seen = EnumSet.noneOf(WorkflowStatus.class);
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            if (r.terminalAction() != RecoveryAction.TERMINATE) {
                continue;
            }
            seen.add(r.terminalStatus());
            assertNotEquals(WorkflowStatus.ANSWERED, r.terminalStatus(), r.key());
            assertTrue(r.terminalStatus().isTerminal(), r.key());
        }
        assertEquals(Set.of(WorkflowStatus.ABORTED_BACKEND, WorkflowStatus.ABORTED_INPUT,
                WorkflowStatus.ACCESS_DENIED), seen);
    }

    @Test
    @DisplayName("T-06 收口态与前代工具出参映射逐一对账")
    void mappedToolOutcomeConsistent() {
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            switch (r.terminalStatus()) {
                case ANSWERED -> assertEquals("SUCCESS", r.terminalStatus().mappedToolOutcome());
                case ACCESS_DENIED -> assertEquals("DENIED", r.terminalStatus().mappedToolOutcome());
                case ABORTED_INPUT -> assertEquals("INVALID_ARGS", r.terminalStatus().mappedToolOutcome());
                case ABORTED_BACKEND -> assertEquals("BACKEND_FAIL", r.terminalStatus().mappedToolOutcome());
                case AWAITING_APPROVAL -> assertNull(r.terminalStatus().mappedToolOutcome());
                default -> fail("收口态越界: " + r.terminalStatus());
            }
        }
    }

    @Test
    @DisplayName("T-07 挂起态可被前代状态机推进")
    void awaitingApprovalIsAdvanceable() {
        Set<WorkflowStatus> next = WorkflowStatus.AWAITING_APPROVAL.nextStates();
        assertEquals(Set.of(WorkflowStatus.APPROVED, WorkflowStatus.REJECTED_BY_APPROVER,
                WorkflowStatus.ABORTED_BACKEND), next);
    }

    @Test
    @DisplayName("T-08 终态无出边：收口后前代不再接受任何事件")
    void terminalStatesAreClosed() {
        for (WorkflowStatus s : WorkflowStatus.values()) {
            if (s.isTerminal()) {
                assertTrue(s.nextStates().isEmpty(), s.name());
            }
        }
    }

    @Test
    @DisplayName("T-09 决策构造期：预算耗尽必须真用尽，否则拒")
    void budgetExhaustedNeedsZeroLeft() {
        FailureSignal s = RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, "NodeOutcome.EMPTY");
        assertThrows(IllegalStateException.class, () -> new RecoveryDecision(s,
                RecoveryAction.DEGRADE_ANSWER, TerminationCause.BUDGET_EXHAUSTED, 1, 2, 1,
                RetryOwnership.RECOVERY_LAYER, WorkflowStatus.ANSWERED, ResultCode.SUCCESS, null, "x", 0));
        assertThrows(IllegalArgumentException.class, () -> new RecoveryDecision(s,
                RecoveryAction.DEGRADE_ANSWER, TerminationCause.BUDGET_EXHAUSTED, 0, 2, 0,
                RetryOwnership.RECOVERY_LAYER, WorkflowStatus.ANSWERED, ResultCode.SUCCESS, null, "x", 0));
        assertThrows(IllegalArgumentException.class, () -> new RecoveryDecision(s,
                RecoveryAction.DEGRADE_ANSWER, TerminationCause.BUDGET_EXHAUSTED, 1, 0, 0,
                RetryOwnership.RECOVERY_LAYER, WorkflowStatus.ANSWERED, ResultCode.SUCCESS, null, "x", 0));
        assertThrows(IllegalArgumentException.class, () -> new RecoveryDecision(s,
                RecoveryAction.DEGRADE_ANSWER, TerminationCause.BUDGET_EXHAUSTED, 1, 2, 0,
                null, WorkflowStatus.ANSWERED, ResultCode.SUCCESS, null, "x", 0));
    }

    @Test
    @DisplayName("T-10 决策构造期：重放不得预落收口态，收口不得缺码")
    void replayAndClosureInvariants() {
        FailureSignal s = RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, "NodeOutcome.EMPTY");
        assertThrows(IllegalStateException.class, () -> new RecoveryDecision(s,
                RecoveryAction.REPLAY_SAME, null, 1, 2, 1, RetryOwnership.RECOVERY_LAYER,
                WorkflowStatus.ANSWERED, null, null, "x", 0));
        assertThrows(IllegalStateException.class, () -> new RecoveryDecision(s,
                RecoveryAction.REPLAY_SAME, null, 1, 2, 1, RetryOwnership.NO_REPLAY,
                null, null, null, "x", 0));
        assertThrows(IllegalStateException.class, () -> new RecoveryDecision(s,
                RecoveryAction.TERMINATE, TerminationCause.REPLAY_FORBIDDEN, 1, 2, 0,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_BACKEND, null, null, "x", 0));
        assertThrows(IllegalStateException.class, () -> new RecoveryDecision(s,
                RecoveryAction.DEGRADE_ANSWER, null, 1, 2, 0, RetryOwnership.RECOVERY_LAYER,
                WorkflowStatus.ANSWERED, ResultCode.SUCCESS, null, "x", 0));
    }

    @Test
    @DisplayName("T-11 reasonCode：账本给出终止码，缺省时回退动作码")
    void reasonCodeFallback() {
        FailureSignal s = RecoveryFixtures.signal(FailureSite.TOOL_QUERY,
                FailureFamily.TOOL_FAILURE, FailureNature.TRANSIENT, 1, "ToolOutcome.BACKEND_FAIL");
        RecoveryDecision fromLedger = RecoveryFixtures.ledger().decide(s);
        assertEquals(TerminationCause.BUDGET_EXHAUSTED.code(), fromLedger.reasonCode());
        assertEquals(fromLedger.cause().code(), fromLedger.reasonCode());
        RecoveryDecision bare = new RecoveryDecision(s, RecoveryAction.TERMINATE,
                TerminationCause.REPLAY_FORBIDDEN, 1, 1, 0, RetryOwnership.NO_REPLAY,
                WorkflowStatus.ABORTED_BACKEND, ResultCode.DATA_SOURCE_UNAVAILABLE, null, "x", 0);
        assertEquals(RecoveryAction.TERMINATE.code(), bare.reasonCode());
        assertNotEquals(bare.cause().code(), bare.reasonCode(), "回退路径与显式路径可区分");
    }

    @Test
    @DisplayName("T-12 每族都有终止路径，且仅两族登记恢复路径")
    void everyFamilyHasClosureAndTwoHaveRecovery() {
        for (FailureFamily family : FailureFamily.values()) {
            boolean anyTerminate = RecoveryPolicy.rows().stream()
                    .filter(r -> r.family() == family)
                    .anyMatch(r -> r.terminalAction().terminatesRun());
            assertTrue(anyTerminate, family + " 缺终止路径");
        }
        Set<FailureFamily> recoverable = new java.util.HashSet<>();
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            if (r.hasReplay()) {
                recoverable.add(r.family());
            }
        }
        assertEquals(Set.of(FailureFamily.RETRIEVAL_EMPTY, FailureFamily.TOOL_FAILURE), recoverable);
        for (FailureFamily family : FailureFamily.values()) {
            assertEquals(recoverable.contains(family), family.isOperationalFailure() && family.isUserRecoverable()
                    || recoverable.contains(family), family.name());
        }
    }

    @Test
    @DisplayName("T-13 四类代表故障跑到底都以收口结束")
    void fourFamiliesAllTerminate() {
        Map<FailureFamily, FailureSignal> reps = new java.util.EnumMap<>(FailureFamily.class);
        reps.put(FailureFamily.RETRIEVAL_EMPTY, FailureClassifier.fromToolOutcome(
                FailureSite.TOOL_QUERY, ToolOutcome.EMPTY, 1));
        reps.put(FailureFamily.TOOL_FAILURE, FailureClassifier.fromToolOutcome(
                FailureSite.TOOL_QUERY, ToolOutcome.BACKEND_FAIL, 1));
        reps.put(FailureFamily.MODEL_TIMEOUT, FailureClassifier.fromStageOutcome(
                FailureSite.ANSWER_GENERATION, StageOutcome.TIMED_OUT, 1));
        reps.put(FailureFamily.BUSINESS_CONFLICT, FailureClassifier.fromStateErrorKind(
                FailureSite.HUMAN_APPROVAL, StateErrorKind.APPROVAL_CONFLICT, 1));
        reps.put(FailureFamily.PRINCIPAL_DENIED, FailureClassifier.fromToolOutcome(
                FailureSite.TOOL_QUERY, ToolOutcome.DENIED, 1));
        reps.put(FailureFamily.INPUT_INSUFFICIENT, FailureClassifier.fromToolOutcome(
                FailureSite.TOOL_QUERY, ToolOutcome.INVALID_ARGS, 1));
        assertEquals(6, reps.size());
        for (Map.Entry<FailureFamily, FailureSignal> e : reps.entrySet()) {
            RecoveryRunReport report = RecoveryRunner.withContractBudget(RecoveryFixtures.ticker())
                    .run(FailureScript.of("T13-" + e.getKey().name(), "各族代表故障", e.getValue()));
            assertTrue(report.terminated(), e.getKey() + " 未收口: " + report.brief());
            assertNotNull(report.finalDecision().terminalStatus());
            assertNotNull(report.finalDecision().resultCode());
            assertEquals(report.terminalStatus(), report.finalDecision().terminalStatus().name());
            assertEquals(report.terminalCode(), report.finalDecision().resultCode().name());
        }
    }

    @Test
    @DisplayName("T-14 唯一未收口剧本＝首次重放即停（exhausted 位如实）")
    void replayOnlyRunIsNotTerminated() {
        RecoveryRunReport report = RecoveryRunner.withContractBudget(RecoveryFixtures.ticker())
                .run(FailureScript.of("T14", "只发一次瞬时检索空", FailureClassifier.fromNodeOutcome(
                        FailureSite.EVIDENCE_RETRIEVAL, NodeOutcome.EMPTY, 1)));
        assertEquals(1, report.steps());
        assertFalse(report.terminated());
        assertTrue(report.exhausted(), "剧本跑完仍无终止决策才算耗尽");
        assertTrue(report.finalDecision().action().isReplay());
        assertEquals("-", report.terminalAction());
    }

    @Test
    @DisplayName("T-15 写位收口不产重放：重复建单在此被结构性挡住")
    void writeSitesCannotLoop() {
        for (FailureSite site : List.of(FailureSite.DRAFT_WRITE, FailureSite.HUMAN_APPROVAL)) {
            RecoveryRunReport report = RecoveryRunner.withContractBudget(RecoveryFixtures.ticker())
                    .run(RecoveryFixtures.repeated(site, FailureFamily.TOOL_FAILURE,
                            FailureNature.TRANSIENT, "ToolOutcome.BACKEND_FAIL", 8));
            assertEquals(1, report.steps(), site.name());
            assertEquals(0, report.replayCount());
            assertEquals(site, report.finalDecision().signal().site());
            assertFalse(site.allowsBlindReplay());
            assertEquals(RecoveryFixtures.ledger().budgetOf(site), report.finalDecision().attemptBudget());
        }
    }
}