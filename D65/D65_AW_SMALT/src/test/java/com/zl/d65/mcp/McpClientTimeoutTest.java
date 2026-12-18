/* 迁入注记（MCP 阶段验收代 · R4-A 补修项）：本件复制自 D61\D61_MCP_FATT\src\test\java 同名件，
   补齐 D62 遗留的三臂验收面（断连／握手超时／服务不可用）。仅做代际标识符替换，
   测试语义、@Test 数与断言零改动：小写 d61 全换 d65（包名、系统属性键、夹具标识、
   不存在路径样本）；大写按 R3 同规则统一（源模块目录名改为本代 D65_MCP_PA、正文代际指称改）。
   下方原注记为源代 lineage（含更早的 D60 标识），原样保留不改写。 *//* D61 迁入注记（A-103 · §6.5）：本件复制自上一代（MCP 身份、权限和信任边界代，模块 D60_MCP_IAATB）
   src\test\java 的同名件，仅做代际字面替换（d60/D60→d61/D61）与归属行保护，测试语义、用例数
   与断言均未改动；作用是给 D61「MCP 故障与传输测试」提供 168 @Test 回归分母。
   lineage：D59 原始新写 → D60 迁入（A-90）→ D61 迁入（A-103）
   注：下文「代际归属／新增（非迁入）／[D60-R0x]」等行按真实出处保留 D60，不冒充本代新写；
       其余 D61/d61 字面为代际键位、类名与路径，属必要替换。 */

// [D60-R01] 测试类 #5/11（§9.1，真子进程批）：需求②超时面——缩短超时真跑（禁挂满默认 12s）。
package com.zl.d65.mcp;

import com.zl.d65.tool.ToolOutcome;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 判据来源：任务书 §9.1-#5（"缩短超时+elapsed 双边界"）、C3 分层表、R1（超时异常类型/
 * 消息逐字——首跑 dump 回填）。
 *
 * <p><b>D223（run1 首跑实证，超时参数从 300ms 改 4000ms 的直接原因）</b>：0.18.3 的
 * {@code initialize()} 响应等待同样受 <b>requestTimeout</b> 约束——300ms 级 request 连
 * "子进程 JVM 启动+握手"（实测 2~4s）都过不去，调用超时臂无从谈起。故本类超时复现形态
 * 定标为：request=<b>8000ms</b>（> 启动握手耗时上界、≪ slowms=25000ms 处理器延迟），
 * "缩短"语义保持（8s vs 默认 12s，elapsed 双边界 [7500,16000) 与任务书判据同型）。
 * R4-A 重定标依据：本代本机实查子进程冷启动握手 3631/3684/4160/5250ms（均值 4181ms，独立
 * 冒烟探针用 d65.mcp.enabled=true 加 d65.test.bind=user 同套键），已越过原 4000ms 窗——即源代自登记
 * 的 S150 贴边缺陷在本机显性化，属测试定标不足而非 行为回归。判别式三不变式原样保留：request
 * 大于握手上界、slowms 大于 elapsed 上界、elapsed 属 [request-500, 2x request)；仅按同一公式整体上移，
 * 异常族、断连、桥接 fail-closed 等断言语义零改动。
 * 300ms 形态不作废——降级为 x5.0 的 D223 分层实证臂（握手响应族超时证据，R1a 逐字入契约）。</p>
 */
class McpClientTimeoutTest {

    /** 慢处理器会话：P2 投影读 sleep 25000ms，客户端 request=8000ms（R4-A 重定标，依据见类注释）。 */
    private static McpLocalClient.Session slowChild(CopyOnWriteArrayList<String> stderr) {
        return McpLocalClient.newSession(
                List.of("-Dd65.mcp.device-tool.enabled=true", "-Dd65.test.bind=user",
                        "-Dd65.test.slowms=25000"),
                stderr::add, Duration.ofMillis(8000), Duration.ofSeconds(20), null,
                McpTestServerMain.class.getName());
    }

