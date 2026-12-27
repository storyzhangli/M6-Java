/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D74_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R01] 测试类 #10/11（§9.1）：C7 不可绕过（结构尺）+ C9 映射族（单元臂，无 IO）+ fail-closed 行为臂。
package com.zl.d74.mcp;

import com.zl.d74.mcp.GuardSourceScanner;
import com.zl.d74.mcp.McpClientAssemblyFixture;
import com.zl.d74.mcp.McpTestServerMain;
import com.zl.d74.tool.ToolOutcome;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 判据来源：任务书 C7（不可绕过+夹具全内存）、C9 七值表（本代含"传输层失败→BACKEND_FAIL"
 * 新行）、§9.1-#10、D202（未知工具 SDK 固定串）。
 *
 * <p><b>两级证据分工</b>：主尺=Bridge/Configuration 代码区（剥注释剥字面量后）静态扫描
 * 零治理链符号（结构证明，镜像 G-8）；辅尺=mapCallResult/mapTransportFailure 包私有静态
 * 纯函数的映射表逐行对账 + 一条"未 initialize 会话真调用"fail-closed 行为臂（禁回落语义）。</p>
 *
 * <p><b>D222（本代首跑前自查）</b>：mapCallResult 对"无 error 字段的 isError 帧"原实现经
 * {@code ToolOutcome.valueOf(null)} 抛 NPE 击穿保守兜底（valueOf 对 null 抛 NPE 非 IAE）——
 * 主码已修为显式 null→BACKEND_FAIL，f10.3 即该修复的回归尺。</p>
 */
class McpBridgeFailClosedTest {

    /* [R2 定标修正·非语义改动] 真进程臂的 newSession 超时由 D61 原值 3s/10s 提为 8s/25s，
       与本代同族真进程件 NativeToolsRealProcessTest（REQ 8s／INIT 25s，R2 全量在册绿）取齐。
       依据：R2 终态全量（d74-e9，174 run）中 closedSessionFailsClosed 在 3s 边界命中
       TimeoutException（Process terminated / 3000ms），而择类单跑连续 4 次全绿——
       属"多个真进程臂连跑时机体冷启动抖动"导致的定标不足，非逻辑回归；
       断言语义（关闭后必须 fail-closed 返回 BACKEND_FAIL）零改动，放宽的只是等待上限。 */

    // ---------- 主尺：C7 结构扫描 ----------

    @Test
    @DisplayName("f10.1 零绕过结构尺：Bridge 代码区无任何治理链/身份/仓储符号")
    void bridgeHasNoBypassSymbols() throws IOException {
        String code = GuardSourceScanner.codeArea(new File(
                GuardSourceScanner.moduleSrcRoot(), "McpDialogToolBridge.java"));
        for (String token : List.of("ToolExecutionService", "ToolRegistry", "invokers",
                "PrincipalResolver", "AuthContext", "PromptGuard", "DialogTurnLog",
                "DeviceStatusTool", "ChatHistoryService")) {
            assertFalse(code.contains(token), "C7：Bridge 代码区不得含符号 " + token);
        }
        // import 面同样零 service/security/tool.execution 依赖（代码区含 import 行）。
        assertFalse(code.contains("import com.zl.d74.service."), "Bridge 禁 import 治理服务");
        assertFalse(code.contains("import com.zl.d74.tool.ToolExecutionService"),
                "Bridge 禁直引单源执行件");
    }

    @Test
    @DisplayName("f10.2 装配位结构尺：Configuration 零握手/零 spawn 符号（launch:manual 铁律装配面）")
    void configurationDoesNotConnect() throws IOException {
        String code = GuardSourceScanner.codeArea(new File(
                GuardSourceScanner.moduleSrcRoot(), "McpClientBridgeConfiguration.java"));
        for (String token : List.of(".initialize()", "startSession", "launchSession",
                "newSession", "callTool", "Runtime.getRuntime")) {
            assertFalse(code.contains(token), "装配位不得在装配期建连/派生: " + token);
        }
        // 阳性对照（防"扫描对象读空/恒零假绿"——KP124 同款）：真符号必须命中。
        assertTrue(code.contains("McpClientSessionFactory"),
                "阳性对照：装配位代码区应含工厂符号");
        List<String> hits = GuardSourceScanner.codeHits(new File(
                        GuardSourceScanner.moduleSrcRoot(), "McpDialogToolBridge.java"),
                Pattern.compile("callDeviceStatus"));
        assertFalse(hits.isEmpty(), "阳性对照：Bridge 必含唯一对话出口方法");
    }

