package com.zl.d71.recovery;

/**
 * 终止原因（「为什么停」），与策略行的 {@code terminalAction}（「停成什么态」）分列。
 *
 * <p>分列的理由是排障时问的是两个不同问题：现场要区分「预算就是 2 次，用完了」与
 * 「明明还有预算，但两次结果一模一样所以提前收手」。混成一个码，运维侧就无法判断
 * 到底是策略太紧还是故障没变。</p>
 *
 * <p>{@link #NO_PROGRESS} 与 {@link #STEP_LIMIT} 是本代新增的<b>循环守卫</b>原因位：
 * 前者防「同签名重复打转」，后者是全局兜底闸——即便策略表被后人改错，运行也不会越限。</p>
 *
 * <p>记忆简语：五条止因——用完、无进展、禁试、越限、上游已止。</p>
 */
public enum TerminationCause {

    /** 该位重试预算用尽（预算来源见 {@link RecoveryBudget#source()}，一律取前代契约值）。 */
    BUDGET_EXHAUSTED("重试预算耗尽", "RECOVERY_BUDGET_EXHAUSTED"),

    /** 同签名重复：重放没带来任何可观测变化，继续即原地打转。 */
    NO_PROGRESS("无进展（同签名重复）", "RECOVERY_NO_PROGRESS"),

    /** 策略禁重放：性质为策略拒／缺料，或重试权不在本层。 */
    REPLAY_FORBIDDEN("策略禁重放", "RECOVERY_REPLAY_FORBIDDEN"),

    /** 全局步限护栏触发：单实例内决策步数越上限（防策略表被改错后的兜底）。 */
    STEP_LIMIT("全局步限护栏", "RECOVERY_STEP_LIMIT"),

    /** 上游已终态：前代状态机／运行实例已收敛，本层不得再推进。 */
    UPSTREAM_TERMINAL("上游已终态", "RECOVERY_UPSTREAM_TERMINAL");

    private final String label;
    private final String code;

    TerminationCause(String label, String code) {
        this.label = label;
        this.code = code;
    }

    public String label() {
        return label;
    }

    public String code() {
        return code;
    }

    /** 是否属循环守卫类原因（文档与告警口径据此分桶，非主观判断）。 */
    public boolean isLoopGuard() {
        return this == NO_PROGRESS || this == STEP_LIMIT;
    }
}