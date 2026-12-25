package com.zl.d72.mainchain;

import com.zl.d72.mainchain.MainChainFailureSemanticsTest;
import com.zl.d72.mainchain.ScriptedChainPorts;
import com.zl.d72.rag.context.ContextAssemblyResult;
import com.zl.d72.workflow.DecisionOwner;
import com.zl.d72.workflow.RepeatPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段契约表与观测记录类型测试（交付物「节点契约」的机读核对）。
 *
 * <p>本件锁三件事：</p>
 * <ol>
 *   <li>契约表与枚举<b>同源</b>——数量、顺序、边数、后继均由 {@link StageContracts} 现算，
 *       文档表格若与代码漂移，这里第一个失败；</li>
 *   <li>契约的构造期闸门<b>真的会拒</b>——每种非法契约都构造一次并断言抛出，
 *       否则「闸门」只是注释；</li>
 *   <li>结论表的每个回读码位<b>都在既有枚举里</b>——这是「本代零新增错误码」的机器证明。</li>
 * </ol>
 */
class StageContractTableTest {

    @Test
    @DisplayName("C-01 契约表数量与阶段枚举同源")
    void tableSizeMatchesStageEnum() {
        assertEquals(ChainStage.count(), StageContracts.all().size());
        assertEquals(4, ChainStage.count());
    }

    @Test
    @DisplayName("C-02 契约表顺序恒等于执行序")
    void tableOrderEqualsExecutionOrder() {
        List<StageContract> table = StageContracts.all();
        for (int i = 0; i < table.size(); i++) {
            assertSame(ChainStage.values()[i], table.get(i).stage());
        }
    }

    @Test
    @DisplayName("C-03 每个阶段都能取到契约，且取到的即表内那份")
    void everyStageHasContract() {
        for (ChainStage stage : ChainStage.values()) {
            assertSame(StageContracts.of(stage), StageContracts.all().get(stage.index()));
        }
    }

    @Test
    @DisplayName("C-04 时序边数恒为阶段数减一且边为相邻阶段")
    void edgesAreAdjacentAndComplete() {
        List<String[]> edges = StageContracts.edges();
        assertEquals(ChainStage.count() - 1, edges.size());
        for (int i = 0; i < edges.size(); i++) {
            assertSame(ChainStage.values()[i], ChainStage.valueOf(edges.get(i)[0]));
            assertSame(ChainStage.values()[i + 1], ChainStage.valueOf(edges.get(i)[1]));
            assertNotNull(StageContracts.edgeCondition(
                    ChainStage.valueOf(edges.get(i)[0]), ChainStage.valueOf(edges.get(i)[1])));
        }
    }

    @Test
    @DisplayName("C-05 非法边条件取值即抛（伪边不得存在）")
    void unknownEdgeConditionThrows() {
        assertThrows(IllegalArgumentException.class, () -> StageContracts.edgeCondition(
                ChainStage.INPUT_VALIDATE, ChainStage.ANSWER_GENERATE));
        assertThrows(IllegalArgumentException.class, () -> StageContracts.edgeCondition(
                ChainStage.ANSWER_GENERATE, ChainStage.INPUT_VALIDATE));
    }

    @Test
    @DisplayName("C-06 后继表与边集一致，末阶段无后继")
    void successorsAgreeWithEdges() {
        Map<ChainStage, List<ChainStage>> successors = StageContracts.successors();
        assertEquals(ChainStage.count(), successors.size());
        assertEquals(List.of(), successors.get(ChainStage.ANSWER_GENERATE));
        for (ChainStage stage : ChainStage.values()) {
            ChainStage next = stage.next();
            assertEquals(next == null ? List.of() : List.of(next), successors.get(stage));
        }
    }

    @Test
    @DisplayName("C-07 表自检通过且模型调用阶段恰为一个")
    void selfCheckPassesAndModelStageIsUnique() {
        assertDoesNotThrow(StageContracts::selfCheck);
        long modelStages = StageContracts.all().stream().filter(StageContract::modelCallAllowed).count();
        assertEquals(1L, modelStages);
        assertTrue(StageContracts.of(ChainStage.ANSWER_GENERATE).modelCallAllowed());
    }

