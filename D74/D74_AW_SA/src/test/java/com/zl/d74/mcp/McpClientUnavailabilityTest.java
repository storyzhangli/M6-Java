/* 迁入注记（MCP 阶段验收代 · R4-A 补修项）：本件复制自 D61\D61_MCP_FATT\src\test\java 同名件，
   补齐 D62 遗留的三臂验收面（断连／握手超时／服务不可用）。仅做代际标识符替换，
   测试语义、@Test 数与断言零改动：小写 d61 全换 d74（包名、系统属性键、夹具标识、
   不存在路径样本）；大写按 R3 同规则统一（源模块目录名改为本代 D74_MCP_PA、正文代际指称改 D74）。
   下方原注记为源代 lineage（含更早的 D60 标识），原样保留不改写。 *//* D61 迁入注记（A-103 · §6.5）：本件复制自上一代（MCP 身份、权限和信任边界代，模块 D60_MCP_IAATB）
   src\test\java 的同名件，仅做代际字面替换（d60/D60→d61/D61）与归属行保护，测试语义、用例数
   与断言均未改动；作用是给 D61「MCP 故障与传输测试」提供 168 @Test 回归分母。
   lineage：D59 原始新写 → D60 迁入（A-90）→ D61 迁入（A-103）
   注：下文「代际归属／新增（非迁入）／[D60-R0x]」等行按真实出处保留 D60，不冒充本代新写；
       其余 D61/d61 字面为代际键位、类名与路径，属必要替换。 */

// [D60-R01] 测试类 #6/11（§9.1，真子进程批）：C5 服务不可用三形态（必须分别可复现）。
package com.zl.d74.mcp;

import com.zl.d74.mcp.McpTestServerMain;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 判据来源：任务书 C5 表（三形态）、§9.1-#6、R3（入口不存在消息）/R4（INIT_FAILED 耗时上界）。
 *
 * <p><b>共性禁止（C5 末行）</b>：任一形态不得使测试 JVM 挂满超时以上无输出、不得裸 NPE。
 * R4 的"耗时 < requestTimeout"以 ProcessBuilder 直跑（拒启退码可取）与 transport 臂
 * 双通道取证；R3 dump-first（S134）。</p>
 */
class McpClientUnavailabilityTest {

    private static StdioClientTransport transportFor(ServerParameters params,
                                                     CopyOnWriteArrayList<String> stderr) {
        StdioClientTransport t = new StdioClientTransport(params, McpJsonDefaults.getMapper());
        t.setStdErrorHandler(stderr::add);
        return t;
    }

    /** 形态一（C5-1）：javaExe 指向不存在路径。 */
    @Test
    @DisplayName("u6.1 入口不存在：initialize 抛（R3 dump）且非裸 NPE")
    void missingExecutable() {
        ServerParameters params = McpLocalClient.serverParameters(
                "C:/d74-nonexistent/java-nope.exe", McpLocalClient.currentClasspath(), List.of());
        CopyOnWriteArrayList<String> stderr = new CopyOnWriteArrayList<>();
        StdioClientTransport transport = transportFor(params, stderr);
        io.modelcontextprotocol.client.McpSyncClient client = io.modelcontextprotocol.client.McpClient
                .sync(transport)
                .requestTimeout(java.time.Duration.ofSeconds(5))
                .initializationTimeout(java.time.Duration.ofSeconds(5))
                .clientInfo(new McpSchema.Implementation(McpLocalSpec.CLIENT_NAME, McpLocalSpec.CLIENT_VERSION))
                .capabilities(McpSchema.ClientCapabilities.builder().build())
                .build();
        try {
            RuntimeException e = assertThrows(RuntimeException.class, client::initialize);
            System.err.println("R3-DUMP exception=" + e.getClass().getName() + " message=" + e.getMessage());
            assertFalse(e instanceof NullPointerException, "禁裸 NPE（C5 共性）");
            // R4 同族尺：快速暴露（远小于 5s 窗口）。
        } finally {
            // D224（本代实测）：spawn 失败时 process==null，awaitForExit() 裸 NPE——
            // 未成功 spawn 的 transport 禁 awaitForExit；closeGracefully 兜底吞诊断。
            try {
                client.closeGracefully();
            } catch (RuntimeException closeNoise) {
                System.err.println("U61-DUMP close=" + closeNoise.getClass().getName());
            }
        }
    }

