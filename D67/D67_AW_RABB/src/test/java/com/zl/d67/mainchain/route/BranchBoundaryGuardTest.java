package com.zl.d67.mainchain.route;

import com.zl.d67.common.ResultCode;
import com.zl.d67.mainchain.ChainIntent;
import com.zl.d67.mainchain.ChainVerdict;
import com.zl.d67.rag.model.RagErrorCode;
import com.zl.d67.tool.MaintenanceTicketTool;
import com.zl.d67.tool.SparePartTool;
import com.zl.d67.tool.SpareStockTool;
import com.zl.d67.tool.TicketDraftTool;
import com.zl.d67.tool.ToolOutcome;
import com.zl.d67.tool.meta.ToolDescriptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 边界与越界守卫（源码级尺，D67 路由面）。
 *
 * <p>本件守的是<b>结构约束</b>而不是行为：行为由 R/S/C/Z/X/N 六件负责，
 * 结构约束（不扩契约、不自写权限式、不引 Spring、不碰 MCP 面、不复述词表）
 * 只能靠读源码钉住——这类退化在跑绿之上发生，测试全绿也看不见。</p>
 *
 * <p>扫描前一律剥注释与字符串字面量（{@link RouteSourceScan}），
 * 否则「注释里解释为什么禁止某写法」会被自己的尺判为违规。</p>
 */
@DisplayName("路由边界守卫（G）")
class BranchBoundaryGuardTest {

    private static final List<String> ROUTE_MAIN_FILES = List.of(
            "RouteTarget.java", "BranchAuthRequirement.java", "BusinessBranch.java", "RouteOutcome.java",
            "RouteFacts.java", "BranchLexicon.java", "RouteConfidence.java", "RouteDecision.java",
            "RouteCall.java", "BranchAuthorizer.java", "RouteExecutionReport.java", "BranchExecutors.java",
            "BranchRouter.java", "RouteTable.java", "ServiceBackedBranchExecutors.java");

    private String routePackageCode() throws IOException {
        StringBuilder builder = new StringBuilder();
        for (String[] entry : RouteSourceScan.codeAreaOfPackage()) {
            builder.append(entry[1]).append('\n');
        }
        return builder.toString();
    }

    @Test
    @DisplayName("G-30 在册 15 件齐全且无多余件（新增件必须同时进尺）")
    void rosterIsComplete() throws IOException {
        List<String> actual = RouteSourceScan.fileNamesUnder(RouteSourceScan.routeRoot());
        assertEquals(ROUTE_MAIN_FILES.size(), actual.size(), actual.toString());
        assertEquals(ROUTE_MAIN_FILES.stream().sorted().toList(), actual);
    }

    @Test
    @DisplayName("G-31 路由包零自写权限布尔式（授权判据必须外委 PermissionScope）")
    void noHomeGrownAuthorizationLogic() throws IOException {
        String code = routePackageCode();
        assertEquals(0, RouteSourceScan.countMatches(code,
                "tenantId\\(\\)\\s*\\.\\s*equals\\(|deptId\\(\\)\\s*\\.\\s*equals\\(|deviceScopes\\(\\)\\s*\\.\\s*contains\\("),
                "越权判式必须由既有 PermissionScope 单点给出");
        assertTrue(code.contains("derivedFrom"), "应通过 derivedFrom 校验身份与权限域同源");
        assertTrue(code.contains("deviceVisible"), "应通过 deviceVisible 校验设备可见域");
    }

    @Test
    @DisplayName("G-32 工具名零硬编码，一律取在册常量")
    void noToolNameLiterals() throws IOException {
        String code = routePackageCode();
        assertEquals(0, RouteSourceScan.countMatches(code,
                "\"(get_device_status|search_fault_manual|query_maintenance_ticket|query_spare_part|query_spare_stock|create_ticket_draft)\""));
        assertTrue(code.contains("ToolNames."), "分支绑定工具名须引 ToolNames 常量");
    }

    @Test
    @DisplayName("G-33 Spring 耦合只允许出现在生产适配件这一处接缝")
    void springCouplingIsSingleSeam() throws IOException {
        List<String> springFiles = new ArrayList<>();
        for (String[] entry : RouteSourceScan.codeAreaOfPackage()) {
            assertEquals(0, RouteSourceScan.countMatches(entry[1],
                            "@(Component|Service|Bean|Autowired|Configuration|ConfigurationProperties|ConditionalOnProperty|Value|Resource)\\b"),
                    entry[0] + "：路由面禁 Spring 装配注解（装配留给接线代际）");
            assertEquals(0, RouteSourceScan.countMatches(entry[1], "jakarta\\.annotation"), entry[0]);
            if (entry[1].contains("org.springframework")) {
                springFiles.add(entry[0]);
            }
        }
        assertEquals(List.of("ServiceBackedBranchExecutors.java"), springFiles,
                "原生工具入口需要 Spring AI 的 ToolContext，这一耦合必须被限制在唯一适配件内，内核零耦合");
    }

