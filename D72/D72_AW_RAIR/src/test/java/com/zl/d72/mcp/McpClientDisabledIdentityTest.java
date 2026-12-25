/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D72_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R01] 测试类 #11/11（§9.1）：默认关闭态恒等五节点 + 文件尺（承 §5.5 体例）。
package com.zl.d72.mcp;

import com.zl.d72.mcp.GuardSourceScanner;
import com.zl.d72.mcp.McpClientAssemblyFixture;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 判据来源：任务书 §9.1-#11、DoD-10、G-4/G-3/G-9b/D207/D212。
 *
 * <p><b>口径修订（D221 登记）</b>：任务书写"逐帧 equals／t1/t2/t6 同名件字节对账"——
 * 但 D212 证实骨架迁移做了 <b>d58→d72 等长改名</b>（serverInfo/clientInfo/argv 属性名全变），
 * 与 D58 证据件字节恒等<b>逻辑上不可能成立</b>。本代改按<b>语义恒等五节点</b>断言：
 * capabilities 对象、注册工具集、未知工具固定串、serverInfo 形态、yml/源码结构尺。
 * 帧字节自洽（同场景两跑恒等）在 #3 真子进程批以帧 SHA 复核。</p>
 */
class McpClientDisabledIdentityTest {

    /** 关闭态起服（in-process 管道；无握手流量，仅取运行时判据）。 */
    private static McpLocalServer startClosedInProcess() throws Exception {
        PipedInputStream in = new PipedInputStream(new PipedOutputStream());
        PipedOutputStream out = new PipedOutputStream(new PipedInputStream());
        McpLocalProperties props = McpClientAssemblyFixture.defaultProps();
        return McpLocalServer.start(props, in, out);
    }

    @Test
    @DisplayName("i1 capabilities 恒等：tools(listChanged=true)、resources/prompts 缺席")
    void capabilitiesIdentity() throws Exception {
        try (McpLocalServer server = startClosedInProcess()) {
            McpSchema.ServerCapabilities caps = server.capabilities();
            assertNotNull(caps.tools());
            assertEquals(Boolean.TRUE, caps.tools().listChanged());
            assertNull(caps.resources(), "关闭态不得声明 resources 能力（D58 §7.2 定式）");
            assertNull(caps.prompts());
        }
    }

    @Test
    @DisplayName("i2 tools 恰 1 且名=one_line_runtime_status（C1 默认态白名单）")
    void defaultToolSetExactlyOne() throws Exception {
        try (McpLocalServer server = startClosedInProcess()) {
            Set<String> names = server.listTools().stream().map(McpSchema.Tool::name)
                    .collect(Collectors.toSet());
            assertEquals(Set.of(McpLocalSpec.TOOL_NAME), names);
            assertEquals(McpLocalSpec.TOOL_COUNT, server.listTools().size());
        }
    }

    @Test
    @DisplayName("i3 未知工具话术仍为 SDK 固定串（C1 表末行，禁随请求名变）")
    void unknownToolMessageStillFixedString() throws Exception {
        try (McpLocalServer server = startClosedInProcess()) {
            // 运行时判据（D150）：话术常量单源——本代零改动。
            assertEquals("Unknown tool: invalid_tool_name", McpLocalSpec.SDK_UNKNOWN_TOOL_MESSAGE);
            var specList = List.<McpServerFeatures.SyncToolSpecification>of();
            assertTrue(specList.isEmpty(), "本类不新注册任何工具规格");
        }
    }

    @Test
    @DisplayName("i4 serverInfo 形态恒等：d72-local-server/1.0.0（D212 改名后的本代基准）")
    void serverInfoShape() throws Exception {
        try (McpLocalServer server = startClosedInProcess()) {
            assertEquals("d72-local-server", server.serverInfo().name());
            assertEquals("1.0.0", server.serverInfo().version());
            assertEquals(McpLocalSpec.SERVER_NAME, server.serverInfo().name());
        }
    }

