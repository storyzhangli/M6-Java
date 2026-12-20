package com.zl.d67.mainchain.route;

import com.zl.d67.device.model.ConfidenceLevel;
import com.zl.d67.mainchain.ChainIntent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 把握度与澄清闸测试（D67「低置信度时澄清」这条任务书要求的直接落点）。
 *
 * <p>本代刻意<b>不引入任何数值分数</b>：把握度复用既有 {@code ConfidenceLevel} 三档定性值
 * （D58 起就是「非概率」语义，造一个 0.83 出来等于凭空发明一个不可验证的量）。
 * 七档判定规则写死在 {@link RouteConfidence#resolve}，本件逐档核对，
 * 并要求归因码与档位<b>同源</b>（X-07）——否则清单里的「为什么澄清」就只能是事后编的。</p>
 */
@DisplayName("把握度与澄清闸（X）")
class BranchConfidenceClarifyTest {

    private final RouteConfidence confidence = new RouteConfidence();

    private BranchLexicon.BranchMatch matchOf(String text, RouteFacts facts) {
        return new BranchLexicon().match(facts);
    }

    @Test
    @DisplayName("X-01 规则命中＋两轴一致＋入参齐备 → HIGH")
    void ruleCoherentIsHigh() {
        RouteFacts facts = new RouteFacts("DEV-1 现在什么状态", "DEV-1", "VM-850", null, null, null, "s-x1");
        BranchLexicon.BranchMatch match = matchOf(null, facts);
        assertEquals(ConfidenceLevel.HIGH, confidence.resolve(ChainIntent.TOOL_LOOKUP, match, facts, "RULE_HIT"));
        assertEquals("CONF_RULE_COHERENT", confidence.reasonCodeOf(ChainIntent.TOOL_LOOKUP, match, facts, "RULE_HIT"));
    }

    @Test
    @DisplayName("X-02 模型提案采信：即使两轴一致也封顶 MEDIUM")
    void adoptedProposalIsBounded() {
        RouteFacts facts = new RouteFacts("DEV-1 现在什么状态", "DEV-1", "VM-850", null, null, null, "s-x2");
        BranchLexicon.BranchMatch match = matchOf(null, facts);
        assertEquals(ConfidenceLevel.MEDIUM,
                confidence.resolve(ChainIntent.TOOL_LOOKUP, match, facts, "CANDIDATE_ADOPTED"));
        assertEquals("CONF_PROPOSAL_BOUNDED",
                confidence.reasonCodeOf(ChainIntent.TOOL_LOOKUP, match, facts, "CANDIDATE_ADOPTED"));
    }

    @Test
    @DisplayName("X-03 两轴不一致：降 MEDIUM 并给出轴分歧归因（不否定细轴）")
    void axisIncoherentDowngrades() {
        RouteFacts facts = new RouteFacts("DEV-1 现在什么状态", "DEV-1", null, null, null, null, "s-x3");
        BranchLexicon.BranchMatch match = matchOf(null, facts);
        assertEquals(ConfidenceLevel.MEDIUM, confidence.resolve(ChainIntent.UNKNOWN, match, facts, "RULE_HIT"));
        assertEquals("CONF_AXIS_INCOHERENT", confidence.reasonCodeOf(ChainIntent.UNKNOWN, match, facts, "RULE_HIT"));
    }

    @Test
    @DisplayName("X-04 缺关键入参：降 MEDIUM 并归因事实缺失")
    void missingFactDowngrades() {
        RouteFacts facts = new RouteFacts("工单进度到哪了", null, null, null, null, null, "s-x4");
        BranchLexicon.BranchMatch match = matchOf(null, facts);
        assertEquals(ConfidenceLevel.MEDIUM,
                confidence.resolve(ChainIntent.TOOL_LOOKUP, match, facts, "RULE_HIT"));
        assertEquals("CONF_FACT_MISSING", confidence.reasonCodeOf(ChainIntent.TOOL_LOOKUP, match, facts, "RULE_HIT"));
    }

    @Test
    @DisplayName("X-05 多分支同现 → LOW（不选边、不按优先级偷偷取第一）")
    void conflictIsLow() {
        RouteFacts facts = new RouteFacts("报修 DEV-1 并查它的运行状态", "DEV-1", null, null, null, null, "s-x5");
        BranchLexicon.BranchMatch match = matchOf(null, facts);
        assertTrue(match.conflicted(), match.candidateNames());
        assertEquals(ConfidenceLevel.LOW, confidence.resolve(ChainIntent.TOOL_LOOKUP, match, facts, "RULE_HIT"));
        assertEquals("CONF_BRANCH_CONFLICT",
                confidence.reasonCodeOf(ChainIntent.TOOL_LOOKUP, match, facts, "RULE_HIT"));
        assertEquals(2, match.candidates().size(), match.candidateNames());
    }

    @Test
    @DisplayName("X-06 细轴无命中 → LOW 且候选集为空")
    void noBranchHitIsLow() {
        RouteFacts facts = new RouteFacts("嗯", null, null, null, null, null, "s-x6");
        BranchLexicon.BranchMatch match = matchOf(null, facts);
        assertTrue(match.candidates().isEmpty(), match.candidateNames());
        assertEquals(ConfidenceLevel.LOW, confidence.resolve(ChainIntent.UNKNOWN, match, facts, "RULE_HIT"));
        assertEquals("CONF_NO_BRANCH_HIT", confidence.reasonCodeOf(ChainIntent.UNKNOWN, match, facts, "RULE_HIT"));
    }

    @Test
    @DisplayName("X-07 档位与归因码同源：七档规则逐条对齐，禁两套口径")
    void levelAndReasonAreConsistent() {
        List<RouteFacts> probes = List.of(
                new RouteFacts("DEV-1 现在什么状态", "DEV-1", null, null, null, null, "p1"),
                new RouteFacts("工单进度到哪了", null, null, null, null, null, "p2"),
                new RouteFacts("报修 DEV-1 并查它的运行状态", "DEV-1", null, null, null, null, "p3"),
                new RouteFacts("今天天气怎么样", null, null, null, null, null, "p4"),
                new RouteFacts("嗯", null, null, null, null, null, "p5"),
                new RouteFacts("密封圈还有库存吗", null, null, null, null, null, "p6"));
        for (RouteFacts facts : probes) {
            BranchLexicon.BranchMatch match = matchOf(null, facts);
            ConfidenceLevel level = confidence.resolve(ChainIntent.TOOL_LOOKUP, match, facts, "RULE_HIT");
            String reason = confidence.reasonCodeOf(ChainIntent.TOOL_LOOKUP, match, facts, "RULE_HIT");
            assertTrue(reason.startsWith("CONF_"), reason);
            switch (reason) {
                case "CONF_RULE_COHERENT" -> assertEquals(ConfidenceLevel.HIGH, level, facts.sessionId());
                case "CONF_PROPOSAL_BOUNDED", "CONF_AXIS_INCOHERENT", "CONF_FACT_MISSING" ->
                        assertEquals(ConfidenceLevel.MEDIUM, level, facts.sessionId());
                case "CONF_BRANCH_CONFLICT", "CONF_NO_BRANCH_HIT" ->
                        assertEquals(ConfidenceLevel.LOW, level, facts.sessionId());
                case "CONF_OUT_OF_SCOPE_MARK" -> assertEquals(ConfidenceLevel.HIGH, level, facts.sessionId());
                default -> throw new AssertionError("未登记的把握度归因码: " + reason);
            }
        }
    }

    @Test
    @DisplayName("X-08 LOW 永不放行（读面同样不接受 LOW）")
    void lowNeverDispatches() {
        BranchRouter router = new BranchRouter();
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            RouteFacts facts = BranchIntentSamples.factsOf(sample);
            RouteDecision decision = router.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(),
                    facts, BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
            if (decision.confidence() == ConfidenceLevel.LOW) {
                assertFalse(decision.executesBusinessSide(), sample.id() + " LOW 却放行: " + decision.line());
            }
        }
    }

    @Test
    @DisplayName("X-09 写面门槛：MEDIUM 建单请求被转澄清并归因写面闸")
    void writeGateNeedsHigh() {
        BranchRouter router = new BranchRouter();
        RouteFacts facts = new RouteFacts("帮我建单，主轴过热", null, null, null, null, null, "s-x9");
        RouteDecision decision = router.decide(ChainIntent.TICKET_DRAFT, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.CLARIFY_REQUIRED, decision.outcome(), decision.line());
        assertEquals("ROUTE_CLARIFY_FACT_MISSING", decision.reasonCode(), decision.line());
        RouteFacts withDevice = new RouteFacts("创建工单 DEV-9", "DEV-9", null, null, null, null, "s-x9b");
        RouteDecision denied = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", withDevice,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, denied.outcome(), denied.line());
    }

    @Test
    @DisplayName("X-10 越界词面即使 HIGH 也拒（把握度不得翻越界结论）")
    void confidenceCannotOutrankScope() {
        BranchRouter router = new BranchRouter();
        RouteDecision decision = router.decide(ChainIntent.KNOWLEDGE_QA, "RULE_HIT",
                new RouteFacts("帮我把这段翻译成英文并解释天气", "DEV-1", null, null, null, null, "s-x10"),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(ConfidenceLevel.HIGH, decision.confidence(), decision.line());
        assertEquals(RouteOutcome.DENIED_OUT_OF_SCOPE, decision.outcome(), decision.line());
    }

    @Test
    @DisplayName("X-11 追问文本按原因码分化，且逐条可执行（不是一句「请补充信息」）")
    void clarifyQuestionsAreActionable() {
        RouteFacts factGap = new RouteFacts("工单进度到哪了", null, null, null, null, null, "s");
        RouteFacts conflict = new RouteFacts("报修 DEV-1 并查它的运行状态", "DEV-1", null, null, null, null, "s");
        BranchLexicon.BranchMatch gapMatch = new BranchLexicon().match(factGap);
        BranchLexicon.BranchMatch conflictMatch = new BranchLexicon().match(conflict);
        String gapQuestion = RouteTable.clarifyQuestionOf(gapMatch.primary(), factGap, gapMatch,
                "ROUTE_CLARIFY_FACT_MISSING");
        String conflictQuestion = RouteTable.clarifyQuestionOf(conflictMatch.primary(), conflict, conflictMatch,
                "ROUTE_CLARIFY_BRANCH_CONFLICT");
        assertNotNull(gapQuestion);
        assertFalse(gapQuestion.equals(conflictQuestion), "两类澄清必须问不同的事");
        assertTrue(gapQuestion.contains(factGap.missingFactHint(BusinessBranch.TICKET_QUERY)), gapQuestion);
        assertTrue(conflictQuestion.contains("哪一件"), conflictQuestion);
    }

    @Test
    @DisplayName("X-12 冲突分支集被完整记录（清单可指出被搁置的是哪一支）")
    void conflictSetIsRecorded() {
        BranchRouter router = new BranchRouter();
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT",
                new RouteFacts("DEV-1 的运行状态如何，另外最近有哪些报警", "DEV-1", null, null, null, null, "s-x12"),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.CLARIFY_REQUIRED, decision.outcome(), decision.line());
        assertEquals(List.of(BusinessBranch.DEVICE_STATUS, BusinessBranch.KNOWLEDGE_QA), decision.conflictBranches(),
                decision.conflictBranches().toString());
        assertTrue(decision.line().contains("冲突"), decision.line());
    }

    @Test
    @DisplayName("X-14 门槛比较按显式定序值，不受枚举声明序（HIGH→LOW）反向影响")
    void thresholdUsesExplicitRank() {
        assertTrue(RouteTable.rankOf(ConfidenceLevel.HIGH) > RouteTable.rankOf(ConfidenceLevel.MEDIUM));
        assertTrue(RouteTable.rankOf(ConfidenceLevel.MEDIUM) > RouteTable.rankOf(ConfidenceLevel.LOW));
        assertTrue(ConfidenceLevel.HIGH.ordinal() < ConfidenceLevel.LOW.ordinal(),
                "既有枚举声明序是降序，本尺存在的理由就是不复用它");
        for (BusinessBranch branch : BusinessBranch.values()) {
            ConfidenceLevel floor = RouteTable.minConfidenceOf(branch);
            for (ConfidenceLevel level : ConfidenceLevel.values()) {
                assertEquals(RouteTable.rankOf(level) >= RouteTable.rankOf(floor),
                        RouteTable.meetsThreshold(branch, level), branch.name() + "/" + level.name());
            }
            assertTrue(RouteTable.meetsThreshold(branch, ConfidenceLevel.HIGH)
                            || floor == ConfidenceLevel.HIGH,
                    "HIGH 除门槛更高外必须放行: " + branch.name());
        }
        assertFalse(RouteTable.meetsThreshold(BusinessBranch.KNOWLEDGE_QA, null), "缺把握度视为不达标");
    }

    @Test
    @DisplayName("X-15 样例集不得出现兜底归因（FALLBACK 只在判定序漏档时出现）")
    void noFallbackReasonLeaks() {
        BranchRouter router = new BranchRouter();
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            RouteDecision decision = router.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(),
                    BranchIntentSamples.factsOf(sample), BranchTestPrincipals.user(),
                    BranchTestPrincipals.userScope());
            assertFalse("ROUTE_CLARIFY_FALLBACK".equals(decision.reasonCode()),
                    sample.id() + " 落到兜底归因，说明判定序有漏档: " + decision.line());
        }
    }
    @Test
    @DisplayName("X-13 事实缺失只问缺的那件事，且提示语不含凭据")
    void missingFactHintIsMinimal() {
        RouteFacts facts = new RouteFacts("密封圈还有库存吗", null, null, null, null, null, "s-x13");
        BranchLexicon.BranchMatch match = new BranchLexicon().match(facts);
        assertEquals(BusinessBranch.SPARE_STOCK, match.primary());
        String hint = facts.missingFactHint(BusinessBranch.SPARE_STOCK);
        assertTrue(hint.contains("备件") || hint.contains("库存"), hint);
        assertFalse(hint.toLowerCase().contains("token"), hint);
        assertFalse(facts.satisfies(BusinessBranch.SPARE_STOCK));
        assertTrue(new RouteFacts("密封圈还有库存吗", null, null, null, "密封圈", null, "s")
                .satisfies(BusinessBranch.SPARE_STOCK));
    }
}