package com.zl.d73.mcp;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * 客户端结构化诊断件（新增，§6.2 第 3 件；G-5 可断的 {@code describe()} 快照在此）。
 *
 * <p><b>信道纪律</b>：诊断只走 {@code System.err}（D165/KP88——stdout 是协议信道，
 * 一行 println 就是一帧脏数据），且<b>禁输出任何口令</b>（§6.2 禁止列）。本件同时是
 * 证据主通道的设计前提：D206 已证子进程文件日志等价失效，客户端侧诊断行 +
 * stderr 收集件即运行时证据的唯一可靠来源。</p>
 *
 * <p><b>为什么单独成件</b>：诊断格式若散落在工厂/桥接/测试里，"launch/initialize/close 三段
 * 可机检"就没有单一实现点。本件把行式（{@link #emit}）与快照串（{@link #describe}）收敛为一处，
 * 用例只断结构前缀与字段名，不锁死取值。</p>
 */
public final class McpClientDiagnostics {

    /** 诊断行前缀（守卫与转录件按此前缀捞行）。 */
    public static final String LINE_PREFIX = "[d73-mcp-client]";

    private McpClientDiagnostics() {
    }

    /** 阶段打点：{@code stage} ∈ {launch, initialize, close, bridge, readiness}。 */
    public static void emit(String stage, String detail) {
        System.err.println(LINE_PREFIX + " stage=" + stage
                + " elapsedMs=" + (System.nanoTime() / 1_000_000L)
                + " pid=" + ProcessHandle.current().pid()
                + " " + detail);
    }

    /**
     * 状态快照单行（C2 状态机的可断言投影；需求①"连接成功"场景 G-5 证据面）。
     *
     * <p>状态判据只用公开 API：{@code isInitialized()} 与
     * {@code getCurrentInitializationResult()}——{@code LifecycleInitializer} 包私有不可 import
     * （D210），任何"从内部初始化器掏状态"的写法都属违例。</p>
     */
    public static String describe(McpSyncClient client) {
        if (client == null) {
            return "state=NULL_CLIENT";
        }
        StringBuilder sb = new StringBuilder();
        boolean initialized;
        try {
            initialized = client.isInitialized();
        } catch (RuntimeException probeFailure) {
            // isInitialized 理论上不外抛；真外抛=SDK 包装缺失，按未初始化记录并留异常类名（禁裸吞）。
            sb.append("state=PROBE_FAILED(").append(probeFailure.getClass().getName()).append(')');
            return sb.toString();
        }
        sb.append("state=").append(initialized ? "INITIALIZED" : "NOT_INITIALIZED");
        if (initialized) {
            try {
                McpSchema.InitializeResult r = client.getCurrentInitializationResult();
                if (r != null) {
                    sb.append(" protocolVersion=").append(r.protocolVersion());
                    if (r.serverInfo() != null) {
                        sb.append(" serverInfo=").append(r.serverInfo().name())
                                .append(':').append(r.serverInfo().version());
                    }
                }
            } catch (RuntimeException infoFailure) {
                sb.append(" initResultProbeFailed=").append(infoFailure.getClass().getName());
            }
        }
        return sb.toString();
    }

    /**
     * 子进程就绪等待（§7.3：{@code client.spawn-wait-ms} 的消费点；C5 拒启形态快速暴露）。
     *
     * <p>语义=在给定上限内轮询握手是否已完成（首帧可读的等价判据就是 initialize 完成或被拒）。
     * 用<b>有界等待+短睡</b>实现，上限即入参；这不是 C4 禁的"sleep 代替 awaitForExit"——
     * 那里禁的是用 sleep 断言"进程真退"，此处断的是"就绪窗口内完成"，窗口本身就是被测契约。
     * 调用方通常在后台线程发起 {@code initialize()}，本方法观察其结果。</p>
     *
     * @return true=窗口内已初始化；false=窗口耗尽仍未初始化（拒启/超时形态）
     */
    public static boolean waitForReadiness(McpSyncClient client, long spawnWaitMs) {
        long deadline = System.nanoTime() + spawnWaitMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            try {
                if (client.isInitialized()) {
                    return true;
                }
            } catch (RuntimeException probeFailure) {
                return false;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }
}
