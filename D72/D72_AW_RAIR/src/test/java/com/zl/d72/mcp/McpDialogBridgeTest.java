/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D72_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R01] 测试类 #8/11（§9.1）：桥接正向面——C9 七值逐值映射、schema 单源、开关构造期裁决。
package com.zl.d72.mcp;

import com.zl.d72.mcp.McpClientAssemblyFixture;
import com.zl.d72.tool.ToolNames;
import com.zl.d72.tool.ToolOutcome;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 判据来源：任务书 §9.1-#8、C9 七值映射表、§6.3-1（schema 单源裁决）。
 *
 * <p>本类断<b>映射层</b>（纯函数面，逐值闭合）与<b>装配裁决</b>；真实回环端到端在 #3
 * （真子进程批）。C9 表每行一条方向断言，isError 分档与 {@code DeviceStatusMcpTool
 * .isErrorFor} 的既有定式互镜（两侧合起来才是七值闭环）。</p>
 */
class McpDialogBridgeTest {

    private static McpSchema.CallToolResult ok(String payload) {
        return new McpSchema.CallToolResult(payload, Boolean.FALSE);
    }

    private static McpSchema.CallToolResult err(String payload) {
        return new McpSchema.CallToolResult(payload, Boolean.TRUE);
    }

    @Test
    @DisplayName("b1 桥接名=既有单源名（H84 零扩大；禁字面漂移）")
    void bridgeNameIsSingleSourceName() {
        assertEquals(ToolNames.GET_DEVICE_STATUS, McpDialogToolBridge.BRIDGE_TOOL_NAME);
        assertEquals(McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME, McpDialogToolBridge.BRIDGE_TOOL_NAME);
    }

    @Test
    @DisplayName("b2 C9 SUCCESS：isError=false 业务载荷原样透出")
    void successMapsToSuccess() {
        String payload = "{\"origin\":\"db\",\"resultCount\":1,\"deviceSerial\":\"DEV-A1\"}";
        var r = McpDialogToolBridge.mapCallResult(ok(payload));
        assertEquals(ToolOutcome.SUCCESS, r.outcome());
        assertEquals(payload, r.payloadJson(), "载荷必须原样（禁重排/裁剪）");
        assertTrue(r.succeeded());
    }

    /** EMPTY 判据=既有执行体定形双特征串（DeviceStatusTool:121-124），非启发式。 */
    @Test
    @DisplayName("b3 C9 EMPTY：resultCount0+matchedFalse 双特征精确识别")
    void emptyMapsToEmpty() {
        var r = McpDialogToolBridge.mapCallResult(ok(
                "{\"origin\":\"db\",\"resultCount\":0,\"matched\":false,\"note\":\"x\"}"));
        assertEquals(ToolOutcome.EMPTY, r.outcome());
        assertTrue(r.succeeded());
    }

    @Test
    @DisplayName("b4 C9 DENIED 原样透出禁降级（C7-3 的桥接面形态）")
    void deniedPassesThroughUndegraded() {
        var r = McpDialogToolBridge.mapCallResult(err(
                "{\"error\":\"DENIED\",\"code\":\"4030\",\"message\":\"越权\"}"));
        assertEquals(ToolOutcome.DENIED, r.outcome());
        assertEquals("4030", r.errorCode());
        assertFalse(r.succeeded());
    }

    /** 七值逐值闭合（SUCCESS/EMPTY/DENIED 已单列，此处覆盖剩余四值同构路径）。 */
    @Test
    @DisplayName("b5 C9 逐值：TIMEOUT/INVALID_ARGS/BACKEND_FAIL/DISABLED 信封全闭合")
    void remainingFourOutcomes() {
        assertEquals(ToolOutcome.TIMEOUT, McpDialogToolBridge.mapCallResult(err(
                "{\"error\":\"TIMEOUT\",\"code\":\"5002\",\"message\":\"t\"}")).outcome());
        assertEquals(ToolOutcome.INVALID_ARGS, McpDialogToolBridge.mapCallResult(err(
                "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"a\"}")).outcome());
        assertEquals(ToolOutcome.BACKEND_FAIL, McpDialogToolBridge.mapCallResult(err(
                "{\"error\":\"BACKEND_FAIL\",\"code\":\"5000\",\"message\":\"b\"}")).outcome());
        assertEquals(ToolOutcome.DISABLED, McpDialogToolBridge.mapCallResult(err(
                "{\"error\":\"DISABLED\",\"code\":\"4033\",\"message\":\"d\"}")).outcome());
    }

    /** 失败信封不可识别时禁乐观归 SUCCESS（保守 BACKEND_FAIL 分支）。 */
    @Test
    @DisplayName("b6 不可解析失败信封保守 BACKEND_FAIL（禁误归成功）")
    void unparsableFailureEnvelopeStaysBackendFail() {
        var r = McpDialogToolBridge.mapCallResult(err("not-a-json-envelope"));
        assertEquals(ToolOutcome.BACKEND_FAIL, r.outcome());
        var nullr = McpDialogToolBridge.mapCallResult(null);
        assertEquals(ToolOutcome.BACKEND_FAIL, nullr.outcome());
        assertEquals("NULL_RESULT", nullr.transportException());
    }

    /** §9.3 负向 1 的映射面：SDK 固定串精确归 DISABLED（承 D202 定稿；禁断请求名 D150/D161）。 */
    @Test
    @DisplayName("b7 McpError 固定串→DISABLED；其余协议错误→BACKEND_FAIL")
    void unknownToolErrorMapsDisabled() {
        var unknown = new McpSchema.JSONRPCResponse.JSONRPCError(-32602,
                McpLocalSpec.SDK_UNKNOWN_TOOL_MESSAGE, null);
        var r = McpDialogToolBridge.mapTransportFailure(new io.modelcontextprotocol.spec.McpError(unknown));
        assertEquals(ToolOutcome.DISABLED, r.outcome());
        assertEquals("-32602", r.errorCode());
        var other = new McpSchema.JSONRPCResponse.JSONRPCError(-32603, "boom", null);
        assertEquals(ToolOutcome.BACKEND_FAIL,
                McpDialogToolBridge.mapTransportFailure(new io.modelcontextprotocol.spec.McpError(other)).outcome());
    }

    /** 开关构造期裁决：disabled 即拒装（DisabledException 区分配置性关闭与传输性失败）。 */
    @Test
    @DisplayName("b8 dialog-bridge-enabled=false 构造即拒（DisabledException）")
    void disabledBridgeRejectedAtConstruction() {
        McpLocalProperties p = McpClientAssemblyFixture.defaultProps();
        assertThrows(McpDialogToolBridge.DisabledException.class,
                () -> new McpDialogToolBridge(p, null));
    }

    /** schema 单源交叉钉（§6.3-1）：桥接面不持有独立 schema——夹具委派件的 schema 与 rawT1 逐字等。 */
    @Test
    @DisplayName("b9 schema 单源：委派件 schema == ToolDefinitionFactory.rawT1Schema() 逐字")
    void schemaSingleSourceByteEqual() {
        var tool = McpClientAssemblyFixture.assembledTool(
                McpClientAssemblyFixture.access(true),
                McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE),
                McpClientAssemblyFixture.user(), "s-fixture-1", McpClientAssemblyFixture.POSITIVE_MESSAGE);
        assertEquals(com.zl.d72.tool.ToolDefinitionFactory.rawT1Schema(), tool.schemaJson());
        assertNotNull(tool.toolDefinition());
        assertEquals(McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME, tool.toolDefinition().name());
        List<McpSchema.Tool> defs = List.of(tool.toolDefinition());
        assertEquals(1, defs.size());
    }
}