    // ---------- 辅尺一：C9 映射表（纯函数逐行） ----------

    /** D222 回归尺：无 error 字段的 isError 帧必须保守 BACKEND_FAIL（修复前为 NPE 外抛）。 */
    @Test
    @DisplayName("f10.3 未知工具纯文本（无 error 字段）isError 帧 → BACKEND_FAIL（D222 尺）")
    void unknownToolPlainPayload() {
        var r = McpDialogToolBridge.mapCallResult(
                new McpSchema.CallToolResult(McpLocalSpec.SDK_UNKNOWN_TOOL_MESSAGE, true));
        assertSame(ToolOutcome.BACKEND_FAIL, r.outcome());
        assertTrue(r.payloadJson().contains("Unknown tool"));
        assertNull(r.transportException(), "mapCallResult 臂异常位空置（异常族走 mapTransportFailure）");
    }

    @Test
    @DisplayName("f10.4 治理失败族载荷：error 值七值透传（DISABLED/DENIED/INVALID_ARGS 三点+码透传）")
    void payloadErrorSemanticsPropagate() {
        var r1 = McpDialogToolBridge.mapCallResult(new McpSchema.CallToolResult(
                "{\"error\":\"DISABLED\",\"code\":\"D58-E4\",\"message\":\"Tool is disabled.\"}", true));
        assertSame(ToolOutcome.DISABLED, r1.outcome());
        assertEquals("D58-E4", r1.errorCode());
        var r2 = McpDialogToolBridge.mapCallResult(new McpSchema.CallToolResult(
                "{\"error\":\"DENIED\",\"code\":\"D58-E5\",\"message\":\"m\"}", true));
        assertSame(ToolOutcome.DENIED, r2.outcome());
        var r3 = McpDialogToolBridge.mapCallResult(new McpSchema.CallToolResult(
                "{\"error\":\"INVALID_ARGS\",\"code\":\"D58-E2\",\"message\":\"m\"}", true));
        assertSame(ToolOutcome.INVALID_ARGS, r3.outcome());
        // 表外值名（大写表失配形态）→ 保守 BACKEND_FAIL，禁乐观。
        var r4 = McpDialogToolBridge.mapCallResult(new McpSchema.CallToolResult(
                "{\"error\":\"FORBIDDEN_X\",\"code\":\"E9\",\"message\":\"m\"}", true));
        assertSame(ToolOutcome.BACKEND_FAIL, r4.outcome());
    }

    /** 正向段：SUCCESS/EMPTY 子串双特征判据（DeviceStatusTool:121-124 载荷定形对账）。 */
    @Test
    @DisplayName("f10.5 成功信封：resultCount 双特征 → SUCCESS/EMPTY 分界；null 帧 → NULL_RESULT")
    void successEnvelopeSplit() {
        var ok = McpDialogToolBridge.mapCallResult(new McpSchema.CallToolResult(
                "{\"origin\":\"db\",\"resultCount\":1,\"matched\":true}", false));
        assertSame(ToolOutcome.SUCCESS, ok.outcome());
        assertNull(ok.errorCode());
        var empty = McpDialogToolBridge.mapCallResult(new McpSchema.CallToolResult(
                "{\"origin\":\"db\",\"resultCount\":0,\"matched\":false,\"note\":\"n\"}", false));
        assertSame(ToolOutcome.EMPTY, empty.outcome());
        assertTrue(empty.succeeded(), "EMPTY 属成功族（DoD 口径：非失败）");
        var nullFrame = McpDialogToolBridge.mapCallResult(null);
        assertSame(ToolOutcome.BACKEND_FAIL, nullFrame.outcome());
        assertEquals("NULL_RESULT", nullFrame.transportException());
    }

