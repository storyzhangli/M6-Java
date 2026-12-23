package com.zl.d70.recovery;

import com.zl.d70.recovery.FailureScript;
import com.zl.d70.recovery.RecoveryDecision;

import java.util.List;
import java.util.Objects;

/**
 * 一次故障注入运行的结果快照。
 *
 * @param script       驱动本次运行的剧本
 * @param decisions    按序产生的决策（长度即判定步数）
 * @param finalDecision 最后一条决策（必为收口类，或剧本耗尽时的最后动作）
 * @param exhausted    剧本是否被完整消费（{@code false} 表示提前收口）
 * @param counters     账本计数摘要（同源）
 * @param trace        决策留痕（单行列表）
 * @param stepLimit    生效的全局步限
 */
public record RecoveryRunReport(FailureScript script,
                                List<RecoveryDecision> decisions,
                                RecoveryDecision finalDecision,
                                boolean exhausted,
                                String counters,
                                List<String> trace,
                                int stepLimit) {

    public RecoveryRunReport {
        Objects.requireNonNull(script, "script");
        decisions = List.copyOf(decisions);
        trace = List.copyOf(trace);
        Objects.requireNonNull(finalDecision, "finalDecision");
        if (decisions.isEmpty()) {
            throw new IllegalArgumentException("无决策的运行不成立");
        }
        if (stepLimit < 1 || decisions.size() > stepLimit) {
            throw new IllegalStateException("判定步数越限: " + decisions.size() + ">" + stepLimit);
        }
    }

    public int steps() {
        return decisions.size();
    }

    /** 是否以收口结束（最后一条决策终止运行）。 */
    public boolean terminated() {
        return finalDecision.terminatesRun();
    }

    /** 收口动作名（未收口为 {@code -}）。 */
    public String terminalAction() {
        return finalDecision.terminatesRun() ? finalDecision.action().name() : "-";
    }

    /** 收口原因名。 */
    public String terminalCause() {
        return finalDecision.cause() == null ? "-" : finalDecision.cause().name();
    }

    /** 收口状态名。 */
    public String terminalStatus() {
        return finalDecision.terminalStatus() == null ? "-" : finalDecision.terminalStatus().name();
    }

    /** 收口结果码名。 */
    public String terminalCode() {
        return finalDecision.resultCode() == null ? finalDecision.reasonCode()
                : finalDecision.resultCode().name();
    }

    /** 重放次数（=消耗预算的动作数）。 */
    public int replayCount() {
        return (int) decisions.stream().filter(d -> d.action().isReplay()).count();
    }

    /** 涉及循环守卫的终止数（无进展／步限）。 */
    public int loopGuardStops() {
        return (int) decisions.stream().filter(RecoveryDecision::isLoopGuardTermination).count();
    }

    /** 可读单行结论（演示与证据件同源）。 */
    public String brief() {
        return script.scriptId() + " steps=" + steps() + " replays=" + replayCount()
                + " exhausted=" + exhausted + " terminal=" + terminalAction()
                + "/" + terminalCause() + " status=" + terminalStatus() + " code=" + terminalCode();
    }
}