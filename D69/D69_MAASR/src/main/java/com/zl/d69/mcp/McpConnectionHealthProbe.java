package com.zl.d69.mcp;

import com.zl.d69.mcp.McpClientDiagnostics;
import io.modelcontextprotocol.client.McpSyncClient;

/**
 * MCP 连接健康快照件（A-101 推荐形态：自研、零依赖新增、零 bean、零端口）。
 *
 * <p><b>为什么不用 actuator</b>：本代 DoD 硬前提是"零网络端口"（Server 侧
 * {@code WebApplicationType.NONE}，Client 侧只走 stdio）。健康判据因此收敛为一个
 * <b>纯静态函数</b>：调用方随时取一行快照，无 bean、无注册、无后台线程。</p>
 *
 * <p><b>判据封闭集（C21）</b>：{@link McpClientDiagnostics#describe}／{@code isInitialized()}／
 * {@code getCurrentInitializationResult()}／{@code ping()}，进程存活走 {@link ProcessHandle#of(long)}；
 * <b>禁</b>反射掏 SDK 私有字段（D210 同族禁令）。</p>
 *
 * <p><b>字段面封闭（DoD-7）</b>：单行、键序固定
 * {@code state=… childPid=… alive=… initOk=… pingRttMs=… probeFailed=…}；
 * {@code state=} 段由 {@code describe} 产出（可追加 protocolVersion/serverInfo 子字段），
 * 本件不自造状态字面。未探测时 {@code pingRttMs=-1 probeFailed=none}，不得读成"探测成功"。</p>
 *
 * <p><b>信道纪律（KP88）</b>：零 {@code System.out}，且本件不打印——返回串即交付形态。
 * 代际归属：新增件（非迁入）；判据：任务书 §6.2／C21／DoD-7／A-101。</p>
 */
public final class McpConnectionHealthProbe {

    /** 快照行前缀（守卫与转录件按此前缀捞行；与 {@code McpClientDiagnostics.LINE_PREFIX} 区分）。 */
    public static final String LINE_PREFIX = "[d69-mcp-health]";

    private McpConnectionHealthProbe() {
    }

    /** 便捷形态：不带子进程 pid（{@code alive=unknown}，其余同上）。 */
    public static String snapshot(McpSyncClient client) {
        return snapshot(client, -1L);
    }

    /**
     * 单行健康快照。{@code client=null} 时状态段为 {@code state=NULL_CLIENT}（承 FT-05c 既有形态）；
     * {@code childPid<=0} 视为未知，不外推存活态。
     */
    public static String snapshot(McpSyncClient client, long childPid) {
        StringBuilder sb = new StringBuilder(LINE_PREFIX).append(' ');
        sb.append(McpClientDiagnostics.describe(client));
        sb.append(" childPid=").append(childPid);
        sb.append(" alive=").append(aliveOf(childPid));
        String initFlag = initOk(client);
        sb.append(" initOk=").append(initFlag);
        long rttMs = -1L;
        String probeFailed = "none";
        // ping 只在握手完成后发：未 initialize 时 SDK 直接抛，那是"未就绪"而非"链路故障"，
        // 混进 probeFailed 会让 FT-05c 的形态判据失去区分度（C21 语义边界）。
        if ("true".equals(initFlag)) {
            long begin = System.nanoTime();
            try {
                client.ping();
                rttMs = (System.nanoTime() - begin) / 1_000_000L;
            } catch (RuntimeException pingFailure) {
                probeFailed = pingFailure.getClass().getName();
            }
        }
        sb.append(" pingRttMs=").append(rttMs);
        sb.append(" probeFailed=").append(probeFailed);
        return sb.toString();
    }

    /** 进程存活三态：{@code true}／{@code false}／{@code unknown}（pid 非正或查询受限）。 */
    private static String aliveOf(long childPid) {
        if (childPid <= 0L) {
            return "unknown";
        }
        try {
            return ProcessHandle.of(childPid).map(handle -> Boolean.toString(handle.isAlive()))
                    .orElse("false");
        } catch (SecurityException restricted) {
            return "unknown";
        }
    }

    /** 握手完成位：{@code true}／{@code false}／{@code probe_failed}（探测本身外抛时）。 */
    private static String initOk(McpSyncClient client) {
        if (client == null) {
            return "false";
        }
        try {
            return Boolean.toString(client.isInitialized());
        } catch (RuntimeException probeFailure) {
            return "probe_failed";
        }
    }
}