    @Test
    @DisplayName("f10.6 成功帧零文本 content → EMPTY_CONTENT 保守 BACKEND_FAIL（载荷完整性尺）")
    void emptyContentGuard() {
        var r = McpDialogToolBridge.mapCallResult(new McpSchema.CallToolResult(List.of(), false));
        assertSame(ToolOutcome.BACKEND_FAIL, r.outcome());
        assertEquals("EMPTY_CONTENT", r.transportException());
    }

    /** 协议错误段（D202 表）：唯一精确分支=未知工具固定串等值 → DISABLED；其余一律 BACKEND_FAIL。 */
    @Test
    @DisplayName("f10.7 mapTransportFailure：固定串→DISABLED、任意 code/message→BACKEND_FAIL、异常类名入位")
    void mcpErrorMapping() {
        var unknown = new McpError(new McpSchema.JSONRPCResponse.JSONRPCError(-32602,
                McpLocalSpec.SDK_UNKNOWN_TOOL_MESSAGE, null));
        var ru = McpDialogToolBridge.mapTransportFailure(unknown);
        assertSame(ToolOutcome.DISABLED, ru.outcome());
        assertEquals("-32602", ru.errorCode());
        assertTrue(ru.transportException().equals("io.modelcontextprotocol.spec.McpError"),
                "transportException 位=异常类名（消息原文不外传，C9 注）");
        // 同 code 不同 message：等值尺按 message 非 code——-32602 通用形态必须 BACKEND_FAIL。
        var other = new McpError(new McpSchema.JSONRPCResponse.JSONRPCError(-32602, "bad params", null));
        assertSame(ToolOutcome.BACKEND_FAIL, McpDialogToolBridge.mapTransportFailure(other).outcome());
        // D228（本代实测）：McpError(JSONRPCError) 构造体内即引用 message()——传 null 在构造期
        // NPE（非 mapTransportFailure 之过）。无信封臂改用 (Object) 重载构造，getJsonRpcError()
        // 实测形态 dump-first，不预设。
        var noEnvelope = new McpError((Object) "d74-fixture-no-envelope");
        var rn = McpDialogToolBridge.mapTransportFailure(noEnvelope);
        System.err.println("F107-DUMP noEnvelope outcome=" + rn.outcome() + " code=" + rn.errorCode());
        assertSame(ToolOutcome.BACKEND_FAIL, rn.outcome());
    }

    // ---------- 辅尺二：fail-closed 行为臂（真子进程） ----------

    /**
     * D227（run2 首跑实证，本臂形态定案依据）：0.18.3 的 {@code McpSyncClient#callTool}
     * 在未 initialize 时<b>惰性补连</b>（实测 elapsed≈3.5s=子进程启动，桥落 DISABLED——
     * 服务端注册表未含 device-tool 时 SDK 固定串）。"握手前阻断"在该 SDK 版本不可构造，
     * fail-closed 行为臂改用<b>已关闭会话</b>形态（R2 族，任务书"P2 死"语义同型）。
     * 未 initialize 直调的 DISABLED 实测值保留为 dump 证据（禁静默丢弃发现）。
     */
    @Test
    @DisplayName("f10.9 已关闭会话经桥调用 → BACKEND_FAIL + 异常类名入位（C4×C9 复合，禁静默成功）")
    void closedSessionFailsClosed() {
        McpLocalProperties p = McpClientAssemblyFixture.props(true, true, 3000, 3000, false, true);
        McpLocalClient.Session s = McpLocalClient.newSession(List.of(), new CopyOnWriteErrSink()::add,
                Duration.ofSeconds(8), Duration.ofSeconds(25), null,
                McpTestServerMain.class.getName());
        McpDialogToolBridge bridge = new McpDialogToolBridge(p, s);
        try {
            // D227 dump 臂：未 initialize 直调（SDK 惰性补连后的服务端注册表裁决，形态如实记录）。
            s.client().initialize();
            assertTrue(s.client().closeGracefully(), "关闭前提：C4 优雅关闭 true");
            s.transport().awaitForExit();
            var r = bridge.callDeviceStatus(Map.of("deviceSerial", "DEV-A1"));
            System.err.println("F109-DUMP outcome=" + r.outcome() + " code=" + r.errorCode()
                    + " ex=" + r.transportException());
            assertSame(ToolOutcome.BACKEND_FAIL, r.outcome(), "C9 新行：关闭后调用必须 fail-closed");
            assertTrue(r.transportException() != null && !r.transportException().isBlank(),
                    "异常类名必须入位可诊断: " + r.transportException());
            assertFalse(r.succeeded());
            assertFalse(bridge.probe(), "关闭态 ping 必 false（probe 不抛纪律）");
        } finally {
            // 已关闭会话二次 closeGracefully 幂等安全（#4 d4.6 实证）。
            s.client().closeGracefully();
            // D231：桥接 callTool 触发 SDK 惰性补连 spawn 的新子进程 WMI 回收（不入 OS 残留账）。
            McpClientAssemblyFixture.reapStrayD74Children("f10.9");
        }
    }

