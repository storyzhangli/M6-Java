package com.zl.d66.mainchain;

import com.zl.d66.access.AccessDeniedException;
import com.zl.d66.access.AuthContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 三种失败态与结论映射测试（任务书验收项②：测试分类失败、空检索和模型超时）。
 *
 * <p>本件同时锁「语义不回退」：三态在结论枚举、阶段结果、既有码位回读、模型是否被调用
 * 四个维度上必须互不相同。若把它们折叠成一个「失败」，需求里「可分辨」这一层就丢了。</p>
 */
class MainChainFailureSemanticsTest {

    private static DeterministicMainChain chain(ScriptedChainPorts ports) {
        AtomicLong counter = new AtomicLong();
        return new DeterministicMainChain(ports, () -> counter.getAndAdd(1_000_000L));
    }

    private static ChainRequest request() {
        return new ChainRequest("chain-f", "session-f", ScriptedChainPorts.QUESTION,
                "VM-850", null, 5);
    }

    // ───────────────── 失败态一：分类失败（意图不可判定） ─────────────────

    @Test
    @DisplayName("F-01 分类不可判定收敛为需澄清且不触达检索面")
    void classificationFailureClarifies() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .intent(ChainPorts.IntentDecision.clarify("NO_INTENT_EVIDENCE"));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.NEEDS_CLARIFICATION, run.verdict());
        assertEquals(ChainIntent.UNKNOWN, run.intent());
        assertEquals(StageOutcome.DEGRADED, run.outcomeOf(ChainStage.INTENT_CLASSIFY));
        assertEquals(0, ports.times(ChainStage.RAG_RETRIEVE));
        assertEquals(0, ports.times(ChainStage.ANSWER_GENERATE));
        assertNull(run.answer());
    }

    @Test
    @DisplayName("F-02 需澄清结论回读既有 MISSING_REQUIRED_CONTEXT 码名")
    void clarificationReadsBackExistingCode() {
        assertTrue(RagCodeProbe.ragNames().contains("MISSING_REQUIRED_CONTEXT"));
        assertEquals("MISSING_REQUIRED_CONTEXT", ChainVerdict.NEEDS_CLARIFICATION.ragErrorCodeName());
        assertTrue(ChainVerdict.NEEDS_CLARIFICATION.modelNotCalled());
    }

    @Test
    @DisplayName("F-03 越界意图按拒绝处理，与不可判定分家")
    void outOfScopeIsRejectionNotClarification() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .intent(ChainPorts.IntentDecision.outOfScope("RULE_HIT"));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.OUT_OF_SCOPE, run.verdict());
        assertEquals(StageOutcome.REJECTED, run.outcomeOf(ChainStage.INTENT_CLASSIFY));
        assertNotEquals(run.verdict(), ChainVerdict.NEEDS_CLARIFICATION);
    }

    // ───────────────── 失败态二：空检索 ─────────────────

    @Test
    @DisplayName("F-04 空检索按合法空集处理（空不等于失败）")
    void emptyRetrievalIsNotFailure() {
        assertFalse(StageOutcome.EMPTY.isTerminalFailure());
        assertTrue(StageOutcome.EMPTY.isExecuted());

        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .retrieval(ChainPorts.RetrievalSlice.empty());
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.NO_EVIDENCE, run.verdict());
        assertEquals(0, run.hitCount());
        assertEquals("NO_EVIDENCE", ChainVerdict.NO_EVIDENCE.ragErrorCodeName());
    }

    @Test
    @DisplayName("F-05 空检索与检索故障给出不同结论")
    void emptyAndFailureAreDistinguishable() {
        ScriptedChainPorts empty = ScriptedChainPorts.happyPath()
                .retrieval(ChainPorts.RetrievalSlice.empty());
        ScriptedChainPorts broken = ScriptedChainPorts.happyPath()
                .retrieval(ChainPorts.RetrievalSlice.backendFail("RETRIEVAL_FAILED"));
        ChainRun a = chain(empty).run(request());
        ChainRun b = chain(broken).run(request());

        assertNotEquals(a.verdict(), b.verdict());
        assertEquals(StageOutcome.EMPTY, a.outcomeOf(ChainStage.RAG_RETRIEVE));
        assertEquals(StageOutcome.BACKEND_UNAVAILABLE, b.outcomeOf(ChainStage.RAG_RETRIEVE));
        assertFalse(a.verdict().isOperationalFailure());
        assertTrue(b.verdict().isOperationalFailure());
    }

    @Test
    @DisplayName("F-06 检索故障同样不调模型")
    void retrievalFailureSkipsGeneration() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .retrieval(ChainPorts.RetrievalSlice.backendFail("RETRIEVAL_FAILED"));
        chain(ports).run(request());

        assertEquals(0, ports.times(ChainStage.ANSWER_GENERATE));
    }

    // ───────────────── 失败态三：模型超时 ─────────────────

    @Test
    @DisplayName("F-07 模型超时映射为独立阶段结论与既有超时码位回读")
    void modelTimeoutHasOwnOutcomeAndCode() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .answer(ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.TIMED_OUT, 800L,
                        "GENERATION_TIMEOUT"));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.ANSWER_TIMEOUT, run.verdict());
        assertEquals(StageOutcome.TIMED_OUT, run.outcomeOf(ChainStage.ANSWER_GENERATE));
        assertTrue(StageOutcome.TIMED_OUT.isTerminalFailure());
        assertTrue(StageOutcome.TIMED_OUT.isOperationalFailure());
        assertEquals("GENERATION_TIMEOUT", ChainVerdict.ANSWER_TIMEOUT.ragErrorCodeName());
        assertEquals("AI_UNAVAILABLE", ChainVerdict.ANSWER_TIMEOUT.resultCodeName());
        assertNull(run.answer());
        assertEquals(800L, run.generationMillis());
    }

    @Test
    @DisplayName("F-08 超时不在链上自动重试（生成端口恰调用一次）")
    void timeoutIsNotRetriedOnChain() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .answer(ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.TIMED_OUT, 800L,
                        "GENERATION_TIMEOUT"));
        chain(ports).run(request());

        assertEquals(1, ports.times(ChainStage.ANSWER_GENERATE));
    }

    @Test
    @DisplayName("F-09 超时与其他生成故障结论互不相同")
    void timeoutDiffersFromOtherGenerationFailures() {
        assertEquals(ChainVerdict.ANSWER_TIMEOUT,
                ChainPorts.AnswerVerdict.TIMED_OUT.verdict());
        assertEquals(ChainVerdict.ANSWER_UNAVAILABLE,
                ChainPorts.AnswerVerdict.BACKEND_FAIL.verdict());
        assertEquals(ChainVerdict.ANSWER_EMPTY,
                ChainPorts.AnswerVerdict.EMPTY_TEXT.verdict());
        assertEquals(ChainVerdict.MODEL_UNCONFIGURED,
                ChainPorts.AnswerVerdict.NOT_CONFIGURED.verdict());
        assertNotEquals(ChainPorts.AnswerVerdict.TIMED_OUT.outcome(),
                ChainPorts.AnswerVerdict.BACKEND_FAIL.outcome());
    }

    @Test
    @DisplayName("F-10 端口未受控异常在生成阶段收敛为生成失败而非静默成功")
    void generationThrowConvergesToFailure() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath().throwAt(ChainStage.ANSWER_GENERATE);
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.ANSWER_UNAVAILABLE, run.verdict());
        assertEquals(StageOutcome.BACKEND_UNAVAILABLE, run.outcomeOf(ChainStage.ANSWER_GENERATE));
        assertNull(run.answer());
    }

    @Test
    @DisplayName("F-11 入参违规属业务拒绝，不计入运维故障")
    void inputRejectionIsBusinessNotOperational() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .validation(ChainPorts.ValidationTicket.reject(
                        ChainPorts.ValidationVerdict.INPUT_BLANK, "QUESTION_BLANK"));
        DeterministicMainChain engine = chain(ports);
        ChainRun run = engine.run(request());

        assertEquals(ChainVerdict.INPUT_REJECTED, run.verdict());
        assertTrue(run.verdict().isBusinessRejection());
        assertFalse(run.verdict().isOperationalFailure());
        assertEquals(1L, engine.businessRejectionCount());
        assertEquals(0L, engine.operationalFailureCount());
    }

    @Test
    @DisplayName("F-12 运维故障计数只对故障类结论递增")
    void operationalCounterTracksOnlyFailures() {
        DeterministicMainChain engine = chain(ScriptedChainPorts.happyPath());
        engine.run(request());
        assertEquals(0L, engine.operationalFailureCount());

        DeterministicMainChain failing = chain(ScriptedChainPorts.happyPath()
                .answer(ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.TIMED_OUT, 5L,
                        "GENERATION_TIMEOUT")));
        failing.run(request());
        assertEquals(1L, failing.operationalFailureCount());
        assertEquals(0L, failing.answeredCount());
    }

    @Test
    @DisplayName("F-13 三种失败态的结论互不相同且均有终止阶段")
    void threeFailureModesAreDistinct() {
        ChainVerdict classifyFail = ChainPorts.IntentDecision.clarify("NO_INTENT_EVIDENCE").verdict();
        ChainVerdict emptyRetrieval = ChainPorts.RetrievalVerdict.EMPTY.verdict();
        ChainVerdict timeout = ChainPorts.AnswerVerdict.TIMED_OUT.verdict();

        assertNotEquals(classifyFail, emptyRetrieval);
        assertNotEquals(emptyRetrieval, timeout);
        assertNotEquals(classifyFail, timeout);
        for (ChainVerdict v : new ChainVerdict[] {classifyFail, emptyRetrieval, timeout}) {
            assertNotNull(v.terminalStage(), "结论缺终止阶段: " + v);
        }
    }

    @Test
    @DisplayName("F-14 结论表回读码位全部在册（零新增错误码的机器证明）")
    void allReadBackCodesExistInProductionEnums() {
        for (ChainVerdict v : ChainVerdict.values()) {
            String rag = v.ragErrorCodeName();
            if (rag != null) {
                assertTrue(RagCodeProbe.ragNames().contains(rag), "RagErrorCode 无此值: " + rag);
            }
            assertTrue(RagCodeProbe.resultNames().contains(v.resultCodeName()),
                    "ResultCode 无此值: " + v.resultCodeName());
        }
    }

    /** 授权异常在阶段 1 的收敛位（与身份缺失同族但原因码可分）。 */
    @Test
    @DisplayName("F-15 端口抛授权异常收敛为身份不可信并留原因码")
    void accessDenialAtValidateMapsToPrincipalUntrusted() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath().denyAt(ChainStage.INPUT_VALIDATE);
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.PRINCIPAL_UNTRUSTED, run.verdict());
        assertEquals(StageOutcome.REJECTED, run.outcomeOf(ChainStage.INPUT_VALIDATE));
        assertEquals("ACCESS_CONTEXT_MISSING", run.traces().get(0).reasonCode());
        assertFalse(ports.invoked(ChainStage.RAG_RETRIEVE));
    }

    /** 主体在拒绝路径不留存的复核（配合端口账本）。 */
    @Test
    @DisplayName("F-16 身份拒绝路径不留可用主体")
    void denialPathLeavesNoUsablePrincipal() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .validation(ChainPorts.ValidationTicket.reject(
                        ChainPorts.ValidationVerdict.PRINCIPAL_MISSING, "NO_CREDENTIAL"));
        ChainRun run = chain(ports).run(request());

        assertNull(ports.principalSeenAt(ChainStage.RAG_RETRIEVE));
        assertNull(ports.principalSeenAt(ChainStage.ANSWER_GENERATE));
        assertEquals(ChainVerdict.PRINCIPAL_UNTRUSTED, run.verdict());
    }

    /** 计数口径与归类的联动（监控面最易踩的坑：把安全拒绝统计成服务不稳定）。 */
    @Test
    @DisplayName("F-18 越权拒绝计入安全计数，端口违约计入故障计数")
    void countersFollowCategory() {
        assertEquals(ChainVerdict.Category.REJECTION, ChainVerdict.SCOPE_DENIED.category());
        assertTrue(ChainVerdict.SCOPE_DENIED.isBusinessRejection());
        assertFalse(ChainVerdict.SCOPE_DENIED.isOperationalFailure());
        assertEquals(ChainVerdict.Category.FAILURE, ChainVerdict.PORT_FAILURE.category());
        assertTrue(ChainVerdict.PORT_FAILURE.isOperationalFailure());
        assertFalse(ChainVerdict.PORT_FAILURE.isBusinessRejection());
        assertNotEquals(ChainVerdict.SCOPE_DENIED.category(), ChainVerdict.OUT_OF_SCOPE.category());
    }

    /** 阶段结论与既有码位对齐的独立探针（避免测试直接依赖生产枚举顺序）。 */
    static final class RagCodeProbe {
        static java.util.Set<String> ragNames() {
            return java.util.Arrays.stream(com.zl.d66.rag.model.RagErrorCode.values())
                    .map(Enum::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
        }

        static java.util.Set<String> resultNames() {
            return java.util.Arrays.stream(com.zl.d66.common.ResultCode.values())
                    .map(Enum::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
        }
    }

    /** 主体在拒绝路径不留存的复核（配合端口账本）。 */
    @Test
    @DisplayName("F-17 检索阶段抛授权异常落可见域拒绝而非后端不可用")
    void accessDenialAtRetrievalIsScopeDeniedNotBackendFailure() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath().denyAt(ChainStage.RAG_RETRIEVE);
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.SCOPE_DENIED, run.verdict());
        assertNotEquals(ChainVerdict.RETRIEVAL_UNAVAILABLE, run.verdict());
        assertEquals(StageOutcome.REJECTED, run.outcomeOf(ChainStage.RAG_RETRIEVE));
        assertEquals("ACCESS_CONTEXT_MISSING", run.traces().get(2).reasonCode());
        assertEquals(0, ports.times(ChainStage.ANSWER_GENERATE));
    }

    // ───────────────── R2-⑥：核验未采信三位的链上语义 ─────────────────

    @Test
    @DisplayName("F-19 生成后核验不通过：结论定型但未采信，答案文本不外泄")
    void validationFailureSuppressesAnswerText() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .answer(new ChainPorts.AnswerSlice(ChainPorts.AnswerVerdict.VALIDATION_FAILED,
                        null, 66L, "GENERATION_VALIDATION_FAILED", false));
        DeterministicMainChain engine = chain(ports);
        ChainRun run = engine.run(request());

        assertEquals(ChainVerdict.ANSWER_UNVERIFIED, run.verdict());
        assertTrue(run.verdict().isUnverified());
        assertNull(run.answer(), "未采信文本不得进入运行快照");
        assertEquals(StageOutcome.UNVERIFIED, run.outcomeOf(ChainStage.ANSWER_GENERATE));
        assertEquals(66L, run.generationMillis());
        // 模型确实被调过一次：调用账与「拒绝即零调用」不是一回事，两账不得互串。
        assertEquals(1, ports.times(ChainStage.ANSWER_GENERATE));
        assertTrue(ports.invoked(ChainStage.ANSWER_GENERATE));
        assertFalse(run.verdict().modelNotCalled());
        assertEquals(0L, engine.answeredCount());
        assertEquals(0L, engine.operationalFailureCount());
        assertEquals(0L, engine.businessRejectionCount());
    }

    @Test
    @DisplayName("F-20 伪引用与核验未通过是两位不同结论（禁折叠成一个数）")
    void fabricatedUrlAndValidationFailureRemainDistinct() {
        ChainRun fabricated = chain(ScriptedChainPorts.happyPath()
                .answer(new ChainPorts.AnswerSlice(ChainPorts.AnswerVerdict.FABRICATED_URL,
                        null, 40L, "FABRICATED_URL", false))).run(request());
        ChainRun unverified = chain(ScriptedChainPorts.happyPath()
                .answer(new ChainPorts.AnswerSlice(ChainPorts.AnswerVerdict.VALIDATION_FAILED,
                        null, 40L, "GENERATION_VALIDATION_FAILED", false))).run(request());

        assertEquals(ChainVerdict.ANSWER_FABRICATED_URL, fabricated.verdict());
        assertNotEquals(fabricated.verdict(), unverified.verdict());
        assertEquals(fabricated.verdict().category(), unverified.verdict().category());
        assertEquals("FABRICATED_URL", fabricated.verdict().ragErrorCodeName());
        assertEquals("GENERATION_VALIDATION_FAILED", unverified.verdict().ragErrorCodeName());
        assertNull(fabricated.answer());
    }

    @Test
    @DisplayName("F-21 来源全部失效在检索阶段即终止：生成端口零调用，且不落合法空集")
    void allRevokedEvidenceStopsBeforeGeneration() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .retrieval(ChainPorts.RetrievalSlice.allRevoked("CITATION_TARGET_DELETED"));
        DeterministicMainChain engine = chain(ports);
        ChainRun run = engine.run(request());

        assertEquals(ChainVerdict.EVIDENCE_REVOKED, run.verdict());
        assertNotEquals(ChainVerdict.NO_EVIDENCE, run.verdict(), "「曾有但不可引用」≠「库里没有」");
        assertEquals(StageOutcome.UNVERIFIED, run.outcomeOf(ChainStage.RAG_RETRIEVE));
        assertEquals(StageOutcome.NOT_REACHED, run.outcomeOf(ChainStage.ANSWER_GENERATE));
        assertEquals(0, ports.times(ChainStage.ANSWER_GENERATE));
        assertTrue(run.verdict().modelNotCalled());
        assertNull(run.answer());
        assertEquals(0L, engine.operationalFailureCount());
    }

    @Test
    @DisplayName("F-22 未采信桶既不计运维故障也不计安全拒绝（三账分立）")
    void unverifiedBucketIsNeitherFailureNorRejection() {
        for (ChainVerdict v : ChainVerdict.values()) {
            if (v.category() != ChainVerdict.Category.UNVERIFIED) {
                continue;
            }
            assertFalse(v.isOperationalFailure(), v + " 不得计入运维故障");
            assertFalse(v.isBusinessRejection(), v + " 不得计入预期拒绝");
            assertTrue(v.isUnverified(), v + " 归类视图不一致");
            assertFalse(v.requiresHandoff(), v + " 不得声明移交");
            assertTrue(RagCodeProbe.ragNames().containsAll(
                    v.ragErrorCodeName() == null ? java.util.List.of() : java.util.List.of(v.ragErrorCodeName())),
                    v + " 回读的码名不在册");
        }
    }
}
