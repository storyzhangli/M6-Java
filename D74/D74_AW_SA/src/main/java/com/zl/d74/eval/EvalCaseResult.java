package com.zl.d74.eval;

import com.zl.d74.eval.CriterionVerdict;
import com.zl.d74.eval.EvalObservation;
import com.zl.d74.eval.EvalScenario;
import com.zl.d74.eval.SuccessCriteriaEvaluator;

import java.util.List;

/**
 * 一案的回放结果（案＋观测＋逐标准判定，三者绑定，禁只留结论）。
 *
 * <p>本 record 存在的意义是让「首轮结果」可复核：导出面上每一案都能回指它的输入、脚本、
 * 观测与逐条判定。只给「27 案通过 25 案」的汇总，等价于把评测变成黑箱记分——
 * 出问题时无法回答「哪一案、哪一条标准、观测到了什么」。</p>
 */
public record EvalCaseResult(EvalCase evalCase,
                             EvalObservation observation,
                             List<CriterionVerdict> verdicts) {

    public EvalCaseResult {
        verdicts = List.copyOf(verdicts);
        if (evalCase == null || observation == null) {
            throw new IllegalArgumentException("结果件必须同时携带案与观测");
        }
        if (!observation.caseId().equals(evalCase.caseId())) {
            throw new IllegalArgumentException("观测与案的编号不同源: "
                    + observation.caseId() + " / " + evalCase.caseId());
        }
        if (verdicts.size() != evalCase.criteria().size()) {
            throw new IllegalArgumentException("判定条数与本案声明的标准数不一致: "
                    + verdicts.size() + " / " + evalCase.criteria().size());
        }
    }

    public String caseId() {
        return evalCase.caseId();
    }

    public EvalScenario scenario() {
        return evalCase.scenario();
    }

    /** 整案是否通过（安全面／业务面违规一票判负）。 */
    public boolean passed() {
        return SuccessCriteriaEvaluator.passed(verdicts);
    }

    public List<String> violations() {
        return SuccessCriteriaEvaluator.violationsOf(verdicts);
    }

    public int satisfiedCount() {
        return count(CriterionVerdict.Status.SATISFIED);
    }

    public int violatedCount() {
        return count(CriterionVerdict.Status.VIOLATED);
    }

    public int notApplicableCount() {
        return count(CriterionVerdict.Status.NOT_APPLICABLE);
    }

    /** 本案已判（计入分母）的标准数。 */
    public int countedCount() {
        return satisfiedCount() + violatedCount();
    }

    private int count(CriterionVerdict.Status status) {
        int n = 0;
        for (CriterionVerdict verdict : verdicts) {
            if (verdict.status() == status) {
                n++;
            }
        }
        return n;
    }

    /** 一行结果摘要（进结果清单，观测值原样，不做美化）。 */
    public String line() {
        return caseId() + "|" + scenario().name() + "|" + (passed() ? "PASS" : "FAIL")
                + "|" + observation.summary()
                + "|判定 达标" + satisfiedCount() + "/违规" + violatedCount() + "/不适用" + notApplicableCount();
    }
}
