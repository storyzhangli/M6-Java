/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D72_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */package com.zl.d72.mcp;

import com.zl.d72.mcp.McpClientAssemblyFixture;
import com.zl.d72.tool.ToolNames;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 前置（run-config 在册）：①MySQL 在听且 {@code one_auth_principal} 有 d54e2eUser 可用行；
 * ②pgvector 口令环境变量在册（生产最小容器的 fail-fast 校验项）；③语料 classpath 件齐备。
 * 结论口径：本件断言的是"跨进程真链"，与结构臂（ConsistencyTest）互不顶替。
 */
@EnabledIfSystemProperty(named = "d72.r2.process", matches = "true")
@Timeout(value = 6, unit = TimeUnit.MINUTES)
class NativeToolsProductionChainTest {

    /** 真身份来自 one_auth_principal 存量行（只读取用，禁在本件写入任何数据）。 */
    private static final String BIND_USER = "d54e2eUser";
    private static final String BIND_TENANT = "D54E2E";

    private static final Duration REQ = Duration.ofSeconds(45);
    private static final Duration INIT = Duration.ofSeconds(120);

    private static List<String> prodArgs(String... extra) {
        List<String> base = new java.util.ArrayList<>(List.of(
                "-Dd72.mcp.enabled=true",
                "-Dd72.mcp.transport=stdio",
                "-Dd72.mcp.native-tools.enabled=true",
                "-Dd72.mcp.device-tool.enabled=false",
                "-D" + McpLocalProperties.SYS_PROP_PREFIX + "device-tool.bind-user-id=" + BIND_USER,
                "-D" + McpLocalProperties.SYS_PROP_PREFIX + "device-tool.bind-tenant-id=" + BIND_TENANT));
        base.addAll(List.of(extra));
        return base;
    }

    private static McpLocalClient.Session open(List<String> props, CopyOnWriteArrayList<String> err) {
        return McpLocalClient.newSession(props, err::add, REQ, INIT, null,
                McpLocalServerMain.class.getName());
    }

    private static java.util.Set<String> toolNames(McpLocalClient.Session s) {
        return s.client().listTools().tools().stream().map(McpSchema.Tool::name).collect(Collectors.toSet());
    }

    private static String tail(CopyOnWriteArrayList<String> err) {
        int n = err.size();
        return n == 0 ? "<empty>" : String.join(" | ", err.subList(Math.max(0, n - 6), n));
    }

