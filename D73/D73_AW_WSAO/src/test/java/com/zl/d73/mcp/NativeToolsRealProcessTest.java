/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D73_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */package com.zl.d73.mcp;

import com.zl.d73.mcp.McpClientAssemblyFixture;
import com.zl.d73.mcp.McpTestServerMain;
import com.zl.d73.tool.meta.ToolDescriptor;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class NativeToolsRealProcessTest {

    private static final Duration REQ = Duration.ofSeconds(8);
    private static final Duration INIT = Duration.ofSeconds(25);

    private static McpLocalClient.Session open(List<String> props, CopyOnWriteArrayList<String> err) {
        return McpLocalClient.newSession(props, err::add, REQ, INIT, null,
                McpTestServerMain.class.getName());
    }

    private static Set<String> toolNames(McpSchema.ListToolsResult r) {
        assertNotNull(r, "listTools 必须回结果对象");
        return r.tools().stream().map(McpSchema.Tool::name).collect(Collectors.toSet());
    }

    /** p1 跨进程正向：开启态客户端经协议帧看到既有面＋六支。 */
    @Test
    @DisplayName("p1 真子进程 tools/list＝7 支（1 既有＋6 原生门面）")
    void childProcessExposesAllSixNativeTools() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(List.of(
                "-Dd73.mcp.enabled=true",
                "-Dd73.mcp.native-tools.enabled=true"), err);
        try {
            s.client().initialize();
            Set<String> names = toolNames(s.client().listTools());
            assertEquals(7, names.size(),
                    "口径：跨进程 listTools 返回条目数（子进程 stderr 见 appendices）; err=" + tail(err));
            assertTrue(names.containsAll(ToolDescriptor.names()),
                    "六支业务工具必须全部越过进程边界可见: " + names);
            assertTrue(names.contains(McpLocalSpec.TOOL_NAME), "既有工具不得消失");
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD73Children("p1");
        }
    }

    /** p2 跨进程恒等：关闭态（默认）客户端只见既有面。 */
    @Test
    @DisplayName("p2 真子进程关闭态 tools/list＝1 支（与 D61 恒等）")
    void childProcessKeepsLegacySurfaceWhenDisabled() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(List.of("-Dd73.mcp.enabled=true"), err);
        try {
            s.client().initialize();
            Set<String> names = toolNames(s.client().listTools());
            assertEquals(Set.of(McpLocalSpec.TOOL_NAME), names,
                    "默认关闭态不得经进程边界多暴露任何工具: " + names);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD73Children("p2");
        }
    }

    /** p3 跨进程调用回包：门面对未装配的 T5 仍必须回结构化错误而非协议异常。 */
    @Test
    @DisplayName("p3 跨进程 callTool 回 isError 结构化载荷（禁协议异常击穿会话）")
    void crossProcessCallToolReturnsStructuredError() {
        var err = new CopyOnWriteArrayList<String>();
        McpLocalClient.Session s = open(List.of(
                "-Dd73.mcp.enabled=true",
                "-Dd73.mcp.native-tools.enabled=true",
                "-Dd73.mcp.native-tools.allowlist=query_spare_stock"), err);
        try {
            s.client().initialize();
            Set<String> names = toolNames(s.client().listTools());
            assertEquals(Set.of(McpLocalSpec.TOOL_NAME, "query_spare_stock"), names,
                    "allowlist 必须经进程边界生效: " + names);
            McpSchema.CallToolResult r = s.client().callTool(
                    new McpSchema.CallToolRequest("query_spare_stock",
                            Map.of("sparePartCode", "SP-DEMO-1")));
            assertNotNull(r, "callTool 必须回包（不得挂起或空返回）");
            assertTrue(Boolean.TRUE.equals(r.isError()),
                    "子进程治理面为 T1-only 装配，未装配支必须显式回断而非伪造成功");
            String text = String.valueOf(r.content());
            assertTrue(text.contains("error") || text.contains("BACKEND_FAIL") || text.contains("DISABLED"),
                    "错误语义必须可跨进程判读: " + text);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
            McpClientAssemblyFixture.reapStrayD73Children("p3");
        }
    }

    private static String tail(CopyOnWriteArrayList<String> err) {
        int n = err.size();
        return n == 0 ? "<empty>" : String.join(" | ", err.subList(Math.max(0, n - 3), n));
    }
}