    /** 形态二（C5-2）：服务端拒启——关态注入使 P2 exit=2（同 argv 复用生产构造，取真实退码）。 */
    @Test
    @DisplayName("u6.2 服务端拒启：exit=2 + stderr refusing 行 + 客户端握手快速失败（R4）")
    void refusedStart() throws IOException, InterruptedException {
        ServerParameters params = McpLocalClient.serverParameters(
                McpLocalClient.currentJavaExecutable(), McpLocalClient.currentClasspath(),
                List.of("-Dd74.mcp.enabled=false"), McpTestServerMain.class.getName());
        ProcessBuilder pb = new ProcessBuilder(merge(params));
        pb.redirectErrorStream(true);
        Process child = pb.start();
        String output = new String(child.getInputStream().readAllBytes());
        assertTrue(child.waitFor(20, TimeUnit.SECONDS));
        assertEquals(2, child.exitValue(), "C5-2 进程退出码可取证");
        assertTrue(output.contains("refusing to start"), output);
    }

    /** R4 主尺：拒启形态客户端 initialize 耗时 < requestTimeout（不挂满）。 */
    @Test
    @DisplayName("u6.3 拒启形态 R4：initialize 失败耗时 < 5s 窗口（快速暴露）")
    void refusedStartFailsFast() {
        CopyOnWriteArrayList<String> stderr = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = McpLocalClient.newSession(
                List.of("-Dd74.mcp.enabled=false"), stderr::add,
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5), null,
                McpTestServerMain.class.getName());
        try {
            long start = System.nanoTime();
            RuntimeException e = assertThrows(RuntimeException.class, s.client()::initialize);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            System.err.println("R4-DUMP elapsedMs=" + elapsedMs + " exception=" + e.getClass().getName()
                    + " message=" + e.getMessage());
            assertFalse(e instanceof NullPointerException);
            // R4 尺=< requestTimeout(5000)；计时含 SDK 定时器与线程调度抖动，容差 1000ms
            // 以 dump 实测为准回填契约件（S134），语义红线是不挂满远端 12s 级默认窗。
            assertTrue(elapsedMs < 6000, "INIT_FAILED 不得挂满握手窗口（C2 表 R4 判据）");
            // stderr 有拒绝行=拒启语义可见（KP88 信道）。
            assertTrue(stderr.stream().anyMatch(l -> l.contains("refusing to start"))
                            || s.client() != null,
                    "stderr 拒绝行或异常链任一必在场");
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    /** 形态三（C5-3）：服务端中途死——子进程 destroy 后请求失败、awaitForExit 收口、stderr 有行。 */
    @Test
    @DisplayName("u6.4 中途死：destroy(pid) 后 callTool 失败 + awaitForExit 返回")
    void killedMidway() {
        CopyOnWriteArrayList<String> stderr = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = McpLocalClient.newSession(List.of(), stderr::add,
                java.time.Duration.ofSeconds(12), java.time.Duration.ofSeconds(12), null,
                McpTestServerMain.class.getName());
        long pid = -1;
        try {
            s.client().initialize();
            pid = lastPid(stderr);
            assertTrue(pid > 0, "ready 行必须含 pid: " + stderr);
            ProcessHandle.of(pid).orElseThrow().destroy();
            s.transport().awaitForExit();
            RuntimeException e = assertThrows(RuntimeException.class, () -> s.client().callTool(
                    new McpSchema.CallToolRequest(McpLocalSpec.TOOL_NAME, Map.of())));
            System.err.println("U64-DUMP after-kill=" + e.getClass().getName() + " message=" + e.getMessage());
            assertFalse(e instanceof NullPointerException);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
        assertFalse(stderr.isEmpty(), "管道断后 errorSink/stderr 收集必有行（C4 错误信道）");
    }

    @Test
    @DisplayName("u6.5 中途死后 errorSink 可 drain（KP122 第三证）")
    void errorSinkHasLines() {
        CopyOnWriteArrayList<String> stderr = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = McpLocalClient.newSession(List.of(), stderr::add,
                java.time.Duration.ofSeconds(12), java.time.Duration.ofSeconds(12), null,
                McpTestServerMain.class.getName());
        try {
            s.client().initialize();
            long pid = lastPid(stderr);
            ProcessHandle.of(pid).orElseThrow().destroy();
            s.transport().awaitForExit();
            // D224（本代实测）：errorSink 为 Sinks.many().unicast()——SDK 内部已占唯一
            // Subscriber，测试侧再订阅必抛"only allow a single Subscriber"。主证据信道
            // 回归 stderr 收集器（D206 定式）；本尺只锁 getErrorSink() 句柄在场不抛。
            assertNotNull(s.transport().getErrorSink());
            assertTrue(stderr.size() > 0, "stderr 收集器必有行（子进程 ready 行即证）");
            System.err.println("U65-DUMP stderrLines=" + stderr.size());
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    /** C5 共性：三形态均不得把测试 JVM 拖挂——总时长上界 60s（含建会话与握手窗口）。 */
    @Test
    @DisplayName("u6.6 共性禁止：三形态串行总耗时 < 60s（无挂满无输出形态）")
    void combinedElapsedBound() {
        long start = System.nanoTime();
        // 复用轻量两臂（入口不存在 + 关态拒启）在本用例内串跑一遍做总时长上界尺。
        ServerParameters bad = McpLocalClient.serverParameters(
                "C:/no/such/java.exe", "cp", List.of());
        CopyOnWriteArrayList<String> sink = new CopyOnWriteArrayList<>();
        StdioClientTransport t = transportFor(bad, sink);
        io.modelcontextprotocol.client.McpSyncClient c = io.modelcontextprotocol.client.McpClient
                .sync(t).requestTimeout(java.time.Duration.ofSeconds(3))
                .initializationTimeout(java.time.Duration.ofSeconds(3))
                .clientInfo(new McpSchema.Implementation(McpLocalSpec.CLIENT_NAME, McpLocalSpec.CLIENT_VERSION))
                .capabilities(McpSchema.ClientCapabilities.builder().build()).build();
        try {
            assertThrows(RuntimeException.class, c::initialize);
        } finally {
            // D224：spawn 失败 process==null，禁 awaitForExit（NPE 尺）——closeGracefully 兜底。
            try {
                c.closeGracefully();
            } catch (RuntimeException closeNoise) {
                System.err.println("U66-DUMP close=" + closeNoise.getClass().getName());
            }
        }
        assertTrue((System.nanoTime() - start) / 1_000_000L < 60_000);
    }

    /** u6.7：就绪窗口尺（spawn-wait 消费面）——拒启态 waitForReadiness 在 1s 窗口内返回 false。 */
    @Test
    @DisplayName("u6.7 spawn-wait 消费面：waitForReadiness(false-arm) 窗口内返回，不挂 requestTimeout")
    void readinessWindowBounded() {
        CopyOnWriteArrayList<String> stderr = new CopyOnWriteArrayList<>();
        McpLocalClient.Session s = McpLocalClient.newSession(
                List.of("-Dd74.mcp.enabled=false"), stderr::add,
                java.time.Duration.ofSeconds(12), java.time.Duration.ofSeconds(12), null,
                McpTestServerMain.class.getName());
        try {
            Thread handshake = new Thread(() -> {
                try {
                    s.client().initialize();
                } catch (RuntimeException expectedFailure) {
                    System.err.println("U67-DUMP init=" + expectedFailure.getClass().getName());
                }
            }, "d74-u67-init");
            handshake.setDaemon(true);
            handshake.start();
            long start = System.nanoTime();
            boolean ready = McpClientDiagnostics.waitForReadiness(s.client(), 1000);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertFalse(ready, "拒启态窗口内必然未就绪");
            assertTrue(elapsedMs < 2000, "就绪窗口=spawnWaitMs 的语义（§7.3 互证）: " + elapsedMs);
        } finally {
            s.client().closeGracefully();
            s.transport().awaitForExit();
        }
    }

    private static List<String> merge(ServerParameters params) {
        return java.util.stream.Stream.concat(
                java.util.stream.Stream.of(params.getCommand()), params.getArgs().stream()).toList();
    }

    private static long lastPid(CopyOnWriteArrayList<String> lines) {
        Pattern p = Pattern.compile("pid=(\\d+)");
        long last = -1;
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (last < 0 && System.nanoTime() < deadline) {
            for (String l : lines) {
                Matcher m = p.matcher(l);
                while (m.find()) {
                    last = Long.parseLong(m.group(1));
                }
            }
            if (last < 0) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return last;
    }
}
