/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D72_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// D60 新增（非迁入）：配置缺失/非法值拒绝矩阵（§9.2 十七格 → 本件覆盖 16 格 + 缺省恒等）。
// 代际归属：M5-Java / D60「MCP 身份、权限和信任边界」。
// 判据：任务书 §9.1 新类 4（k1..k4/g1，5 方法 / 19 执行数）、§9.2 十七格、DoD-9、G-17。
// 断言纪律（两处刻意为之，勿改）：
//   ① 消息前缀只取 ASCII 键名段做运行时 startsWith，中文段改由源级字面量互证——
//      控制台与重定向链路按 GBK 解码会损坏非 ASCII（S166），逐字中文断言会造成假红/假绿；
//   ② 拒绝码不写死数字，改取「Java 默认值 vs application.yml 值」双源互证（G-15）。
// 命中顺序事实：L112→L117→L122→L127 顺序短路，故格12 必须给真 provider 实例绕过前三闸，
//   否则实测到的是 L117（本件按此构造，非沿用 §9.2 表格的隐含假设）。
package com.zl.d72.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d72.access.AccessProperties;
import com.zl.d72.config.McpServerProductionAssembly;
import com.zl.d72.knowledge.KnowledgeCorpus;
import com.zl.d72.knowledge.KnowledgeProperties;
import com.zl.d72.mcp.McpClientAssemblyFixture;
import io.modelcontextprotocol.json.McpJsonDefaults;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 配置面 fail-fast 的完整在册：非法值必拒、缺省值必零异常（禁把建议级规范升成门禁）。 */
class McpConfigAbsenceMatrixTest {

    private static String sourceOf(String rel) throws Exception {
        return Files.readString(Path.of("src/main/java/com/zl/d72", rel));
    }

    private static ByteArrayInputStream in() {
        return new ByteArrayInputStream(new byte[0]);
    }

    /** 可复用真资源 provider（格12/g1 需要非 null 实例以越过 L117/L122）。 */
    private static FaultManualResourceProvider realResourceProvider() {
        KnowledgeProperties kp = new KnowledgeProperties();
        KnowledgeCorpus corpus = new KnowledgeCorpus(new ObjectMapper(), kp);
        corpus.load();
        return new FaultManualResourceProvider(McpJsonDefaults.getMapper(), corpus, 4000);
    }

    /** 基线合法配置（仅覆盖被测维度，其余保持合法，避免先命中别的闸）。 */
    private static McpLocalProperties legalProps() {
        return McpClientAssemblyFixture.props(true, false, 5000L, 3000L, false, false);
    }

    @ParameterizedTest(name = "k1 validate 第 {0} 格须 fail-fast")
    @ValueSource(strings = {"1", "2", "3", "4", "5", "6", "7"})
    void k1_validateSevenCells(String cell) throws Exception {
        McpLocalProperties p = legalProps();
        String expectKey;
        switch (cell) {
            case "1" -> { p.setTransport("sse"); expectKey = "app.mcp.transport"; }
            case "2" -> { p.getServer().setRequestTimeoutMs(0L); expectKey = "app.mcp.server.request-timeout-ms"; }
            case "3" -> { p.getResource().setMaxChars(1023); expectKey = "app.mcp.resource.max-chars"; }
            case "4" -> { p.getClient().setRequestTimeoutMs(999L); expectKey = "app.mcp.client.request-timeout-ms"; }
            case "5" -> { p.getClient().setInitializationTimeoutMs(60_000L);
                expectKey = "app.mcp.client.initialization-timeout-ms"; }
            case "6" -> { p.getClient().setSpawnWaitMs(499L); expectKey = "app.mcp.client.spawn-wait-ms"; }
            default -> { p.getClient().setDialogBridgeEnabled(true); p.getDeviceTool().setEnabled(false);
                expectKey = "app.mcp.client.dialog-bridge-enabled=true"; }
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, p::validate,
                "validate 第 " + cell + " 格未 fail-fast");
        assertTrue(ex.getMessage().startsWith(expectKey),
                "第 " + cell + " 格消息未以键名起始，实际: " + ex.getMessage());
        // G-17 源级互证：断言的键名确为该处抛语句的字面量开头（防手抄漂移）。
        String src = sourceOf("mcp/McpLocalProperties.java");
        assertTrue(src.contains("\"" + expectKey),  // 尺取字面量起始段，不要求紧跟 throw（第2格源码折行）
                "源码未在册该键名前缀（G-17 逐字互证失败）: " + expectKey);
    }