    @Test
    @DisplayName("G-34 内核不取环境与墙钟，无随机无睡眠（判定必须可复现）")
    void noEnvironmentRandomOrSleep() throws IOException {
        for (String[] entry : RouteSourceScan.codeAreaOfPackage()) {
            String name = entry[0];
            String code = entry[1];
            assertEquals(0, RouteSourceScan.countMatches(code, "System\\.(getenv|getProperty)\\("), name);
            assertEquals(0, RouteSourceScan.countMatches(code, "java\\.util\\.rand\\.|Math\\.random\\("), name);
            assertEquals(0, RouteSourceScan.countMatches(code, "UUID\\.randomUUID|Thread\\.sleep"), name);
            if (!name.equals("ServiceBackedBranchExecutors.java")) {
                assertEquals(0, RouteSourceScan.countMatches(code, "System\\.currentTimeMillis\\("),
                        name + "：内核不得自取墙钟，耗时位由注入时钟统一给出");
            } else {
                assertEquals(1, RouteSourceScan.countMatches(code, "System\\.currentTimeMillis\\("),
                        "历元秒只允许出现在 production 装配面（工作流幂等键需要），且必须是注入位");
                assertTrue(code.contains("epochSecondSupplier"), name);
            }
        }
    }

    @Test
    @DisplayName("G-35 契约面零扩张：冻结枚举规模未被改动")
    void frozenContractsUntouched() {
        assertEquals(7, ToolOutcome.values().length, "线规 §6.3 禁扩 ToolOutcome");
        assertEquals(11, ResultCode.values().length, "禁新增错误码");
        assertTrue(RagErrorCode.values().length >= 20, "RagErrorCode 面不得回退: " + RagErrorCode.values().length);
        assertEquals(5, ChainIntent.values().length, "粗轴枚举本代未扩（新增轴走 BusinessBranch）");
        assertEquals(19, ChainVerdict.values().length, "链结论枚举本代未扩");
    }

    @Test
    @DisplayName("G-36 新轴规模封闭：8/5/6/4，扩值必须同步路由表与样例集")
    void newAxesAreClosed() {
        assertEquals(8, BusinessBranch.values().length);
        assertEquals(5, RouteTarget.values().length);
        assertEquals(6, RouteOutcome.values().length);
        assertEquals(4, BranchAuthRequirement.values().length);
        assertEquals(BusinessBranch.values().length, RouteTable.rows().size(),
                "路由表必须逐分支一行，新增分支不得漏行");
    }

    @Test
    @DisplayName("G-37 不触碰 MCP 面与正式建单口（本代职责只在原生业务面分流）")
    void noMcpOrFormalTicketCoupling() throws IOException {
        String code = routePackageCode();
        assertEquals(0, RouteSourceScan.countMatches(code, "com\\.zl\\.d67\\.mcp"));
        assertEquals(0, RouteSourceScan.countMatches(code, "FormalTicketPort|submitTicket|McpBridge|mcpClient"));
    }

    @Test
    @DisplayName("G-38 无约束集合契约：内核零 Map，适配件仅 ToolContext 入口一处")
    void noUnboundedMapContracts() throws IOException {
        for (String[] entry : RouteSourceScan.codeAreaOfPackage()) {
            if (entry[0].equals("ServiceBackedBranchExecutors.java")) {
                // 既有原生工具的入参类型就是 Map<String, Object>（ToolContext），本代不改工具签名。
                assertEquals(1, RouteSourceScan.countMatches(entry[1], "Map<String,\\s*Object>"),
                        "ToolContext 入口位只允许出现一次，禁向内核扩散");
                continue;
            }
            assertEquals(0, RouteSourceScan.countMatches(entry[1], "Map<String,\\s*Object>"), entry[0]);
            assertEquals(0, RouteSourceScan.countMatches(entry[1], "HashMap<String,\\s*Object>"), entry[0]);
        }
    }

