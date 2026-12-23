package com.zl.d70.mcp;

import com.zl.d70.mcp.McpClientDiagnostics;
import com.zl.d70.mcp.McpLocalClient;
import com.zl.d70.mcp.McpLocalProperties;
import com.zl.d70.mcp.McpLocalSpec;
import com.zl.d70.mcp.McpToolChangeWatcher;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

/**
 * 客户端会话工厂（新增，§6.2 第 1 件）——键位驱动的<b>唯一客户端出口</b>。
 *
 * <p><b>职责边界（与 {@link McpLocalClient} 的分工）</b>：{@code McpLocalClient} 是能力面
 * （给定参数怎么装配），本件是键位面（{@code app.mcp.client.*} 五个新键怎么翻译成参数）。
 * 两层各只有一个实现点：演示/生产走本件，测试构造异常形态走 {@code McpLocalClient} 全参重载。</p>
 *
 * <p><b>三条禁令（§6.2）与其代码形态</b>：
 * ①构造期禁自动 spawn——本类所有方法都只 {@code build()} client，不 {@code initialize()}；
 * ②禁在工厂里握手——{@code initialize()} 属调用方决策（承 {@code McpLocalClient:98-100}
 * 的取证理由：协商结果是断言对象，藏进工厂就没法取证）；
 * ③禁第二套 ServerParameters 组装——复用 {@link McpLocalClient#serverParameters} 唯一构造点，
 * 本件只决定 {@code javaExe} 入参取值（键位值优先，空回落当前 JVM）。</p>
 */
public final class McpClientSessionFactory {

    private final McpLocalProperties props;
    private final McpJsonMapper mapper = McpJsonDefaults.getMapper();

    public McpClientSessionFactory(McpLocalProperties props) {
        if (props == null) {
            throw new IllegalStateException("SessionFactory 需要已装载的 McpLocalProperties（null=装配错误）");
        }
        // 键位值域在唯一落点 McpLocalProperties#validate() 兜底（D201 定式；C3 硬尺 client<server 在此生效）。
        props.validate();
        this.props = props;
    }

    /**
     * 键位面默认出口：按 {@code tools-list-changed-enabled} 决定是否接线。
     *
     * <p>开关为 true 时工厂<b>自建并持有</b> watcher，调用方经 {@link Managed#watcher()} 读快照；
     * 开关为 false 时 watcher 仍存在但<b>不接线</b>——这就是 §9.3 负向 2 的机检形态
     * （服务端 notify 后 {@code watcher.eventCount()} 恒 0，证明确实没偷偷注册）。</p>
     */
    public Managed openManaged(Consumer<String> stdErrorHandler) {
        McpToolChangeWatcher watcher = new McpToolChangeWatcher();
        boolean attach = props.getClient().isToolsListChangedEnabled();
        McpLocalClient.Session session = openRaw(stdErrorHandler,
                attach ? watcher::onToolsChanged : null, attach);
        return new Managed(session, watcher, attach);
    }

    /** 会话与其观察面的成对句柄（watcher 未接线时依然可安全查询，恒 0）。 */
    public record Managed(McpLocalClient.Session session, McpToolChangeWatcher watcher,
                          boolean consumerAttached) {
    }

    /** 简形：只要会话句柄（键位开关语义照常生效）。 */
    public McpLocalClient.Session open(Consumer<String> stdErrorHandler) {
        return openManaged(stdErrorHandler).session();
    }

    /** 键位快照（R2：{@code McpDialogBridgeHolder} 构桥需要同一 props——禁第二份配置读点）。 */
    public McpLocalProperties properties() {
        return props;
    }

    /**
     * args 键切分（D234 消费面，包可见供单测直测）：空白分词、逐 token 透传；
     * null/空白 → 空列表（R01 行为恒等臂）。
     */
    static List<String> splitArgs(String raw) {
        List<String> out = new java.util.ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String token : raw.trim().split("\\s+")) {
            if (!token.isBlank()) {
                out.add(token);
            }
        }
        return out;
    }

    /**
     * 显式接线出口（演示/用例专用）：无论键位开关，consumer 一律接上——用于 C6 用例把
     * "接线能力"与"键位门"分离验证（键位面 false 时的零监听面反证走 {@link #open(Consumer)}
     * 配 watcher 计数=0，见 §9.3 负向 2）。
     */
    public McpLocalClient.Session openWithConsumer(Consumer<String> stdErrorHandler,
                                                   Consumer<List<McpSchema.Tool>> toolsChangeConsumer) {
        return openRaw(stdErrorHandler, toolsChangeConsumer, toolsChangeConsumer != null);
    }

    private McpLocalClient.Session openRaw(Consumer<String> stdErrorHandler,
                                           Consumer<List<McpSchema.Tool>> toolsChangeConsumer,
                                           boolean consumerAttached) {
        McpLocalProperties.Client c = props.getClient();
        String javaExe = (c.getJavaExecutable() == null || c.getJavaExecutable().isBlank())
                ? McpLocalClient.currentJavaExecutable()
                : c.getJavaExecutable();
        // D234（R2 兑现键位）：app.mcp.client.args 在 R01 是"声明未消费"的悬空键——
        // 生产装配形态（device-tool.enabled=true 的子进程需带外 bind 键）没有注入通道，
        // 键-码一致性在此闭合。空串=空列表=R01 行为逐参恒等。
        // 值域纪律：本键只透传 token，不做二次解析/改写（argv 组装唯一实现点仍在
        // McpLocalClient.serverParameters，禁令③不破）。
        List<String> extraArgs = splitArgs(c.getArgs());
        ServerParameters params = McpLocalClient.serverParameters(javaExe,
                McpLocalClient.currentClasspath(), extraArgs);
        StdioClientTransport transport = new StdioClientTransport(params, mapper);
        if (stdErrorHandler != null) {
            transport.setStdErrorHandler(stdErrorHandler);
        }
        McpClient.SyncSpec spec = McpClient.sync(transport)
                .requestTimeout(Duration.ofMillis(c.getRequestTimeoutMs()))
                .initializationTimeout(Duration.ofMillis(c.getInitializationTimeoutMs()))
                .clientInfo(new McpSchema.Implementation(McpLocalSpec.CLIENT_NAME, McpLocalSpec.CLIENT_VERSION))
                .capabilities(McpSchema.ClientCapabilities.builder().build());
        if (consumerAttached && toolsChangeConsumer != null) {
            spec.toolsChangeConsumer(toolsChangeConsumer);
        }
        McpSyncClient client = spec.build();
        McpClientDiagnostics.emit("launch", "requestTimeoutMs=" + c.getRequestTimeoutMs()
                + " initTimeoutMs=" + c.getInitializationTimeoutMs()
                + " spawnWaitMs=" + c.getSpawnWaitMs()
                + " toolsChanged=" + c.isToolsListChangedEnabled()
                + " consumerAttached=" + consumerAttached
                + " " + McpClientDiagnostics.describe(client));
        return new McpLocalClient.Session(client, transport);
    }
}
