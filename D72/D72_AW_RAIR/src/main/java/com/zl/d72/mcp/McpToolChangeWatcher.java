package com.zl.d72.mcp;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 工具列表变化观察件（
 * <p><b>存在理由（C6/G-c1）</b>：SDK 的 {@code McpClient.SyncSpec#toolsChangeConsumer} 收的是
 * 回调，测试与演示需要一个"收到了什么"的可断言记录体。本件把每帧通知落成
 * <b>名字集合的快照序列</b>，断言口径只有一类：<b>集合差集</b>（新增集/删除集恰等于预期）。</p>
 *
 * <p><b>断言纪律（承 D203／§9.1-#7）</b>：
 * ①<b>禁断到达顺序</b>——SDK 不承诺多帧通知的时序，集合快照也不得被用来推断顺序；
 * ②<b>禁断"恰好收到 1 次通知"</b>——SDK 可能补发（任务书 C6 明文）。本件如实记录全部到达帧，
 * "恰好 1 次"若实测成立也只是<b>实测事实</b>，由用例注释声明，不写进 {@code assert} 主判据
 * （主判据=并集/差集恰等）。
 * ③无共享可变静态字段——每个实例独立持有记录，多会话并行互不污染（§6.2 禁止列）。</p>
 *
 * <p>线程安全：通知帧来自 SDK 后台读线程，读取断言发生在测试主线程，
 * 故底层用同步化容器；{@link #snapshots()} 返回防御性拷贝。</p>
 */
public final class McpToolChangeWatcher {

    /** 每次到达通知的名字集合快照（到达先后仅为记录序，非契约断言对象）。 */
    private final List<Set<String>> snapshots = Collections.synchronizedList(new ArrayList<>());

    /** 注册进 {@code SyncSpec#toolsChangeConsumer} 的回调本体。 */
    public void onToolsChanged(List<McpSchema.Tool> tools) {
        Set<String> names = new LinkedHashSet<>();
        if (tools != null) {
            for (McpSchema.Tool t : tools) {
                if (t != null && t.name() != null) {
                    names.add(t.name());
                }
            }
        }
        snapshots.add(Collections.unmodifiableSet(names));
    }

    /** 全部到达快照的并集（"曾经出现过的名字"——差集断言的两翼之一）。 */
    public Set<String> union() {
        Set<String> all = new LinkedHashSet<>();
        synchronized (snapshots) {
            for (Set<String> s : snapshots) {
                all.addAll(s);
            }
        }
        return all;
    }

    /** 末帧快照；无任何到达时返回空集（空集≠未注册——未注册判据用 {@link #eventCount()}）。 */
    public Set<String> latest() {
        synchronized (snapshots) {
            return snapshots.isEmpty() ? Set.of() : snapshots.get(snapshots.size() - 1);
        }
    }

    /**
     * 关闭态反证主尺：consumer 未接线时应恒 0。
     * 注意本值是"是否注册了监听面"的证据，<b>不用于</b>开启态的次数承诺（纪律②）。
     */
    public int eventCount() {
        return snapshots.size();
    }

    /** 快照序列防御性拷贝（供证据件 dump）。 */
    public List<Set<String>> snapshots() {
        synchronized (snapshots) {
            return List.copyOf(snapshots);
        }
    }
}
