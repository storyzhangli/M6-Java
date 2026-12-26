package com.zl.d73.recovery;

import com.zl.d73.recovery.RecoveryFixtures;
import com.zl.d73.workflow.NodeContract;
import com.zl.d73.workflow.NodeContracts;
import com.zl.d73.workflow.WorkflowNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 预算取数与账本记账单测（B 面）。
 *
 * <p>钉两件事：预算只能来自前代契约（本层无权自行放宽），以及账本把「已用几次」记成
 * 单调不回退的下界而非精确计数（{@code attempt} 缺号或倒退时仍安全）。</p>
 */
@DisplayName("恢复预算与账本（B）")
class RecoveryBudgetLedgerTest {

    /** 契约位＝预算出处写在 NodeContracts 的位；其余三位来自主链 StageContract。 */
    private static boolean fromNode(Map<FailureSite, RecoveryBudget> m, FailureSite site) {
        return m.get(site).source().startsWith("NodeContracts.");
    }

    @Test
    @DisplayName("B-01 位覆盖完整：每个失败位都有预算行，无多余位")
    void budgetCoversEverySite() {
        Map<FailureSite, RecoveryBudget> m = RecoveryLedger.contractBudgets();
        for (FailureSite site : FailureSite.values()) {
            assertNotNull(m.get(site), "缺预算位: " + site);
        }
        assertEquals(FailureSite.values().length, m.size());
        assertThrows(UnsupportedOperationException.class, () -> m.remove(FailureSite.TOOL_QUERY));
    }

    @Test
    @DisplayName("B-02 契约位预算逐位等于前代 NodeContract.maxAttempts 且出处可回溯")
    void nodeSiteBudgetsComeFromContract() {
        Map<FailureSite, RecoveryBudget> m = RecoveryLedger.contractBudgets();
        Map<FailureSite, WorkflowNode> map = new EnumMap<>(FailureSite.class);
        map.put(FailureSite.EVIDENCE_RETRIEVAL, WorkflowNode.EVIDENCE);
        map.put(FailureSite.CLASSIFICATION, WorkflowNode.CLASSIFY);
        map.put(FailureSite.DRAFT_WRITE, WorkflowNode.RESOLVE);
        map.put(FailureSite.HUMAN_APPROVAL, WorkflowNode.APPROVAL);
        for (Map.Entry<FailureSite, WorkflowNode> e : map.entrySet()) {
            NodeContract contract = NodeContracts.of(e.getValue());
            RecoveryBudget b = m.get(e.getKey());
            assertTrue(fromNode(m, e.getKey()), "出处未指向 NodeContracts: " + e.getKey());
            assertEquals(contract.maxAttempts(), b.maxAttempts(), "预算必须等于契约值: " + e.getKey());
            assertEquals("NodeContracts." + e.getValue().name() + ".maxAttempts", b.source());
            assertEquals(contract.repeatPolicy().hasWriteEffect(), e.getKey().hasWriteEffect(),
                    "写副作用轴必须与前代契约同源: " + e.getKey());
        }
        assertEquals(4, map.size(), "契约位应恰为 4 个");
        assertEquals(3, List.of(FailureSite.values()).stream().filter(s -> !fromNode(m, s)).count());
    }

    @Test
    @DisplayName("B-03 证据位是唯一预算大于 1 的位，主链三位恒为 1")
    void onlyEvidenceSiteHasExtraAttempt() {
        Map<FailureSite, RecoveryBudget> m = RecoveryLedger.contractBudgets();
        assertEquals(2, m.get(FailureSite.EVIDENCE_RETRIEVAL).maxAttempts(),
                "NodeContracts.EVIDENCE 的 2 次此前从未被消费，本层是它第一次真的起作用");
        for (FailureSite site : FailureSite.values()) {
            if (fromNode(m, site)) {
                assertEquals(site == FailureSite.EVIDENCE_RETRIEVAL ? 2 : 1, m.get(site).maxAttempts());
            } else {
                assertEquals(1, m.get(site).maxAttempts(), "主链位不得声明多次尝试: " + site);
                assertTrue(m.get(site).source().contains("恒 1"), "出处须写明恒 1: " + site);
            }
        }
    }

    @Test
    @DisplayName("B-04 位与节点的写副作用轴不一致即抛（防把写位当读位重试）")
    void writeEffectAxisMustMatch() {
        assertThrows(IllegalStateException.class,
                () -> RecoveryBudget.ofNode(WorkflowNode.EVIDENCE, FailureSite.DRAFT_WRITE));
        assertThrows(IllegalStateException.class,
                () -> RecoveryBudget.ofNode(WorkflowNode.RESOLVE, FailureSite.CLASSIFICATION));
        assertEquals(2, RecoveryBudget.ofNode(WorkflowNode.EVIDENCE,
                FailureSite.EVIDENCE_RETRIEVAL).maxAttempts());
        assertEquals(1, RecoveryBudget.ofNode(WorkflowNode.APPROVAL,
                FailureSite.HUMAN_APPROVAL).maxAttempts());
    }