    @Test
    @DisplayName("G-39 生产适配件只装参数不做判定，且身份键取在册常量")
    void serviceAdapterStaysThin() throws IOException {
        String code = RouteSourceScan.codeAreaOf(RouteSourceScan.routeRoot(), "ServiceBackedBranchExecutors.java");
        assertTrue(RouteSourceScan.countMatches(code, "ToolContextKeys\\.") >= 3,
                "工具上下文须用 ToolContextKeys 常量位");
        assertEquals(0, RouteSourceScan.countMatches(code, "\\.put\\(\""), "禁自造上下文键字面量");
        assertEquals(0, RouteSourceScan.countMatches(code, "tenantId\\(\\)\\s*\\.\\s*equals\\("));
        String raw = RouteSourceScan.rawContains(RouteSourceScan.routeRoot(),
                "ServiceBackedBranchExecutors.java", "isToolEnabled")
                ? "isToolEnabled" : null;
        assertTrue(raw != null, "禁用位必须如实回读（T3 的公开 isToolEnabled）");
    }

    @Test
    @DisplayName("G-40 词表单源：越界词面直取 D66 分类器，禁复制第二份")
    void lexiconIsSingleSourceForOutOfScope() throws IOException {
        String code = RouteSourceScan.codeAreaOf(RouteSourceScan.routeRoot(), "BranchLexicon.java");
        assertTrue(code.contains("RuleIntentClassifier.OUT_OF_SCOPE_MARKERS"),
                "越界词表必须引用同一实例，两份清单必然漂移");
        assertEquals(0, RouteSourceScan.countMatches(code, "翻译|赌博|写诗|做饭"),
                "越界词面禁在路由包重复字面量");
    }

    @Test
    @DisplayName("G-41 敏感位不入路由层：无凭据字面量、无身份导出")
    void noCredentialMaterial() throws IOException {
        String code = routePackageCode();
        assertEquals(0, RouteSourceScan.countMatches(code,
                "(?i)\"(bearer|password|api[-_]?key|secret)"));
        assertFalse(RouteSourceScan.codeAreaOf(RouteSourceScan.routeRoot(), "RouteDecision.java")
                .contains("userId()"), "路由结论不得携带身份位（身份只在 RouteCall 透传）");
    }

    @Test
    @DisplayName("G-42 测试面齐全且新类不带代际前缀（线规 §4.6）")
    void testSurfaceIsCompleteAndNamedClean() throws IOException {
        List<String> names = RouteSourceScan.fileNamesUnder(RouteSourceScan.routeTestRoot());
        for (String expected : List.of("BranchRouteTableTest.java", "BranchSampleRoutingTest.java",
                "BranchAuthorizationTest.java", "BranchZeroSideEffectTest.java",
                "BranchConfidenceClarifyTest.java", "BranchRouteDeterminismTest.java",
                "BranchBoundaryGuardTest.java", "BranchIntentSamples.java", "BranchTestPrincipals.java",
                "ScriptedBranchExecutors.java", "RouteSourceScan.java")) {
            assertTrue(names.contains(expected), "缺测试件: " + expected + " 实际" + names);
        }
        for (String name : names) {
            assertFalse(name.matches("^D6\\d.*"), "新测试类不得带代际前缀: " + name);
            if (name.endsWith("Test.java")) {
                String code = RouteSourceScan.codeAreaOf(RouteSourceScan.routeTestRoot(), name);
                assertTrue(RouteSourceScan.countMatches(code, "@Test|@ParameterizedTest") >= 3,
                        "测试件用例过少: " + name);
                assertEquals(0, RouteSourceScan.countMatches(code, "@Disabled|@Ignore"),
                        "本代禁挂起用例: " + name);
            }
        }
    }

    @Test
    @DisplayName("G-43 文档同源件不得各写一份：导出入口在内核，测试只调用")
    void exportsComeFromKernelOnly() throws IOException {
        String table = RouteSourceScan.codeAreaOf(RouteSourceScan.routeRoot(), "RouteTable.java");
        assertTrue(table.contains("tableExport") && table.contains("lexiconExport")
                && table.contains("routeDiagram") && table.contains("selfCheck"));
        int exportSites = 0;
        for (String[] entry : RouteSourceScan.codeAreaOfPackage()) {
            if (!entry[0].equals("RouteTable.java")) {
                exportSites += RouteSourceScan.countMatches(entry[1], "graph TD");
            }
        }
        assertEquals(0, exportSites, "路由图只允许在 RouteTable 单点生成");
    }

