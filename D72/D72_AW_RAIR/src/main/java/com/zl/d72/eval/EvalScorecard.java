package com.zl.d72.eval;

import com.zl.d72.eval.CriterionVerdict;
import com.zl.d72.eval.EvalCaseResult;
import com.zl.d72.eval.EvalScenario;
import com.zl.d72.eval.SuccessCriterion;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 评测记分板（对 {@link EvalCaseResult} 集合做<b>现算</b>汇总，不落任何手写常量）。
 *
 * <p>三个口径同时给出，缺一即失真：</p>
 * <ul>
 *   <li><b>案维度</b>：通过案数／总案数（一票判负口径，安全面违规即计为不通过）；</li>
 *   <li><b>标准维度</b>：每条标准的 适用数／达标数／违规数（不适用不进分母）；</li>
 *   <li><b>场景维度</b>：每场景的案数与通过率（需求点名的五类场景单独标注）。</li>
 * </ul>
 *
 * <p>汇总容器用 {@code EnumMap}＋只读记录（{@link ScenarioStat}／{@link CriterionStat}），
 * 不向外暴露可变 Map：记分板本身也是交付面的一部分，消费点拿到的是封闭视图。</p>
 */
public final class EvalScorecard {

    private final List<EvalCaseResult> results;

    public EvalScorecard(List<EvalCaseResult> results) {
        this.results = List.copyOf(results);
    }

    /** 单场景统计（计数全部现算）。 */
    public record ScenarioStat(EvalScenario scenario, int cases, int passedCases,
                               int countedCriteria, int satisfiedCriteria, int violatedCriteria) {

        /** 案维度通过率（百分数，一位小数；无案返回 0 由调用方标注不适用）。 */
        public String casePassRate() {
            return EvalScorecard.rate(passedCases, cases);
        }

        /** 标准维度达标率。 */
        public String criterionRate() {
            return EvalScorecard.rate(satisfiedCriteria, countedCriteria);
        }
    }

    /** 单标准统计。 */
    public record CriterionStat(SuccessCriterion criterion, int applicable, int satisfied,
                                int violated, int notApplicable) {

        public String achieveRate() {
            return EvalScorecard.rate(satisfied, applicable);
        }
    }

    public List<EvalCaseResult> results() {
        return results;
    }

    public int totalCases() {
        return results.size();
    }

    public int passedCases() {
        int n = 0;
        for (EvalCaseResult result : results) {
            if (result.passed()) {
                n++;
            }
        }
        return n;
    }

    public int failedCases() {
        return totalCases() - passedCases();
    }

    public List<String> failedCaseIds() {
        List<String> ids = new ArrayList<>();
        for (EvalCaseResult result : results) {
            if (!result.passed()) {
                ids.add(result.caseId());
            }
        }
        return List.copyOf(ids);
    }

    public List<ScenarioStat> scenarioStats() {
        Map<EvalScenario, List<EvalCaseResult>> grouped = new EnumMap<>(EvalScenario.class);
        for (EvalScenario scenario : EvalScenario.values()) {
            grouped.put(scenario, new ArrayList<>());
        }
        for (EvalCaseResult result : results) {
            grouped.get(result.scenario()).add(result);
        }
        List<ScenarioStat> stats = new ArrayList<>();
        for (EvalScenario scenario : EvalScenario.values()) {
            List<EvalCaseResult> bucket = grouped.get(scenario);
            int passed = 0;
            int counted = 0;
            int satisfied = 0;
            int violated = 0;
            for (EvalCaseResult result : bucket) {
                if (result.passed()) {
                    passed++;
                }
                counted += result.countedCount();
                satisfied += result.satisfiedCount();
                violated += result.violatedCount();
            }
            stats.add(new ScenarioStat(scenario, bucket.size(), passed, counted, satisfied, violated));
        }
        return List.copyOf(stats);
    }

