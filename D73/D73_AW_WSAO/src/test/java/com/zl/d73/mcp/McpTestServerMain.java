/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D73_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R01] 测试支撑件：真子进程 P2 入口（非 main 源码树，生产入口 McpLocalServerMain 零改动）。
package com.zl.d73.mcp;

import com.zl.d73.access.AccessProperties;
import com.zl.d73.mcp.McpClientAssemblyFixture;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.concurrent.locks.LockSupport;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 角色：<b>测试态独立进程入口</b>——生产 {@link McpLocalServerMain} 走三参 start（device-tool
 * 开启态按其铁律拒启，D183 装配外移），而需求①端到端与 DoD-8 必须跑"真子进程 + device-tool
 * 开启态"（D58 NOT RUN 承接项）。本件即该缺口的新臂：与生产入口同样的 guard/props/start 链，
 * 只是委派件在此装配（数据访问类型仅出现在 test 树，G-2 尺不破）。
 *
 * <p><b>注入键（主进程经 {@code extraSystemProperties} 传入）</b>：</p>
 * <ul>
 *   <li>{@code -Dd73.test.bind=admin|user|none}：P2 侧身份臂选择。none=不绑定（既有
 *       fail-closed 自然产出 DENIED，C7-1 禁在 MCP 侧自写拒绝分支——本件也不写）；</li>
 *   <li>{@code -Dd73.test.slowms=N}：投影读前 sleep N（超时臂，配合 P1 短 requestTimeout）；</li>
 *   <li>{@code -Dd73.test.change-delay-ms=N}：C6 演示线程——就绪 N ms 后 addTool+notify、
 *       再 N ms 后 removeTool+notify；-1=不演示；</li>
 *   <li>{@code -Dd73.test.extra-tool=NAME}：演示临时工具名（默认取夹具常量）。</li>
 * </ul>
 *
 * <p><b>故障注入键（FT-01／FT-03／FT-04，登记 D278）</b>：三键默认值使本件行为与 D60 逐字一致
 * （零回归分母扰动），仅在键被显式下发时生效——</p>
 * <ul>
 *   <li>{@code -Dd73.test.hang-ms=N}：{@code start} 之前静默 N ms（服务无响应→握手窗越界臂）；</li>
 *   <li>{@code -Dd73.test.die-after-ms=N}：就绪后 N ms 自杀并 {@code exit(7)}（服务重启臂，
 *       7 为本代"故障注入自杀"专用退出码，不与拒启 2／生产 exit 族冲突）；</li>
 *   <li>{@code -Dd73.test.bad-frames=CSV}：就绪后向<b>协议信道</b>写垃圾行
 *       （{@code plain}／{@code partial}／{@code nonobj}，可逗号组合）——错误输出韧性臂。
 *       这是本件对"零 {@code System.out}"纪律的<b>唯一</b>受控例外，且只在键存在时执行（D279）。</li>
 * </ul>
 *
 * <p>信道纪律与生产入口一致：guard 先行、零 {@code System.out}、诊断全 stderr、main 挂住、
 * 进程退出交由 Client 侧 {@code closeGracefully()} 销毁。</p>
 */
public final class McpTestServerMain {

    private McpTestServerMain() {
    }

    public static void main(String[] args) {
        var detached = McpStdioChannelGuard.redirectRootLoggingToStderr();
        System.err.println("[d73-mcp-test] channel guard bound, detached=" + detached);

        McpLocalProperties props = McpLocalProperties.fromSystemProperties();
        String bindMode = System.getProperty("d73.test.bind", "none");
        long slowMs = longProp("d73.test.slowms", 0L);
        long changeDelayMs = longProp("d73.test.change-delay-ms", -1L);
        String extraTool = System.getProperty("d73.test.extra-tool", McpClientAssemblyFixture.EXTRA_TOOL_NAME);
        // 三键（D278）：默认值＝不改变 D60 行为，既有 5 键与用例分母不受扰动。
        long hangMs = longProp("d73.test.hang-ms", 0L);
        long dieAfterMs = longProp("d73.test.die-after-ms", -1L);
        String badFrames = System.getProperty("d73.test.bad-frames", "");

        if (!props.isEnabled()) {
            System.err.println("[d73-mcp-test] refusing to start: app.mcp.enabled=false");
            System.exit(2);
            return;
        }

        AccessProperties access = new AccessProperties();
        access.setEnabled(true);
        var childAuth = switch (bindMode) {
            case "admin" -> McpClientAssemblyFixture.admin();
            case "user" -> McpClientAssemblyFixture.user();
            default -> null;
        };
        DeviceStatusMcpTool deviceTool = null;
        if (props.getDeviceTool().isEnabled()) {
            deviceTool = McpClientAssemblyFixture.assembledTool(access,
                    McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE, slowMs),
                    childAuth, "s-d73-child-1", McpClientAssemblyFixture.POSITIVE_MESSAGE);
        }

