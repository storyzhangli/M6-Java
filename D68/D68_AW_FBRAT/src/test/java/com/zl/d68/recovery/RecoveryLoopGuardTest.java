package com.zl.d68.recovery;

import com.zl.d68.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 循环护栏单测（L 面）——当日交付物「禁止无限循环」的直接证据。
 *
 * <p>三重闸各自独立成立才算数：预算闸（前代上限）、进展闸（同签名即原地打转）、
 * 步限闸（兜底防后人改错表）。本类逐闸验「单独生效」，再穷举验「任意位任意组合必在
 * 有限步内收口」，最后验执行器一收口就停止喂信号（不是靠调用方自觉）。</p>
 */
@DisplayName("恢复循环护栏（L）")
class RecoveryLoopGuardTest {

    @Test
    @DisplayName("L-01 进展闸：同签名第二次即止，早于预算闸")
    void noProgressFiresBeforeBudget() {
        Map<FailureSite, RecoveryBudget> budgets = RecoveryFixtures.budgetsWith(FailureSite.EVIDENCE_RETRIEVAL, 6);
        RecoveryLedger ledger = new RecoveryLedger(budgets, RecoveryLedger.DEFAULT_STEP_LIMIT,
                RecoveryFixtures.ticker());
        RecoveryDecision d1 = ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, "NodeOutcome.EMPTY"));
        RecoveryDecision d2 = ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 2, "NodeOutcome.EMPTY"));
        assertEquals(RecoveryAction.REPLAY_ALTERNATIVE, d1.action());
        assertEquals(TerminationCause.NO_PROGRESS, d2.cause(),
                "预算还剩 4 次却已无进展——进展闸必须比预算闸更早收口");
        assertTrue(d2.terminatesRun());
        assertEquals(WorkflowStatus.ANSWERED, d2.terminalStatus());
        assertTrue(TerminationCause.NO_PROGRESS.isLoopGuard());
    }

    @Test
    @DisplayName("L-02 有进展时不误伤：换来源才走预算闸")
    void progressIsRespected() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, "NodeOutcome.EMPTY"));
        RecoveryDecision d2 = ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 2, "ToolOutcome.EMPTY"));
        assertEquals(TerminationCause.BUDGET_EXHAUSTED, d2.cause(), "来源变了算有进展，收口理由只能是预算");
        assertNotEquals(TerminationCause.NO_PROGRESS, d2.cause());
    }

    @Test
    @DisplayName("L-03 归属闸：模型超时族在本层零重放，与预算无关")
    void resilienceOwnedNeverReplays() {
        for (FailureNature n : FailureNature.values()) {
            Map<FailureSite, RecoveryBudget> budgets =
                    RecoveryFixtures.budgetsWith(FailureSite.EVIDENCE_RETRIEVAL, 5);
            RecoveryLedger ledger = new RecoveryLedger(budgets, RecoveryLedger.DEFAULT_STEP_LIMIT,
                    RecoveryFixtures.ticker());
            RecoveryDecision d = ledger.decide(RecoveryFixtures.signal(FailureSite.EVIDENCE_RETRIEVAL,
                    FailureFamily.MODEL_TIMEOUT, n, 1, "StageOutcome.TIMED_OUT"));
            assertEquals(TerminationCause.REPLAY_FORBIDDEN, d.cause(), n + " 也不得在本层重放");
            assertFalse(RecoveryPolicy.rowOf(FailureFamily.MODEL_TIMEOUT, n).ownership().mayReplayHere(),
                    "模型超时族任何性质都不得由本层重放");
            assertTrue(d.note().contains("重试权归"), d.note());
            assertTrue(d.terminatesRun());
        }
    }

    @Test
    @DisplayName("L-04 写位闸：行允许重放也不得重放写副作用位")
    void writeSiteNeverReplaysEvenWhenRowAllows() {
        for (FailureSite site : new FailureSite[] {FailureSite.DRAFT_WRITE, FailureSite.HUMAN_APPROVAL}) {
            Map<FailureSite, RecoveryBudget> budgets = RecoveryFixtures.budgetsWith(site, 5);
            RecoveryLedger ledger = new RecoveryLedger(budgets, RecoveryLedger.DEFAULT_STEP_LIMIT,
                    RecoveryFixtures.ticker());
            RecoveryDecision d = ledger.decide(RecoveryFixtures.signal(site,
                    FailureFamily.TOOL_FAILURE, FailureNature.TRANSIENT, 1, "ToolOutcome.BACKEND_FAIL"));
            assertEquals(TerminationCause.REPLAY_FORBIDDEN, d.cause(), site + " 为写位");
            assertTrue(d.note().contains("写副作用"), d.note());
            assertTrue(site.hasWriteEffect());
            assertFalse(site.allowsBlindReplay());
        }
    }

    @Test
    @DisplayName("L-05 步限闸独立生效：预算充足仍被全局上限收口")
    void stepLimitIsIndependentOfBudget() {
        Map<FailureSite, RecoveryBudget> wide = new EnumMap<>(FailureSite.class);
        for (FailureSite site : FailureSite.values()) {
            wide.put(site, new RecoveryBudget(site, 9, "test-wide"));
        }
        RecoveryLedger ledger = new RecoveryLedger(wide, 3, RecoveryFixtures.ticker());
        String[] sources = {"S1", "S2", "S3", "S4", "S5"};
        FailureSite[] sites = FailureSite.values();
        TerminationCause last = null;
        for (int i = 0; i < sources.length; i++) {
            RecoveryDecision d = ledger.decide(RecoveryFixtures.signal(sites[i % sites.length],
                    FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 1, sources[i]));
            last = d.cause();
        }
        assertEquals(TerminationCause.STEP_LIMIT, last, "超步限后新信号一律兜底收口");
        assertTrue(TerminationCause.STEP_LIMIT.isLoopGuard());
        assertTrue(ledger.isStepLimitReached());
        assertEquals(5, ledger.decisions(), "步限只截断重放，不截断判定次数本身");
    }

    @Test
    @DisplayName("L-06 上游已终态：收口位再喂不得推进")
    void closedSiteStaysClosed() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        ledger.decide(RecoveryFixtures.signal(FailureSite.CLASSIFICATION,
                FailureFamily.TOOL_FAILURE, FailureNature.PERMANENT, 1, "StageOutcome.BACKEND_UNAVAILABLE"));
        assertTrue(ledger.closedSites().contains(FailureSite.CLASSIFICATION));
        int attemptsBefore = ledger.attemptsOf(FailureSite.CLASSIFICATION);
        RecoveryDecision again = ledger.decide(RecoveryFixtures.signal(FailureSite.CLASSIFICATION,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, 2, "NodeOutcome.EMPTY"));
        assertEquals(TerminationCause.UPSTREAM_TERMINAL, again.cause(),
                "已收口的位不得因换个族就重新拿到重放");
        assertFalse(again.action().isReplay());
        assertEquals(attemptsBefore + 1, ledger.attemptsOf(FailureSite.CLASSIFICATION));
        assertSame(TerminationCause.REPLAY_FORBIDDEN, ledger.lastTermination().cause(),
                "首次收口原因不得被后来的信号改写");
        // 沿用首次收口形状：同一位不得因换族报出第二个答案
        RecoveryDecision first = ledger.terminationOf(FailureSite.CLASSIFICATION);
        assertEquals(first.terminalStatus(), again.terminalStatus());
        assertEquals(first.resultCode(), again.resultCode());
        assertEquals(first.action(), again.action());
    }

    @Test
    @DisplayName("L-07 执行器一收口即停喂：60 条同故障剧本只走 2 步")
    void runnerStopsAtTermination() {
        FailureScript script = RecoveryFixtures.repeated(FailureSite.EVIDENCE_RETRIEVAL,
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, "NodeOutcome.EMPTY", 60);
        RecoveryRunReport report = RecoveryRunner.withContractBudget(RecoveryFixtures.ticker()).run(script);
        assertEquals(2, report.steps(), "1 次重放＋1 次无进展收口，其余信号不得再喂");
        assertTrue(report.terminated());
        assertFalse(report.exhausted());
        assertEquals(TerminationCause.NO_PROGRESS, report.finalDecision().cause());
        assertEquals(1, report.replayCount());
        assertEquals(1, report.loopGuardStops());
        assertTrue(report.counters().contains("decisions=2"));
        assertTrue(report.brief().contains("EVIDENCE_RETRIEVAL"), report.brief());
    }

    @Test
    @DisplayName("L-08 禁试类剧本一步即止（无重放也无第二步）")
    void forbiddenScriptStopsInOneStep() {
        FailureScript script = RecoveryFixtures.repeated(FailureSite.DRAFT_WRITE,
                FailureFamily.TOOL_FAILURE, FailureNature.TRANSIENT, "ToolOutcome.BACKEND_FAIL", 30);
        RecoveryRunReport report = RecoveryRunner.withContractBudget(RecoveryFixtures.ticker()).run(script);
        assertEquals(1, report.steps());
        assertEquals(0, report.replayCount());
        assertEquals(WorkflowStatus.ABORTED_BACKEND, report.finalDecision().terminalStatus());
    }

    @Test
    @DisplayName("L-09 穷举有界性：7 位×6 族×4 性质连发 6 次必在 3 步内收口")
    void everyCombinationBoundedWithinThreeDecisions() {
        int combos = 0;
        for (FailureSite site : FailureSite.values()) {
            for (FailureFamily family : FailureFamily.values()) {
                for (FailureNature nature : FailureNature.values()) {
                    combos++;
                    RecoveryLedger ledger = RecoveryFixtures.ledger();
                    RecoveryDecision third = null;
                    int seen = 0;
                    for (int i = 1; i <= 6; i++) {
                        RecoveryDecision d = ledger.decide(RecoveryFixtures.signal(site, family, nature,
                                i, "Exhaustive.source"));
                        seen++;
                        if (i == 3) {
                            third = d;
                        }
                        if (d.terminatesRun() && i >= 2) {
                            break;
                        }
                    }
                    assertTrue(seen <= 3, "组合超 3 步未收口: " + site + "/" + family + "/" + nature);
                    assertTrue(third == null || third.terminatesRun(),
                            "第 3 步必须已收口: " + site + "/" + family + "/" + nature);
                    assertTrue(ledger.decisions() <= RecoveryLedger.DEFAULT_STEP_LIMIT);
                }
            }
        }
        assertEquals(168, combos, "7 位 × 6 族 × 4 性质");
    }

    @Test
    @DisplayName("L-10 每位的重放次数不超该位预算")
    void replaysNeverExceedSiteBudget() {
        for (FailureSite site : FailureSite.values()) {
            Map<FailureSite, RecoveryBudget> wide = RecoveryFixtures.budgetsWith(site, 4);
            RecoveryLedger ledger = new RecoveryLedger(wide, RecoveryLedger.DEFAULT_STEP_LIMIT,
                    RecoveryFixtures.ticker());
            int replays = 0;
            for (int i = 1; i <= 20; i++) {
                // 每步换一个来源字面（假装「每次都有进展」），验预算闸单独也能兜住
                RecoveryDecision d = ledger.decide(RecoveryFixtures.signal(site,
                        FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, i, "src-" + i));
                if (d.action().isReplay()) {
                    replays++;
                }
                if (d.terminatesRun()) {
                    break;
                }
            }
            assertTrue(replays <= 4 - 1, site + " 重放次数应受预算约束: " + replays);
            assertTrue(ledger.closedSites().contains(site));
        }
    }


    @Test
    @DisplayName("L-11 循环守卫计数只算进展闸，不含预算与禁试")
    void loopGuardCounterIsNarrow() {
        RecoveryRunReport progress = RecoveryRunner.withContractBudget(RecoveryFixtures.ticker())
                .run(RecoveryFixtures.repeated(FailureSite.EVIDENCE_RETRIEVAL,
                        FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, "NodeOutcome.EMPTY", 5));
        assertEquals(1, progress.loopGuardStops(), "无进展收口计入循环守卫");
        assertEquals(1, progress.replayCount());
        RecoveryRunReport budget = RecoveryRunner.withContractBudget(RecoveryFixtures.ticker())
                .run(RecoveryFixtures.repeated(FailureSite.TOOL_QUERY,
                        FailureFamily.TOOL_FAILURE, FailureNature.TRANSIENT, "ToolOutcome.BACKEND_FAIL", 5));
        assertEquals(TerminationCause.BUDGET_EXHAUSTED, budget.finalDecision().cause());
        assertEquals(0, budget.loopGuardStops(), "预算耗尽属正常收口，不算循环守卫");
    }

    @Test
    @DisplayName("L-12 报告构造期拒空决策与越限步数")
    void reportRejectsIllegalShape() {
        RecoveryLedger ledger = RecoveryFixtures.ledger();
        RecoveryDecision d = ledger.decide(RecoveryFixtures.signal(FailureSite.TOOL_QUERY,
                FailureFamily.TOOL_FAILURE, FailureNature.TRANSIENT, 1, "ToolOutcome.BACKEND_FAIL"));
        FailureScript script = RecoveryFixtures.repeated(FailureSite.TOOL_QUERY,
                FailureFamily.TOOL_FAILURE, FailureNature.TRANSIENT, "ToolOutcome.BACKEND_FAIL", 1);
        assertThrows(IllegalArgumentException.class, () -> new RecoveryRunReport(script,
                java.util.List.of(), d, false, ledger.counters(), ledger.trace(), 14));
        assertThrows(IllegalStateException.class, () -> new RecoveryRunReport(script,
                java.util.List.of(d, d), d, false, ledger.counters(), ledger.trace(), 1));
        assertThrows(NullPointerException.class, () -> new RecoveryRunReport(script,
                java.util.List.of(d), null, false, ledger.counters(), ledger.trace(), 14));
        assertEquals(1, ledger.decisions());
        assertNotNull(ledger.terminationOf(FailureSite.TOOL_QUERY));
        assertNotNull(d.action());
    }
}