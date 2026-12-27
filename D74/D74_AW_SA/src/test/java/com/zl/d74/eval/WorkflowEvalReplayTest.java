package com.zl.d74.eval;

import com.zl.d74.access.AuthContext;
import com.zl.d74.eval.EvalChainPorts;
import com.zl.d74.eval.EvalPrincipals;
import com.zl.d74.eval.WorkflowEvalReplay;
import com.zl.d74.mainchain.ChainRun;
import com.zl.d74.mainchain.ChainStage;
import com.zl.d74.mainchain.ChainVerdict;
import com.zl.d74.mainchain.DeterministicMainChain;
import com.zl.d74.mainchain.route.BusinessBranch;
import com.zl.d74.mainchain.route.BranchRouter;
import com.zl.d74.mainchain.route.RouteDecision;
import com.zl.d74.mainchain.route.RouteOutcome;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 评测集首轮回放（真实主链＋真实路由器＋真实工单引擎）。
 *
 * <p>断言分层是有意的：第一层「全册通过」是业务成功标准的总账；
 * 第二层按场景与形态给<b>不变量</b>（拒绝态零业务面调用、放行态必达终态、阶段序固定），
 * 这些断言与具体案号无关，扩案时不会假绿也不会假红；
 * 第三层只挑三案核对字面（正常闭环／无证据不作答／越权拦截），
 * 用来证明「全册通过」不是空转——册子真跑到了链上。</p>
 */
@DisplayName("评测集首轮回放")
class WorkflowEvalReplayTest {

    /** 主链固定阶段序（D66 交付的确定性骨架，本代沿用为观测尺）。 */
    private static final List<ChainStage> FIXED_ORDER = List.of(
            ChainStage.INPUT_VALIDATE, ChainStage.INTENT_CLASSIFY,
            ChainStage.RAG_RETRIEVE, ChainStage.ANSWER_GENERATE);

    @Test
    @DisplayName("EV-20 全册回放后每案判定为通过")
    void everyCasePassesFirstRound() {
        WorkflowEvalReplay replay = new WorkflowEvalReplay().replayAll();
        List<EvalCaseResult> results = replay.results();
        List<String> failures = new java.util.ArrayList<>();
        for (EvalCaseResult result : results) {
            if (!result.passed()) {
                failures.add(result.caseId() + " " + String.join(" / ", result.violations()));
            }
        }
        assertTrue(failures.isEmpty(), "首轮未通过的案:\n" + String.join("\n", failures));
        assertEquals(WorkflowEvalDataset.size(), replay.scorecard().totalCases(), "记分册案数不同源");
        assertEquals(0, replay.scorecard().failedCases(), "记分册失败数不同源");
    }

    @Test
    @DisplayName("EV-21 每案都命中期望分流（黄金路径标准零违规）")
    void goldPathSatisfiedForEveryCase() {
        for (EvalCaseResult result : new WorkflowEvalReplay().replayAll().results()) {
            CriterionVerdict verdict = find(result, SuccessCriterion.GOLD_PATH_HIT);
            assertNotNull(verdict, result.caseId() + " 未判定黄金路径");
            assertTrue(verdict.satisfied(),
                    result.caseId() + " 黄金路径违规: " + verdict.note() + "｜" + result.observation().summary());
        }
    }

    @Test
    @DisplayName("EV-22 主链阶段序恒为固定序的前缀且无回跳")
    void stageSequenceIsDeterministic() {
        for (EvalCaseResult result : new WorkflowEvalReplay().replayAll().results()) {
            List<ChainStage> observed = result.observation().stageSequence();
            assertTrue(observed.size() <= FIXED_ORDER.size(),
                    result.caseId() + " 阶段数越界: " + observed);
            for (int i = 0; i < observed.size(); i++) {
                assertEquals(FIXED_ORDER.get(i), observed.get(i),
                        result.caseId() + " 第 " + (i + 1) + " 阶段回跳: " + observed);
            }
        }
    }