    @Test
    @DisplayName("C-08 全阶段纯读、单次执行、无幂等键来源")
    void allStagesAreReadonlySingleShot() {
        for (StageContract c : StageContracts.all()) {
            assertTrue(c.isReadonly(), "阶段声明了写副作用: " + c.stage());
            assertEquals(1, c.maxAttempts(), "阶段允许重复执行: " + c.stage());
            assertNull(c.keySource());
            assertFalse(c.repeatPolicy().hasWriteEffect());
        }
    }

    @Test
    @DisplayName("C-09 判定权与边界位一致：校验阶段禁模型判定，其余为受验提案")
    void ownerAndBoundaryBitsAgree() {
        assertEquals(DecisionOwner.WORKFLOW_ONLY,
                StageContracts.of(ChainStage.INPUT_VALIDATE).owner());
        assertTrue(StageContracts.of(ChainStage.INPUT_VALIDATE).rejectsAgentDecision());
        for (ChainStage stage : List.of(ChainStage.INTENT_CLASSIFY, ChainStage.RAG_RETRIEVE,
                ChainStage.ANSWER_GENERATE)) {
            assertEquals(DecisionOwner.WORKFLOW_VALIDATED_AGENT, StageContracts.of(stage).owner());
            assertFalse(StageContracts.of(stage).rejectsAgentDecision());
            assertNotNull(StageContracts.of(stage).agentInputField());
        }
    }

    @Test
    @DisplayName("C-10 阶段边界位自洽：禁判定与允许提案不同真")
    void boundaryBitsAreCoherent() {
        for (ChainStage stage : ChainStage.values()) {
            assertTrue(stage.isBoundaryCoherent(), "边界位矛盾: " + stage);
        }
    }

    @Test
    @DisplayName("C-11 每阶段成功态与非成功态互斥且均已声明")
    void outcomeSetsAreDisjoint() {
        for (StageContract c : StageContracts.all()) {
            for (StageOutcome o : c.altOutcomes()) {
                assertFalse(c.acceptedOutcomes().contains(o),
                        c.stage() + " 的成功态与非成功态相交于 " + o);
            }
            assertFalse(c.acceptedOutcomes().contains(StageOutcome.NOT_REACHED));
        }
    }

    // ───────────────── 构造期闸门的反向验证 ─────────────────

    private static StageContract valid() {
        return new StageContract(ChainStage.INPUT_VALIDATE,
                List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY,
                1, null, null, false);
    }

