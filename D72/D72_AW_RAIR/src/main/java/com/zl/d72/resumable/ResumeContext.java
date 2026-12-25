package com.zl.d72.resumable;

import com.zl.d72.execution.ExecutionRow;

/**
 * 续投现场位：恢复决策所需的<b>仅三项</b>事实。
 *
 * <p><b>为什么现场位要由调用方显式给出</b>：这三项都能从持久行推出，但推出方式本身是一条规则
 * （「有草稿号即视为写面已落」）。若把规则埋进判定器，判定器就成了既读数据又解释数据的双重角色，
 * 将来库里新增一个效应位时，没人会记得来改解释方式。显式传入后，{@link #from(ExecutionRow)}
 * 是唯一的解释点，测试也可以直接构造矛盾现场来验判定。</p>
 *
 * <p><b>{@code keyAvailable} 恒为 false 是本代最重要的实测结论</b>：持久行有意不落
 * userId 与规范化故障码（{@code ExecutionRow} 的 13 分量里没有这两列，D70 的敏感面守卫
 * {@code SensitiveSurfaceGuardTest} 钉住了这一点），而 {@code IdempotencyKeyFactory} 的派生键
 * 需要这两段作输入。因此<b>重启后无法从库里复原同一把键</b>——写面重放要么靠效应位自证跳过，
 * 要么就必须承认缺键转人工，绝不允许「凭记忆再算一次」。</p>
 *
 * @param keyAvailable   调用方是否仍持有该写面节点的幂等键（重启路径通常为 false）
 * @param effectLanded   该步的业务效应是否已由持久行自证为已发生
 * @param humanAwaiting  该记录当前是否处于等人裁决态
 */
public record ResumeContext(boolean keyAvailable, boolean effectLanded, boolean humanAwaiting) {

    /** 重启默认现场：无键、无自证、非等待——最保守的一组。 */
    public static ResumeContext cold() {
        return new ResumeContext(false, false, false);
    }

    /**
     * 由持久行推导现场位（唯一解释点）。
     *
     * <p>推导刻意保守：{@code keyAvailable} 一律 false（理由见类注释），
     * {@code effectLanded} 只认「草稿号已落在行上」这一项机器可证的效应位，
     * 其它节点的外部效应（如回答已推送）不在持久面，因此不在此处声称已知。</p>
     */
    public static ResumeContext from(ExecutionRow row) {
        if (row == null) {
            throw new IllegalArgumentException("row 不可为空");
        }
        boolean landed = row.ticketDraftId() != null && !row.ticketDraftId().isBlank();
        return new ResumeContext(false, landed, row.status().isAwaitingHuman());
    }

    /** 现场位摘要（导出件用，不含任何标识值）。 */
    public String describe() {
        return "键可得=" + keyAvailable + "／效应已落=" + effectLanded + "／等人裁决=" + humanAwaiting;
    }
}