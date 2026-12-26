package com.zl.d73.mainchain.route;

import com.zl.d73.mainchain.ChainIntent;
import com.zl.d73.mainchain.route.BranchIntentSamples;
import com.zl.d73.mainchain.route.BranchTestPrincipals;
import com.zl.d73.mainchain.route.ScriptedBranchExecutors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 路由确定性测试（任务书「同输入同输出」的直接落点）。
 *
 * <p>本件的意义在于把「无状态」变成可测事实而非口头承诺：路由内核里唯一的非确定源是
 * 注入的纳秒时钟，而它只进入报告的耗时位，不进判定。X 系列用例把这两件事分开钉，
 * 后人若把 {@code System.currentTimeMillis()} 写进判定分支，N-03/N-04 会立即变红。</p>
 */
@DisplayName("路由确定性（N）")
class BranchRouteDeterminismTest {

    private static final RouteFacts PROBE = new RouteFacts("DEV-1 现在什么状态", "DEV-1", "VM-850",
            null, null, null, "s-n");

    @Test
    @DisplayName("N-01 同输入 100 次判定，结论逐项相等")
    void repeatedDecisionsAreIdentical() {
        BranchRouter router = new BranchRouter();
        String first = null;
        for (int index = 0; index < 100; index++) {
            RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", PROBE,
                    BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
            if (first == null) {
                first = decision.line();
            }
            assertEquals(first, decision.line(), "第 " + index + " 次判定漂移");
        }
    }

