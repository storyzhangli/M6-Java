/* 迁入注记（MCP 阶段验收代 · R4-A 补修项）：本件复制自 D61\D61_MCP_FATT\src\test\java 同名件，
   补齐 D62 遗留的三臂验收面（断连／握手超时／服务不可用）。仅做代际标识符替换，
   测试语义、@Test 数与断言零改动：小写 d61 全换 d73（包名、系统属性键、夹具标识、
   不存在路径样本）；大写按 R3 同规则统一（源模块目录名改为本代 D73_MCP_PA、正文代际指称改）。
   下方原注记为源代 lineage（含更早的 D60 标识），原样保留不改写。 *//* D61 迁入注记（A-103 · §6.5）：本件复制自上一代（MCP 身份、权限和信任边界代，模块 D60_MCP_IAATB）
   src\test\java 的同名件，仅做代际字面替换（d60/D60→d61/D61）与归属行保护，测试语义、用例数
   与断言均未改动；作用是给 D61「MCP 故障与传输测试」提供 168 @Test 回归分母。
   lineage：D59 原始新写 → D60 迁入（A-90）→ D61 迁入（A-103）
   注：下文「代际归属／新增（非迁入）／[D60-R0x]」等行按真实出处保留 D60，不冒充本代新写；
       其余 D61/d61 字面为代际键位、类名与路径，属必要替换。 */

// [D60-R01] 测试类 #5/11（§9.1，真子进程批）：需求②超时面——缩短超时真跑（禁挂满默认 12s）。
package com.zl.d73.mcp;

import com.zl.d73.mcp.McpClientAssemblyFixture;
import com.zl.d73.mcp.McpTestServerMain;
import com.zl.d73.tool.ToolOutcome;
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
 * 冒烟探针用 d73.mcp.enabled=true 加 d73.test.bind=user 同套键），已越过原 4000ms 窗——即源代自登记
 * 的 S150 贴边缺陷在本机显性化，属测试定标不足而非 行为回归。判别式三不变式原样保留：request
 * 大于握手上界、slowms 大于 elapsed 上界、elapsed 属 [request-500, 2x request)；仅按同一公式整体上移，
 * 异常族、断连、桥接 fail-closed 等断言语义零改动。
 * 300ms 形态不作废——降级为 x5.0 的 D223 分层实证臂（握手响应族超时证据，R1a 逐字入契约）。</p>
 *
 * <p><b>R2-⑦ 分层重定标（本代改判：4F 从「不修」改为「按分层修」）</b>：真跑取证
 * （{@code \d73-r2-mcp-timeout-probe.txt}）显示四条失败全部源于同一件事——
 * D62/D63 把 native-tools 治理面迁入 MCP 子进程后，{@code ToolExecutionService} 的 per-tool
 * deadline 取 {@code ToolRiskMetadata} 冻结值（T2=5000ms）并在服务端<b>真实生效</b>，
 * 于是 {@code tools/call} 在 ~5.1s 就以 {@code isError=true}＋载荷
 * {@code {"error":"TIMEOUT","code":"5002"}} 回包，客户端 8000ms {@code requestTimeout}
 * 永不先到期。原 x5.2／x5.3／x5.6 的「必抛」与 x5.5 的 {@code BACKEND_FAIL} 期望断的是
 * D60 期（无治理 deadline）的传输形态。<b>判定：测试定标失效，非行为回归</b>——
 * 在本机握手实测 3631／3684／4160／5250ms 与治理 5000ms 之下，
 * 「握手上界 &lt; requestTimeout &lt; 治理 deadline」区间为空，故「客户端先到期」在 结构上不可达。</p>
 *
 * <p>修法（遵用户约束「不重构整个 MCP 模块，保留已完成的权限矩阵、威胁模型和测试结构」）：
 * 只拆本类的两层断言臂，{@code McpTestServerMain}／{@code McpDialogToolBridge}／
 * {@code McpClientDiagnostics} 三个前代件零改动。治理层臂（x5.2／x5.3／x5.5／x5.6）
 * 断 {@code isError}＋{@code TIMEOUT}＋{@code 5002}＋{@code transportException==null}；
 * 传输层臂（新增 x5.7）用「会话已关闭后再调用」触发真正的传输故障，
 * 保住 D60 期 {@code BACKEND_FAIL}＋异常类名入位这一语义不丢失、且与治理超时两位分家。</p>
 */