    /**
     * G-44（R2 裁决 W-6）：工具开关位的<b>公开读点</b>必须存在，且存在性与 {@code ToolDescriptor} 台账同源。
     *
     * <p>R1 的不舒服之处在这里：T3 有 {@code isToolEnabled()}，T4／T5 没有，于是适配件的
     * {@code supports()} 只能对 T3 回读、对 T4／T5 默认放行。真跑本件即可看到后果——
     * 禁用态下工具自己会返 {@code DISABLED}，但路由终态写的是 {@code DISPATCHED}，
     * 「未接线」与「接线了但办不成」两件事被压成一件。故 W-6 补 getter，本件钉住不再退化。</p>
     */
    @Test
    @DisplayName("G-44 工具开关位有公开读点，且与 ToolDescriptor 台账同源")
    void toolEnableBitsAreReadableAndMatchLedger() {
        MaintenanceTicketTool t3 = new MaintenanceTicketTool(null, null, null, false);
        SparePartTool t4 = new SparePartTool(null, null, null, null, null, null, false);
        SpareStockTool t5 = new SpareStockTool(null, null, false);
        TicketDraftTool t6 = new TicketDraftTool(null, null, null, false);

        assertFalse(t3.isToolEnabled(), "T3 开关位须可回读且为禁用态");
        assertFalse(t4.isToolEnabled(), "R2 补的 T4 开关位读点须存在且如实返回禁用");
        assertFalse(t5.isToolEnabled(), "R2 补的 T5 开关位读点须存在且如实返回禁用");
        assertFalse(t6.isToolEnabled(), "R2 补的 T6 开关位读点须存在且如实返回禁用");

        // 开关位存在性以台账为唯一权威：T1 无开关（ENABLED_KEY_NONE），不得为凑形状假造一个。
        assertFalse(ToolDescriptor.of(BusinessBranch.DEVICE_STATUS.boundToolName()).hasEnabledKey(),
                "T1 在册无禁用位，supports() 对 T1 恒真是事实而非猜测");
        for (BusinessBranch branch : List.of(BusinessBranch.TICKET_QUERY, BusinessBranch.SPARE_MANUAL,
                BusinessBranch.SPARE_STOCK, BusinessBranch.TICKET_DRAFT)) {
            assertTrue(ToolDescriptor.of(branch.boundToolName()).hasEnabledKey(),
                    branch + " 的在册工具应有禁用位: " + branch.boundToolName());
        }

        // 禁用短路先于身份检查与一切读取：null 依赖下仍能拿到显式 DISABLED（非静默空）。
        assertEquals(ToolOutcome.DISABLED, t3.query(
                new MaintenanceTicketTool.TicketArgs("DEV-1", null, null, null), null).outcome());
        assertEquals(ToolOutcome.DISABLED, t4.search(
                new SparePartTool.SparePartArgs("密封圈", "VM-850", null), null).outcome());
        assertEquals(ToolOutcome.DISABLED, t5.search(
                new SpareStockTool.SpareStockArgs("密封圈", "VM-850"), null).outcome());
    }

    /**
     * G-45（R2 裁决 W-7）：{@code BLOCKED_UNBOUND} 与 {@code ToolOutcome.DISABLED} 是同一事实的
     * <b>两个层次</b>的表述，必须成对出现且互不冒充。
     *
     * <p>路由终态说「我没派」，工具结论说「派了但办不成」。若允许把后者写成前者，越权面与故障面
     * 会在同一格混色；若允许把前者写成后者，未接线分支会产生一次真实调用（违反 Z 族不变量）。
     * 本件用真实禁用态工具＋{@code RouteBinding} 把两态同时钉住。</p>
     */
    @Test
    @DisplayName("G-45 未接线终态与工具禁用态成对且不互写")
    void unboundOutcomePairsWithToolDisabledWithoutMerging() {
        SpareStockTool t5 = new SpareStockTool(null, null, false);
        assertEquals(ToolOutcome.DISABLED, t5.search(
                new SpareStockTool.SpareStockArgs("密封圈", "VM-850"), null).outcome(),
                "工具侧禁用事实须为 DISABLED");

        BranchRouter router = new BranchRouter();
        RouteFacts facts = new RouteFacts("密封圈还有多少库存", null, "VM-850", null, "密封圈", null, "s-g45");
        RouteDecision decision = router.decide(ChainIntent.TOOL_LOOKUP, "RULE_HIT", facts,
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope(),
                branch -> branch != BusinessBranch.SPARE_STOCK);

        assertEquals(RouteOutcome.BLOCKED_UNBOUND, decision.outcome(), decision.line());
        assertEquals("ROUTE_TARGET_UNBOUND", decision.reasonCode(), decision.line());
        assertEquals("ROUTE_BLOCKED_UNBOUND", decision.outcome().code(), decision.line());
        assertEquals(BusinessBranch.SPARE_STOCK, decision.branch(), "阻断须保留原分支归因: " + decision.line());
        assertFalse(decision.outcome().name().equals(ToolOutcome.DISABLED.name()),
                "两态字面不得相同，否则清单里读不出是没派还是派了失败");
        assertFalse(router.counters().contains("dispatched=1"),
                "未接线不得计入派发: " + router.counters());
    }
}