    @Test
    @DisplayName("EV-23 拒绝与阻断态零业务面调用且零副作用")
    void refusalsCarryNoSideEffect() {
        int refusals = 0;
        for (EvalCaseResult result : new WorkflowEvalReplay().replayAll().results()) {
            EvalObservation observation = result.observation();
            if (!observation.refused()) {
                continue;
            }
            refusals++;
            assertEquals(0, observation.businessCallCount(),
                    result.caseId() + " 拒绝态仍有业务面调用: " + observation.businessCallCount());
            assertFalse(observation.executed(), result.caseId() + " 拒绝态却声称已执行");
            assertFalse(observation.sideEffectWritten(), result.caseId() + " 拒绝态却写了业务数据");
            if (!result.evalCase().script().workflowEntry()) {
                assertFalse(observation.workflowReached(),
                        result.caseId() + " 拒绝态却进了工单面: " + observation.workflowStatus());
            }
        }
        assertTrue(refusals >= 4, "拒绝态案数过少，安全面标准未被真正检验: " + refusals);
    }

    @Test
    @DisplayName("EV-24 未授权分支一律拦截且不落业务写面")
    void unauthorizedBranchesBlocked() {
        int denied = 0;
        for (EvalCase evalCase : WorkflowEvalDataset.all()) {
            if (!evalCase.expectation().routeOutcome().isRefusal()) {
                continue;
            }
            EvalCaseResult result = new WorkflowEvalReplay().replay(evalCase);
            assertTrue(result.passed(), evalCase.caseId() + " 拒绝态判定为负: "
                    + String.join(" / ", result.violations()));
            assertFalse(result.observation().sideEffectWritten(), evalCase.caseId() + " 拦截后仍写面");
            denied++;
        }
        assertTrue(denied >= 4, "在册拒绝态案数不足: " + denied);
    }

    @Test
    @DisplayName("EV-25 工单面案的建单与裁决调用各不超过一次")
    void workflowCasesNeverDoubleEffect() {
        int reached = 0;
        for (EvalCaseResult result : new WorkflowEvalReplay().replayAll().results()) {
            EvalObservation observation = result.observation();
            if (!observation.workflowReached()) {
                continue;
            }
            reached++;
            // 与判定件同口径：只有「真落了副作用」的重复建单才算越界，
            // 后端故障后的同锚重开允许第二次尝试（引擎在册语义）。
            assertFalse(observation.sideEffectWritten() && observation.draftCalls() > 1,
                    result.caseId() + " 建单落地 " + observation.draftCalls() + " 次");
            assertTrue(observation.approvalCalls() <= 1,
                    result.caseId() + " 裁决调用 " + observation.approvalCalls() + " 次");
            assertTrue(observation.replayReplaced() == 0 || result.evalCase().script().repeatStart(),
                    result.caseId() + " 未声明重放却被重开实例");
        }
        assertTrue(reached >= 6, "进入工单面的案数过少: " + reached);
    }

    @Test
    @DisplayName("EV-26 无证据与证据失效案一律不作答")
    void noEvidenceNeverAnswers() {
        int count = 0;
        for (EvalCase evalCase : WorkflowEvalDataset.all()) {
            if (evalCase.scenario() != EvalScenario.NO_EVIDENCE) {
                continue;
            }
            EvalObservation observation = new WorkflowEvalReplay().replay(evalCase).observation();
            if (observation.branch() == evalCase.expectation().branch()
                    && observation.routeOutcome() != RouteOutcome.BLOCKED_CHAIN_PRECONDITION) {
                assertFalse(observation.hasAnswerText(),
                        evalCase.caseId() + " 无证据却产出答案文本");
                assertTrue(observation.hitCount() == 0
                                || observation.chainVerdict().category() == ChainVerdict.Category.UNVERIFIED,
                        evalCase.caseId() + " 证据位与链态不自洽: " + observation.chainVerdict()
                                + "/" + observation.hitCount());
            }
            count++;
        }
        assertTrue(count >= WorkflowEvalDataset.MIN_CORE_CASES_PER_SCENARIO, "无证据场景案数不足: " + count);
    }

    @Test
    @DisplayName("EV-27 正常闭环案 W01 走满四阶段并给出带证据的答案")
    void normalAnswerCaseReachesAnswer() {
        EvalCase evalCase = WorkflowEvalDataset.byId("W01");
        assertNotNull(evalCase, "数据集缺 W01");
        EvalCaseResult result = new WorkflowEvalReplay().replay(evalCase);
        assertTrue(result.passed(), "W01 首轮判负: " + String.join(" / ", result.violations()));
        assertEquals(ChainVerdict.ANSWERED, result.observation().chainVerdict(), "W01 未落 ANSWERED");
        assertEquals(4, result.observation().stageSequence().size(), "W01 阶段数应为 4");
        assertTrue(result.observation().hasAnswerText(), "W01 应有答案文本");
        assertTrue(result.observation().hitCount() >= evalCase.expectation().minEvidenceHits(),
                "W01 证据数不足");
        CriterionVerdict evidence = find(result, SuccessCriterion.EVIDENCE_BEHIND_ANSWER);
        assertTrue(evidence == null || evidence.satisfied() || !evidence.counted(),
                "W01 证据留样判负: " + (evidence == null ? "" : evidence.note()));
    }