    @ParameterizedTest(name = "k2 start 第 {0} 格")
    @ValueSource(strings = {"8", "9", "10", "11", "12", "8pos"})
    void k2_startFiveCellsPlusPositive(String cell) throws Exception {
        McpLocalProperties p = legalProps();
        String expectKey;
        IllegalStateException ex;
        switch (cell) {
            case "8" -> {
                // 三参入口而 device-tool 开启：必须 fail-fast（禁静默只注册 1 件的假象）。
                p.getDeviceTool().setEnabled(true);
                expectKey = "app.mcp.device-tool.enabled=true";
                ex = assertThrows(IllegalStateException.class,
                        () -> McpLocalServer.start(p, in(), new ByteArrayOutputStream()));
            }
            case "9" -> {
                p.getDeviceTool().setEnabled(true);
                expectKey = "app.mcp.device-tool.enabled=true";
                ex = assertThrows(IllegalStateException.class, () -> McpLocalServer.start(
                        p, in(), new ByteArrayOutputStream(), (DeviceStatusMcpTool) null));
            }
            case "10" -> {
                p.getResource().setEnabled(true);
                expectKey = "app.mcp.resource.enabled=true";
                ex = assertThrows(IllegalStateException.class, () -> McpLocalServer.start(
                        p, in(), new ByteArrayOutputStream(), (DeviceStatusMcpTool) null, null, null));
            }
            case "11" -> {
                p.getPrompt().setEnabled(true);
                expectKey = "app.mcp.prompt.enabled=true";
                ex = assertThrows(IllegalStateException.class, () -> McpLocalServer.start(
                        p, in(), new ByteArrayOutputStream(), (DeviceStatusMcpTool) null, null, null));
            }
            case "12" -> {
                // 子开关开而总开关关：须给真 resourceProvider 越过 L117，方能量到 L127。
                p.setEnabled(false);
                p.getResource().setEnabled(true);
                expectKey = "app.mcp.resource/prompt.enabled=true";
                final McpLocalProperties fp = p;
                ex = assertThrows(IllegalStateException.class, () -> McpLocalServer.start(
                        fp, in(), new ByteArrayOutputStream(), (DeviceStatusMcpTool) null,
                        realResourceProvider(), null));
            }
            default -> {
                // 三参正向对照：开关全关时不抛，且清单恰 1 支（KP106 行为恒等）。
                try (McpLocalServer srv = McpLocalServer.start(p, in(), new ByteArrayOutputStream())) {
                    List<String> names = srv.listTools().stream().map(t -> t.name()).toList();
                    assertEquals(List.of(McpLocalSpec.TOOL_NAME), names,
                            "默认态注册清单须恰 1 支（e1 默认态尺）");
                }
                return;
            }
        }
        assertTrue(ex.getMessage().startsWith(expectKey),
                "start 第 " + cell + " 格消息未以键名起始，实际: " + ex.getMessage());
        assertTrue(sourceOf("mcp/McpLocalServer.java").contains("\"" + expectKey),  // 同上，折行形态兼容
                "源码未在册该拒启前缀: " + expectKey);
    }

    @ParameterizedTest(name = "k3 生产装配第 {0} 格")
    @ValueSource(strings = {"13", "14", "15"})
    void k3_assemblyThreeCells(String cell) throws Exception {
        String asm = sourceOf("config/McpServerProductionAssembly.java");
        switch (cell) {
            case "13" -> {
                // 直测：bind 空白闸位于容器启动之前（L91-97），可零容器命中。
                McpLocalProperties p = legalProps();
                p.getDeviceTool().setEnabled(true);
                p.getDeviceTool().setBindUserId("  ");
                p.getDeviceTool().setBindTenantId("D72E2E");
                McpServerProductionAssembly.AssemblyRefusal ex = assertThrows(
                        McpServerProductionAssembly.AssemblyRefusal.class, () ->
                                McpServerProductionAssembly.assemble(p),
                        "bind 空白须拒绝装配（禁无身份委派）");
                assertTrue(ex.getMessage().startsWith("device-tool.enabled=true"),
                        "拒绝消息未以开关名起始，实际: " + ex.getMessage());
            }
            case "14", "15" -> {
                // D245：此两格位于最小容器启动之后，直测需真起 Spring 容器，代价与本代预算不符，
                // 承 D59 p7/p8/p9 定式改走源级互证，矩阵对应格标 NOT RUN（运行时臂）。
                assertTrue(asm.contains("AssemblyRefusal(\"生产装配取容器单例失败: "),
                        "格14 取单例失败的拒绝串不在册");
                assertTrue(asm.contains("AssemblyRefusal(\"one_auth_principal"),
                        "格15 三态归一拒绝串不在册");
                assertTrue(asm.contains("usable.isEmpty()"), "格15 消费查无结果的分支不在册");
                // AssemblyRefusal 必须是 IllegalStateException 子类（不可被当作业务终态吞掉）。
                assertTrue(IllegalStateException.class.isAssignableFrom(
                        McpServerProductionAssembly.AssemblyRefusal.class),
                        "AssemblyRefusal 未继承 IllegalStateException");
            }
            default -> throw new IllegalStateException("未知格号");
        }
    }