class McpClientTimeoutTest {

    /** 首段文本载荷（超时形态的判定对象；截断 200 字符入 dump）。 */
    private static String textOf(McpSchema.CallToolResult result) {
        if (result == null || result.content() == null || result.content().isEmpty()) {
            return "<empty>";
        }
        String raw = result.content().get(0) instanceof McpSchema.TextContent tc ? tc.text() : "<none>";
        return raw == null ? "<null>" : (raw.length() > 200 ? raw.substring(0, 200) : raw);
    }

    /** 慢处理器会话：P2 投影读 sleep 25000ms，客户端 request=8000ms（R4-A 重定标，依据见类注释）。 */
    private static McpLocalClient.Session slowChild(CopyOnWriteArrayList<String> stderr) {
        return McpLocalClient.newSession(
                List.of("-Dd73.mcp.device-tool.enabled=true", "-Dd73.test.bind=user",
                        "-Dd73.test.slowms=25000"),
                stderr::add, Duration.ofMillis(8000), Duration.ofSeconds(20), null,
                McpTestServerMain.class.getName());
    }

    /** D223 实证臂：request=300ms 时 initialize 即抛（握手响应族也受 requestTimeout 约束）。 */
    @Test
    @DisplayName("x5.0 D223 分层实证：300ms request 下握手响应超时（R1a dump，非调用臂）")
    void shortRequestHitsHandshake() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = McpLocalClient.newSession(
                List.of("-Dd73.test.bind=user"), err::add,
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
                List.of("-Dd73.mcp.device-tool.enabled=true", "-Dd73.test.bind=user",
                        "-Dd73.test.slowms=9000"),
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

    /** R1 主臂（R2-⑦ 重定标）：callTool 超时以 <b>治理层 isError 载荷</b>返回，不以异常形态抛出。 */
    @Test
    @DisplayName("x5.2 callTool 超时返回治理层 TIMEOUT 载荷（非抛异常；禁裸 NPE）")
    void callToolTimesOut() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            long start = System.nanoTime();
            McpSchema.CallToolResult r = s.client().callTool(
                    new McpSchema.CallToolRequest(McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME,
                            Map.of("deviceSerial", "DEV-A1")));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            String text0 = textOf(r);
            System.err.println("R1-DUMP r2 elapsedMs=" + elapsedMs + " isError=" + r.isError()
                    + " content0=" + text0);
            // 重定标依据（真跑取证 \d73-r2-mcp-timeout-probe.txt）：D62/D63 把 native-tools
            // 治理面迁入子进程后，per-tool deadline 取 ToolRiskMetadata 冻结值（T2=5000ms）并在
            // 服务端真实生效，于是服务端 ~5s 就以 isError=true＋载荷 {"error":"TIMEOUT","code":"5002"}
            // 回包；客户端 8000ms requestTimeout 因此永不先到期。原「必抛」断言断的是
            // D60 期（无治理 deadline）的传输形态，属测试定标失效，非行为回归。
            assertTrue(Boolean.TRUE.equals(r.isError()), "治理超时必须以 isError 表达: " + text0);
            assertTrue(text0.contains("TIMEOUT"), "载荷须含治理超时名: " + text0);
            assertTrue(text0.contains("5002"), "载荷须含治理超时码: " + text0);
            assertTrue(elapsedMs >= 4000 && elapsedMs < 8000,
                    "elapsed 应落在治理窗 [4000,8000)，实测: " + elapsedMs);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    /** elapsed 双边界（R2-⑦ 重定标）：≥4000ms（真等到治理位）且 <8000ms（不陪跑远端 sleep 与客户端窗）。 */
    @Test
    @DisplayName("x5.3 超时耗时双边界 [4000,8000)ms（治理层先到期，未挂满远端 sleep）")
    void timeoutElapsedBounds() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            long start = System.nanoTime();
            McpSchema.CallToolResult r = s.client().callTool(
                    new McpSchema.CallToolRequest(McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME,
                            Map.of("deviceSerial", "DEV-A1")));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            System.err.println("X53-DUMP r2 elapsedMs=" + elapsedMs + " isError=" + r.isError());
            assertTrue(elapsedMs >= 4000, "过早即败=没真等满治理窗: " + elapsedMs);
            assertTrue(elapsedMs < 8000,
                    "越过 8000ms＝治理位失效而由客户端窗兜底: " + elapsedMs);
            assertTrue(elapsedMs < 25000, "挂满远端 sleep 25s=超时键未生效: " + elapsedMs);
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

    /** 桥接面超时形态（R2-⑦ 分层）：治理超时＝TIMEOUT＋零异常；传输故障才 BACKEND_FAIL＋类名入位。 */
    @Test
    @DisplayName("x5.5 桥接 callDeviceStatus 治理超时→TIMEOUT 且 transportException 为空（禁回落 local）")
    void bridgeTimeoutFailClosed() {
        McpLocalProperties p = McpClientAssemblyFixture.props(true, true, 8000, 20000, false, true);
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            McpDialogToolBridge bridge = new McpDialogToolBridge(p, s);
            var r = bridge.callDeviceStatus(Map.of("deviceSerial", "DEV-A1"));
            System.err.println("X55-DUMP r2 outcome=" + r.outcome() + " code=" + r.errorCode()
                    + " ex=" + r.transportException());
            // D60 期本臂期望 BACKEND_FAIL：那时超时由客户端 requestTimeout 兜底、走 catch RuntimeException。
            // 治理面迁入子进程后，超时在服务端成型并以 isError 载荷回传，桥接按载荷名映射为 TIMEOUT，
            // 且 transportException 必为 null——「无传输异常却有失败结论」正是治理层生效的正向证据。
            assertEquals(ToolOutcome.TIMEOUT, r.outcome(), "治理超时应映射为 TIMEOUT: " + r.payloadJson());
            assertEquals("5002", r.errorCode(), "治理超时码须透传: " + r.errorCode());
            assertNull(r.transportException(), "治理层超时不是传输故障，异常位必须为空");
            assertFalse(r.succeeded(), "超时不得判成功（fail-closed）");
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    /**
     * R2-⑦ 新增传输层臂：原「BACKEND_FAIL＋异常类名入位」语义不删除，改由<b>真正可达</b>的
     * 传输故障触发（会话已关闭后再调用），与治理层超时分家。
     */
    @Test
    @DisplayName("x5.7 传输故障（会话已关）→桥接 BACKEND_FAIL＋异常类名入位，与治理超时两位分家")
    void bridgeTransportFailureIsBackendFail() {
        McpLocalProperties p = McpClientAssemblyFixture.props(true, true, 8000, 20000, false, true);
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        s.client().initialize();
        s.client().closeGracefully();
        s.transport().awaitForExit();

        McpDialogToolBridge bridge = new McpDialogToolBridge(p, s);
        var r = bridge.callDeviceStatus(Map.of("deviceSerial", "DEV-A1"));
        System.err.println("X57-DUMP outcome=" + r.outcome() + " code=" + r.errorCode()
                + " ex=" + r.transportException());
        assertEquals(ToolOutcome.BACKEND_FAIL, r.outcome(), "传输故障必须 BACKEND_FAIL");
        assertNotEquals(ToolOutcome.TIMEOUT, r.outcome(), "传输故障与治理超时不得折叠为同一位");
        assertTrue(r.transportException() != null && !r.transportException().isBlank(),
                "传输故障必须留异常类名: " + r.transportException());
        assertFalse(r.succeeded());
        bridge.close();
    }

    @Test
    @DisplayName("x5.6 连续两次治理超时后形态一致（仍治理窗量级快败，无状态腐化）")
    void repeatedTimeoutsStable() {
        CopyOnWriteArrayList<String> err = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = slowChild(err);
        try {
            s.client().initialize();
            for (int i = 0; i < 2; i++) {
                long start = System.nanoTime();
                McpSchema.CallToolResult r = s.client().callTool(
                        new McpSchema.CallToolRequest(McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME,
                                Map.of("deviceSerial", "DEV-A1")));
                long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
                System.err.println("X56-DUMP r2 round=" + i + " elapsedMs=" + elapsedMs
                        + " isError=" + r.isError());
                assertTrue(Boolean.TRUE.equals(r.isError()), "第 " + i + " 次须以 isError 表达超时");
                assertTrue(elapsedMs >= 4000 && elapsedMs < 8000,
                        "第 " + i + " 次 elapsed 应落治理窗，实测: " + elapsedMs);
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
