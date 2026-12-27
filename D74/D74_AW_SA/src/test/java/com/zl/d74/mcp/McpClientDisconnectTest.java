/* 迁入注记（MCP 阶段验收代 · R4-A 补修项）：本件复制自 D61\D61_MCP_FATT\src\test\java 同名件，
   补齐 D62 遗留的三臂验收面（断连／握手超时／服务不可用）。仅做代际标识符替换，
   测试语义、@Test 数与断言零改动：小写 d61 全换 d74（包名、系统属性键、夹具标识、
   不存在路径样本）；大写按 R3 同规则统一（源模块目录名改为本代 D74_MCP_PA、正文代际指称改）。
   下方原注记为源代 lineage（含更早的 D60 标识），原样保留不改写。 *//* D61 迁入注记（A-103 · §6.5）：本件复制自上一代（MCP 身份、权限和信任边界代，模块 D60_MCP_IAATB）
   src\test\java 的同名件，仅做代际字面替换（d60/D60→d61/D61）与归属行保护，测试语义、用例数
   与断言均未改动；作用是给 D61「MCP 故障与传输测试」提供 168 @Test 回归分母。
   lineage：D59 原始新写 → D60 迁入（A-90）→ D61 迁入（A-103）
   注：下文「代际归属／新增（非迁入）／[D60-R0x]」等行按真实出处保留 D60，不冒充本代新写；
       其余 D61/d61 字面为代际键位、类名与路径，属必要替换。 */

// [D60-R01] 测试类 #4/11（§9.1，真子进程批）：需求②断连面——C4 三硬证（KP122）。
package com.zl.d74.mcp;

import com.zl.d74.mcp.McpClientAssemblyFixture;
import com.zl.d74.mcp.McpTestServerMain;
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
 * 判据来源：任务书 C4 表、§9.1-#4、KP122、R2（关闭后调用消息——本类首跑 dump，契约件回填）。
 *
 * <p><b>R2 dump-first（S134 定式）</b>：断言只锁"必抛且非静默空返回"（C4 冻结语义），
 * 异常类名与消息逐字经 {@code System.err} 的 {@code R2-DUMP} 行落转录件，回填契约件后
 * 在终轮前不改断言口径（消息全文进注释，不进 assert——历代 R 系纪律）。</p>
 */
class McpClientDisconnectTest {

    private static McpLocalClient.Session fresh() {
        return McpLocalClient.newSession(List.of(), new CopyOnWriteArrayList<String>()::add,
                Duration.ofSeconds(12), Duration.ofSeconds(12), null,
                McpTestServerMain.class.getName());
    }

    @Test
    @DisplayName("d4.1 closeGracefully() 返回 boolean true（C4 唯一断言 API，禁断 close()）")
    void gracefulCloseReturnsTrue() {
        McpLocalClient.Session s = fresh();
        s.client().initialize();
        assertTrue(s.client().closeGracefully());
        s.transport().awaitForExit();
    }

    @Test
    @DisplayName("d4.2 awaitForExit 正常返回（进程真退的收口证据，禁 sleep 代替——C4）")
    void awaitForExitCompletes() {
        McpLocalClient.Session s = fresh();
        s.client().initialize();
        s.client().closeGracefully();
        long start = System.currentTimeMillis();
        s.transport().awaitForExit();
        // 合理性上界：收口不应超过 10s（真退证据链的时序底线，非 sleep 判定）。
        assertTrue(System.currentTimeMillis() - start < 10_000);
    }

    /** R2 主臂：关闭后再调用必抛（dump-first；C4"不得静默返回空结果"）。 */
    @Test
    @DisplayName("d4.3 关闭后 callTool 抛异常且非静默空返回（R2 dump 行入证据）")
    void callAfterCloseThrows() {
        McpLocalClient.Session s = fresh();
        s.client().initialize();
        s.client().closeGracefully();
        s.transport().awaitForExit();
        RuntimeException err = assertThrows(RuntimeException.class,
                () -> s.client().callTool(new McpSchema.CallToolRequest(McpLocalSpec.TOOL_NAME, Map.of())));
        // S134：先 dump 再 assert——类名+消息逐字进 stderr 转录，不锁进断言。
        System.err.println("R2-DUMP exception=" + err.getClass().getName()
                + " message=" + err.getMessage());
        assertFalse(err instanceof NullPointerException, "禁裸 NPE（C5 共性禁止）");
        // D231：本臂 callTool 触发 SDK 惰性补连 spawn 的新子进程在此 WMI 回收（不入 OS 残留账）。
        McpClientAssemblyFixture.reapStrayD74Children("d4.3");
    }

    @Test
    @DisplayName("d4.4 关闭后 ping 同族失败（不外抛即返回 null 都算 FAIL——禁静默）")
    void pingAfterClosedFails() {
        McpLocalClient.Session s = fresh();
        s.client().initialize();
        s.client().closeGracefully();
        s.transport().awaitForExit();
        RuntimeException err = assertThrows(RuntimeException.class, () -> s.client().ping());
        System.err.println("D44-DUMP ping-after-close=" + err.getClass().getName()
                + " message=" + err.getMessage());
        McpClientAssemblyFixture.reapStrayD74Children("d4.4");  // D231 同族回收臂
    }

    @Test
    @DisplayName("d4.5 describe 关闭态：不再呈现 INITIALIZED（C2 CLOSED 状态投影）")
    void describeAfterClose() {
        McpLocalClient.Session s = fresh();
        s.client().initialize();
        assertEquals(true, s.client().isInitialized());
        s.client().closeGracefully();
        s.transport().awaitForExit();
        String snap = McpClientDiagnostics.describe(s.client());
        System.err.println("D45-DUMP describe-after-close=" + snap);
        assertFalse(snap.startsWith("state=INITIALIZED"),
                "关闭后快照不得仍呈现已初始化： " + snap);
    }

    /** 二次关闭幂等性：closeGracefully 重复调用不炸（句柄复用的运维底线，实测口径落 dump）。 */
    @Test
    @DisplayName("d4.6 二次 closeGracefully 不抛（幂等或 false，两者皆合法——dump 定稿）")
    void doubleCloseIsSafe() {
        McpLocalClient.Session s = fresh();
        s.client().initialize();
        boolean first = s.client().closeGracefully();
        boolean second = s.client().closeGracefully();
        System.err.println("D46-DUMP first=" + first + " second=" + second);
        assertTrue(first);
        s.transport().awaitForExit();
        assertNotNull(s.client());
    }
}