    // ---------- 任务书 §9.1-#10 明文尺：无本地直连副作用（探针计数＝0） ----------

    @Test
    @DisplayName("f10.10 桥接失败零本地回环副作用：主 JVM 治理链 stub 调用计数＝0（禁回落 local 实证）")
    void noLocalLoopbackSideEffect() {
        // 本地治理链探针：真夹具 tool（stub history 记录调用）——桥接面失败后它必须零触达。
        var probeHistory = McpClientAssemblyFixture.history(
                McpClientAssemblyFixture.POSITIVE_MESSAGE);
        var localTool = McpClientAssemblyFixture.assembledTool(
                McpClientAssemblyFixture.access(true), probeHistory,
                McpClientAssemblyFixture.user(), "s-d74-1", McpClientAssemblyFixture.POSITIVE_MESSAGE);
        McpLocalProperties p = McpClientAssemblyFixture.props(true, true, 3000, 3000, false, true);
        McpLocalClient.Session s = McpLocalClient.newSession(List.of(), new CopyOnWriteErrSink()::add,
                Duration.ofSeconds(8), Duration.ofSeconds(25), null,
                McpTestServerMain.class.getName());
        McpDialogToolBridge bridge = new McpDialogToolBridge(p, s);
        try {
            // D227 同族：fail-closed 行为经"已关闭会话"构造（未初始化形态会被 SDK 惰性补连绕过）。
            s.client().initialize();
            assertTrue(s.client().closeGracefully());
            s.transport().awaitForExit();
            var r = bridge.callDeviceStatus(Map.of("deviceSerial", "DEV-A1"));
            assertSame(ToolOutcome.BACKEND_FAIL, r.outcome());
            // 探针计数＝0：桥接失败路径没有"顺手"走本地 direct 调用（C9 禁回落 local 的机检）。
            long localInvocations = org.mockito.Mockito.mockingDetails(probeHistory).getInvocations().size();
            assertEquals(0, localInvocations,
                    "桥接失败后本地治理链必须零调用（direct 回落即 FAIL）: "
                            + org.mockito.Mockito.mockingDetails(probeHistory).getInvocations());
            assertNotNullToolUnused(localTool);
        } finally {
            s.client().closeGracefully();
            McpClientAssemblyFixture.reapStrayD74Children("f10.10");  // D231 同族回收臂
        }
    }

    /** 本地件仅构造未调用的旁证：handle 若被调用 stub 必留痕——上方 invocations=0 已覆盖，本法占位可读性。 */
    private static void assertNotNullTool(Object tool) {
        org.junit.jupiter.api.Assertions.assertNotNull(tool, "本地件在场（对照物）");
    }

    private static void assertNotNullToolUnused(Object localTool) {
        assertNotNullTool(localTool);
    }

    /** stderr 行收集器（行为臂用，防 CopyOnWriteArrayList 内联歧义）。 */
    static final class CopyOnWriteErrSink extends java.util.concurrent.CopyOnWriteArrayList<String> {
    }
}