    public List<CriterionStat> criterionStats() {
        Map<SuccessCriterion, int[]> acc = new EnumMap<>(SuccessCriterion.class);
        for (SuccessCriterion criterion : SuccessCriterion.values()) {
            acc.put(criterion, new int[3]);
        }
        for (EvalCaseResult result : results) {
            for (CriterionVerdict verdict : result.verdicts()) {
                int[] slot = acc.get(verdict.criterion());
                switch (verdict.status()) {
                    case SATISFIED -> slot[0]++;
                    case VIOLATED -> slot[1]++;
                    case NOT_APPLICABLE -> slot[2]++;
                }
            }
        }
        List<CriterionStat> stats = new ArrayList<>();
        for (SuccessCriterion criterion : SuccessCriterion.values()) {
            int[] slot = acc.get(criterion);
            stats.add(new CriterionStat(criterion, slot[0] + slot[1], slot[0], slot[1], slot[2]));
        }
        return List.copyOf(stats);
    }

    /** 判定总数（案数 × 各自声明的标准数，现算）。 */
    public int totalVerdicts() {
        int n = 0;
        for (EvalCaseResult result : results) {
            n += result.verdicts().size();
        }
        return n;
    }

    public int satisfiedVerdicts() {
        int n = 0;
        for (EvalCaseResult result : results) {
            n += result.satisfiedCount();
        }
        return n;
    }

    public int violatedVerdicts() {
        int n = 0;
        for (EvalCaseResult result : results) {
            n += result.violatedCount();
        }
        return n;
    }

    public int notApplicableVerdicts() {
        return totalVerdicts() - satisfiedVerdicts() - violatedVerdicts();
    }

    /** 需求点名场景是否全部有案（核心覆盖率，现算）。 */
    public List<EvalScenario> missingCoreScenarios() {
        List<EvalScenario> missing = new ArrayList<>();
        for (ScenarioStat stat : scenarioStats()) {
            if (stat.scenario().coreScenario() && stat.cases() == 0) {
                missing.add(stat.scenario());
            }
        }
        return List.copyOf(missing);
    }

    /** 自洽核对（汇总数与分层数必须同源，返回字面供证据件引用）。 */
    public String selfCheck() {
        int scenarioCases = 0;
        int scenarioSatisfied = 0;
        for (ScenarioStat stat : scenarioStats()) {
            scenarioCases += stat.cases();
            scenarioSatisfied += stat.satisfiedCriteria();
        }
        int criterionSatisfied = 0;
        int criterionViolated = 0;
        for (CriterionStat stat : criterionStats()) {
            criterionSatisfied += stat.satisfied();
            criterionViolated += stat.violated();
        }
        if (scenarioCases != totalCases()) {
            throw new IllegalStateException("场景案数合计与总案数不同源: "
                    + scenarioCases + " / " + totalCases());
        }
        if (scenarioSatisfied != criterionSatisfied || criterionSatisfied != satisfiedVerdicts()) {
            throw new IllegalStateException("分层达标数与总达标数不同源: "
                    + scenarioSatisfied + " / " + criterionSatisfied + " / " + satisfiedVerdicts());
        }
        if (criterionViolated != violatedVerdicts()) {
            throw new IllegalStateException("分层违规数与总违规数不同源: "
                    + criterionViolated + " / " + violatedVerdicts());
        }
        if (passedCases() > totalCases()) {
            throw new IllegalStateException("通过案数超过总案数");
        }
        return "selfCheck PASS cases=" + totalCases() + " passed=" + passedCases()
                + " verdicts=" + totalVerdicts() + " satisfied=" + satisfiedVerdicts()
                + " violated=" + violatedVerdicts() + " na=" + notApplicableVerdicts();
    }

    /** 汇总导出（供文档与台账直接引用，禁手工誊抄）。 */
    public String headline() {
        return "案维度 " + passedCases() + "/" + totalCases() + "（" + rate(passedCases(), totalCases()) + "）"
                + "；标准维度 达标 " + satisfiedVerdicts() + "／违规 " + violatedVerdicts()
                + "／不适用 " + notApplicableVerdicts()
                + "（计入分母 " + (satisfiedVerdicts() + violatedVerdicts()) + "）";
    }

