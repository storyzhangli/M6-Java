package com.zl.d67.mainchain.route;

import com.zl.d67.access.AuthContext;
import com.zl.d67.access.PermissionScope;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 部门与设备授权判定测试（D60 R2 两条 P0 的同类补修在 D67 的落点）。
 *
 * <p>本代纪律：<b>路由层不写任何一条自己的布尔权限式</b>，判定一律委托既有
 * {@link PermissionScope#derivedFrom(AuthContext)} 与 {@code deviceVisible}，
 * 因此「PermissionScope 与设备查询路径同判据」由构造保证，并由 C-17 反向钉住。
 * 同时覆盖 fail-closed 三态：身份缺失、权限域缺失、身份与权限域错主。</p>
 */
@DisplayName("路由授权判定（C）")
class BranchAuthorizationTest {

    private final BranchRouter router = new BranchRouter();

    private RouteDecision decide(String text, String serial, AuthContext auth, PermissionScope scope) {
        return router.decide(com.zl.d67.mainchain.ChainIntent.TOOL_LOOKUP, "RULE_HIT",
                new RouteFacts(text, serial, "VM-850", null, null, null, "s-c"),
                auth, scope, BranchRouter.RouteBinding.ALL_BOUND);
    }

    @Test
    @DisplayName("C-01 同身份同租户同可见设备：正常放行并记录身份")
    void samePrincipalSameTenantProceeds() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteDecision decision = decide("DEV-1 现在什么状态", "DEV-1",
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        RouteExecutionReport report = router.dispatch(RouteCall.ofDispatch(decision,
                new RouteFacts("DEV-1 现在什么状态", "DEV-1", "VM-850", null, null, null, "s-c"),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), executors);
        assertEquals(RouteOutcome.DISPATCHED, decision.outcome(), decision.line());
        assertTrue(report.executed());
        assertEquals("u-1", executors.principalAt(BusinessBranch.DEVICE_STATUS));
        assertEquals(1, executors.times(BusinessBranch.DEVICE_STATUS));
    }

    @Test
    @DisplayName("C-02 同租户但设备不在本人可见域：拒绝")
    void sameTenantForeignDeviceDenied() {
        RouteDecision decision = decide("DEV-3 现在什么状态", "DEV-3",
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decision.outcome(), decision.line());
        assertEquals(BranchAuthorizer.REASON_DEVICE_NOT_VISIBLE, decision.reasonCode());
    }

    @Test
    @DisplayName("C-03 跨租户（设备号同名也拒）：拒绝")
    void crossTenantDeniedEvenWithSameSerial() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteDecision decision = decide("DEV-1 现在什么状态", "DEV-1",
                BranchTestPrincipals.foreignTenant(), BranchTestPrincipals.foreignTenantScope());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decision.outcome(), decision.line());
        router.dispatch(RouteCall.ofRefusal(decision,
                new RouteFacts("DEV-1 现在什么状态", "DEV-1", "VM-850", null, null, null, "s-c"),
                BranchTestPrincipals.foreignTenant(), BranchTestPrincipals.foreignTenantScope()), executors);
        assertEquals(0, executors.businessCallCount());
    }

    @Test
    @DisplayName("C-04 跨部门（同租户）：拒绝，且拒绝原因指向设备可见域")
    void crossDepartmentDenied() {
        RouteDecision decision = decide("DEV-1 现在什么状态", "DEV-1",
                BranchTestPrincipals.other(), BranchTestPrincipals.otherScope());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decision.outcome(), decision.line());
        assertEquals(BranchAuthorizer.REASON_DEVICE_NOT_VISIBLE, decision.reasonCode(),
                "部门差异必须经 deviceScopes 落到同一判据，不得另立部门布尔式");
    }

    @Test
    @DisplayName("C-05 身份缺失：fail-closed 拒绝且不进业务面")
    void absentIdentityFailsClosed() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteDecision decision = router.decide(com.zl.d67.mainchain.ChainIntent.TOOL_LOOKUP, "RULE_HIT",
                new RouteFacts("DEV-1 现在什么状态", "DEV-1", null, null, null, null, "s-c"),
                null, BranchTestPrincipals.userScope(), BranchRouter.RouteBinding.ALL_BOUND);
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decision.outcome(), decision.line());
        assertEquals(BranchAuthorizer.REASON_AUTH_ABSENT, decision.reasonCode());
        router.dispatch(RouteCall.ofRefusal(decision,
                new RouteFacts("DEV-1 现在什么状态", "DEV-1", null, null, null, null, "s-c"),
                null, null), executors);
        assertEquals(0, executors.businessCallCount());
    }

    @Test
    @DisplayName("C-06 权限域缺失：同样 fail-closed（不因 enabled=false 而放行）")
    void absentScopeFailsClosed() {
        RouteDecision decision = router.decide(com.zl.d67.mainchain.ChainIntent.TOOL_LOOKUP, "RULE_HIT",
                new RouteFacts("DEV-1 现在什么状态", "DEV-1", null, null, null, null, "s-c"),
                BranchTestPrincipals.user(), null, BranchRouter.RouteBinding.ALL_BOUND);
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decision.outcome(), decision.line());
        assertEquals(BranchAuthorizer.REASON_AUTH_ABSENT, decision.reasonCode());
    }

    @Test
    @DisplayName("C-07 身份与权限域错主（A 身份＋B 域）：拒绝并给出错主归因")
    void mismatchedIdentityAndScopeDenied() {
        RouteDecision decision = decide("DEV-3 现在什么状态", "DEV-3",
                BranchTestPrincipals.mismatchedAuth(), BranchTestPrincipals.mismatchedScope());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decision.outcome(), decision.line());
        assertEquals(BranchAuthorizer.REASON_NOT_SAME_ORIGIN, decision.reasonCode(),
                "错主组合必须先于设备可见性被看见，否则 stdio 直调可用他人域自证");
    }

    @Test
    @DisplayName("C-08 设备号字面 \"*\" 不得自证通配")
    void wildcardLiteralInRequestDoesNotSelfProve() {
        RouteDecision decision = decide("DEV-1 现在什么状态", "*",
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decision.outcome(), decision.line());
        assertEquals(BranchAuthorizer.REASON_DEVICE_NOT_VISIBLE, decision.reasonCode());
    }

    @Test
    @DisplayName("C-09 授权集合含哨兵的用户：全设备可见（沿用既有代数，不另立判据）")
    void sentinelGrantsDeviceVisibility() {
        RouteDecision decision = decide("DEV-9 现在什么状态", "DEV-9",
                BranchTestPrincipals.wide(), BranchTestPrincipals.wideScope());
        assertEquals(RouteOutcome.DISPATCHED, decision.outcome(), decision.line());
    }

    @Test
    @DisplayName("C-10 管理员租户内 bypass 部门与设备，跨租户仍拒")
    void adminBypassIsTenantBounded() {
        assertEquals(RouteOutcome.DISPATCHED, decide("DEV-9 现在什么状态", "DEV-9",
                BranchTestPrincipals.admin(), BranchTestPrincipals.adminScope()).outcome());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decide("DEV-9 现在什么状态", "DEV-9",
                BranchTestPrincipals.admin(), BranchTestPrincipals.foreignTenantScope()).outcome());
    }

    @Test
    @DisplayName("C-11 写面授权：可见设备放行建草稿，不可见设备拒绝且未调用工作流")
    void writeBranchHonoursSameJudgement() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteFacts facts = new RouteFacts("报修 DEV-2，主轴过热", "DEV-2", null, null, null, null, "s-c11");
        RouteDecision allowed = router.decide(com.zl.d67.mainchain.ChainIntent.TICKET_DRAFT, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope(),
                BranchRouter.RouteBinding.ALL_BOUND);
        assertEquals(RouteOutcome.DISPATCHED, allowed.outcome(), allowed.line());
        router.dispatch(RouteCall.ofDispatch(allowed, facts, BranchTestPrincipals.user(),
                BranchTestPrincipals.userScope()), executors);
        assertEquals(1, executors.times(BusinessBranch.TICKET_DRAFT));

        ScriptedBranchExecutors guarded = new ScriptedBranchExecutors();
        RouteFacts foreign = new RouteFacts("报修 DEV-3，主轴过热", "DEV-3", null, null, null, null, "s-c11");
        RouteDecision denied = router.decide(com.zl.d67.mainchain.ChainIntent.TICKET_DRAFT, "RULE_HIT", foreign,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope(),
                BranchRouter.RouteBinding.ALL_BOUND);
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, denied.outcome(), denied.line());
        router.dispatch(RouteCall.ofRefusal(denied, foreign, BranchTestPrincipals.user(),
                BranchTestPrincipals.userScope()), guarded);
        assertEquals(0, guarded.times(BusinessBranch.TICKET_DRAFT), "被拒的建单请求绝不允许触到工作流");
    }

    @Test
    @DisplayName("C-12 写面缺设备号：走澄清而不是猜一个设备建单")
    void writeBranchWithoutDeviceClarifies() {
        ScriptedBranchExecutors executors = new ScriptedBranchExecutors();
        RouteDecision decision = router.decide(com.zl.d67.mainchain.ChainIntent.TICKET_DRAFT, "RULE_HIT",
                new RouteFacts("帮我建单", null, null, null, null, null, "s-c12"),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope(),
                BranchRouter.RouteBinding.ALL_BOUND);
        assertEquals(RouteOutcome.CLARIFY_REQUIRED, decision.outcome(), decision.line());
        assertEquals("ROUTE_CLARIFY_FACT_MISSING", decision.reasonCode());
        router.dispatch(RouteCall.ofRefusal(decision,
                new RouteFacts("帮我建单", null, null, null, null, null, "s-c12"),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope()), executors);
        assertEquals(0, executors.times(BusinessBranch.TICKET_DRAFT));
        assertEquals(1, executors.times(BusinessBranch.CLARIFY));
    }

    @Test
    @DisplayName("C-13 同一问题换身份得到不同结论（证明授权位真的参与判定）")
    void sameRequestDifferentPrincipalDifferentVerdict() {
        RouteDecision owner = decide("DEV-1 现在什么状态", "DEV-1",
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        RouteDecision stranger = decide("DEV-1 现在什么状态", "DEV-1",
                BranchTestPrincipals.other(), BranchTestPrincipals.otherScope());
        assertEquals(RouteOutcome.DISPATCHED, owner.outcome());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, stranger.outcome());
        assertNotEquals(owner.reasonCode(), stranger.reasonCode());
    }

    @Test
    @DisplayName("C-14 问答轨只要求租户在场：跨租户用户可读知识库，但不因此获得设备可见性")
    void knowledgeBranchNeedsTenantOnly() {
        RouteDecision decision = router.decide(com.zl.d67.mainchain.ChainIntent.KNOWLEDGE_QA, "RULE_HIT",
                new RouteFacts("E14 故障怎么处理", null, null, "E14", null, null, "s-c14"),
                BranchTestPrincipals.foreignTenant(), BranchTestPrincipals.foreignTenantScope(),
                BranchRouter.RouteBinding.ALL_BOUND);
        assertEquals(RouteOutcome.DISPATCHED, decision.outcome(), decision.line());
        assertEquals(RouteTarget.MAIN_CHAIN_RAG, decision.target());
        assertEquals(RouteOutcome.DENIED_UNAUTHORIZED, decide("DEV-1 现在什么状态", "DEV-1",
                BranchTestPrincipals.foreignTenant(), BranchTestPrincipals.foreignTenantScope()).outcome());
    }

    @Test
    @DisplayName("C-15 双身份并发判定无串线（各 200 次）")
    void concurrentPrinciplesDoNotCrossTalk() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<List<RouteOutcome>> ownerTask = () -> {
                List<RouteOutcome> outcomes = new java.util.ArrayList<>();
                for (int index = 0; index < 200; index++) {
                    outcomes.add(decide("DEV-1 现在什么状态", "DEV-1",
                            BranchTestPrincipals.user(), BranchTestPrincipals.userScope()).outcome());
                }
                return outcomes;
            };
            Callable<List<RouteOutcome>> strangerTask = () -> {
                List<RouteOutcome> outcomes = new java.util.ArrayList<>();
                for (int index = 0; index < 200; index++) {
                    outcomes.add(decide("DEV-1 现在什么状态", "DEV-1",
                            BranchTestPrincipals.other(), BranchTestPrincipals.otherScope()).outcome());
                }
                return outcomes;
            };
            Future<List<RouteOutcome>> owner = pool.submit(ownerTask);
            Future<List<RouteOutcome>> stranger = pool.submit(strangerTask);
            List<RouteOutcome> ownerOutcomes = owner.get(30, TimeUnit.SECONDS);
            List<RouteOutcome> strangerOutcomes = stranger.get(30, TimeUnit.SECONDS);
            assertEquals(200, ownerOutcomes.size());
            assertTrue(ownerOutcomes.stream().allMatch(RouteOutcome.DISPATCHED::equals), "u-1 出现非放行结论");
            assertTrue(strangerOutcomes.stream().allMatch(RouteOutcome.DENIED_UNAUTHORIZED::equals),
                    "u-2 出现放行结论＝身份串线");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("C-16 拒绝结论绝不出追问文本以外的业务信息（防存在性泄漏）")
    void refusalDoesNotLeakExistence() {
        RouteDecision decision = decide("DEV-3 现在什么状态", "DEV-3",
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope());
        assertTrue(decision.isRefusal(), decision.line());
        assertTrue(decision.clarifyQuestion() == null, "越权拒绝不得携带追问（追问会暴露该设备可谈）");
        assertFalse(decision.line().contains("u-1"), "导出行禁含身份：" + decision.line());
    }

    @Test
    @DisplayName("C-17 与既有设备可见性判据同结论（路由层零自写权限式的反向钉）")
    void sameJudgementAsDeviceVisibility() {
        List<String> serials = List.of("DEV-1", "DEV-2", "DEV-3", "DEV-9", "*");
        for (String serial : serials) {
            PermissionScope scope = BranchTestPrincipals.userScope();
            boolean visible = scope.deviceVisible(serial);
            RouteDecision decision = decide("DEV 现在什么状态", serial,
                    BranchTestPrincipals.user(), scope);
            assertEquals(visible, decision.outcome() == RouteOutcome.DISPATCHED,
                    "路由结论与 deviceVisible 必须逐设备一致: " + serial);
        }
        assertFalse(BranchTestPrincipals.userScope().deviceVisible(null), "空设备号不自证可见");
    }
}
