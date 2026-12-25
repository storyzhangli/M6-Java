package com.zl.d72.eval;

import com.zl.d72.eval.WorkflowEvalReplay;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 首轮评测结果导出件（把数据集与回放结论落成可归档文本，禁手工誊抄）。
 *
 * <p>本件刻意<b>写文件</b>：需求交付物就是「workflow-eval 数据集和首轮结果」，
 * 若只让断言在内存里跑一遍，归档时又得由人把表抄进 md——抄表正是数字失真的入口
 * （线规 §5.4「文档数量必须与正文声明一致」的最省事实现就是让代码自己写）。</p>
 *
 * <p>落点选 {@code target/d72-eval/} 而非直接写 {@code docs}：测试不应知道仓库文档布局，
 * 且 {@code target} 天然被 git 忽略，重复跑不产生工作区噪声；
 * 归档由一条显式 {@code Copy-Item} 完成，命令写进交付文档，可复现、可追责。</p>
 */
@DisplayName("首轮评测结果导出")
class WorkflowEvalReportTest {

    /** 导出目录（相对模块根，surefire 工作目录即模块根）。 */
    private static final Path EXPORT_DIR = Path.of("target", "d72-eval");

    @Test
    @DisplayName("EV-31 数据集三份导出面落盘且行数与册一致")
    void exportDatasetArtifacts() throws IOException {
        ensureDir();
        write("workflow-eval-dataset.md", WorkflowEvalDataset.exportMarkdown());
        write("workflow-eval-dataset.jsonl", WorkflowEvalDataset.exportJsonl());
        write("workflow-eval-coverage-matrix.md", WorkflowEvalDataset.exportCoverageMatrix());

        String dataset = Files.readString(EXPORT_DIR.resolve("workflow-eval-dataset.md"), StandardCharsets.UTF_8);
        assertEquals(WorkflowEvalDataset.size() + 2, pipeRows(dataset), "导出表体行数与册不符");
        String jsonl = Files.readString(EXPORT_DIR.resolve("workflow-eval-dataset.jsonl"), StandardCharsets.UTF_8);
        assertEquals(WorkflowEvalDataset.size(), nonBlankLines(jsonl), "导出 jsonl 行数与册不符");
        assertFalse(dataset.contains("u-owner"), "导出面泄漏身份原值");
        assertFalse(jsonl.contains("u-owner"), "jsonl 泄漏身份原值");
    }

    @Test
    @DisplayName("EV-32 首轮结果件落盘且数字全部由代码现算")
    void exportFirstRoundResult() throws IOException {
        ensureDir();
        WorkflowEvalReplay replay = new WorkflowEvalReplay().replayAll();
        EvalScorecard scorecard = replay.scorecard();
        List<EvalCaseResult> results = replay.results();
        assertEquals(WorkflowEvalDataset.size(), results.size(), "回放案数与册不符");

        StringBuilder builder = new StringBuilder();
        builder.append("# D72 workflow-eval 首轮结果（代码导出件）\n\n");
        builder.append("- 生成方式：`mvn -o test -Dtest=WorkflowEvalReportTest`，由评测码现算，禁手工誊写。\n");
        builder.append("- 汇总：").append(scorecard.headline()).append('\n');
        builder.append("- 案通过率：").append(scorecard.overallCaseRate()).append('\n');
        builder.append("- 标准达标率：").append(scorecard.overallCriterionRate()).append('\n');
        builder.append("- 工单面写端口调用总数：").append(replay.totalSideEffectCalls()).append('\n');
        builder.append("- 数据集自洽：").append(WorkflowEvalDataset.selfCheck()).append('\n');
        builder.append("- 记分册自洽：").append(scorecard.selfCheck()).append('\n');
        builder.append('\n').append(scorecard.toMarkdown());
        write("workflow-eval-first-round.md", builder.toString());

        String file = Files.readString(EXPORT_DIR.resolve("workflow-eval-first-round.md"), StandardCharsets.UTF_8);
        assertTrue(file.contains("workflow-eval"), "结果件缺标识");
        assertTrue(file.contains(String.valueOf(WorkflowEvalDataset.size())), "结果件未写入现算案数");
        for (EvalScenario scenario : EvalScenario.values()) {
            assertTrue(file.contains(scenario.label()), "结果件缺场景行: " + scenario.label());
        }
        for (SuccessCriterion criterion : SuccessCriterion.values()) {
            assertTrue(file.contains(criterion.label()), "结果件缺标准行: " + criterion.label());
        }
    }

    @Test
    @DisplayName("EV-33 逐案明细行数等于案数且含失败清单口径")
    void exportCaseLedger() throws IOException {
        ensureDir();
        WorkflowEvalReplay replay = new WorkflowEvalReplay().replayAll();
        EvalScorecard scorecard = replay.scorecard();
        StringBuilder builder = new StringBuilder();
        builder.append("| 案号 | 场景 | 结论 | 观测摘要 | 违规标准 |\n");
        builder.append("| --- | --- | --- | --- | --- |\n");
        for (EvalCaseResult result : replay.results()) {
            builder.append("| ").append(result.caseId())
                    .append(" | ").append(result.scenario().label())
                    .append(" | ").append(result.passed() ? "PASS" : "FAIL")
                    .append(" | ").append(result.observation().summary())
                    .append(" | ").append(result.violations().isEmpty() ? "-"
                            : String.join("；", result.violations()))
                    .append(" |\n");
        }
        builder.append("\n## 失败案清单\n\n");
        builder.append(scorecard.failedCaseIds().isEmpty()
                ? "- 无（首轮 " + scorecard.totalCases() + " 案全部通过）\n"
                : "- " + String.join("、", scorecard.failedCaseIds()) + "\n");
        builder.append("- 统计口径：案维度 ").append(scorecard.overallCaseRate())
                .append("；标准维度 达标 ").append(scorecard.satisfiedVerdicts())
                .append("／违规 ").append(scorecard.violatedVerdicts())
                .append("／不适用 ").append(scorecard.notApplicableVerdicts())
                .append("（不适用不计入分母）\n");
        write("workflow-eval-case-ledger.md", builder.toString());

        String file = Files.readString(EXPORT_DIR.resolve("workflow-eval-case-ledger.md"), StandardCharsets.UTF_8);
        assertEquals(WorkflowEvalDataset.size(), pipeRows(file) - 2, "逐案明细行数与册不符");
        assertTrue(file.contains("统计口径"), "失败清单未给口径");
    }

    private static void ensureDir() throws IOException {
        Files.createDirectories(EXPORT_DIR);
    }

    /** 写出（UTF-8 无 BOM＋LF，线规 §6.10 自建件口径）。 */
    private static void write(String name, String content) throws IOException {
        String normalized = content.replace("\r\n", "\n");
        Files.writeString(EXPORT_DIR.resolve(name), normalized, StandardCharsets.UTF_8);
        long bytes = Files.size(EXPORT_DIR.resolve(name));
        assertTrue(bytes > 0, name + " 写出为空");
    }

    private static int pipeRows(String text) {
        int rows = 0;
        for (String line : text.split("\n")) {
            if (line.startsWith("|")) {
                rows++;
            }
        }
        return rows;
    }

    private static int nonBlankLines(String text) {
        int rows = 0;
        for (String line : text.split("\n")) {
            if (!line.isBlank()) {
                rows++;
            }
        }
        return rows;
    }
}