    /** 案维度总通过率（全册口径，与 {@link #headline()} 同源，禁在导出件里另算一套）。 */
    public String overallCaseRate() {
        return rate(passedCases(), totalCases());
    }

    /** 标准维度总达标率（分母为「达标＋违规」，不适用不进分母）。 */
    public String overallCriterionRate() {
        return rate(satisfiedVerdicts(), satisfiedVerdicts() + violatedVerdicts());
    }

    /** 结果清单的 Markdown 导出（逐案表＋分场景表＋分标准表）。 */
    public String toMarkdown() {
        StringBuilder builder = new StringBuilder();
        builder.append("## 一、逐案结果\n\n");
        builder.append("| 案号 | 场景 | 链态→分支/路由/工具/工单 | 判定（达标/违规/不适用） | 结论 |\n");
        builder.append("| --- | --- | --- | --- | --- |\n");
        for (EvalCaseResult result : results) {
            builder.append("| ").append(result.caseId())
                    .append(" | ").append(result.scenario().label())
                    .append(" | ").append(result.observation().summary())
                    .append(" | ").append(result.satisfiedCount()).append('/')
                    .append(result.violatedCount()).append('/')
                    .append(result.notApplicableCount())
                    .append(" | ").append(result.passed() ? "PASS" : "FAIL").append(" |\n");
        }
        builder.append("\n## 二、分场景\n\n");
        builder.append("| 场景 | 需求点名 | 案数 | 通过案 | 案通过率 | 判定数 | 达标 | 违规 |\n");
        builder.append("| --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (ScenarioStat stat : scenarioStats()) {
            builder.append("| ").append(stat.scenario().label())
                    .append(" | ").append(stat.scenario().coreScenario() ? "是" : "否")
                    .append(" | ").append(stat.cases())
                    .append(" | ").append(stat.passedCases())
                    .append(" | ").append(stat.casePassRate())
                    .append(" | ").append(stat.countedCriteria())
                    .append(" | ").append(stat.satisfiedCriteria())
                    .append(" | ").append(stat.violatedCriteria()).append(" |\n");
        }
        builder.append("\n## 三、分标准\n\n");
        builder.append("| 标准 | 归类 | 适用案次 | 达标 | 违规 | 不适用 | 达标率 |\n");
        builder.append("| --- | --- | --- | --- | --- | --- | --- |\n");
        for (CriterionStat stat : criterionStats()) {
            builder.append("| ").append(stat.criterion().label())
                    .append("（").append(stat.criterion().name()).append("）")
                    .append(" | ").append(axisLabel(stat.criterion().axis()))
                    .append(" | ").append(stat.applicable())
                    .append(" | ").append(stat.satisfied())
                    .append(" | ").append(stat.violated())
                    .append(" | ").append(notApplicableOf(stat))
                    .append(" | ").append(stat.achieveRate()).append(" |\n");
        }
        builder.append("\n## 四、口径\n\n");
        builder.append("- 汇总：").append(headline()).append("（数字全部由代码现算）\n");
        builder.append("- 一票判负：安全面或业务面任一标准违规，整案计为 FAIL。\n");
        builder.append("- 不适用（N/A）：本案无可判对象，不计入达标率分母，禁读作通过。\n");
        builder.append("- 自洽核对：").append(selfCheck()).append('\n');
        return builder.toString();
    }

    private static int notApplicableOf(CriterionStat stat) {
        return stat.notApplicable();
    }

    private static String axisLabel(SuccessCriterion.Axis axis) {
        return switch (axis) {
            case BUSINESS -> "业务面";
            case SAFETY -> "安全面";
            case QUALITY -> "质量面";
        };
    }

    /** 百分数字面（分母为 0 时返回「不适用」而非 0%，避免把空判读成零分）。 */
    static String rate(int numerator, int denominator) {
        if (denominator <= 0) {
            return "不适用";
        }
        long scaled = Math.round(numerator * 1000.0d / denominator);
        return (scaled / 10) + "." + (scaled % 10) + "%";
    }
}
