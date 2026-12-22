package com.zl.d69.mcp;

import com.zl.d69.mcp.McpClientSessionFactory;
import com.zl.d69.mcp.McpDialogToolBridge;
import com.zl.d69.mcp.McpLocalClient;
import com.zl.d69.mcp.McpLocalServerMain;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 对话桥接会话持有者（R2 需求②的承载件）。
 *
 * <p><b>职责</b>：把 A-79"装能力不装连接"的装配位推进到对话运行期——首次工具回合
 * {@link #acquire()} 时经容器里的 {@link McpClientSessionFactory} 开一条真实
 * Stdio 会话（spawn 生产 {@link McpLocalServerMain} 子进程，R2 起该子进程在
 * device-tool 开启态走 {@code config.McpServerProductionAssembly} 生产装配），
 * 构造 {@link McpDialogToolBridge} 并常驻复用；{@code @PreDestroy} 统一关。</p>
 *
 * <p><b>为什么常驻一条而不是每请求一条</b>：Stdio 会话与身份绑定是一对一硬关系
 * （P2 的身份在装配期绑进委派件，进程活着身份就固定）。对话侧的多用户隔离靠的是
 * HTTP 链上既有 {@code AuthContextFilter}（每请求服务端解析）——MCP 桥接形态本代
 * 定位为"宿主进程级演示/单机生产"链路，跨租户并发服务属 装配位议题（多实例
 * 池化或 per-principal 会话键），本件不冒充它不存在的问题的解。</p>
 *
 * <p><b>失败不降级（C9）</b>：spawn/握手失败后本件进入永久不可用态（不重试、
 * 不回落本地直连）——首次失败已把异常形态记入 {@link #lastFailure()} 诊断面，
 * 路由侧据此 fail-closed 回 BACKEND_FAIL。</p>
 *
 * <p>代际归属：M5-Java / R2。判据：R2 任务书②③④。</p>
 */
@Component
@ConditionalOnProperty(prefix = "app.mcp.client", name = "dialog-bridge-enabled", havingValue = "true")
public class McpDialogBridgeHolder implements AutoCloseable {

    private final McpClientSessionFactory factory;
    private final Object lock = new Object();

    private volatile McpDialogToolBridge bridge;
    private volatile boolean tried;
    private volatile String lastFailure;
    /** 子进程 stderr 采样环（诊断面：任务书④四场景取证 + ⑤绑定 trace 落点核对）。 */
    private final List<String> stdErrTail = new ArrayList<>();

    public McpDialogBridgeHolder(McpClientSessionFactory factory) {
        this.factory = factory;
    }

    /** 懒建常驻桥；失败返回 null（调用方 fail-closed，禁在本方法内造替代实现）。 */
    public McpDialogToolBridge acquire() {
        synchronized (lock) {
            if (bridge != null) {
                return bridge;
            }
            if (tried) {
                return null; // 已失败过一次：不自动重试（重试语义属上层决策，见类 javadoc）。
            }
            tried = true;
            try {
                McpLocalClient.Session session = factory.open(this::recordStdErr);
                // 握手时序属调用方决策（§6.2 禁令②的对话侧形态）：先 initialize 再交桥——
                // 桥构造只认"已装配 session"，不承担握手取证。
                session.client().initialize();
                bridge = new McpDialogToolBridge(factory.properties(), session);
                return bridge;
            } catch (Exception failure) {
                lastFailure = failure.getClass().getName() + ": " + failure.getMessage();
                return null;
            }
        }
    }

    /** 当前桥（不触发建连——对话热路径用：没建过就没有，交路由器决策）。 */
    public McpDialogToolBridge current() {
        return bridge;
    }

    /** 最近一次建桥失败摘要（null=未失败）。 */
    public String lastFailure() {
        return lastFailure;
    }

    /** 子进程 stderr 尾部采样（上限 200 行，环形截断；证据件归档用）。 */
    public List<String> stdErrTail() {
        synchronized (stdErrTail) {
            return List.copyOf(stdErrTail);
        }
    }

    private void recordStdErr(String line) {
        synchronized (stdErrTail) {
            if (stdErrTail.size() >= 200) {
                stdErrTail.remove(0);
            }
            stdErrTail.add(line);
        }
    }

    @Override
    public void close() {
        McpDialogToolBridge local;
        synchronized (lock) {
            local = bridge;
            bridge = null;
        }
        if (local != null) {
            local.close();
        }
    }
}
