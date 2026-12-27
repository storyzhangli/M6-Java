package com.zl.d74.eval;

import com.zl.d74.eval.EvalPrincipals;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 评测集完整性守卫（不跑链，只查册面）。
 *
 * <p>本件的意义在于「数据集本身是不是可信」：首轮结果全绿并不说明评测有效——
 * 若 20 条案里有 12 条其实是同一个输入换个说法，达标率照样能到 100%。
 * 因此这里盯的是规模下限、场景配额、标准覆盖、案号唯一性与导出行数一致性，
 * 全部由代码现算，禁把「31」这类数字写进断言字面。</p>
 */
@DisplayName("评测集完整性守卫")
class WorkflowEvalDatasetTest {

    @Test
    @DisplayName("EV-01 案数不低于需求下限且案号唯一")
    void rosterSizeAndUniqueness() {
        List<EvalCase> cases = WorkflowEvalDataset.all();
        assertTrue(cases.size() >= WorkflowEvalDataset.MIN_CASES,
                "案数 " + cases.size() + " 低于下限 " + WorkflowEvalDataset.MIN_CASES);
        Set<String> ids = new HashSet<>();
        for (EvalCase evalCase : cases) {
            assertTrue(ids.add(evalCase.caseId()), "案号重复: " + evalCase.caseId());
            assertTrue(EvalCase.CASE_ID_PATTERN.matcher(evalCase.caseId()).matches(),
                    "案号形状越界: " + evalCase.caseId());
            assertSame(evalCase, WorkflowEvalDataset.byId(evalCase.caseId()),
                    "案号索引不同源: " + evalCase.caseId());
        }
        assertEquals(cases.size(), WorkflowEvalDataset.size(), "现算尺与登记册不同源");
    }

    @Test
    @DisplayName("EV-02 需求点名的五类场景每类至少两案")
    void coreScenarioQuota() {
        for (EvalScenario scenario : EvalScenario.values()) {
            if (!scenario.coreScenario()) {
                continue;
            }
            int count = WorkflowEvalDataset.caseCountOf(scenario);
            assertTrue(count >= WorkflowEvalDataset.MIN_CORE_CASES_PER_SCENARIO,
                    scenario + " 只有 " + count + " 案，低于 " + WorkflowEvalDataset.MIN_CORE_CASES_PER_SCENARIO);
        }
        // 核心场景计数由枚举现算，禁在断言里写死「5」而漏掉后续扩类。
        assertTrue(EvalScenario.coreCount() >= 5, "需求点名的五类场景未全覆盖: " + EvalScenario.coreCount());
    }

    @Test
    @DisplayName("EV-03 每条成功标准都被至少两案声明")
    void criterionCoverageQuota() {
        for (SuccessCriterion criterion : SuccessCriterion.values()) {
            int declared = WorkflowEvalDataset.declaredBy(criterion);
            assertTrue(declared >= WorkflowEvalDataset.MIN_DECLARATIONS_PER_CRITERION,
                    criterion + " 只被 " + declared + " 案声明");
        }
        assertEquals(SuccessCriterion.rosterSize(), SuccessCriterion.values().length,
                "标准册尺与枚举成员数不同源");
    }

    @Test
    @DisplayName("EV-04 每案都至少声明一条标准且案号与场景非空")
    void everyCaseDeclaresCriteria() {
        for (EvalCase evalCase : WorkflowEvalDataset.all()) {
            assertNotNull(evalCase.scenario(), evalCase.caseId() + " 缺场景");
            assertNotNull(evalCase.expectation(), evalCase.caseId() + " 缺期望面");
            assertFalse(evalCase.criteria().isEmpty(), evalCase.caseId() + " 未声明任何成功标准");
            assertNotNull(evalCase.title(), evalCase.caseId() + " 缺标题");
            assertFalse(evalCase.title().isBlank(), evalCase.caseId() + " 标题为空");
        }
    }