    /** q1 装配过滤跨进程成立：仅 T5 开闸时，注册面＝既有面＋T1＋T2＋T5（禁用态不进清单）。 */
    @Test
    @DisplayName("q1 生产装配注册面：expose-disabled=false 时 T3/T4/T6 不得出现（D260 结案真进程证据）")
    void productionAssemblyHonoursThreeStateSwitches() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(prodArgs("-Dapp.tool.t5.enabled=true"), err);
        try {
            s.client().initialize();
            assertEquals(java.util.Set.of(McpLocalSpec.TOOL_NAME, ToolNames.GET_DEVICE_STATUS,
                            ToolNames.SEARCH_FAULT_MANUAL, ToolNames.QUERY_SPARE_STOCK),
                    toolNames(s), "口径：跨进程 listTools 条目集合; err=" + tail(err));
            assertTrue(err.stream().anyMatch(l -> l.contains("assembly natives=")),
                    "子进程必须呈现生产装配实锤行: " + tail(err));
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD72Children("q1");
        }
    }

    /** q2 反向对照：T5 不开闸则连 T5 也没有（证明 q1 的入选确由开关键驱动，而非恒全开）。 */
    @Test
    @DisplayName("q2 反向：app.tool.t5.enabled 缺省→T5 不在注册面（开关键是唯一读取口）")
    void disabledToolStaysHidden() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(prodArgs(), err);
        try {
            s.client().initialize();
            java.util.Set<String> names = toolNames(s);
            assertEquals(java.util.Set.of(McpLocalSpec.TOOL_NAME, ToolNames.GET_DEVICE_STATUS,
                    ToolNames.SEARCH_FAULT_MANUAL), names, "err=" + tail(err));
            assertFalse(names.contains(ToolNames.QUERY_SPARE_STOCK), "禁用态工具出现在清单即假能力: " + names);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD72Children("q2");
        }
    }

    /** q3 ③＋④：T5 真链跨进程执行——真 MySQL 表 0 行必须落 EMPTY（isError=false），禁伪装成功也禁伪装失败。 */
    @Test
    @DisplayName("q3 T5 真链：query_spare_stock 经真容器与真库执行，与 one_spare_stock 实测 0 行同为空")
    void spareStockRunsThroughRealGovernanceChain() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(prodArgs("-Dapp.tool.t5.enabled=true"), err);
        try {
            s.client().initialize();
            McpSchema.CallToolResult r = s.client().callTool(new McpSchema.CallToolRequest(
                    ToolNames.QUERY_SPARE_STOCK, Map.of("partCode", "SP-D72-PROBE-NONE")));
            assertNotNull(r, "callTool 必须回包");
            String text = String.valueOf(r.content());
            System.err.println("Q3-DUMP isError=" + r.isError() + " content=" + text);
            assertFalse(Boolean.TRUE.equals(r.isError()),
                    "DB 实测 0 行应落 EMPTY（成功语义），若为 true 说明权限/源不可达被误报: " + text);
            assertFalse(text.contains("5030") || text.contains("DATA_SOURCE_UNAVAILABLE"),
                    "数据源可达（连接 PASS），不得伪装后端不可用: " + text);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD72Children("q3");
        }
    }

    /** q4 ④：T2 真链跨进程执行——真语料命中，载荷必须带溯源字段与真实数据源标识。 */
    @Test
    @DisplayName("q4 T2 真链：search_fault_manual 经真治理面返回语料命中（含 chunkId/documentId）")
    void faultManualSearchRunsThroughRealChain() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(prodArgs(), err);
        try {
            s.client().initialize();
            McpSchema.CallToolResult r = s.client().callTool(new McpSchema.CallToolRequest(
                    ToolNames.SEARCH_FAULT_MANUAL, Map.of("query", "冷却液", "topK", 3)));
            assertNotNull(r, "callTool 必须回包");
            String text = String.valueOf(r.content());
            System.err.println("Q4-DUMP isError=" + r.isError() + " len=" + text.length());
            assertFalse(Boolean.TRUE.equals(r.isError()), "语料实测非空，真链应命中: " + tail(err));
            assertTrue(text.contains("chunkId") && text.contains("documentId"),
                    "出参必须带溯源字段（H4 六字段）: " + text);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD72Children("q4");
        }
    }

    /** q5 ②：资源面经生产装配取到带门禁实例，真身份下可读三支资源（门禁非无条件拦截）。 */
    @Test
    @DisplayName("q5 资源面真链：生产装配带身份时 resources/list 三支且 read 命中八字段正文")
    void resourceSurfaceWorksThroughProductionAssembly() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(List.of(
                "-Dd72.mcp.enabled=true",
                "-Dd72.mcp.transport=stdio",
                "-Dd72.mcp.resource.enabled=true",
                "-Dd72.mcp.device-tool.enabled=false",
                "-D" + McpLocalProperties.SYS_PROP_PREFIX + "device-tool.bind-user-id=" + BIND_USER,
                "-D" + McpLocalProperties.SYS_PROP_PREFIX + "device-tool.bind-tenant-id=" + BIND_TENANT), err);
        try {
            s.client().initialize();
            List<McpSchema.Resource> rs = s.client().listResources().resources();
            assertEquals(3, rs.size(), "口径：生产装配下 resources/list 条目数（H80 三支）; err=" + tail(err));
            McpSchema.ReadResourceResult read = s.client().readResource(
                    new McpSchema.ReadResourceRequest(McpLocalSpec.RESOURCE_URI_PREFIX + "DOC-CNC-COOLING-001"));
            assertEquals(1, read.contents().size(), "§8.2 实测：单元素 contents");
            String text = ((McpSchema.TextResourceContents) read.contents().get(0)).text();
            assertTrue(text.contains("DOC-CNC-COOLING-001") && text.contains("excerpt"),
                    "正文须为 H82 八字段数组: " + text);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD72Children("q5");
        }
    }

    /** q6 恒等锚：生产装配位关闭门面时注册面仍恰为既有单件（R01 行为零扰动的真进程版）。 */
    @Test
    @DisplayName("q6 恒等锚：native-tools 关闭→生产装配注册面恰 1 支")
    void productionAssemblyKeepsLegacySurface() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(List.of(
                "-Dd72.mcp.enabled=true",
                "-Dd72.mcp.transport=stdio"), err);
        try {
            s.client().initialize();
            assertEquals(java.util.Set.of(McpLocalSpec.TOOL_NAME), toolNames(s), "err=" + tail(err));
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD72Children("q6");
        }
    }
}