    @Test
    @DisplayName("B-05 漏位等于假预算：账本构造期即拒")
    void missingSiteBudgetRejected() {
        Map<FailureSite, RecoveryBudget> partial = new EnumMap<>(FailureSite.class);
        partial.putAll(RecoveryLedger.contractBudgets());
        partial.remove(FailureSite.EVIDENCE_RETRIEVAL);
        assertThrows(IllegalArgumentException.class, () -> new RecoveryLedger(partial,
                RecoveryLedger.DEFAULT_STEP_LIMIT, RecoveryFixtures.ticker()));
    }

    @Test
    @DisplayName("B-06 预算非正即拒：零次与负次都不是预算")
    void illegalBudgetRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new RecoveryBudget(FailureSite.TOOL_QUERY, 0, "test"));
        assertThrows(IllegalArgumentException.class,
                () -> new RecoveryBudget(FailureSite.TOOL_QUERY, -1, "test"));
        assertEquals(0, new RecoveryBudget(FailureSite.TOOL_QUERY, 1, "test").replaysLeft(1));
        assertEquals(0, new RecoveryBudget(FailureSite.TOOL_QUERY, 2, "test").replaysLeft(9),
                "剩余额度归零不取负");
    }

    @Test
    @DisplayName("B-07 账本与决策入参非法即拒")
    void illegalLedgerArgsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new RecoveryLedger(
                RecoveryLedger.contractBudgets(), 0, RecoveryFixtures.ticker()));
        assertThrows(NullPointerException.class, () -> new RecoveryLedger(
                null, 5, RecoveryFixtures.ticker()));
        assertThrows(NullPointerException.class, () -> new RecoveryLedger(
                RecoveryLedger.contractBudgets(), 5, null));
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        assertThrows(NullPointerException.class, () -> ledger.decide(null));
        // 重放动作带终止原因＝假账
        FailureSignal s = RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, "NodeOutcome.EMPTY");
        assertThrows(IllegalStateException.class, () -> new RecoveryDecision(s,
                RecoveryAction.REPLAY_SAME, TerminationCause.NO_PROGRESS, 1, 2, 1,
                RetryOwnership.RECOVERY_LAYER, null, null, null, "x", 0));
        // 收口动作无终止原因
        assertThrows(IllegalStateException.class, () -> new RecoveryDecision(s,
                RecoveryAction.DEGRADE_ANSWER, null, 1, 2, 0, RetryOwnership.RECOVERY_LAYER,
                com.zl.d73.workflow.WorkflowStatus.ANSWERED, com.zl.d73.common.ResultCode.SUCCESS, null, "x", 0));
        // 空 note 的决策不可解释
        assertThrows(IllegalArgumentException.class, () -> new RecoveryDecision(s,
                RecoveryAction.REPLAY_SAME, null, 1, 2, 1, RetryOwnership.RECOVERY_LAYER,
                null, null, null, "  ", 0));
    }

    @Test
    @DisplayName("B-08 首次瞬时检索空：给一次重放，剩余额度如实记账")
    void firstRetrievalEmptyGetsOneReplay() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        RecoveryDecision d = ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, "NodeOutcome.EMPTY"));
        assertEquals(RecoveryAction.REPLAY_ALTERNATIVE, d.action());
        assertEquals(1, d.attemptsUsed());
        assertEquals(2, d.attemptBudget());
        assertEquals(1, d.replaysLeft(), "预算 2 次，已用 1 次应剩 1 次");
        assertNull(d.cause());
        assertNull(d.terminalStatus());
        assertNull(d.resultCode());
        assertEquals(RetryOwnership.RECOVERY_LAYER, d.ownership());
        assertTrue(d.note().contains("出处 NodeContracts.EVIDENCE.maxAttempts"), d.note());
        assertFalse(ledger.closedSites().contains(FailureSite.EVIDENCE_RETRIEVAL));
        assertEquals(1, ledger.attemptsOf(FailureSite.EVIDENCE_RETRIEVAL));
        assertEquals(1, ledger.replaysLeftOf(FailureSite.EVIDENCE_RETRIEVAL));
    }

    @Test
    @DisplayName("B-09 预算用尽必收口：单预算位首发即止，双预算位第二次止")
    void budgetExhaustionTerminates() {
        RecoveryLedger one = RecoveryFixtures.ledger();
        RecoveryDecision d1 = one.decide(RecoveryFixtures.signal(FailureSite.TOOL_QUERY,
                FailureFamily.TOOL_FAILURE, FailureNature.TRANSIENT, 1, "ToolOutcome.BACKEND_FAIL"));
        assertEquals(TerminationCause.BUDGET_EXHAUSTED, d1.cause());
        assertEquals(0, d1.replaysLeft());
        assertTrue(d1.note().contains("预算 1 次已用尽"), d1.note());

        RecoveryLedger two = RecoveryFixtures.ledger();
        two.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, "NodeOutcome.EMPTY"));
        RecoveryDecision d2 = two.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 2, "ChainVerdict.NO_EVIDENCE"));
        assertEquals(TerminationCause.BUDGET_EXHAUSTED, d2.cause(), "有进展时收口理由应是预算用尽");
        assertEquals(RecoveryAction.DEGRADE_ANSWER, d2.action());
        assertEquals(2, d2.attemptsUsed());
        assertEquals(com.zl.d73.workflow.WorkflowStatus.ANSWERED, d2.terminalStatus());
    }

    @Test
    @DisplayName("B-10 已用次数单调：低号次信号不得把账记回去")
    void attemptsAreMonotonic() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        ledger.decide(RecoveryFixtures.signal(FailureSite.TOOL_QUERY, FailureFamily.TOOL_FAILURE,
                FailureNature.TRANSIENT, 3, "ToolOutcome.BACKEND_FAIL"));
        assertEquals(3, ledger.attemptsOf(FailureSite.TOOL_QUERY));
        ledger.decide(RecoveryFixtures.signal(FailureSite.TOOL_QUERY, FailureFamily.TOOL_FAILURE,
                FailureNature.TRANSIENT, 1, "ToolOutcome.BACKEND_FAIL"));
        assertEquals(3, ledger.attemptsOf(FailureSite.TOOL_QUERY), "号次倒退不得抹掉已用次数");
        assertEquals(1, ledger.budgetOf(FailureSite.TOOL_QUERY), "预算值不得被本层放大");
    }

    @Test
    @DisplayName("B-11 剩余额度永不为负：超发号次仍归零")
    void replaysLeftNeverNegative() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        RecoveryDecision d = ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 99, "NodeOutcome.EMPTY"));
        assertEquals(0, d.replaysLeft());
        assertEquals(TerminationCause.BUDGET_EXHAUSTED, d.cause());
        assertEquals(0, ledger.replaysLeftOf(FailureSite.EVIDENCE_RETRIEVAL));
    }

    @Test
    @DisplayName("B-12 同剧本两次运行轨迹全等（时钟只进耗时位）")
    void traceIndependentOfClock() {
        FailureScript script = RecoveryFixtures.repeated(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, "NodeOutcome.EMPTY", 4);
        String t1 = String.join("|", RecoveryRunner.withContractBudget(RecoveryFixtures.ticker())
                .run(script).trace());
        String t2 = String.join("|", RecoveryRunner.withContractBudget(RecoveryFixtures.ticker())
                .run(script).trace());
        assertEquals(t1, t2, "判定轨迹不得掺入注入时钟读数");
        assertTrue(t1.contains("REPLAY_ALTERNATIVE"), t1);
        assertTrue(t1.contains("NO_PROGRESS"), t1);
        assertTrue(script.brief().contains("#4"), script.brief());
        assertEquals(4, script.size());
    }

    @Test
    @DisplayName("B-13 全局步限推导口径：位×2，账本默认值与之一致")
    void stepLimitDerivationIsExposed() {
        assertEquals(FailureSite.values().length * 2, RecoveryLedger.DEFAULT_STEP_LIMIT);
        assertEquals(14, RecoveryLedger.DEFAULT_STEP_LIMIT);
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        assertEquals(14, ledger.stepLimit());
        assertEquals(0, ledger.decisions());
        assertTrue(ledger.closedSites().isEmpty());
        assertNull(ledger.lastTermination());
        assertFalse(ledger.isStepLimitReached());
        assertTrue(ledger.counters().startsWith("decisions=0 "));
    }

    @Test
    @DisplayName("B-14 计数摘要字段齐备且无耗时位")
    void countersFieldsComplete() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, "NodeOutcome.EMPTY"));
        ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 2, "NodeOutcome.EMPTY"));
        String c = ledger.counters();
        for (String key : List.of("decisions=", "replays=", "stops=", "budgetStops=", "noProgress=",
                "forbidden=", "upstream=", "stepLimitStops=", "stepLimit=", "totalBudget=", "closed=")) {
            assertTrue(c.contains(key), "缺计数位 " + key + " : " + c);
        }
        assertTrue(c.contains("replays=1"));
        assertTrue(c.contains("noProgress=1"));
        assertTrue(c.contains("closed=1"));
        assertFalse(c.toLowerCase().contains("elapsed"));
    }
}