package com.zl.d69.recovery;

import com.zl.d69.recovery.FailureFamily;
import com.zl.d69.recovery.RetryOwnership;

/**
 * 故障性质（策略表第二键）：同族不同性质的处置完全不同，故不能只按族建表。
 *
 * <p>例：{@link FailureFamily#TOOL_FAILURE} 里 {@code BACKEND_FAIL}（瞬时可重放）与
 * {@code DISABLED}（禁用位关掉，重放一万次仍是 {@code DISABLED}）若同判一行，
 * 就会对不可恢复的故障反复打库——正是本代要防的「无限循环」变体。</p>
 *
 * <p>记忆简语：四性质——瞬时可试、永久止、策略禁试、缺料问人。</p>
 */
public enum FailureNature {

    /** 瞬时：同一请求再试一次有机会不同果（依赖抖动、连接失败、限流退避后可恢复）。 */
    TRANSIENT("瞬时"),

    /** 永久：重试必然复现同果（后端明确失败且非抖动、数据源已不可用、解析失败）。 */
    PERMANENT("永久"),

    /** 策略拒：判定结果为不可办（禁用位、越权、越界、冲突、终态不可逆）。 */
    POLICY("策略拒"),

    /** 缺料：输入或事实不足，系统自身无法补全，须由用户或人工提供。 */
    USER_INPUT("缺料");

    private final String label;

    FailureNature(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /**
     * 是否允许进入重放候选。<b>只有 {@code TRANSIENT} 是候选</b>：{@code PERMANENT} 重放必同果，
     * {@code POLICY} 重放是同一道门第二次撞，{@code USER_INPUT} 重放是把同一个缺参请求再送一遍。
     *
     * <p>本判据同时被策略表构造期（禁为非瞬时性质声明重放动作）与账本第 4 步使用，
     * 是一处判据而非两处写法。</p>
     *
     * <p>注意这只是<b>候选</b>位，最终能否重放还要过 {@link RetryOwnership} 与
     * {@code RecoveryLedger} 的预算与无进展检测——三层都放行才真的重放，
     * 缺任一层即终止，这是「禁无限循环」的结构保证。</p>
     */
    public boolean replayCandidate() {
        return this == TRANSIENT;
    }
}