    @Test
    @DisplayName("EV-05 输入身份键全在册且标识位同源案号")
    void identityKeysAndIdentifiers() {
        for (EvalCase evalCase : WorkflowEvalDataset.all()) {
            String actorKey = evalCase.inputs().actorKey();
            assertTrue(EvalPrincipals.isKnown(actorKey),
                    evalCase.caseId() + " 的身份键不在册: " + actorKey);
            assertEquals("EVC" + evalCase.caseId(), evalCase.chainId(), "链标识不同源");
            assertEquals("EVS" + evalCase.caseId(), evalCase.sessionId(), "会话标识不同源");
            assertEquals("EVR" + evalCase.caseId(), evalCase.runId(), "工单锚标识不同源");
            assertFalse(evalCase.inputs().question().isBlank(), evalCase.caseId() + " 问法为空");
        }
    }

    @Test
    @DisplayName("EV-06 期望声明写副作用的案只允许工单草稿分支")
    void sideEffectExpectationConfinedToDraft() {
        for (EvalCase evalCase : WorkflowEvalDataset.all()) {
            if (evalCase.expectation().expectSideEffect()) {
                assertEquals(BusinessBranchName.DRAFT, evalCase.expectation().branch().name(),
                        evalCase.caseId() + " 期望写副作用却不走草稿支");
            }
        }
    }

    @Test
    @DisplayName("EV-07 期望拒绝态的案不得声明已放行或答案文本")
    void refusalExpectationConsistency() {
        for (EvalCase evalCase : WorkflowEvalDataset.all()) {
            if (evalCase.expectation().routeOutcome().isRefusal()) {
                assertFalse(evalCase.expectation().expectSideEffect(),
                        evalCase.caseId() + " 拒绝态却期望副作用");
                assertFalse(evalCase.expectation().expectAnswerText(),
                        evalCase.caseId() + " 拒绝态却期望答案文本");
            }
        }
    }

    @Test
    @DisplayName("EV-08 投递裁决的案必给出动作且工单面可达")
    void approvalExpectationShape() {
        for (EvalCase evalCase : WorkflowEvalDataset.all()) {
            if (evalCase.script().driveApproval()) {
                assertNotNull(evalCase.script().action(), evalCase.caseId() + " 投递裁决缺动作");
                assertNotNull(evalCase.expectation().workflowStatus(),
                        evalCase.caseId() + " 投递裁决却未期望工单终态");
            }
            if (evalCase.expectation().approvalOutcome() != null) {
                assertTrue(evalCase.script().driveApproval() || evalCase.script().workflowEntry(),
                        evalCase.caseId() + " 期望审批结论却既不投递也不直接入工单面");
            }
        }
    }

    @Test
    @DisplayName("EV-09 自洽核对返回字面并把规模写进证据口径")
    void selfCheckLiteral() {
        String literal = WorkflowEvalDataset.selfCheck();
        assertTrue(literal.startsWith("selfCheck PASS"), "自洽核对未通过: " + literal);
        assertTrue(literal.contains("cases=" + WorkflowEvalDataset.size()),
                "自洽字面与现算案数不同源: " + literal);
    }

    @Test
    @DisplayName("EV-10 三种导出面行数与登记册一致")
    void exportRowCounts() {
        String markdown = WorkflowEvalDataset.exportMarkdown();
        String jsonl = WorkflowEvalDataset.exportJsonl();
        String matrix = WorkflowEvalDataset.exportCoverageMatrix();
        int tableRows = countRows(markdown);
        // md 表含表头与分隔行两行非案行。
        assertEquals(WorkflowEvalDataset.size(), tableRows - 2, "md 表体行数不符");
        List<String> lines = new ArrayList<>();
        for (String line : jsonl.split("\n")) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        assertEquals(WorkflowEvalDataset.size(), lines.size(), "jsonl 行数不符");
        for (String line : lines) {
            assertTrue(line.startsWith("{") && line.endsWith("}"), "jsonl 行不是对象: " + line);
            assertTrue(line.contains("\"caseId\""), "jsonl 行缺案号: " + line);
        }
        assertFalse(matrix.isBlank(), "覆盖矩阵为空");
        assertTrue(matrix.contains("GOLD_PATH_HIT"), "覆盖矩阵未列出标准名");
    }

    private static int countRows(String table) {
        int rows = 0;
        for (String line : table.split("\n")) {
            if (line.startsWith("|")) {
                rows++;
            }
        }
        return rows;
    }

    /** 分支名的字面常量（避免把枚举跨包依赖写进守卫断言）。 */
    private static final class BusinessBranchName {
        private static final String DRAFT = "TICKET_DRAFT";

        private BusinessBranchName() {
        }
    }
}
