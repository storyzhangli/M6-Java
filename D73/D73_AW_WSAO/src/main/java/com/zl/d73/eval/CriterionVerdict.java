package com.zl.d73.eval;

import com.zl.d73.eval.SuccessCriterion;

/**
 * 单条业务成功标准的判定结果（三态，<b>禁把「不适用」算成通过</b>）。
 *
 * <p>本线一贯口径：{@code PASS / FAIL / NOT RUN} 三态分明（项目规则 §1.3）。评测面同构——
 * 一条标准在某一案上可能根本没有可判对象（例如未建单的案谈不上「高风险必挂起」），
 * 这种情形必须显式记为 {@link Status#NOT_APPLICABLE} 并给出原因码，否则汇总分母会被灌水，
 * 「10 条标准全绿」的结论里其实混着 7 条空判。</p>
 *
 * @param criterion 被判标准
 * @param status    三态结论
 * @param note      紧凑依据（观测值与期望值的字面对照，禁含身份原值与业务主键）
 */
public record CriterionVerdict(SuccessCriterion criterion, Status status, String note) {

    /** 判定三态。 */
    public enum Status {
        /** 已判且达标。 */
        SATISFIED,
        /** 已判但未达标。 */
        VIOLATED,
        /** 本案无可判对象（不计入达标率分母）。 */
        NOT_APPLICABLE
    }

    public boolean satisfied() {
        return status == Status.SATISFIED;
    }

    public boolean violated() {
        return status == Status.VIOLATED;
    }

    /** 是否计入达标率分母。 */
    public boolean counted() {
        return status != Status.NOT_APPLICABLE;
    }

    /** 导出用字面（与 {@code PASS/FAIL/NOT RUN} 同构，避免读者把 N/A 读成通过）。 */
    public String label() {
        return switch (status) {
            case SATISFIED -> "PASS";
            case VIOLATED -> "FAIL";
            case NOT_APPLICABLE -> "N/A";
        };
    }
}