    @Test
    @DisplayName("C-12 缺输入位／缺输出位的契约装不出来")
    void emptyInputOrOutputSlotsThrow() {
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of(), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, null, false));
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of(),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, null, false));
    }

    @Test
    @DisplayName("C-13 未声明非成功态的契约装不出来（失败状态必须显式）")
    void missingFailureStatesThrow() {
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, null, false));
    }

    @Test
    @DisplayName("C-14 成功态含未达、或非成功态含通过／未达，一律拒绝")
    void illegalOutcomeMembershipThrows() {
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED, StageOutcome.NOT_REACHED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, null, false));
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.PASSED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, null, false));
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.NOT_REACHED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, null, false));
    }

    @Test
    @DisplayName("C-15 声明写副作用或键来源的阶段被拒绝（主链纯读）")
    void writeSideEffectsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.KEY_GUARDED_WRITE, DecisionOwner.WORKFLOW_ONLY,
                1, "someKeySource", null, false));
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY,
                1, "onlyKey", null, false));
    }

    @Test
    @DisplayName("C-16 maxAttempts 非 1 的契约被拒绝（链上不重试）")
    void retryContractsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 2, null, null, false));
    }

    @Test
    @DisplayName("C-17 人工裁决归属在主链不成立")
    void humanOnlyOwnerRejected() {
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.HUMAN_ONLY, 1, null, null, false));
    }

    @Test
    @DisplayName("C-18 判定权与候选位矛盾时拒绝")
    void ownerAndCandidateFieldMustAgree() {
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INPUT_VALIDATE, List.of("question"), List.of("authContext"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null,
                "suggestedIntent", false));
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.INTENT_CLASSIFY, List.of("question"), List.of("intent"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.REJECTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_VALIDATED_AGENT, 1, null,
                null, false));
    }

    @Test
    @DisplayName("C-19 非生成阶段声明模型调用被拒绝")
    void modelCallOutsideGenerateRejected() {
        assertThrows(IllegalArgumentException.class, () -> new StageContract(
                ChainStage.RAG_RETRIEVE, List.of("question"), List.of("hitCount"),
                List.of(StageOutcome.PASSED), List.of(StageOutcome.BACKEND_UNAVAILABLE),
                RepeatPolicy.REPEATABLE_NON_ANCHORING, DecisionOwner.WORKFLOW_VALIDATED_AGENT,
                1, null, "suggestedQuery", true));
    }

    // ───────────────── 观测记录与运行快照的类型闸门 ─────────────────

    @Test
    @DisplayName("C-20 未达阶段带端口位／耗时／计数时记录装不出来")
    void notReachedRowsRejectNonZeroSlots() {
        assertThrows(IllegalArgumentException.class, () -> new StageTrace(
                2, ChainStage.INTENT_CLASSIFY, StageOutcome.NOT_REACHED, "X", 0, 1L, false));
        assertThrows(IllegalArgumentException.class, () -> new StageTrace(
                2, ChainStage.INTENT_CLASSIFY, StageOutcome.NOT_REACHED, "X", 3, 0L, false));
        assertThrows(IllegalArgumentException.class, () -> new StageTrace(
                2, ChainStage.INTENT_CLASSIFY, StageOutcome.NOT_REACHED, "X", 0, 0L, true));
    }

    @Test
    @DisplayName("C-21 序号与阶段声明序不符的记录装不出来")
    void sequenceMustMatchStageIndex() {
        assertThrows(IllegalArgumentException.class, () -> new StageTrace(
                3, ChainStage.INTENT_CLASSIFY, StageOutcome.PASSED, null, 0, 1L, true));
        assertThrows(IllegalArgumentException.class, () -> StageTrace.executed(
                ChainStage.RAG_RETRIEVE, StageOutcome.NOT_REACHED, "X", 0, 0L));
    }

    @Test
    @DisplayName("C-22 原因码自由文本进不了观测记录")
    void freeTextReasonRejected() {
        assertThrows(IllegalArgumentException.class, () -> new StageTrace(
                1, ChainStage.INPUT_VALIDATE, StageOutcome.REJECTED, "用户 u-1 无权访问", 0, 1L, true));
        assertThrows(IllegalArgumentException.class, () -> new StageTrace(
                1, ChainStage.INPUT_VALIDATE, StageOutcome.REJECTED, "lower_case", 0, 1L, true));
    }

    @Test
    @DisplayName("C-23 运行快照拒绝缺阶段、乱序与结论不匹配的组装")
    void runSnapshotGatesWork() {
        List<StageTrace> shortList = List.of(
                StageTrace.executed(ChainStage.INPUT_VALIDATE, StageOutcome.PASSED, null, 0, 1L));
        assertThrows(IllegalArgumentException.class, () -> new ChainRun("c", "s", shortList,
                ChainVerdict.ANSWERED, null, "答案", 1L));

        List<StageTrace> answered = List.of(
                StageTrace.executed(ChainStage.INPUT_VALIDATE, StageOutcome.PASSED, null, 0, 1L),
                StageTrace.executed(ChainStage.INTENT_CLASSIFY, StageOutcome.PASSED, "RULE_HIT", 0, 1L),
                StageTrace.executed(ChainStage.RAG_RETRIEVE, StageOutcome.PASSED, null, 2, 1L),
                StageTrace.executed(ChainStage.ANSWER_GENERATE, StageOutcome.PASSED, null, 5, 1L));
        assertThrows(IllegalArgumentException.class, () -> new ChainRun("c", "s", answered,
                ChainVerdict.ANSWERED, ChainIntent.KNOWLEDGE_QA, null, 4L));
        assertThrows(IllegalArgumentException.class, () -> new ChainRun("c", "s", answered,
                ChainVerdict.ANSWER_TIMEOUT, ChainIntent.KNOWLEDGE_QA, "答案", 4L));

        List<StageTrace> stoppedEarly = List.of(
                StageTrace.executed(ChainStage.INPUT_VALIDATE, StageOutcome.PASSED, null, 0, 1L),
                StageTrace.executed(ChainStage.INTENT_CLASSIFY, StageOutcome.PASSED, "RULE_HIT", 0, 1L),
                StageTrace.executed(ChainStage.RAG_RETRIEVE, StageOutcome.PASSED, null, 2, 1L),
                StageTrace.notReached(ChainStage.ANSWER_GENERATE, "STAGE3_STOP"));
        assertThrows(IllegalArgumentException.class, () -> new ChainRun("c", "s", stoppedEarly,
                ChainVerdict.ANSWERED, ChainIntent.KNOWLEDGE_QA, "答案", 3L));
    }

    @Test
    @DisplayName("C-24 意图只能出现在分类阶段执行之后")
    void intentRequiresClassifyStageExecuted() {
        List<StageTrace> stoppedAtValidate = List.of(
                StageTrace.executed(ChainStage.INPUT_VALIDATE, StageOutcome.REJECTED, "NO_CREDENTIAL", 0, 1L),
                StageTrace.notReached(ChainStage.INTENT_CLASSIFY, "STAGE1_STOP"),
                StageTrace.notReached(ChainStage.RAG_RETRIEVE, "STAGE1_STOP"),
                StageTrace.notReached(ChainStage.ANSWER_GENERATE, "STAGE1_STOP"));
        assertThrows(IllegalArgumentException.class, () -> new ChainRun("c", "s", stoppedAtValidate,
                ChainVerdict.PRINCIPAL_UNTRUSTED, ChainIntent.KNOWLEDGE_QA, null, 1L));
    }

    @Test
    @DisplayName("C-25 结论对照表行数与枚举同源且回读码名在册")
    void verdictTableIsDerivedFromEnum() {
        List<String[]> rows = StageContracts.verdictRows();
        assertEquals(ChainVerdict.values().length, rows.size());
        for (String[] row : rows) {
            assertEquals(7, row.length);
            assertTrue(MainChainFailureSemanticsTest.RagCodeProbe.resultNames().contains(row[4]),
                    "回读的 ResultCode 名不在册: " + row[4]);
            if (!"-".equals(row[3])) {
                assertTrue(MainChainFailureSemanticsTest.RagCodeProbe.ragNames().contains(row[3]),
                        "回读的 RagErrorCode 名不在册: " + row[3]);
            }
        }
    }

    @Test
    @DisplayName("C-26 检索切片的 HIT／非 HIT 形态互斥")
    void retrievalSliceShapeGatesWork() {
        ContextAssemblyResult context = ScriptedChainPorts.evidence(2);
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.RetrievalSlice(
                ChainPorts.RetrievalVerdict.HIT, 2, List.of("c-1"), null, null));
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.RetrievalSlice(
                ChainPorts.RetrievalVerdict.HIT, 0, List.of("c-1"), context, null));
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.RetrievalSlice(
                ChainPorts.RetrievalVerdict.EMPTY, 0, List.of(), context, null));
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.RetrievalSlice(
                ChainPorts.RetrievalVerdict.EMPTY, 2, List.of(), null, null));
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.RetrievalSlice(
                ChainPorts.RetrievalVerdict.HIT, 2, List.of("a", "b", "c", "d", "e", "f", "g", "h", "i"),
                context, null));
    }

    @Test
    @DisplayName("C-27 留样上限生效且留样不改变条数语义")
    void refProbeIsCapped() {
        List<String> many = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            many.add("c-" + i);
        }
        List<String> probed = ChainPorts.probe(many);
        assertEquals(ChainPorts.REF_PROBE_LIMIT, probed.size());
        assertEquals(List.of("c-0", "c-1"), ChainPorts.probe(List.of("c-0", "c-1")));
        assertEquals(List.of(), ChainPorts.probe(null));
    }

    @Test
    @DisplayName("C-28 结论四类归类互斥穷尽且与两个布尔视图同源")
    void verdictCategoriesAreExclusiveAndCoverAll() {
        java.util.EnumMap<ChainVerdict.Category, Integer> counts =
                new java.util.EnumMap<>(ChainVerdict.Category.class);
        for (ChainVerdict v : ChainVerdict.values()) {
            ChainVerdict.Category category = v.category();
            assertNotNull(category, "结论缺归类: " + v);
            counts.merge(category, 1, Integer::sum);
            assertEquals(category == ChainVerdict.Category.FAILURE, v.isOperationalFailure(),
                    "故障视图与归类不符: " + v);
            assertEquals(category == ChainVerdict.Category.REJECTION, v.isBusinessRejection(),
                    "拒绝视图与归类不符: " + v);
            if (category == ChainVerdict.Category.ANSWER) {
                assertTrue(v.isAnswered(), "成功产出类结论必须可携带答案: " + v);
            }
        }
        assertEquals(ChainVerdict.Category.values().length, counts.size(), "四类归类未被穷尽");
        assertEquals(ChainVerdict.values().length,
                counts.values().stream().mapToInt(Integer::intValue).sum());
        for (Integer n : counts.values()) {
            assertTrue(n >= 1);
        }
    }

    @Test
    @DisplayName("C-29 结论对照表末列取归类中文名（禁文档与代码两处各写一套判定）")
    void verdictTableLastColumnIsCategoryLabel() {
        List<String[]> rows = StageContracts.verdictRows();
        for (int i = 0; i < rows.size(); i++) {
            ChainVerdict v = ChainVerdict.values()[i];
            assertEquals(v.name(), rows.get(i)[0]);
            assertEquals(v.category().label(), rows.get(i)[6]);
        }
        assertEquals("成功产出", rows.get(0)[6]);
    }

    @Test
    @DisplayName("C-30 R2-⑥ 后归类分布锁定，且未采信桶与 isUnverified／答案抑制同源")
    void unverifiedBucketIsPinnedAndSuppressesAnswer() {
        java.util.EnumMap<ChainVerdict.Category, Integer> counts =
                new java.util.EnumMap<>(ChainVerdict.Category.class);
        for (ChainVerdict v : ChainVerdict.values()) {
            counts.merge(v.category(), 1, Integer::sum);
            assertEquals(v.category() == ChainVerdict.Category.UNVERIFIED, v.isUnverified(),
                    "未采信视图与归类不符: " + v);
            if (v.category() == ChainVerdict.Category.UNVERIFIED) {
                assertFalse(v.isAnswered(), "未采信结论不得可携带答案: " + v);
                assertFalse(v.isOperationalFailure(), "未采信不得计入运维故障: " + v);
                assertFalse(v.isBusinessRejection(), "未采信不得计入安全拒绝: " + v);
            }
            if (v == ChainVerdict.ANSWER_FABRICATED_URL || v == ChainVerdict.ANSWER_UNVERIFIED) {
                // 生成后核验的两位必须在生成阶段定型
                assertEquals(ChainStage.ANSWER_GENERATE, v.terminalStage(),
                        "生成后核验应在生成阶段定型: " + v);
            }
            if (v == ChainVerdict.EVIDENCE_REVOKED) {
                // 证据侧核验在阶段 3 就拦下，禁「先取证再空转一次生成」（零调用不变量）
                assertEquals(ChainStage.RAG_RETRIEVE, v.terminalStage(),
                        "来源全失效应在检索阶段定型: " + v);
            }
        }
        // 口径：ANSWER 1／ROUTING 5／REJECTION 4／FAILURE 6／UNVERIFIED 3 ＝ 19（R2-⑥ 由 16 增至 19）
        assertEquals(1, counts.get(ChainVerdict.Category.ANSWER).intValue());
        assertEquals(5, counts.get(ChainVerdict.Category.ROUTING).intValue());
        assertEquals(4, counts.get(ChainVerdict.Category.REJECTION).intValue());
        assertEquals(6, counts.get(ChainVerdict.Category.FAILURE).intValue());
        assertEquals(3, counts.get(ChainVerdict.Category.UNVERIFIED).intValue());
        assertEquals(19, ChainVerdict.values().length);
    }

    @Test
    @DisplayName("C-31 生成结论与链结论一一映射；模型调用账逐值核对（唯一分歧位显式登记）")
    void answerVerdictMappingAndModelLedgerAreConsistent() {
        java.util.EnumSet<ChainVerdict> seen = java.util.EnumSet.noneOf(ChainVerdict.class);
        for (ChainPorts.AnswerVerdict v : ChainPorts.AnswerVerdict.values()) {
            ChainVerdict mapped = v.verdict();
            assertNotNull(mapped, "生成结论缺链映射: " + v);
            assertTrue(seen.add(mapped), "生成结论到链结论出现折叠: " + v + "->" + mapped);
            if (v == ChainPorts.AnswerVerdict.NOT_CONFIGURED) {
                // 分歧位登记（R2 待裁）：链视图 ChainVerdict.MODEL_UNCONFIGURED 落在
                // modelNotCalled() 的取反清单里（含义是「阶段 4 端口已到达」），而端口视图
                // AnswerVerdict.NOT_CONFIGURED 的 modelWasCalled() 取<b>字面</b>含义
                // （ChatModel 未配置即未调用模型）。两名不同轴，本断言把差异钉成事实而非掩盖。
                assertFalse(v.modelWasCalled(), "无 ChatModel 时不得声称调用过模型");
                assertFalse(mapped.modelNotCalled(), "链视图把「到达阶段 4」计为已调用位");
                continue;
            }
            assertEquals(v.modelWasCalled(), !mapped.modelNotCalled(),
                    "模型调用账与链结论视图相反: " + v + "->" + mapped);
            if (v == ChainPorts.AnswerVerdict.FABRICATED_URL
                    || v == ChainPorts.AnswerVerdict.VALIDATION_FAILED) {
                assertEquals(StageOutcome.UNVERIFIED, v.outcome(), "核验未通过须落未采信态: " + v);
                assertTrue(v.outcome().isTerminalFailure(), "未采信必须终止推进: " + v);
                assertFalse(v.outcome().isOperationalFailure(), "未采信不得触发运维故障告警: " + v);
                assertTrue(v.modelWasCalled(), "核验是在模型产出之后进行，不得记为零调用: " + v);
            }
        }
        assertEquals(ChainPorts.AnswerVerdict.values().length, seen.size());
    }

    @Test
    @DisplayName("C-32 两形态时序图同源（graph TD 与 sequenceDiagram 的节点集与推进边一致）")
    void bothDiagramFormsShareOneSource() {
        List<String> graph = StageContracts.graphDiagram();
        List<String> sequence = StageContracts.sequenceDiagram();

        assertEquals("graph TD", graph.get(0));
        assertEquals("sequenceDiagram", sequence.get(0));
        // 节点集：graph TD 的声明行数＝阶段数＋1（多出的一个是 NOTE 短路说明位）；
        // sequenceDiagram 的 participant 行数＝阶段数＋1（多出的一个是 CALLER 位）。
        long graphNodes = graph.stream().filter(l -> l.contains("[\"")).count();
        long participants = sequence.stream().filter(l -> l.trim().startsWith("participant ")).count();
        assertEquals(ChainStage.count() + 1L, graphNodes);
        assertEquals(ChainStage.count() + 1L, participants);
        assertTrue(graph.stream().anyMatch(l -> l.startsWith("  NOTE[")), "graph TD 缺短路说明位");
        // 阶段序号一律 1 基（本代实测曾出「阶段0」，与 §1 枚举表的 1 基口径分叉）
        assertTrue(graph.stream().anyMatch(l -> l.startsWith("  INPUT_VALIDATE[\"阶段1 ")),
                "graph TD 首节点序号非 1 基");
        assertTrue(sequence.stream().anyMatch(l -> l.contains("as \"1. ")),
                "sequenceDiagram 首节点序号非 1 基");
        assertEquals(0, graph.stream().filter(l -> l.contains("\"阶段0 ")).count(),
                "graph TD 出现 0 基序号");
        // 边集：graph TD 的实边数＝阶段数−1；sequenceDiagram 的请求消息数＝阶段数（含调用方首发）。
        long graphEdges = graph.stream().filter(l -> l.contains("-->")).count();
        long requests = sequence.stream().filter(l -> l.contains("->>+")).count();
        assertEquals(StageContracts.edges().size(), graphEdges);
        assertEquals(ChainStage.count(), requests);
        assertEquals(ChainStage.count(),
                sequence.stream().filter(l -> l.contains("-->>-")).count());
        // 每条推进边的两端名必须在两形态里同时出现（禁一处改图另一处没改）。
        for (String[] e : StageContracts.edges()) {
            assertTrue(graph.stream().anyMatch(l -> l.contains(e[0]) && l.contains(e[1])),
                    "graph TD 缺边: " + e[0] + "->" + e[1]);
            assertTrue(sequence.stream().anyMatch(l -> l.contains(e[0]) && l.contains(e[1])),
                    "sequenceDiagram 缺阶段: " + e[0] + "->" + e[1]);
        }
        // 破例纪律：本代只允许这两处出现 sequenceDiagram 关键字之一（另一处是测试自身）。
        assertTrue(sequence.stream().anyMatch(l -> l.trim().equals("sequenceDiagram")));
        assertEquals(0, graph.stream().filter(l -> l.contains("sequenceDiagram")).count());
    }
}