        // R1（L2 真进程臂）：native-tools 开启态在子进程内装配门面集合。
        // 关闭态 natives 恒为空表 → start 走与 D61 逐帧一致的注册面（既有 5 键行为零扰动）。
        java.util.List<NativeToolMcpFacade> natives = java.util.List.of();
        if (props.getNativeTools().isEnabled()) {
            var nativeService = McpClientAssemblyFixture.service(access,
                    McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE, slowMs));
            var nativeBinding = childAuth == null ? null : McpClientAssemblyFixture.binding(
                    childAuth, access, "s-d73-child-1", McpClientAssemblyFixture.POSITIVE_MESSAGE);
            java.util.List<NativeToolMcpFacade> built = new java.util.ArrayList<>();
            for (com.zl.d73.tool.meta.ToolDescriptor d : com.zl.d73.tool.meta.ToolDescriptor.all()) {
                if (!props.getNativeTools().isAllowed(d.name())) {
                    System.err.println("[d73-mcp-test] native tool hidden by allowlist: " + d.name());
                    continue;
                }
                built.add(new NativeToolMcpFacade(d, McpJsonDefaults.getMapper(), nativeService,
                        nativeBinding));
            }
            natives = built;
            System.err.println("[d73-mcp-test] native tools facade count=" + natives.size());
        }

        // FT-01 服务无响应臂：起服前静默，客户端就绪窗须自行到点（禁无限等待，S176）。
        if (hangMs > 0) {
            System.err.println("[d73-mcp-test] hang begin ms=" + hangMs);
            sleepQuietly(hangMs);
            System.err.println("[d73-mcp-test] hang end ms=" + hangMs);
        }

        McpLocalServer server = McpLocalServer.start(props, null, null, deviceTool, null, null, natives);
        System.err.println("[d73-mcp-test] ready pid=" + ProcessHandle.current().pid()
                + " bind=" + bindMode + " slowMs=" + slowMs
                + " changeDelayMs=" + changeDelayMs + " extra=" + extraTool
                + " hangMs=" + hangMs + " dieAfterMs=" + dieAfterMs + " badFrames=" + badFrames);

        if (changeDelayMs > 0) {
            startToolsChangeDemo(server.delegate(), McpJsonDefaults.getMapper(), extraTool, changeDelayMs);
        }
        // FT-03 服务重启臂：就绪后自杀，父侧须以"进程退＋调用失败"两路观测到（exit 7＝本代注入码）。
        if (dieAfterMs >= 0) {
            startSelfDeath(dieAfterMs);
        }
        // FT-04 错误输出臂：向协议信道写垃圾，验客户端不被带崩、不静默。
        if (!badFrames.isBlank()) {
            startBadFrameInjection(badFrames);
        }

        Thread self = Thread.currentThread();
        while (!self.isInterrupted()) {
            LockSupport.park();
        }
        System.err.println("[d73-mcp-test] main interrupted, shutting down");
        server.shutdown();
    }

    /**
     * C6 演示线程：注册→通知→删除→通知 两次（任务书 C6 明文形态）。
     * 命名线程（非裸虚拟线程）保证 stderr 诊断行可与帧序对账。
     */
    private static void startToolsChangeDemo(McpSyncServer raw, McpJsonMapper mapper,
                                             String toolName, long delayMs) {
        Thread demo = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
                McpSchema.Tool extra = McpSchema.Tool.builder()
                        .name(toolName)
                        .description("演示临时工具（仅列表变化用例）")
                        .inputSchema(mapper, "{\"type\":\"object\",\"properties\":{}}")
                        .build();
                raw.addTool(new McpServerFeatures.SyncToolSpecification(extra,
                        (exchange, arguments) -> new McpSchema.CallToolResult("{}", Boolean.FALSE)));
                raw.notifyToolsListChanged();
                System.err.println("[d73-mcp-test] toolschange demo: add notified name=" + toolName);
                Thread.sleep(delayMs);
                raw.removeTool(toolName);
                raw.notifyToolsListChanged();
                System.err.println("[d73-mcp-test] toolschange demo: remove notified name=" + toolName);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException demoFailure) {
                System.err.println("[d73-mcp-test] toolschange demo failed: "
                        + demoFailure.getClass().getName() + " " + demoFailure.getMessage());
            }
        }, "d73-toolschange-demo");
        demo.setDaemon(true);
        demo.start();
    }

    /** FT-03：就绪 {@code delayMs} 后自杀（exit 7），模拟服务在会话中途崩退。 */
    private static void startSelfDeath(long delayMs) {
        Thread death = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
                System.err.println("[d73-mcp-test] self-death after ms=" + delayMs);
                System.exit(7);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }, "d73-self-death");
        death.setDaemon(true);
        death.start();
    }

    /**
     * FT-04：按 CSV 向协议信道写垃圾行。{@code partial} 故意<b>不换行</b>——撕帧会令后续合法帧
     * 错位，是"错误输出"里最难看、也最该先测清的一档（D279 受控例外）。
     */
    private static void startBadFrameInjection(String csv) {
        Thread injector = new Thread(() -> {
            try {
                Thread.sleep(400);
                for (String raw : csv.split(",")) {
                    String kind = raw.trim();
                    switch (kind) {
                        case "plain" -> System.out.println("this-is-not-a-json-frame");
                        case "nonobj" -> System.out.println("[1,2,3]");
                        case "partial" -> System.out.print("{\"jsonrpc\":\"2.0\",\"id\":");
                        default -> System.err.println("[d73-mcp-test] bad-frame kind ignored: " + kind);
                    }
                    System.out.flush();
                    System.err.println("[d73-mcp-test] bad-frame injected kind=" + kind);
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }, "d73-bad-frame-injector");
        injector.setDaemon(true);
        injector.start();
    }

    /** 有界静默：中断只复位标志，不外抛（子进程入口无调用方可抛）。 */
    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static long longProp(String key, long fallback) {
        try {
            return Long.parseLong(System.getProperty(key, String.valueOf(fallback)));
        } catch (NumberFormatException malformed) {
            return fallback;
        }
    }
}
