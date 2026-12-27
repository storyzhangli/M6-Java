package com.zl.d74.wftrace;

import com.zl.d74.wftrace.FlowTraceRecorder;

/**
 * 轨迹采集预算（记录条数上限 ＋ 慢步阈值）。
 *
 * <p>本代刻意<b>不把轮数上限放进这里</b>：执行轮数的权威值是节点契约的
 * {@code maxAttempts()}（D64 在册），观测层再存一份就成了两个真相。
 * 这里只放两个<b>纯观测资源参数</b>——它们不影响业务判定，只决定
 * 「一条轨迹最多留多少行、多久算慢」。</p>
 *
 * <p>预算的作用是被打断而不是打满：轨迹条数触顶后采集器进入
 * {@link FlowTraceRecorder#isBudgetExhausted()} 状态并<b>继续接受业务调用</b>，
 * 只丢后续行。观测件绝不允许因为自己满了就把流程抛死——
 * 那是把可观测性做成新的故障源。</p>
 *
 * @param maxRecords     单次实例最多保留的轨迹行数，必须为正
 * @param slowStepMicros 慢步阈值（微秒），必须为非负；0 表示不判慢步
 */
public record WfTraceBudget(int maxRecords, long slowStepMicros) {

    /** 在册默认值：单实例 64 行。 */
    public static final int DEFAULT_MAX_RECORDS = 64;

    /** 在册默认值：慢步阈值 250 毫秒（换算微秒后为 250_000）。 */
    public static final long DEFAULT_SLOW_STEP_MICROS = 250_000L;

    /** 上限护栏：超过即拒绝构造（防「一百万行」把堆吃穿）。 */
    public static final int MAX_RECORDS_CEILING = 4_096;

    public WfTraceBudget {
        if (maxRecords < 1 || maxRecords > MAX_RECORDS_CEILING) {
            throw new IllegalArgumentException("maxRecords 须在 1.." + MAX_RECORDS_CEILING + "：" + maxRecords);
        }
        if (slowStepMicros < 0) {
            throw new IllegalArgumentException("slowStepMicros 禁为负：" + slowStepMicros);
        }
    }

    /** 在册默认预算。 */
    public static WfTraceBudget defaults() {
        return new WfTraceBudget(DEFAULT_MAX_RECORDS, DEFAULT_SLOW_STEP_MICROS);
    }

    /** 不判慢步的预算（用于确定性测试）。 */
    public static WfTraceBudget neverSlow(int maxRecords) {
        return new WfTraceBudget(maxRecords, 0L);
    }

    /** 本阈值是否启用慢步判定。 */
    public boolean slowCheckEnabled() {
        return slowStepMicros > 0L;
    }
}
