package com.zl.d70.execution;

/**
 * 执行记录持久层的<b>运行参数</b>（本代 D70 新增：三个上限，全部有明确失效方向）。
 *
 * <p>本 record 的校验写在规范构造器里，<b>不存在未过校验的实例</b>；
 * 生产者是配置装配面的 {@code WorkflowExecutionProperties#toSettings()}（把四个配置值原样传入），
 * 测试则直接构造。之所以不让存储件直读配置类：
 * 存储层要在单测里用非缺省值反复构造（超限、极小窗口），若直读 Spring 配置件，
 * 单测就得开容器；把「读键」与「用键」之间放一个已校验的纯值对象，容器面与逻辑面各自可测。</p>
 *
 * <p><b>数字唯一落点在 {@code application.yml}</b>：本 record 不留任何默认值副本
 * （前代同纪律，注释内也不写具体数字）。配置缺键时字段为零值，由 {@link #fromRaw} 直接拒绝，
 * 禁静默回落到隐性默认。</p>
 *
 * @param maxEventRows        单条记录最多保留的事件行数（含登记行）；超限后不再写事件行，
 *                            留痕完整性由「事件行数 &lt; 版本数＋1」自证（取舍 K-3）
 * @param historyReadLimit    {@code history()} 单次最多重建的快照数
 * @param unfinishedScanLimit 恢复扫描一次最多取多少条未完成记录
 * @param staleAfterSeconds   未完成记录的<b>新鲜度</b>边界（秒）：{@code 注入时钟 - epochSecond}
 *                            超过该值即判「陈旧」，恢复层只报告不自动重放
 *                            （方向与审批时限一致——挂太久的事不该被一次重启悄悄推下去）
 */
public record WorkflowExecutionSettings(long maxEventRows,
                                        int historyReadLimit,
                                        int unfinishedScanLimit,
                                        long staleAfterSeconds) {

    /**
     * 校验即构造（唯一入口，无旁路）。
     *
     * <p>本 record 刻意<b>不</b>提供「先建对象再校验」的两段式：
     * 一旦存在一个未过校验的实例，「maxEventRows=0 会不会流到存储层」就成了要靠调用方自觉的问题，
     * 而 0 上限在存储层等价于「关掉留痕」——静默降级比启动期报错难查得多。</p>
     */
    public WorkflowExecutionSettings {
        if (maxEventRows < 1L) {
            throw new IllegalArgumentException("maxEventRows 须为正（留痕上限为 0 等于关掉可追溯性）: " + maxEventRows);
        }
        if (historyReadLimit < 1) {
            throw new IllegalArgumentException("historyReadLimit 须为正: " + historyReadLimit);
        }
        if (unfinishedScanLimit < 1) {
            throw new IllegalArgumentException("unfinishedScanLimit 须为正: " + unfinishedScanLimit);
        }
        if (staleAfterSeconds < 1L) {
            throw new IllegalArgumentException("staleAfterSeconds 须为正（无界即等于允许复活任意年龄的链）: "
                    + staleAfterSeconds);
        }
        // 重建尺不得大于保留尺，否则「读得比留得多」＝每次扫描都按上限空转，且掩盖超限事实
        if (historyReadLimit > maxEventRows) {
            throw new IllegalArgumentException("historyReadLimit 不得大于 maxEventRows（两尺方向须一致）: "
                    + historyReadLimit + " > " + maxEventRows);
        }
    }

    /** 日志友好形式（不含路径与任何标识）。 */
    @Override
    public String toString() {
        return "WorkflowExecutionSettings[maxEventRows=" + maxEventRows
                + ", historyReadLimit=" + historyReadLimit
                + ", unfinishedScanLimit=" + unfinishedScanLimit
                + ", staleAfterSeconds=" + staleAfterSeconds + "]";
    }
}