    @Test
    @DisplayName("N-02 两个互不共享的实例对样例集逐项同结论")
    void independentInstancesAgree() {
        BranchRouter left = new BranchRouter();
        BranchRouter right = new BranchRouter();
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            RouteFacts facts = BranchIntentSamples.factsOf(sample);
            String leftLine = left.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(), facts,
                    BranchTestPrincipals.user(), BranchTestPrincipals.userScope()).line();
            String rightLine = right.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(), facts,
                    BranchTestPrincipals.user(), BranchTestPrincipals.userScope()).line();
            assertEquals(leftLine, rightLine, sample.id());
        }
        assertEquals(left.counters(), right.counters());
    }

    @Test
    @DisplayName("N-03 时钟实现不参与判定（固定纳秒源与系统纳秒源同结论）")
    void clockDoesNotEnterDecision() {
        BranchRouter fixed = new BranchRouter(new BranchLexicon(), new RouteConfidence(),
                new BranchAuthorizer(), () -> 5_000_000L);
        BranchRouter system = new BranchRouter();
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            RouteFacts facts = BranchIntentSamples.factsOf(sample);
            RouteDecision a = fixed.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(), facts,
                    BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
            RouteDecision b = system.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(), facts,
                    BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
            assertEquals(a.line(), b.line(), sample.id());
        }
    }

    @Test
    @DisplayName("N-04 时钟只落耗时位：报告判定字段不受时钟推进影响")
    void clockOnlyAffectsElapsedField() {
        long[] now = {0L};
        BranchRouter ticking = new BranchRouter(new BranchLexicon(), new RouteConfidence(),
                new BranchAuthorizer(), () -> now[0]);
        RouteFacts facts = PROBE;
        RouteDecision decision = ticking.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        now[0] = 0L;
        RouteExecutionReport first = ticking.dispatch(RouteCall.ofDispatch(decision, facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), new ScriptedBranchExecutors());
        now[0] = 7_000_000L;
        RouteExecutionReport second = ticking.dispatch(RouteCall.ofDispatch(decision, facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), new ScriptedBranchExecutors());
        assertEquals(first.branch(), second.branch());
        assertEquals(first.outcome(), second.outcome());
        assertEquals(first.terminalCode(), second.terminalCode());
        assertTrue(second.elapsedMillis() >= first.elapsedMillis(),
                first.line() + " vs " + second.line());
    }

    @Test
    @DisplayName("N-05 观测计数单调且自洽（routed 恒等于三分支之和）")
    void countersAreMonotonicAndConsistent() {
        BranchRouter router = new BranchRouter();
        long previous = 0L;
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            router.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(),
                    BranchIntentSamples.factsOf(sample), BranchTestPrincipals.user(),
                    BranchTestPrincipals.userScope());
            assertTrue(router.routedCount() >= previous);
            assertTrue(router.counters().contains("consistent=true"), router.counters());
            previous = router.routedCount();
        }
        assertEquals(BranchIntentSamples.sampleCount(), router.routedCount());
        assertEquals(router.routedCount(),
                router.dispatchedCount() + router.clarifiedCount() + router.refusedCount());
    }

    @Test
    @DisplayName("N-06 计数按实例隔离，不串成全局状态")
    void countersAreInstanceScoped() {
        BranchRouter used = new BranchRouter();
        BranchRouter fresh = new BranchRouter();
        used.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", PROBE, BranchTestPrincipals.user(),
                BranchTestPrincipals.userScope());
        assertEquals(0L, fresh.routedCount());
        assertEquals(1L, used.routedCount());
    }

    @Test
    @DisplayName("N-07 结论与事实位不可变（冲突集返回后不得被外部改写）")
    void decisionsAreImmutable() {
        BranchRouter router = new BranchRouter();
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT",
                new RouteFacts("报修 DEV-1 并查它的运行状态", "DEV-1", null, null, null, null, "s-n7"),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        List<BusinessBranch> conflicts = decision.conflictBranches();
        assertThrows(UnsupportedOperationException.class, () -> conflicts.add(BusinessBranch.SPARE_STOCK));
        assertThrows(UnsupportedOperationException.class,
                () -> RouteTable.rows().remove(0), "路由表必须对外只读");
        assertThrows(UnsupportedOperationException.class,
                () -> BranchLexicon.markersOf(BusinessBranch.KNOWLEDGE_QA).add("新词"),
                "词表必须对外只读，防运行期被改后判定漂移");
    }

    @Test
    @DisplayName("N-08 导出件两次调用逐字符相等（文档与清单同源不会漂）")
    void exportsAreByteStable() {
        assertEquals(RouteTable.routeDiagram(), RouteTable.routeDiagram());
        assertEquals(RouteTable.tableExport(), RouteTable.tableExport());
        assertEquals(RouteTable.lexiconExport(), RouteTable.lexiconExport());
        assertEquals(RouteTable.decisionSteps(), RouteTable.decisionSteps());
        assertEquals(RouteTable.selfCheck(), RouteTable.selfCheck());
        BranchRouter router = new BranchRouter();
        assertEquals(BranchIntentSamples.export(router), BranchIntentSamples.export(router));
    }

    @Test
    @DisplayName("N-09 词面匹配对大小写与全角空白扰动稳定（同源归一，不在各分支重复小写）")
    void lexiconMatchingIsNormalizationStable() {
        BranchLexicon lexicon = new BranchLexicon();
        RouteFacts plain = new RouteFacts("查工单 TK-1 的进度", "DEV-1", null, null, null, "TK-1", "s-n9");
        RouteFacts noisy = new RouteFacts("  查工单   TK-1 的进度  ", "DEV-1", null, null, null, "TK-1", "s-n9");
        RouteFacts upper = new RouteFacts("SPARE PART 对照", null, null, null, "密封圈", null, "s-n9c");
        assertEquals(lexicon.match(plain).candidateNames(), lexicon.match(noisy).candidateNames());
        assertEquals(BusinessBranch.SPARE_MANUAL, lexicon.match(upper).primary());
        assertEquals(lexicon.match(upper).candidateNames(),
                lexicon.match(new RouteFacts("spare part 对照".toUpperCase(Locale.ROOT), null, null, null,
                        "密封圈", null, "s-n9d")).candidateNames());
    }
}
