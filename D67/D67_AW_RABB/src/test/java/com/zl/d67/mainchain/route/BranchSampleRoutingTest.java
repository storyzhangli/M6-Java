package com.zl.d67.mainchain.route;

import com.zl.d67.device.model.ConfidenceLevel;
import com.zl.d67.mainchain.ChainIntent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 意图样例集路由测试（当日交付物「20 条测试集＋误分类清单」的取证件）。
 *
 * <p>断言口径：一条样例要么与 gold 完全一致，要么与 {@link BranchIntentSamples#deviations()} 里
 * <b>登记的偏差</b>完全一致。未登记的偏差即测试失败——这保证误分类清单不会随词表演化悄悄变化。</p>
 *
 * <p>R2（裁决 W-2）后偏差登记为空集，S17 由 {@link BranchIntentSamples#fixedInR2()} 留痕；
 * S-07 专门钉「归零必须留痕」，防止下代直接把漏判记录删成从未出过错的样子。</p>
 */
@DisplayName("意图样例集路由（S）")
class BranchSampleRoutingTest {

    private final BranchRouter router = new BranchRouter();

    static List<BranchIntentSamples.Sample> samples() {
        return BranchIntentSamples.all();
    }

    @Test
    @DisplayName("S-00 测试集规模满足任务书下限（≥20 条）")
    void sampleSetIsLargeEnough() {
        assertTrue(BranchIntentSamples.sampleCount() >= 20, "实际 " + BranchIntentSamples.sampleCount());
        Set<String> ids = new HashSet<>();
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            assertTrue(ids.add(sample.id()), "样例号重复: " + sample.id());
            assertTrue(sample.text().length() >= 2);
            assertNotNull(sample.goldBranch());
            assertNotNull(sample.goldOutcome());
            assertNotNull(sample.note());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("samples")
    @DisplayName("S-01 逐样例：系统结论等于 gold，或等于已登记偏差")
    void eachSampleMatchesGoldOrRecordedDeviation(BranchIntentSamples.Sample sample) {
        RouteFacts facts = BranchIntentSamples.factsOf(sample);
        BranchLexicon.BranchMatch match = new BranchLexicon().match(facts);
        ChainIntent coarse = BranchIntentSamples.coarseOf(sample);
        RouteDecision decision = router.decide(coarse, sample.stage2Reason(), facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope(),
                BranchRouter.RouteBinding.ALL_BOUND);

        assertNotNull(decision.reasonCode(), sample.id());
        assertTrue(decision.confidence() != null, sample.id());

        BranchIntentSamples.Deviation deviation = BranchIntentSamples.deviations().get(sample.id());
        if (deviation == null) {
            assertEquals(sample.goldBranch(), decision.branch(),
                    sample.id() + " 分支不符: " + decision.line());
            assertEquals(sample.goldOutcome(), decision.outcome(),
                    sample.id() + " 终态不符: " + decision.line());
        } else {
            assertEquals(deviation.actualBranch(), decision.branch().name(),
                    sample.id() + " 偏差已变化（须同步清单）: " + decision.line());
            assertEquals(deviation.actualOutcome(), decision.outcome().name(),
                    sample.id() + " 偏差终态已变化: " + decision.line());
            assertTrue(BranchIntentSamples.CONSERVATIVE.equals(deviation.kind())
                            || BranchIntentSamples.MISS.equals(deviation.kind()),
                    "偏差类型未登记: " + deviation.kind());
        }
    }

    @Test
    @DisplayName("S-02 偏差集合与登记完全对齐（既不多也不漏）")
    void deviationsAreExactlyTheRecordedSet() {
        Set<String> actual = new HashSet<>();
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            RouteFacts facts = BranchIntentSamples.factsOf(sample);
            RouteDecision decision = router.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(),
                    facts, BranchTestPrincipals.user(), BranchTestPrincipals.userScope(),
                    BranchRouter.RouteBinding.ALL_BOUND);
            if (decision.branch() != sample.goldBranch() || decision.outcome() != sample.goldOutcome()) {
                actual.add(sample.id());
            }
        }
        assertEquals(BranchIntentSamples.deviations().keySet(), actual,
                "误分类清单与实际偏差集合不一致：清单外的偏差必须登记，清单内的必须仍然存在");
    }

    @Test
    @DisplayName("S-03 一致率下限（钉住质量，退化即红）")
    void agreementRateHasFloor() {
        int agree = 0;
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            RouteDecision decision = router.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(),
                    BranchIntentSamples.factsOf(sample), BranchTestPrincipals.user(),
                    BranchTestPrincipals.userScope(), BranchRouter.RouteBinding.ALL_BOUND);
            if (decision.branch() == sample.goldBranch() && decision.outcome() == sample.goldOutcome()) {
                agree++;
            }
        }
        int total = BranchIntentSamples.sampleCount();
        assertTrue(agree >= total - 10, "一致行过少: " + agree + "/" + total);
        assertTrue(agree >= 15, "R2 补词表后一致行须≥15（R1 为 14）: " + agree);
    }

    @Test
    @DisplayName("S-04 误分类清单可导出且逐行字段完整（同源件，禁手抄）")
    void checklistExports() {
        String export = BranchIntentSamples.export(router);
        System.out.println("[D67-SAMPLE-SUMMARY] " + BranchIntentSamples.summary(router));
        System.out.println("[D67-SAMPLE-EXPORT-BEGIN]");
        System.out.print(export);
        System.out.println("[D67-SAMPLE-EXPORT-END]");
        assertEquals(BranchIntentSamples.sampleCount(), export.split("\n").length);
        assertEquals(14, BranchIntentSamples.COLUMNS.size());
        for (String line : export.split("\n")) {
            String[] parts = line.split("\\|");
            assertEquals(BranchIntentSamples.COLUMNS.size(), parts.length, "清单列数须与列名一致: " + line);
            for (String part : parts) {
                assertFalse(part.isEmpty(), "清单列禁空位（无值须写显式占位）: " + line);
            }
            int kindIndex = BranchIntentSamples.COLUMNS.indexOf("判定");
            assertEquals(11, kindIndex, "判定列位须与列名表一致: " + BranchIntentSamples.COLUMNS);
            assertTrue(List.of(BranchIntentSamples.AGREE, BranchIntentSamples.CLARIFY_TRIGGERED,
                            BranchIntentSamples.CONSERVATIVE, BranchIntentSamples.MISS)
                    .contains(parts[kindIndex]), "判定列取值非法: " + line);
        }
        assertTrue(BranchIntentSamples.summary(router).contains("recorded=0"), BranchIntentSamples.summary(router));
        assertTrue(BranchIntentSamples.summary(router).contains("fixed=1"), BranchIntentSamples.summary(router));
    }

    @Test
    @DisplayName("S-05 两轴分歧行必须被归因，不得静默按粗轴放行")
    void crossAxisDisagreementIsAlwaysAttributed() {
        int incoherentDispatched = 0;
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            ChainIntent coarse = BranchIntentSamples.coarseOf(sample);
            BranchLexicon.BranchMatch match = new BranchLexicon().match(BranchIntentSamples.factsOf(sample));
            RouteDecision decision = router.decide(coarse, sample.stage2Reason(),
                    BranchIntentSamples.factsOf(sample), BranchTestPrincipals.user(),
                    BranchTestPrincipals.userScope(), BranchRouter.RouteBinding.ALL_BOUND);
            if (decision.outcome() == RouteOutcome.DISPATCHED
                    && !RouteConfidence.coherent(coarse, decision.branch())) {
                incoherentDispatched++;
                assertEquals(ConfidenceLevel.MEDIUM, decision.confidence(), sample.id());
                assertEquals("CONF_AXIS_INCOHERENT", BranchIntentSamples.confidenceReasonOf(sample), sample.id());
            }
            assertNotNull(match.reasonCode(), sample.id());
        }
        assertTrue(incoherentDispatched <= 6, "轴不一致仍放行的行数应受控: " + incoherentDispatched);
        assertTrue(incoherentDispatched >= 1, "本集设计包含轴不一致样本，为 0 说明样例集退化了");
    }

    @Test
    @DisplayName("S-06 清单的把握归因与内核同值（导出列可信，非另起炉灶）")
    void exportConfidenceAttributionAgreesWithKernel() {
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            RouteDecision decision = BranchIntentSamples.decideOf(router, sample);
            assertEquals(decision.confidence(), BranchIntentSamples.resolvedLevelOf(sample),
                    sample.id() + " 把握度取值路径与内核不一致");
            String reason = BranchIntentSamples.confidenceReasonOf(sample);
            assertTrue(reason.startsWith("CONF_"), sample.id() + " " + reason);
        }
    }

    @Test
    @DisplayName("S-07 R2 补词表后 S17 归位，且已修登记在册（归零必须留痕）")
    void s17FixedInR2IsRecorded() {
        BranchIntentSamples.Sample s17 = null;
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            if ("S17".equals(sample.id())) {
                s17 = sample;
            }
        }
        assertNotNull(s17, "样例集须保留 S17，不得因修复而删除条目");

        RouteDecision decision = BranchIntentSamples.decideOf(router, s17);
        assertEquals(BranchIntentSamples.AGREE, BranchIntentSamples.kindOf(s17, decision), decision.line());
        assertEquals(BusinessBranch.KNOWLEDGE_QA, decision.branch(), decision.line());
        assertEquals(RouteOutcome.DISPATCHED, decision.outcome(), decision.line());

        assertTrue(BranchIntentSamples.deviations().isEmpty(),
                "R2 后偏差登记应为空集（历史改登 FIXED_IN_R2）: " + BranchIntentSamples.deviations().keySet());
        assertTrue(BranchIntentSamples.fixedInR2().containsKey("S17"), "已修登记必须保留 S17 说明");
        assertTrue(BranchIntentSamples.fixedInR2().get("S17").contains("W-2"),
                "已修说明须指向裁决项: " + BranchIntentSamples.fixedInR2().get("S17"));

        BranchLexicon.BranchMatch match = new BranchLexicon().match(BranchIntentSamples.factsOf(s17));
        assertFalse(match.conflicted(), "补词后 S17 不应引入分支同现冲突: " + match.candidateNames());
        assertEquals(BranchLexicon.HIT, match.reasonCode(), match.candidateNames());
    }
}