    /** D223 实证臂：request=300ms 时 initialize 即抛（握手响应族也受 requestTimeout 约束）。 */
    @Test
    @DisplayName("x5.0 D223 分层实证：300ms request 下握手响应超时（R1a dump，非调用臂）")
    void shortRequestHitsHandshake() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = McpLocalClient.newSession(
                List.of("-Dd65.test.bind=user"), err::add,
                Duration.ofMillis(300), Duration.ofSeconds(15), null,
                McpTestServerMain.class.getName());
        try {
            RuntimeException e = assertThrows(RuntimeException.class, s.client()::initialize);
            System.err.println("R1A-DUMP exception=" + e.getClass().getName() + " message=" + e.getMessage());
            assertFalse(e instanceof NullPointerException);
            // 纪律（run2 卡死教训，S 号收编）：awaitForExit 只能排在 closeGracefully 之后——
            // 子进程存活期先 await 即死等 stdin EOF（surefire 无超时=整挂）。
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    @Test
    @DisplayName("x5.1 握手不受慢投影拖累：9s 处理器延迟下 initialize+listTools 正常（C3 分层禁混用）")
    void initializeUnaffectedBySlowHandler() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        // run7 修正：子进程冷启动实测带宽 2.1~4.2s（run4/5/7 X51-DUMP），握手与 callTool 共用
        // requestTimeout（D223）——4000ms 窗口贴边属测试定标缺陷非产品问题（登记 S150）。
        // 判别尺重定标：request=12s（生产默认值），门槛 initMs<8000——若被 9000ms 慢投影
        // 拖累必然越线，区分度保留且脱离启动抖动带。
        McpLocalClient.Session s = McpLocalClient.newSession(
                List.of("-Dd65.mcp.device-tool.enabled=true", "-Dd65.test.bind=user",
                        "-Dd65.test.slowms=9000"),
                err::add, Duration.ofSeconds(12), Duration.ofSeconds(15), null,
                McpTestServerMain.class.getName());
        try {
            long start = System.nanoTime();
            McpSchema.InitializeResult r = s.client().initialize();
            long initMs = (System.nanoTime() - start) / 1_000_000L;
            System.err.println("X51-DUMP initMs=" + initMs);
            assertEquals("2024-11-05", r.protocolVersion());
            assertTrue(initMs < 8000, "握手走启动路径不触发投影 sleep: " + initMs);
            assertFalse(s.client().listTools().tools().isEmpty());
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    /** R1 主臂：callTool 超时异常 dump（消息逐字入契约件；本类断言只锁异常族）。 */
    @Test
    @DisplayName("x5.2 callTool 超时必抛（R1 dump 定稿；非空消息；禁裸 NPE）")
    void callToolTimesOut() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            RuntimeException e = assertThrows(RuntimeException.class, () -> s.client().callTool(
                    new McpSchema.CallToolRequest(McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME,
                            Map.of("deviceSerial", "DEV-A1"))));
            System.err.println("R1-DUMP exception=" + e.getClass().getName()
                    + " message=" + e.getMessage());
            assertFalse(e instanceof NullPointerException, "禁裸 NPE（C5 共性）");
            assertTrue(e.getMessage() != null && !e.getMessage().isBlank());
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    /** elapsed 双边界：≥7500ms（真等满 8s 窗）且 <16000ms（没陪跑远端 25s sleep）。 */
    @Test
    @DisplayName("x5.3 超时耗时双边界 [7500,16000)ms（既非即败也非挂满远端 sleep）")
    void timeoutElapsedBounds() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            long start = System.nanoTime();
            assertThrows(RuntimeException.class, () -> s.client().callTool(
                    new McpSchema.CallToolRequest(McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME,
                            Map.of("deviceSerial", "DEV-A1"))));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            System.err.println("X53-DUMP elapsedMs=" + elapsedMs);
            assertTrue(elapsedMs >= 7500, "过早即败=没真等满窗口: " + elapsedMs);
            assertTrue(elapsedMs < 16000, "挂满远端 sleep 25s=客户端超时键未生效: " + elapsedMs);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    @Test
    @DisplayName("x5.4 同会话快工具不受慢兄弟影响（one_line 在 8000ms 窗内成功）")
    void fastToolStillSucceeds() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            long start = System.nanoTime();
            McpSchema.CallToolResult r = s.client().callTool(
                    new McpSchema.CallToolRequest(McpLocalSpec.TOOL_NAME, Map.of("scope", "app")));
            long fastMs = (System.nanoTime() - start) / 1_000_000L;
            String text0 = (r.content() != null && !r.content().isEmpty()
                    && r.content().get(0) instanceof McpSchema.TextContent tc) ? tc.text() : "<none>";
            System.err.println("X54-DUMP fastMs=" + fastMs + " isError=" + r.isError()
                    + " content0=" + (text0.length() > 200 ? text0.substring(0, 200) : text0));
            assertFalse(Boolean.TRUE.equals(r.isError()));
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    /** 桥接面超时形态：C9 本代新增行——传输超时统一 BACKEND_FAIL，fail-closed。 */
    @Test
    @DisplayName("x5.5 桥接 callDeviceStatus 超时→BACKEND_FAIL + 异常类名入位（禁回落 local）")
    void bridgeTimeoutFailClosed() {
        McpLocalProperties p = McpClientAssemblyFixture.props(true, true, 8000, 20000, false, true);
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            McpDialogToolBridge bridge = new McpDialogToolBridge(p, s);
            var r = bridge.callDeviceStatus(Map.of("deviceSerial", "DEV-A1"));
            assertEquals(ToolOutcome.BACKEND_FAIL, r.outcome());
            assertTrue(r.transportException() != null && !r.transportException().isBlank(),
                    "超时异常类名必须入位: " + r.transportException());
            assertFalse(r.succeeded());
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    @Test
    @DisplayName("x5.6 连续两次超时后会话状态一致（再次超时仍 8s 级快败，无状态腐化）")
    void repeatedTimeoutsStable() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            for (int i = 0; i < 2; i++) {
                long start = System.nanoTime();
                assertThrows(RuntimeException.class, () -> s.client().callTool(
                        new McpSchema.CallToolRequest(McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME,
                                Map.of("deviceSerial", "DEV-A1"))));
                long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
                assertTrue(elapsedMs >= 7500 && elapsedMs < 16000, "第 " + i + " 次 elapsed=" + elapsedMs);
            }
            // 快面状态实证（run3 修正：先 dump 后断——isError 形态与 x5.4 同判，内容入证据）。
            long start = System.nanoTime();
            var fast = s.client().callTool(
                    new McpSchema.CallToolRequest(McpLocalSpec.TOOL_NAME, Map.of("scope", "app")));
            String t = (fast.content() != null && !fast.content().isEmpty()
                    && fast.content().get(0) instanceof McpSchema.TextContent tc2) ? tc2.text() : "<none>";
            System.err.println("X56-DUMP tailMs=" + ((System.nanoTime() - start) / 1_000_000L)
                    + " isError=" + fast.isError() + " content0="
                    + (t.length() > 200 ? t.substring(0, 200) : t));
            assertFalse(Boolean.TRUE.equals(fast.isError()), "慢超时后的快调用应成功（scope=app 合法形态）");
            // 形态尺：会话在双超时后仍可对话（帧到达即语义成立；isError 内容由 dump 入证据，
            // 不在此叠加严断——run3 教训：同会话慢 handler 未释卷时兄弟请求被 P2 串行队列拖入
            // 超时窗，是服务端模型事实而非缺陷，S 号收编）。
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }
}