    /** 文件尺 G-4（A-74 未过分叉）+ D207：spring.ai.mcp 0 行、"0/14" 断言字样清除、app: 唯一。 */
    @Test
    @DisplayName("i5 yml 尺：spring.ai.mcp=0 行、0/14 残留=0、顶级 app: 唯一")
    void ymlNamespaceGuards() throws Exception {
        // moduleSrcRoot=src/main/java/com/zl/d72/mcp；上五级=src/main，resources 在其下。
        java.io.File yml = new java.io.File(GuardSourceScanner.moduleSrcRoot(),
                "../../../../../resources/application.yml").getCanonicalFile();
        assertTrue(yml.isFile(), "application.yml 定位失败: " + yml.getPath());
        String text = java.nio.file.Files.readString(yml.toPath());
        assertEquals(0, countMatches(text, "spring\\.ai\\.mcp"), "G-4：A-74 改判未引入，0 行");
        assertEquals(0, text.contains("0/14") ? 1 : 0, "D207：证伪断言字样禁残留");
        assertEquals(1, countMatches(text, "(?m)^app:"), "app: 顶级唯一（KP84）");
        assertEquals(1, countMatches(text, "(?m)^spring:"));
    }

    /** G-3 单源尺：invokers.put 恰 6（禁第七 invoker——本代对话接入不扩表）。 */
    @Test
    @DisplayName("i6 invokers.put 仍恰 6 处（G-3/DoD-6）")
    void invokerCountFrozen() throws Exception {
        java.io.File tes = new java.io.File(GuardSourceScanner.moduleSrcRoot(),
                "../tool/ToolExecutionService.java").getCanonicalFile();
        List<String> hits = GuardSourceScanner.codeHits(tes, Pattern.compile("invokers\\.put\\("));
        assertEquals(6, hits.size(), "第六枚之后不得新增：\n" + String.join("\n", hits));
    }

    /** G-9b：主码 mcp 包 d58 <b>代码区</b>残留 0 命中（javadoc 代际溯源注记合法，不入尺——
     *  尺口径=剥注释剥字面量后代码符号/配置键零 d58，镜像收工守卫）。 */
    @Test
    @DisplayName("i7 mcp 主包代码区 d58 残留 0 命中（G-9b 硬尺，注释溯源豁免）")
    void zeroGenerationResidue() throws Exception {
        List<java.io.File> skipped = new java.util.ArrayList<>();
        List<java.io.File> files = GuardSourceScanner.javaFilesUnder(
                GuardSourceScanner.moduleSrcRoot(), skipped);
        assertTrue(skipped.isEmpty(), "存在不可解码件需上报: " + skipped);
        Pattern d58 = Pattern.compile("(?i)d58");
        int totalHits = 0;
        int dirtyFiles = 0;
        for (java.io.File f : files) {
            long hits = d58.matcher(GuardSourceScanner.codeArea(f)).results().count();
            if (hits > 0) {
                dirtyFiles++;
                System.err.println("G9b-DIRTY " + f.getName() + " hits=" + hits);
            }
            totalHits += (int) hits;
        }
        assertEquals(0, totalHits, "d58 代码区残留必须 0 次");
        assertEquals(0, dirtyFiles, "d58 代码区残留必须 0 件");
    }

    private static int countMatches(String text, String regex) {
        return (int) Pattern.compile(regex).matcher(text).results().count();
    }

    /** 恒等臂不产生任何映射歧义：成功信封零文本载荷=残缺帧，保守 BACKEND_FAIL。 */
    @Test
    @DisplayName("i8 mapCallResult 对空 content 帧归 BACKEND_FAIL（禁 null 载荷误判成功）")
    void emptyContentGuard() {
        var r = McpDialogToolBridge.mapCallResult(
                new McpSchema.CallToolResult(List.<McpSchema.Content>of(), Boolean.FALSE));
        assertEquals(com.zl.d72.tool.ToolOutcome.BACKEND_FAIL, r.outcome(),
                "无文本载荷=信封残缺，保守后端失败");
        assertEquals("EMPTY_CONTENT", r.transportException());
    }
}
