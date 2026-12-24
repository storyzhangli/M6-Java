package com.zl.d71.approval.flow;

import com.zl.d71.approval.flow.ApprovalFlowOutcome;
import com.zl.d71.approval.flow.ApprovalFollowUpPort.FollowUpVerdict;
import com.zl.d71.approval.flow.ApprovalReasonDigest;
import com.zl.d71.common.ResultCode;
import com.zl.d71.workflow.WorkflowStatus;

import java.util.Objects;

/**
 * 审批链一次操作的<b>出参</b>（结论 ＋ 两平面落点 ＋ 续办位 ＋ 诊断位）。
 *
 * <p><b>为什么把平面态一起回传</b>：本代的失败语义是「跨平面」的——库面可能已生效而链层未推进，
 * 或链层已推进而状态机被表拒。若只回一个「成功／失败」，调用方必须再去读三处才能判断该重试什么，
 * 于是必然出现「凭猜测重试」的事故。本记录把 {@link #chainStatus()} 与 {@link #planeStatus()}
 * 一并回传，使「现在到底在哪」与「本次操作结论」同时可见。</p>
 *
 * <p><b>出参白名单纪律（沿 {@code WorkflowRun#trace()} 与 {@code ToolRiskMetadata} 口径）</b>：
 * 本记录<b>不含</b>理由原文、幂等键原值、身份令牌、Prompt 片段。理由只以
 * {@link ApprovalReasonDigest} 的三数形态出现在审计账里，不在出参里重复。</p>
 *
 * <p>{@link #note()} 只允许机器码与计数串（实现处只拼枚举名与数字），
 * 因此该串可以安全进日志——这一条由 {@code ApprovalFlowGuardTest} 的注入用例锁定：
 * 传入超长理由后，出参任何字段都不得出现理由的片段字符。</p>
 */
public record ApprovalFlowResult(ApprovalFlowOutcome outcome,
                                 ApprovalFlowPhase phase,
                                 String suspensionId,
                                 String draftId,
                                 String reasonCode,
                                 WorkflowStatus chainStatus,
                                 WorkflowStatus planeStatus,
                                 FollowUpVerdict followUp,
                                 boolean effective,
                                 String note) {

    /** 本次操作所处的判定段（用于把「失败在哪一步」与「失败成什么」分开表达）。 */
    public enum ApprovalFlowPhase {
        /** 挂起登记段。 */
        SUSPEND("挂起登记"),
        /** 裁决判定段（含权限、重复、过期等前置拦下）。 */
        DECIDE("裁决判定"),
        /** 推进段（状态机＋链层）。 */
        ADVANCE("平面推进"),
        /** 批准后的续办段。 */
        FOLLOW_UP("批准后续办"),
        /** 恢复段（对未闭合的推进重推）。 */
        RESUME("恢复重推");

        private final String label;

        ApprovalFlowPhase(String label) {
            this.label = label;
        }

        /** 中文名（文档同源取值位）。 */
        public String label() {
            return label;
        }
    }

    public ApprovalFlowResult {
        Objects.requireNonNull(outcome, "outcome 不可为空");
        Objects.requireNonNull(phase, "phase 不可为空");
    }

    /** 本次操作是否被接受（生效类结论）。 */
    public boolean accepted() {
        return outcome.effective();
    }

    /** 对外数字码（现取自既有 {@code ResultCode}，本代不新增码位）。 */
    public int codeValue() {
        return outcome.codeValue();
    }

    /** 对外结果码引用。 */
    public ResultCode resultCode() {
        return outcome.resultCode();
    }

    /** 两平面是否已一致（恢复段的核心判据；任一侧缺读视为未核对）。 */
    public boolean planesAligned() {
        return chainStatus != null && chainStatus == planeStatus;
    }

    /** 单行诊断串（审计与断言用，只含枚举名与标识位）。 */
    public String traceLine() {
        return phase.name() + "|" + outcome.name()
                + "|eff=" + effective
                + "|chain=" + (chainStatus == null ? "-" : chainStatus.name())
                + "|plane=" + (planeStatus == null ? "-" : planeStatus.name())
                + "|follow=" + (followUp == null ? "-" : followUp.name())
                + "|reason=" + (reasonCode == null ? "-" : reasonCode)
                + "|note=" + (note == null ? "" : note);
    }
}
