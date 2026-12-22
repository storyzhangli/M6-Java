package com.zl.d69.recovery;

import com.zl.d69.common.ResultCode;
import com.zl.d69.recovery.FailureSignal;
import com.zl.d69.recovery.RecoveryAction;
import com.zl.d69.recovery.RetryOwnership;
import com.zl.d69.recovery.TerminationCause;
import com.zl.d69.workflow.WorkflowStatus;

import java.util.Objects;

/**
 * 恢复决策：一次判定（含判定序七步的落点与全部依据）的不可变快照。
 *
 * <p>本记录是测试与演示的<b>唯一</b>断言面：所有字段都来自策略行与账本状态，
 * 无一处是「事后补的解释」。因此 {@link #reasonCode()} 与 {@link #cause()} 的成对关系、
 * {@link #replaysLeft()} 与动作的相容关系都在构造期钉死——写错即刻红，不靠测试兜。</p>
 *
 * @param signal         触发本次判定的故障信号
 * @param action         本次决定的动作
 * @param cause          终止原因；重放类动作必为 {@code null}（还没终止，不该有终止原因）
 * @param attemptsUsed   该位已执行次数（含刚失败的那一次）
 * @param attemptBudget  该位预算上限（取自前代契约，见 {@link RecoveryBudget#source()}）
 * @param replaysLeft    决策时该位剩余额度（含本次；重放决策须 {@code >= 1}，不为负）
 * @param ownership      重试权归属（来自策略行）
 * @param terminalStatus 收口落到的前代状态；重放时为 {@code null}
 * @param resultCode     对外结果码；重放时为 {@code null}
 * @param reasonCode     机器可读原因码（终止类必非空）
 * @param note           人类可读说明（含预算出处）
 * @param elapsedMillis  耗时位（注入时钟，唯一允许随执行变化的字段）
 */
public record RecoveryDecision(FailureSignal signal,
                               RecoveryAction action,
                               TerminationCause cause,
                               int attemptsUsed,
                               int attemptBudget,
                               int replaysLeft,
                               RetryOwnership ownership,
                               WorkflowStatus terminalStatus,
                               ResultCode resultCode,
                               String reasonCode,
                               String note,
                               long elapsedMillis) {

    public RecoveryDecision {
        Objects.requireNonNull(signal, "signal");
        Objects.requireNonNull(action, "action");
        if (attemptsUsed < 1) {
            throw new IllegalArgumentException("attemptsUsed 须为正: " + attemptsUsed);
        }
        if (attemptBudget < 1) {
            throw new IllegalArgumentException("attemptBudget 须为正: " + attemptBudget);
        }
        if (replaysLeft < 0) {
            throw new IllegalArgumentException("replaysLeft 不得为负: " + replaysLeft);
        }
        if (ownership == null) {
            throw new IllegalArgumentException("ownership 不得为空（重试权必须显式）");
        }
        if (action.isReplay()) {
            if (cause != null) {
                throw new IllegalStateException("重放动作不得携带终止原因: " + action + " " + cause);
            }
            if (replaysLeft < 1) {
                throw new IllegalStateException("重放动作必须有剩余预算: " + signal.site());
            }
            if (terminalStatus != null || resultCode != null) {
                throw new IllegalStateException("重放动作不得预先落收口态: " + signal.site());
            }
            if (!ownership.mayReplayHere()) {
                throw new IllegalStateException("归属不在本层却放行重放: " + ownership);
            }
        } else {
            if (cause == null) {
                throw new IllegalStateException("收口动作必须有终止原因: " + action);
            }
            if (terminalStatus == null || resultCode == null) {
                throw new IllegalStateException("收口动作必须给出状态与结果码: " + signal.site());
            }
            if (signal.site().hasWriteEffect() && action.isReplay()) {
                throw new IllegalStateException("写位禁重放，实码不应到达此处: " + signal.site());
            }
        }
        if (cause == TerminationCause.BUDGET_EXHAUSTED && replaysLeft != 0) {
            throw new IllegalStateException("预算耗尽却仍有剩余: replaysLeft=" + replaysLeft);
        }
        if (note == null || note.isBlank()) {
            throw new IllegalArgumentException("note 不得为空（决策必须可解释）");
        }
        if (elapsedMillis < 0) {
            throw new IllegalArgumentException("elapsedMillis 不得为负");
        }
    }

    public String reasonCode() {
        return reasonCode == null ? action.code() : reasonCode;
    }

    /** 本次判定是否让该位收口（与 {@link RecoveryAction#terminatesRun()} 同源）。 */
    public boolean terminatesRun() {
        return action.terminatesRun();
    }

    /** 是否属循环守卫类终止（供告警分桶）。 */
    public boolean isLoopGuardTermination() {
        return cause != null && cause.isLoopGuard();
    }

    /** 是否需要人工接手。 */
    public boolean requiresHuman() {
        return action.needsHuman();
    }

    /** 是否需要用户补信息。 */
    public boolean requiresUser() {
        return action.needsUser();
    }

    /** 单行摘要（trace 与导出同源取值位；耗时位刻意排除，保证同输入同输出可比）。 */
    public String brief() {
        return signal.brief() + " -> " + action.name()
                + (cause == null ? "" : "/" + cause.name())
                + " attempts=" + attemptsUsed + "/" + attemptBudget
                + " left=" + replaysLeft
                + " status=" + (terminalStatus == null ? "-" : terminalStatus.name())
                + " code=" + reasonCode();
    }
}