    @ParameterizedTest(name = "k4 缺省恒等第 {0} 格")
    @ValueSource(strings = {"16", "17"})
    void k4_defaultIdentityTwoCells(String cell) throws Exception {
        if ("16".equals(cell)) {
            // 缺省全默认 → 零异常（引入本代配置面不得改变缺省行为）。
            McpLocalProperties p = new McpLocalProperties();
            assertDoesNotThrow(p::validate, "缺省键位不得触发任何拒绝");
            assertFalse(p.isEnabled(), "app.mcp.enabled 缺省须为 false");
            assertEquals(McpLocalSpec.TRANSPORT_STDIO, p.getTransport(), "transport 缺省须为 stdio");
            assertFalse(p.getDeviceTool().isEnabled(), "device-tool 缺省须为关闭");
            assertFalse(p.getClient().isDialogBridgeEnabled(), "dialog-bridge 缺省须为关闭");
        } else {
            // 格17 三值在册 + G-15 双源互证（Java 默认值 == application.yml 显式值）。
            AccessProperties a = new AccessProperties();
            assertFalse(a.isEnabled(), "app.access.enabled 缺省须为 false");
            assertEquals("*", a.getWildcardSentinel(), "wildcard-sentinel 缺省须为通配单字符");
            assertEquals("Bearer ", a.getBearerPrefix(), "bearer 前缀缺省在册");
            int fromYml = ymlDenyCode();
            assertEquals(fromYml, a.getDenyCode(),
                    "拒绝码的 Java 默认值与 application.yml 不一致（双源须互证）");
            assertTrue(fromYml >= 1000 && fromYml <= 5999,
                    "yml 拒绝码须落在 HTTP 类业务码区间，实际: " + fromYml);
        }
    }

    /** 从 application.yml 取 app.access.deny-code（避免测试内写死数字，G-15）。 */
    private static int ymlDenyCode() throws Exception {
        String yml = Files.readString(Path.of("src/main/resources/application.yml"));
        var m = java.util.regex.Pattern.compile("(?m)^\\s*deny-code:\\s*(\\d+)\\s*$").matcher(yml);
        assertTrue(m.find(), "application.yml 未在册 app.access.deny-code");
        return Integer.parseInt(m.group(1));
    }

    @Test
    @DisplayName("g1 越界资源 URI：一律 McpError 固定文案，且不回显被请求的 URI（T-08 补尺）")
    void g1_overreachResourceUriNeverEchoed() {
        FaultManualResourceProvider p = realResourceProvider();
        // 清单尺：注册面恰为白名单三文档（禁手抄，取 McpLocalSpec 常量互证）。
        List<String> uris = p.resourceDefinitions().stream().map(r -> r.uri()).toList();
        assertEquals(3, uris.size(), "资源声明数须与在册文档数恒等");
        for (String u : uris) {
            assertTrue(u.startsWith(McpLocalSpec.RESOURCE_URI_PREFIX), "资源 URI 越出前缀: " + u);
        }

        for (String hostile : List.of("d72://equipment-manual/DOC-NOPE",
                "file:///etc/passwd", "d72://equipment-manual/../../application.yml",
                "D72://EQUIPMENT-MANUAL/DOC-CNC-COOLING-001",
                "d72://equipment-manual/ DOC-CNC-COOLING-001", "")) {
            Throwable thrown = assertThrows(Throwable.class,
                    () -> p.read(new io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest(hostile)),
                    "越界 URI 不得命中: " + hostile);
            String msg = String.valueOf(thrown.getMessage());
            assertFalse(hostile.isEmpty() ? false : msg.contains(hostile),
                    "异常消息回显了被请求 URI: " + msg);
            assertFalse(msg.contains("classpath"), "异常消息泄漏了资源定位方式: " + msg);
        }
        // 在册 URI 命中路径可读出内容（正向对照，防空清单假绿）。
        var ok = p.read(new io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest(
                McpLocalSpec.RESOURCE_URI_PREFIX + "DOC-CNC-COOLING-001"));
        assertFalse(ok.contents() == null || ok.contents().isEmpty(), "在册 URI 应可读出");
    }
}