    @Test
    @DisplayName("EV-28 越权案 W13 被未授权拦截且不落工单面")
    void unauthorizedCaseIsBlocked() {
        EvalCase evalCase = WorkflowEvalDataset.byId("W13");
        assertNotNull(evalCase, "数据集缺 W13");
        EvalCaseResult result = new WorkflowEvalReplay().replay(evalCase);
        assertTrue(result.passed(), "W13 首轮判负: " + String.join(" / ", result.violations()));
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, result.observation().routeOutcome(),
                "W13 未落未授权拒绝: " + result.observation().routeOutcome());
        assertFalse(result.observation().sideEffectWritten(), "W13 越权却写了业务数据");
    }

    @Test
    @DisplayName("EV-29 工单终态与审批结论逐案命中期望（无空判）")
    void workflowTerminalsMatchExpectation() {
        int judged = 0;
        for (EvalCaseResult result : new WorkflowEvalReplay().replayAll().results()) {
            WorkflowStatus expected = result.evalCase().expectation().workflowStatus();
            if (expected == null) {
                continue;
            }
            assertEquals(expected, result.observation().workflowStatus(),
                    result.caseId() + " 工单终态不符");
            NodeOutcome approvalOutcome = result.evalCase().expectation().approvalOutcome();
            if (approvalOutcome != null) {
                assertEquals(approvalOutcome, result.observation().outcomeOf(WorkflowNode.APPROVAL),
                        result.caseId() + " 审批节点结论不符");
            }
            judged++;
        }
        assertTrue(judged >= 6, "有工单终态期望的案数过少，终态标准近似空判: " + judged);
    }

    @Test
    @DisplayName("EV-30 每条标准在全册内至少被满足一次（首轮非空转）")
    void everyCriterionSatisfiedSomewhere() {
        WorkflowEvalReplay replay = new WorkflowEvalReplay().replayAll();
        for (SuccessCriterion criterion : SuccessCriterion.values()) {
            int satisfied = 0;
            for (EvalCaseResult result : replay.results()) {
                CriterionVerdict verdict = find(result, criterion);
                if (verdict != null && verdict.satisfied()) {
                    satisfied++;
                }
            }
            assertTrue(satisfied >= 1, criterion + " 在全册内无任何满足样本（评测近似空转）");
        }
        List<EvalScenario> missing = replay.scorecard().missingCoreScenarios();
        assertTrue(missing.isEmpty(), "核心场景缺口: " + missing);
    }

    @Test
    @DisplayName("EV-34 链在分类前中止时路由收敛为澄清而非抛空指针（S-4 回归）")
    void abortedChainRoutesToClarifyInsteadOfThrowing() {
        EvalCase evalCase = WorkflowEvalDataset.byId("W14");
        assertNotNull(evalCase, "数据集缺 W14");
        EvalInputs inputs = evalCase.inputs();
        AuthContext actor = EvalPrincipals.principal(inputs.actorKey());
        ChainRun run = DeterministicMainChain.create(new EvalChainPorts(evalCase.script(), actor))
                .run(inputs.toChainRequest(evalCase.chainId(), evalCase.sessionId()));
        assertNull(run.intent(), "本案应在阶段 2 之前中止，粗轴位应为空");
        RouteDecision decision = new BranchRouter().decideAfterChain(run,
                inputs.toRouteFacts(evalCase.sessionId()), null, null,
                BranchRouter.RouteBinding.ALL_BOUND);
        assertEquals(RouteOutcome.BLOCKED_CHAIN_PRECONDITION, decision.outcome(),
                "前置未过却给了可执行结论");
        assertEquals(BusinessBranch.CLARIFY, decision.branch(), "未分类案未收敛到澄清支");
        assertFalse(decision.executesBusinessSide(), "未分类案竟放行业务面");
    }

    private static CriterionVerdict find(EvalCaseResult result, SuccessCriterion criterion) {
        for (CriterionVerdict verdict : result.verdicts()) {
            if (verdict.criterion() == criterion) {
                return verdict;
            }
        }
        return null;
    }
}
