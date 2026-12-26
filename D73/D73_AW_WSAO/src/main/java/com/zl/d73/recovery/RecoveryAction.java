package com.zl.d73.recovery;

import com.zl.d73.recovery.RecoveryPolicy;

/**
 * 恢复动作（策略表的输出位，共 6 值）。
 *
 * <p>四个布尔位是本枚举的全部语义，且互斥关系由构造期钉死：<b>重放位不终止</b>、
 * <b>终止位不消耗重放预算</b>——一旦有人给 {@code TERMINATE} 加上 {@code consumesAttempt}，
 * 「终止」就会变成还能继续数下去的状态，无限循环防护当场失效。故这里用断言而非注释约束。</p>
 *
 * <p>与 {@code NodeOutcome}／{@code RouteOutcome} 的关系：本枚举是<b>处置</b>轴，
 * 前两者是<b>结论</b>轴，不可互替。一次决策既给动作（怎么继续）也由动作导出
 * 结论态（给调用方看什么），映射见 {@link RecoveryPolicy} 行的 {@code terminalStatus} 列。</p>
 *
 * <p>记忆简语：两种重放、四种收口；重放不终止，终止不计数。</p>
 */
public enum RecoveryAction {

    /** 原位重放：入参不变再跑一次，仅当重复执行安全（幂等读／非锚定读）时有意义。 */
    REPLAY_SAME("原位重放", "RECOVERY_REPLAY_SAME", true, false, false, false),

    /** 改写后重放：换一个合法输入形态再跑（检索空最常见——改写查询词而非原样重打）。 */
    REPLAY_ALTERNATIVE("改写后重放", "RECOVERY_REPLAY_ALTERNATIVE", true, false, false, false),

    /** 降级回答：不再取理想证据，按已有事实给受限定结论（不装作成功）。 */
    DEGRADE_ANSWER("降级回答", "RECOVERY_DEGRADED_ANSWER", false, true, false, false),

    /** 向用户澄清：系统自身补不齐输入，须用户补事实；不泄露缺失对象的可见性。 */
    CLARIFY_USER("向用户澄清", "RECOVERY_CLARIFY_USER", false, true, false, true),

    /** 挂起待人工：判定权在人（高风险建单、裁决冲突），本层无权自动收口。 */
    SUSPEND_HUMAN("挂起待人工", "RECOVERY_SUSPEND_HUMAN", false, true, true, false),

    /** 终止：本链到此为止，向外落明确的失败态。 */
    TERMINATE("终止", "RECOVERY_TERMINATED", false, true, false, false);

    private final String label;
    private final String code;
    private final boolean consumesAttempt;
    private final boolean terminatesRun;
    private final boolean needsHuman;
    private final boolean needsUser;

    RecoveryAction(String label, String code, boolean consumesAttempt, boolean terminatesRun,
                   boolean needsHuman, boolean needsUser) {
        this.label = label;
        this.code = code;
        this.consumesAttempt = consumesAttempt;
        this.terminatesRun = terminatesRun;
        this.needsHuman = needsHuman;
        this.needsUser = needsUser;
        if (consumesAttempt == terminatesRun) {
            throw new IllegalStateException("动作位互斥被破坏: " + name());
        }
        if (needsHuman && needsUser) {
            throw new IllegalStateException("动作不得同时要人与用户: " + name());
        }
    }

    public String label() {
        return label;
    }

    /** 机器可读码（本层专用，未进 {@code ResultCode}／{@code RagErrorCode}，不扩前代错误码面）。 */
    public String code() {
        return code;
    }

    public boolean consumesAttempt() {
        return consumesAttempt;
    }

    public boolean terminatesRun() {
        return terminatesRun;
    }

    public boolean needsHuman() {
        return needsHuman;
    }

    public boolean needsUser() {
        return needsUser;
    }

    /** 是否属重放类动作（与 {@link #consumesAttempt()} 同源，供预算与守卫复用，禁另写判据）。 */
    public boolean isReplay() {
        return consumesAttempt;
    }
}