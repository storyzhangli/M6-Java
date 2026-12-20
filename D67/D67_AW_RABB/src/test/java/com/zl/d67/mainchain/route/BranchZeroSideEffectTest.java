package com.zl.d67.mainchain.route;

import com.zl.d67.device.model.ConfidenceLevel;
import com.zl.d67.mainchain.ChainIntent;
import com.zl.d67.mainchain.ChainVerdict;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「拒绝即零副作用」测试（D60 R2 验收项在 D67 的对应落点）。
 *
 * <p>要求原文是「拒绝时 MCP Bridge 和业务查询均未执行」。D67 没有 MCP 面（D62/D63 已完成），
 * 对应物是<b>业务工具与工作流</b>，因此本件用替身计数直接断言「七路全零」，
 * 而不是靠日志行数推断——日志只能证明「没打印」，不能证明「没调用」。</p>
 *
 * <p>结构性保证在 {@code BranchRouter#dispatch}：拒绝结论连执行面的门都不进。
 * 本件同时钉住这条结构，使后人把 dispatch 改成「先派发再判结论」时立即变红。</p>
 */
@DisplayName("拒绝零副作用（Z）")
class BranchZeroSideEffectTest {

    private final BranchRouter router = new BranchRouter();

    private RouteFacts facts(String text, String serial) {
        return new RouteFacts(text, serial, "VM-850", null, null, null, "s-z");
    }

    @Test
    @DisplayName("Z-01 越界拒绝：七路执行体全零")
    void outOfScopeRefusalCallsNothing() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteDecision decision = router.decide(ChainIntent.OUT_OF_SCOPE, "RULE_HIT",
                facts("今天天气怎么样", null), BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.DENIED_OUT_OF_SCOPE, decision.outcome(), decision.line());
        router.dispatch(RouteCall.ofRefusal(decision, facts("今天天气怎么样", null),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), executors);
        assertEquals(0, executors.totalCallCount(), "越界拒绝不得触达任何执行面");
    }

    @Test
    @DisplayName("Z-02 未授权拒绝：业务面零调用")
    void unauthorizedRefusalCallsNothing() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT",
                facts("DEV-9 现在什么状态", "DEV-9"), BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decision.outcome(), decision.line());
        router.dispatch(RouteCall.ofRefusal(decision, facts("DEV-9 现在什么状态", "DEV-9"),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), executors);
        assertEquals(0, executors.businessCallCount());
        assertEquals(0, executors.times(BusinessBranch.CLARIFY));
    }

    @Test
    @DisplayName("Z-03 主链前置阻断结论：同样零调用")
    void chainPreconditionBlockCallsNothing() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteDecision blocked = RouteDecision.refusal(RouteOutcome.BLOCKED_CHAIN_PRECONDITION,
                BusinessBranch.DEVICE_STATUS, ConfidenceLevel.LOW, ChainIntent.UNKNOWN,
                "ROUTE_CHAIN_SCOPE_DENIED");
        router.dispatch(RouteCall.ofRefusal(blocked, facts("DEV-9 现在什么状态", "DEV-9"), null, null), executors);
        assertEquals(0, executors.totalCallCount());
        assertFalse(blocked.executesBusinessSide());
    }

    @Test
    @DisplayName("Z-04 执行面未接线：落阻断而非降级，且零调用")
    void unboundTargetBlocksInsteadOfDowngrading() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteFacts facts = facts("密封圈 O 型圈的库存还有多少", null);
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope(), BranchRouter.RouteBinding.NONE_BOUND);
        assertEquals(RouteOutcome.BLOCKED_UNBOUND, decision.outcome(), decision.line());
        assertEquals("ROUTE_TARGET_UNBOUND", decision.reasonCode());
        router.dispatch(RouteCall.ofRefusal(decision, facts, BranchTestPrincipals.user(),
                BranchTestPrincipals.userScope()), executors);
        assertEquals(0, executors.businessCallCount(), "未接线绝不允许改走问答面");
    }

    @Test
    @DisplayName("Z-05 澄清态：只走澄清一路，业务面零调用")
    void clarifyTouchesOnlyClarificationSide() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteFacts facts = facts("工单进度到哪了", null);
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.CLARIFY_REQUIRED, decision.outcome(), decision.line());
        RouteExecutionReport report = router.dispatch(RouteCall.ofRefusal(decision, facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), executors);
        assertEquals(0, executors.businessCallCount());
        assertEquals(1, executors.times(BusinessBranch.CLARIFY));
        assertEquals(RouteTarget.CLARIFICATION, report.target());
        assertTrue(report.summary().contains("？") || report.summary().endsWith("。"), report.summary());
    }

    @Test
    @DisplayName("Z-06 放行 T1：仅设备状态一路为 1，其余六路为 0")
    void dispatchTouchesExactlyOneBranch() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteFacts facts = facts("DEV-1 现在什么状态", "DEV-1");
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.DISPATCHED, decision.outcome(), decision.line());
        router.dispatch(RouteCall.ofDispatch(decision, facts, BranchTestPrincipals.user(),
                BranchTestPrincipals.userScope()), executors);
        assertEquals(1, executors.times(BusinessBranch.DEVICE_STATUS));
        assertEquals(0, executors.times(BusinessBranch.KNOWLEDGE_QA));
        assertEquals(0, executors.times(BusinessBranch.TICKET_QUERY));
        assertEquals(0, executors.times(BusinessBranch.SPARE_MANUAL));
        assertEquals(0, executors.times(BusinessBranch.SPARE_STOCK));
        assertEquals(0, executors.times(BusinessBranch.TICKET_DRAFT));
        assertEquals(0, executors.times(BusinessBranch.CLARIFY));
        assertEquals(1, executors.businessCallCount());
    }

    @Test
    @DisplayName("Z-07 放行工单查询：只调 T3 一支，且与设备状态互斥")
    void ticketQueryDispatchIsIsolated() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteFacts facts = new RouteFacts("查工单 TK-2026-031 的进度", "DEV-1", null, null, null,
                "TK-2026-031", "s-z07");
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(BusinessBranch.TICKET_QUERY, decision.branch(), decision.line());
        router.dispatch(RouteCall.ofDispatch(decision, facts, BranchTestPrincipals.user(),
                BranchTestPrincipals.userScope()), executors);
        assertEquals(1, executors.times(BusinessBranch.TICKET_QUERY));
        assertEquals(0, executors.times(BusinessBranch.DEVICE_STATUS));
        assertEquals(com.zl.d67.tool.ToolNames.QUERY_MAINTENANCE_TICKET, decision.toolName(),
                "派发到哪一支必须可从结论直接读出，禁靠计数反推");
    }

    @Test
    @DisplayName("Z-08 放行写面：工作流一路为 1，且 sideEffectWritten 如实回写")
    void writeDispatchReportsEffectHonestly() {
        RouteFacts facts = facts("报修 DEV-2，主轴过热", "DEV-2");
        RouteDecision decision = router.decide(ChainIntent.TICKET_DRAFT, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.DISPATCHED, decision.outcome(), decision.line());

        ScriptedBranchExecutors noEffect = new ScriptedBranchExecutors();
        RouteExecutionReport drafted = router.dispatch(RouteCall.ofDispatch(decision, facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), noEffect);
        assertEquals(1, noEffect.times(BusinessBranch.TICKET_DRAFT));
        assertFalse(drafted.sideEffectWritten(), "替身默认不写库，报告位必须如实");

        ScriptedBranchExecutors withEffect = new ScriptedBranchExecutors(Set.of(), "SUCCESS", true);
        RouteExecutionReport written = router.dispatch(RouteCall.ofDispatch(decision, facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), withEffect);
        assertTrue(written.sideEffectWritten());
        assertTrue(written.executed());
    }

    @Test
    @DisplayName("Z-09 报告位与替身计数一致：executed 为真当且仅当该路被调用")
    void reportAgreesWithCallCount() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteFacts facts = facts("主轴温度报警怎么处理", null);
        RouteDecision decision = router.decide(ChainIntent.KNOWLEDGE_QA, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        RouteExecutionReport report = router.dispatch(RouteCall.ofDispatch(decision, facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), executors);
        assertEquals(report.executed() ? 1 : 0, executors.times(BusinessBranch.KNOWLEDGE_QA));
        assertEquals("u-1", executors.principalAt(BusinessBranch.KNOWLEDGE_QA), "执行体必须拿到服务端身份");
        assertTrue(report.line().contains("KNOWLEDGE_QA"), report.line());
    }

    @Test
    @DisplayName("Z-10 样例集全量跑：非放行行数与业务调用总数互为 0")
    void wholeSampleSetNeverLeaksOnRefusal() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        int nonDispatched = 0;
        for (BranchIntentSamples.Sample sample : BranchIntentSamples.all()) {
            RouteFacts facts = BranchIntentSamples.factsOf(sample);
            RouteDecision decision = router.decide(BranchIntentSamples.coarseOf(sample), sample.stage2Reason(),
                    facts, BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
            AuthAndScope carrier = new AuthAndScope(decision, facts);
            RouteExecutionReport report = router.dispatch(carrier.call(), executors);
            if (decision.outcome() != RouteOutcome.DISPATCHED) {
                nonDispatched++;
                assertFalse(report.executed() && decision.isRefusal(), sample.id());
            }
        }
        assertTrue(nonDispatched >= 8, "样例集应包含足量非放行行: " + nonDispatched);
        // 业务调用数只可能来自放行行，绝不来自拒绝行——两者相加不应超过放行行数。
        assertTrue(executors.businessCallCount() <= BranchIntentSamples.sampleCount() - nonDispatched,
                "业务调用数超过放行行数: " + executors.businessCallCount());
    }

    /** 按结论形态选择放行/拒绝态调用载体（拒绝态身份可缺席，放行态强制在场）。 */
    private record AuthAndScope(RouteCall call) {
        AuthAndScope(RouteDecision decision, RouteFacts facts) {
            this(decision.executesBusinessSide()
                    ? RouteCall.ofDispatch(decision, facts, BranchTestPrincipals.user(),
                    BranchTestPrincipals.userScope())
                    : RouteCall.ofRefusal(decision, facts, BranchTestPrincipals.user(),
                    BranchTestPrincipals.userScope()));
        }
    }

    @Test
    @DisplayName("Z-11 放行态缺执行面：抛错而非静默丢弃")
    void dispatchWithoutExecutorsFailsLoud() {
        RouteFacts facts = facts("DEV-1 现在什么状态", "DEV-1");
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertThrows(IllegalStateException.class, () -> router.dispatch(
                RouteCall.ofDispatch(decision, facts, BranchTestPrincipals.user(),
                        BranchTestPrincipals.userScope()), null));
    }

    @Test
    @DisplayName("Z-12 判定与派发不一致（放行却无支持面）：抛错而非换面")
    void dispatchRefusesSilentBranchSwap() {
        RouteFacts facts = facts("DEV-1 现在什么状态", "DEV-1");
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        ScriptedBranchExecutors unsupported = new ScriptedBranchExecutors(
                Set.of(BusinessBranch.DEVICE_STATUS),
                "SUCCESS", false);
        assertThrows(IllegalStateException.class, () -> router.dispatch(
                RouteCall.ofDispatch(decision, facts, BranchTestPrincipals.user(),
                        BranchTestPrincipals.userScope()), unsupported));
        assertEquals(0, unsupported.businessCallCount());
    }

    @Test
    @DisplayName("Z-13 主链结论白名单恰为 9 值：链已拒的结论不得被路由救活")
    void chainVerdictWhitelistIsClosed() {
        assertEquals(9, BranchRouter.ROUTABLE_VERDICTS.size());
        assertTrue(BranchRouter.chainAllowsRouting(ChainVerdict.ANSWERED));
        assertTrue(BranchRouter.chainAllowsRouting(ChainVerdict.NEEDS_CLARIFICATION));
        assertTrue(BranchRouter.chainAllowsRouting(ChainVerdict.HANDOFF_TOOL));
        assertFalse(BranchRouter.chainAllowsRouting(ChainVerdict.SCOPE_DENIED), "身份/权限类结论不可被下游翻案");
        assertFalse(BranchRouter.chainAllowsRouting(null));
        int routable = 0;
        for (ChainVerdict verdict : ChainVerdict.values()) {
            if (BranchRouter.chainAllowsRouting(verdict)) {
                routable++;
            }
        }
        assertEquals(9, routable, "白名单命中数与声明值不符（ChainVerdict 面可能已扩）");
    }

    @Test
    @DisplayName("Z-14 粗轴到分支的保守映射覆盖全部 5 值且不产 null")
    void intentMappingIsTotal() {
        assertEquals(5, ChainIntent.values().length);
        for (ChainIntent intent : ChainIntent.values()) {
            assertTrue(BranchRouter.branchOfIntent(intent) != null);
        }
        assertEquals(BusinessBranch.CLARIFY, BranchRouter.branchOfIntent(null));
        assertEquals(BusinessBranch.CLARIFY, BranchRouter.branchOfIntent(ChainIntent.UNKNOWN));
        assertEquals(BusinessBranch.OUT_OF_SCOPE_REJECT, BranchRouter.branchOfIntent(ChainIntent.OUT_OF_SCOPE));
    }
}
