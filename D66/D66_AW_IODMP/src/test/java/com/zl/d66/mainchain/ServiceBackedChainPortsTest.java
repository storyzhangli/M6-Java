package com.zl.d66.mainchain;

import com.zl.d66.access.AccessDeniedException;
import com.zl.d66.access.AccessPolicyService;
import com.zl.d66.access.AuthContext;
import com.zl.d66.access.AuthRole;
import com.zl.d66.document.retrieval.dto.SimilarityMatchView;
import com.zl.d66.rag.citation.CitationVerificationService;
import com.zl.d66.rag.config.RagProperties;
import com.zl.d66.rag.context.ContextAssemblyResult;
import com.zl.d66.rag.context.ContextAssemblyService;
import com.zl.d66.rag.context.EvidenceItem;
import com.zl.d66.rag.generation.GenerationResult;
import com.zl.d66.rag.generation.GenerationService;
import com.zl.d66.rag.model.GenerationStatus;
import com.zl.d66.rag.model.RagErrorCode;
import com.zl.d66.rag.model.RetrievalStatus;
import com.zl.d66.rag.retrieval.RagRetrievalQuery;
import com.zl.d66.rag.retrieval.RagRetrievalResult;
import com.zl.d66.rag.retrieval.RagRetrievalService;
import com.zl.d66.rag.validation.CitationValidationResult;
import com.zl.d66.rag.validation.ResponseValidationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 生产装配端口测试：既有件的真实返回如何映射为本链封闭结论。
 *
 * <p>本件的意义在于<b>核对接缝而非重测既有件</b>：检索服务的向量逻辑、组装服务的预算剔除、
 * 生成服务的模型韧性都由各自的既有测试覆盖，这里只验三件事——
 * ① 身份缺失/配置缺失在本链上确实 fail-closed；
 * ② 权限面在位时一定走「显式身份重载」，绝不落到无主体的单参路径；
 * ③ 既有 8 值 {@code GenerationStatus} 与 3 值 {@code RetrievalStatus} 的映射不折叠语义。</p>
 *
 * <p>打桩一律走 {@code doReturn/doThrow ... when(mock).method(...)} 形态：
 * 本件存在同一方法的多次重打桩与「打桩为抛异常」的场景，
 * 若改用 {@code when(mock.method())} 形态，桩内异常会在打桩过程中被真实触发
 * （Mockito 的既知陷阱），得到的就不是被测码的结论而是打桩噪音。</p>
 */
class ServiceBackedChainPortsTest {

    private final AccessPolicyService accessPolicy = mock(AccessPolicyService.class);
    private final RagRetrievalService retrievalService = mock(RagRetrievalService.class);
    private final ContextAssemblyService assemblyService = mock(ContextAssemblyService.class);
    private final GenerationService generationService = mock(GenerationService.class);
    /** 核验件（R2-⑥）：来源侧核验桩，默认恒等放行（有效集＝入参），个案另行改写。 */
    private final CitationVerificationService citationVerification =
            mock(CitationVerificationService.class);
    /** 核验件（R2-⑥）：生成侧核验桩，默认 {@code pass()}，个案另行改写。 */
    private final ResponseValidationService responseValidation = mock(ResponseValidationService.class);
    private final RagProperties ragProperties = new RagProperties();

    private static final AuthContext PRINCIPAL =
            new AuthContext("u-1", "t-1", "d-1", Set.of("DEV-1"), AuthRole.USER);

    /**
     * 生产形态端口（核验件在位）：本件绝大多数用例走此处，等价于 {@code production()} 的入参组合。
     *
     * <p>两个核验桩采用<b>恒等放行</b>默认值：{@code verify} 把入参证据原样作为有效集返回、
     * {@code validate} 返回既有 {@code CitationValidationResult.pass()}。之所以用
     * {@code doAnswer} 而不是 {@code doReturn} 表达恒等：有效集必须等于<b>本次被传入</b>的证据，
     * 若固定桩为某个具体列表，「端口是否把组装结果交给核验件」这一接缝就测不出来
     * （桩会替被测码答对）。恒等桩不引入任何判定，只镜像既有 {@code RagOrchestrator}
     * 在核验通过时的实际形态。</p>
     */
    private ServiceBackedChainPorts ports() {
        return portsWithValidation(citationVerification, responseValidation, false);
    }

    /** 指定核验件与开发模式位的全参装配（{@code devModeAllowed} 只有同包测试能置真）。 */
    private ServiceBackedChainPorts portsWithValidation(CitationVerificationService citation,
                                                       ResponseValidationService validation,
                                                       boolean devModeAllowed) {
        return portsWith(accessPolicy, citation, validation, devModeAllowed);
    }

    /** 全参装配（可替换权限 Bean 与核验件）：{@code devModeAllowed} 只有同包测试能置真。 */
    private ServiceBackedChainPorts portsWith(AccessPolicyService access,
                                             CitationVerificationService citation,
                                             ResponseValidationService validation,
                                             boolean devModeAllowed) {
        stubValidationHappy();
        return new ServiceBackedChainPorts(access, retrievalService, assemblyService,
                generationService, ragProperties, new RuleIntentClassifier(), citation, validation,
                devModeAllowed);
    }

    /** 恒等核验桩（幂等重复打桩，避免用例间桩位串味）。 */
    private void stubValidationHappy() {
        doAnswer(invocation -> new CitationVerificationService.CitationVerification(
                        invocation.getArgument(0), List.of(), Map.of()))
                .when(citationVerification).verify(anyList());
        doReturn(CitationValidationResult.pass()).when(responseValidation)
                .validate(anyString(), anyList());
    }

    private static ChainRequest request(String question, Integer topK) {
        return new ChainRequest("chain-p", "session-p", question, "VM-850", "e-12", topK);
    }

    private static ChainRequest bareRequest(String question) {
        return new ChainRequest("chain-p", "session-p", question, null, null, null);
    }

    private static ContextAssemblyResult contextWith(int evidenceCount) {
        ContextAssemblyResult result = new ContextAssemblyResult();
        List<EvidenceItem> items = new ArrayList<>();
        for (int i = 1; i <= evidenceCount; i++) {
            EvidenceItem item = new EvidenceItem();
            item.setSourceRef("S" + i);
            item.setChunkId("chunk-" + i);
            item.setContent("片段 " + i);
            items.add(item);
        }
        result.setEvidence(items);
        return result;
    }

    private static List<SimilarityMatchView> matches(int count) {
        List<SimilarityMatchView> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(SimilarityMatchView.from("chunk-" + i, "内容 " + i, Map.of(), 0.1, 0.9));
        }
        return out;
    }

    // ───────────────── 阶段 1：校验接缝 ─────────────────

    @Test
    @DisplayName("P-01 空白问题在触达权限面前即拒")
    void blankQuestionRejectedBeforeAccess() {
        ChainPorts.ValidationTicket ticket = ports().validate(request("   ", null));

        assertEquals(ChainPorts.ValidationVerdict.INPUT_BLANK, ticket.verdict());
        assertEquals("QUESTION_BLANK", ticket.reasonCode());
        assertNull(ticket.principal());
        verify(accessPolicy, never()).requireCurrent();
    }

    @Test
    @DisplayName("P-02 超长问题按既有 2000 码位上限拒")
    void overLongQuestionRejected() {
        assertEquals(2000, ServiceBackedChainPorts.MAX_QUESTION_CODE_POINTS);
        assertEquals(ChainPorts.ValidationVerdict.INPUT_TOO_LONG,
                ports().validate(request("问".repeat(2001), null)).verdict());
        assertEquals("QUESTION_TOO_LONG", ports().validate(request("问".repeat(2001), null)).reasonCode());
    }

    @Test
    @DisplayName("P-03 topK 越界按既有 1..20 边界拒且上下界分别可测")
    void topKBoundsRejected() {
        doReturn(PRINCIPAL).when(accessPolicy).requireCurrent();
        assertEquals(ChainPorts.ValidationVerdict.TOPK_OUT_OF_RANGE,
                ports().validate(request("报警怎么处理", 0)).verdict());
        assertEquals(ChainPorts.ValidationVerdict.TOPK_OUT_OF_RANGE,
                ports().validate(request("报警怎么处理", 21)).verdict());
        assertEquals(ChainPorts.ValidationVerdict.OK,
                ports().validate(request("报警怎么处理", 20)).verdict());
    }

    @Test
    @DisplayName("P-04 权限 Bean 缺席在生产安全模式下 fail-closed")
    void absentAccessPolicyFailsClosedByDefault() {
        ServiceBackedChainPorts unsafe = new ServiceBackedChainPorts(null, retrievalService,
                assemblyService, generationService, ragProperties);
        ChainPorts.ValidationTicket ticket = unsafe.validate(request("报警怎么处理", null));

        assertEquals(ChainPorts.ValidationVerdict.CONFIG_MISSING, ticket.verdict());
        assertEquals("ACCESS_POLICY_ABSENT", ticket.reasonCode());
        assertEquals(ChainVerdict.CONFIG_MISSING, ticket.verdict().verdict());
        assertTrue(ticket.verdict().outcome().isTerminalFailure());
        verify(retrievalService, never()).retrieve(any(RagRetrievalQuery.class));
    }

    @Test
    @DisplayName("P-05 开发模式放行后仍要求存在服务端主体（无主体照样拒）")
    void devModeStillRequiresPrincipal() {
        ServiceBackedChainPorts devMode = portsWith(null, null, null, true);
        ChainPorts.ValidationTicket ticket = devMode.validate(request("报警怎么处理", null));

        assertEquals(ChainPorts.ValidationVerdict.PRINCIPAL_MISSING, ticket.verdict());
        assertEquals("NO_CREDENTIAL", ticket.reasonCode());
    }

    @Test
    @DisplayName("P-06 RAG 配置不在位或非正属配置缺失（与身份缺失分家）")
    void missingRagConfigIsConfigMissing() {
        ServiceBackedChainPorts nullProps = new ServiceBackedChainPorts(accessPolicy, retrievalService,
                assemblyService, generationService, null);
        ChainPorts.ValidationTicket t1 = nullProps.validate(request("报警怎么处理", 5));
        assertEquals(ChainPorts.ValidationVerdict.CONFIG_MISSING, t1.verdict());
        assertEquals("RAG_CONFIG_UNSET", t1.reasonCode());

        RagProperties zero = new RagProperties();
        zero.setDefaultTopK(0);
        ServiceBackedChainPorts zeroPort = new ServiceBackedChainPorts(accessPolicy, retrievalService,
                assemblyService, generationService, zero);
        assertEquals(ChainPorts.ValidationVerdict.CONFIG_MISSING,
                zeroPort.validate(request("报警怎么处理", 5)).verdict());
    }

    @Test
    @DisplayName("P-07 既有授权原因逐项映射且原因码回读既有字面名")
    void accessDeniedReasonsAreMappedIndividually() {
        // 用 LinkedHashMap 固定遍历序，使「每条原因各自成态」的失败可定位到具体原因
        Map<AccessDeniedException.Reason, ChainPorts.ValidationVerdict> expected = new LinkedHashMap<>();
        expected.put(AccessDeniedException.Reason.CREDENTIAL_MISSING, ChainPorts.ValidationVerdict.PRINCIPAL_MISSING);
        expected.put(AccessDeniedException.Reason.CONTEXT_MISSING, ChainPorts.ValidationVerdict.PRINCIPAL_MISSING);
        expected.put(AccessDeniedException.Reason.STORE_UNREACHABLE, ChainPorts.ValidationVerdict.PRINCIPAL_BACKEND_FAIL);
        expected.put(AccessDeniedException.Reason.CREDENTIAL_INVALID, ChainPorts.ValidationVerdict.PRINCIPAL_INVALID);
        expected.put(AccessDeniedException.Reason.CREDENTIAL_EXPIRED, ChainPorts.ValidationVerdict.PRINCIPAL_INVALID);
        expected.put(AccessDeniedException.Reason.CREDENTIAL_DISABLED, ChainPorts.ValidationVerdict.PRINCIPAL_INVALID);
        expected.put(AccessDeniedException.Reason.ADMIN_REQUIRED, ChainPorts.ValidationVerdict.PRINCIPAL_INVALID);
        expected.put(AccessDeniedException.Reason.POLICY_BROKEN, ChainPorts.ValidationVerdict.PRINCIPAL_INVALID);
        assertEquals(AccessDeniedException.Reason.values().length - 1, expected.size(),
                "既有授权原因有未覆盖项");

        for (Map.Entry<AccessDeniedException.Reason, ChainPorts.ValidationVerdict> e : expected.entrySet()) {
            doThrow(new AccessDeniedException(e.getKey())).when(accessPolicy).requireCurrent();
            ChainPorts.ValidationTicket ticket = ports().validate(request("报警怎么处理", 5));

            assertEquals(e.getValue(), ticket.verdict(), "原因映射不符: " + e.getKey());
            assertEquals("ACCESS_" + e.getKey().name(), ticket.reasonCode());
            assertNull(ticket.principal());
        }
        // 身份源故障与其他拒绝在阶段结论上分家
        doThrow(new AccessDeniedException(AccessDeniedException.Reason.STORE_UNREACHABLE))
                .when(accessPolicy).requireCurrent();
        assertEquals(StageOutcome.BACKEND_UNAVAILABLE,
                ports().validate(request("报警怎么处理", 5)).verdict().outcome());
    }

    @Test
    @DisplayName("P-08 主体字段不全即不可信（禁按最小权限放行）")
    void incompletePrincipalIsInvalid() {
        doReturn(new AuthContext("  ", "t-1", "d-1", Set.of("DEV-1"), AuthRole.USER))
                .when(accessPolicy).requireCurrent();
        ChainPorts.ValidationTicket blankUser = ports().validate(request("报警怎么处理", 5));
        assertEquals(ChainPorts.ValidationVerdict.PRINCIPAL_INVALID, blankUser.verdict());
        assertEquals("PRINCIPAL_INCOMPLETE", blankUser.reasonCode());

        doReturn(new AuthContext("u-1", null, "d-1", Set.of("DEV-1"), AuthRole.USER))
                .when(accessPolicy).requireCurrent();
        assertEquals(ChainPorts.ValidationVerdict.PRINCIPAL_INVALID,
                ports().validate(request("报警怎么处理", 5)).verdict());

        doReturn(new AuthContext("u-1", "t-1", "d-1", Set.of("DEV-1"), null))
                .when(accessPolicy).requireCurrent();
        assertEquals(ChainPorts.ValidationVerdict.PRINCIPAL_INVALID,
                ports().validate(request("报警怎么处理", 5)).verdict());
    }

    @Test
    @DisplayName("P-09 通过路径复用既有归一口径并给出生效 topK")
    void happyValidationReusesExistingNormalization() {
        doReturn(PRINCIPAL).when(accessPolicy).requireCurrent();
        ChainPorts.ValidationTicket ticket = ports().validate(request(" 主轴温度报警怎么处理 E-12 ", 7));

        assertEquals(ChainPorts.ValidationVerdict.OK, ticket.verdict());
        assertEquals("主轴温度报警怎么处理 E-12", ticket.normalizedQuestion());
        assertEquals("E-12", ticket.faultCodeNorm());
        assertEquals(7, ticket.effectiveTopK());
        assertSame(PRINCIPAL, ticket.principal());
    }

    @Test
    @DisplayName("P-10 未指定 topK 与未给故障码时取既有默认与 NA 口径")
    void defaultTopKComesFromExistingConfig() {
        doReturn(PRINCIPAL).when(accessPolicy).requireCurrent();
        ragProperties.setDefaultTopK(6);
        ChainPorts.ValidationTicket ticket = ports().validate(bareRequest("报警怎么处理"));

        assertEquals(6, ticket.effectiveTopK());
        assertEquals("NA", ticket.faultCodeNorm());
        assertEquals(ChainPorts.ValidationVerdict.OK, ticket.verdict());
    }

    // ───────────────── 阶段 3：检索接缝 ─────────────────

    @Test
    @DisplayName("P-11 端口无主体即抛授权异常，绝不降级为匿名检索")
    void retrieveWithoutPrincipalThrows() {
        ServiceBackedChainPorts p = ports();
        AccessDeniedException thrown = assertThrows(AccessDeniedException.class,
                () -> p.retrieve(new ChainPorts.RetrieveInput("报警", "报警", 5), null));
        assertEquals(AccessDeniedException.Reason.CONTEXT_MISSING, thrown.reason());
        verify(retrievalService, never()).retrieve(any(RagRetrievalQuery.class));
        verify(retrievalService, never()).retrieve(any(RagRetrievalQuery.class), any());
    }

    @Test
    @DisplayName("P-12 权限面在位时只走显式身份重载")
    void retrieveUsesExplicitIdentityOverload() {
        doReturn(new RagRetrievalResult(RetrievalStatus.EMPTY, List.of(), null))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any(AuthContext.class));
        ChainPorts.RetrievalSlice slice = ports().retrieve(
                new ChainPorts.RetrieveInput("报警怎么处理", "报警怎么处理", 5), PRINCIPAL);

        assertEquals(ChainPorts.RetrievalVerdict.EMPTY, slice.verdict());
        assertEquals("NO_EVIDENCE", slice.reasonCode());
        verify(retrievalService).retrieve(any(RagRetrievalQuery.class), eq(PRINCIPAL));
        verify(retrievalService, never()).retrieve(any(RagRetrievalQuery.class));
        verify(assemblyService, never()).assemble(anyList());
    }

    @Test
    @DisplayName("P-13 开发模式（权限 Bean 缺席）才允许单参路径")
    void devModeUsesSingleArgOverload() {
        doReturn(new RagRetrievalResult(RetrievalStatus.FAILED, List.of(), "向量库不可用"))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class));
        ServiceBackedChainPorts devMode = portsWith(null, citationVerification, responseValidation, true);
        ChainPorts.RetrievalSlice slice = devMode.retrieve(
                new ChainPorts.RetrieveInput("报警怎么处理", "报警怎么处理", 5), PRINCIPAL);

        assertEquals(ChainPorts.RetrievalVerdict.BACKEND_FAIL, slice.verdict());
        assertEquals("RETRIEVAL_FAILED", slice.reasonCode());
        assertNull(slice.context());
        verify(retrievalService).retrieve(any(RagRetrievalQuery.class));
    }

    @Test
    @DisplayName("P-14 检索成功且有证据时产出 HIT 并留样 chunkId（上限 8 条）")
    void hitSliceCarriesContextAndCappedProbe() {
        doReturn(new RagRetrievalResult(RetrievalStatus.SUCCESS, matches(10), null))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any(AuthContext.class));
        doReturn(contextWith(10)).when(assemblyService).assemble(anyList());

        ChainPorts.RetrievalSlice slice = ports().retrieve(
                new ChainPorts.RetrieveInput("报警怎么处理", "报警怎么处理", 5), PRINCIPAL);

        assertEquals(ChainPorts.RetrievalVerdict.HIT, slice.verdict());
        assertEquals(10, slice.hitCount());
        assertEquals(ChainPorts.REF_PROBE_LIMIT, slice.refProbe().size());
        assertEquals("chunk-1", slice.refProbe().get(0));
        assertTrue(slice.context().hasEvidence());
    }

    @Test
    @DisplayName("P-15 组装把命中剔空时按合法空集处理，不伪装成可生成")
    void assemblyEmptyingMatchesIsTreatedAsEmpty() {
        doReturn(new RagRetrievalResult(RetrievalStatus.SUCCESS, matches(1), null))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any(AuthContext.class));
        doReturn(contextWith(0)).when(assemblyService).assemble(anyList());

        ChainPorts.RetrievalSlice slice = ports().retrieve(
                new ChainPorts.RetrieveInput("报警怎么处理", "报警怎么处理", 5), PRINCIPAL);

        assertEquals(ChainPorts.RetrievalVerdict.EMPTY, slice.verdict());
        assertEquals(0, slice.hitCount());
        assertNull(slice.context());
    }

    @Test
    @DisplayName("P-16 组装异常留独立原因码，组装空返回按空集处理")
    void assemblyFailureIsDistinguishable() {
        doReturn(new RagRetrievalResult(RetrievalStatus.SUCCESS, matches(1), null))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any(AuthContext.class));
        doThrow(new IllegalStateException("组装预算异常")).when(assemblyService).assemble(anyList());
        ChainPorts.RetrievalSlice thrown = ports().retrieve(
                new ChainPorts.RetrieveInput("q", "q", 5), PRINCIPAL);
        assertEquals("ASSEMBLY_THROW", thrown.reasonCode());
        assertEquals(ChainPorts.RetrievalVerdict.BACKEND_FAIL, thrown.verdict());

        doReturn(null).when(assemblyService).assemble(anyList());
        assertEquals(ChainPorts.RetrievalVerdict.EMPTY,
                ports().retrieve(new ChainPorts.RetrieveInput("q", "q", 5), PRINCIPAL).verdict());
    }

    @Test
    @DisplayName("P-17 检索返回 null 状态与调用异常分别留可辨原因码")
    void retrievalNullShapeIsBackendFail() {
        doReturn(new RagRetrievalResult(null, List.of(), null))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any(AuthContext.class));
        assertEquals("RETRIEVAL_NULL_RESULT",
                ports().retrieve(new ChainPorts.RetrieveInput("q", "q", 5), PRINCIPAL).reasonCode());

        doThrow(new IllegalStateException("向量库超时"))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any(AuthContext.class));
        ChainPorts.RetrievalSlice slice = ports().retrieve(
                new ChainPorts.RetrieveInput("q", "q", 5), PRINCIPAL);
        assertEquals("RETRIEVAL_THROW", slice.reasonCode());
        assertSame(StageOutcome.BACKEND_UNAVAILABLE, slice.verdict().outcome());
    }

    @Test
    @DisplayName("P-18 检索面的授权异常原样上抛（不得折叠为后端不可用）")
    void retrievalAccessDenialPropagatesUnchanged() {
        doThrow(new AccessDeniedException(AccessDeniedException.Reason.OUT_OF_SCOPE))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any(AuthContext.class));
        AccessDeniedException thrown = assertThrows(AccessDeniedException.class,
                () -> ports().retrieve(new ChainPorts.RetrieveInput("q", "q", 5), PRINCIPAL));
        assertEquals(AccessDeniedException.Reason.OUT_OF_SCOPE, thrown.reason());
    }

    // ───────────────── 阶段 4：生成接缝 ─────────────────

    private ChainPorts.GenerateInput generateInput() {
        return new ChainPorts.GenerateInput("报警怎么处理", contextWith(2), PRINCIPAL);
    }

    @Test
    @DisplayName("P-19 生成成功映射为 GENERATED 并保留未知引用位")
    void successMapsToGenerated() {
        doReturn(GenerationResult.success("按手册处理[S1]。", true, 320L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        ChainPorts.AnswerSlice slice = ports().generate(generateInput());

        assertEquals(ChainPorts.AnswerVerdict.GENERATED, slice.verdict());
        assertEquals("按手册处理[S1]。", slice.answerText());
        assertEquals(320L, slice.elapsedMillis());
        assertTrue(slice.unknownCitationUsed());
        assertEquals(ChainVerdict.ANSWERED, slice.verdict().verdict());
    }

    @Test
    @DisplayName("P-20 既有超时状态映射为本链独立超时结论并回读原码名")
    void timeoutMapsToOwnVerdict() {
        doReturn(GenerationResult.failure(GenerationStatus.FAILED_TIMEOUT,
                RagErrorCode.GENERATION_TIMEOUT, "read timed out", 30000L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        ChainPorts.AnswerSlice slice = ports().generate(generateInput());

        assertEquals(ChainPorts.AnswerVerdict.TIMED_OUT, slice.verdict());
        assertEquals("GENERATION_TIMEOUT", slice.reasonCode());
        assertEquals(30000L, slice.elapsedMillis());
        assertNull(slice.answerText());
        assertEquals(ChainVerdict.ANSWER_TIMEOUT, slice.verdict().verdict());
    }

    @Test
    @DisplayName("P-21 未配置模型、空响应与一般故障各自成态，不并入同一结论")
    void notConfiguredAndEmptyAreSeparate() {
        doReturn(GenerationResult.failure(GenerationStatus.NOT_CONFIGURED,
                RagErrorCode.MODEL_NOT_CONFIGURED, null, 0L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        assertEquals(ChainPorts.AnswerVerdict.NOT_CONFIGURED, ports().generate(generateInput()).verdict());

        doReturn(GenerationResult.failure(GenerationStatus.FAILED_ERROR,
                RagErrorCode.EMPTY_RESPONSE, null, 12L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        assertEquals(ChainPorts.AnswerVerdict.EMPTY_TEXT, ports().generate(generateInput()).verdict());

        doReturn(GenerationResult.failure(GenerationStatus.FAILED_ERROR,
                RagErrorCode.GENERATION_FAILED, null, 12L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        assertEquals(ChainPorts.AnswerVerdict.BACKEND_FAIL, ports().generate(generateInput()).verdict());
    }

    @Test
    @DisplayName("P-22 本链不该出现的既有状态按后端故障留名，不静默当成功")
    void unexpectedExistingStatusIsBackendFail() {
        for (GenerationStatus status : List.of(GenerationStatus.SKIPPED_NO_EVIDENCE,
                GenerationStatus.NOT_ATTEMPTED, GenerationStatus.CLARIFY, GenerationStatus.CONFLICT)) {
            doReturn(GenerationResult.failure(status, RagErrorCode.NONE, null, 5L))
                    .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
            ChainPorts.AnswerSlice slice = ports().generate(generateInput());

            assertEquals(ChainPorts.AnswerVerdict.BACKEND_FAIL, slice.verdict(), status.name());
            assertEquals("GENERATION_" + status.name(), slice.reasonCode());
        }
    }

    @Test
    @DisplayName("P-23 生成异常与空返回收敛为后端故障且原因码为封闭字面")
    void generationFailureShapesAreConverged() {
        doThrow(new IllegalStateException("connection reset"))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        assertEquals("GENERATION_THROW", ports().generate(generateInput()).reasonCode());

        doReturn(null).when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        assertEquals("GENERATION_NULL_RESULT", ports().generate(generateInput()).reasonCode());

        doReturn(new GenerationResult(null, null, null, null, false, 1L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        ChainPorts.AnswerSlice slice = ports().generate(generateInput());
        assertEquals("GENERATION_NULL_RESULT", slice.reasonCode());
        assertEquals(ChainPorts.AnswerVerdict.BACKEND_FAIL, slice.verdict());
    }

    @Test
    @DisplayName("P-24 成功状态但内容为空时由类型闸门拦下（不产出伪答案）")
    void successWithBlankContentIsRejectedByTypeGate() {
        doReturn(GenerationResult.success("   ", false, 10L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        assertThrows(IllegalArgumentException.class, () -> ports().generate(generateInput()));
    }

    // ───────────────── 端口＋引擎端到端（仍不触网、不启容器） ─────────────────

    @Test
    @DisplayName("P-25 端口接引擎后可产出完整四阶段轨迹与已回答结论")
    void portsDriveEngineEndToEnd() {
        doReturn(PRINCIPAL).when(accessPolicy).requireCurrent();
        doReturn(new RagRetrievalResult(RetrievalStatus.SUCCESS, matches(1), null))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any(AuthContext.class));
        doReturn(contextWith(1)).when(assemblyService).assemble(anyList());
        doReturn(GenerationResult.success("检查冷却回路[S1]。", false, 210L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));

        DeterministicMainChain engine = new DeterministicMainChain(ports(),
                new AtomicLong()::incrementAndGet);
        ChainRun run = engine.run(request(ScriptedChainPorts.QUESTION, null));

        assertEquals(ChainVerdict.ANSWERED, run.verdict());
        assertEquals(4, run.portCallCount());
        assertEquals(List.of(ChainStage.values()), run.stageSequence());
        assertEquals(ChainIntent.KNOWLEDGE_QA, run.intent());
        assertTrue(run.trace().contains("ANSWER_GENERATE=PASSED"));
        assertTrue(run.trace().contains("RAG_RETRIEVE=PASSED"));
    }

    @Test
    @DisplayName("P-26 端口装配缺权限 Bean 时整链在阶段 1 收敛且零检索零生成")
    void engineWithUnsafePortsStopsAtStageOne() {
        ServiceBackedChainPorts unsafe = new ServiceBackedChainPorts(null, retrievalService,
                assemblyService, generationService, ragProperties);
        DeterministicMainChain engine = new DeterministicMainChain(unsafe, new AtomicLong()::incrementAndGet);
        ChainRun run = engine.run(request(ScriptedChainPorts.QUESTION, null));

        assertEquals(ChainVerdict.CONFIG_MISSING, run.verdict());
        assertEquals(1, run.portCallCount());
        assertFalse(run.executed(ChainStage.RAG_RETRIEVE));
        assertFalse(run.executed(ChainStage.ANSWER_GENERATE));
        assertNull(run.intent());
        assertEquals(1L, engine.businessRejectionCount());
        assertEquals(0L, engine.operationalFailureCount());
        verify(retrievalService, never()).retrieve(any(RagRetrievalQuery.class));
        verify(retrievalService, never()).retrieve(any(RagRetrievalQuery.class), any());
        verify(generationService, never()).generate(anyString(), any(ContextAssemblyResult.class));
    }

    // ───────────────── R2-⑥／⑧：权威核验串接与开发模式覆盖位 ─────────────────

    @Test
    @DisplayName("P-27 核验件未接线按配置缺失 fail-closed，且原因码与权限缺失分家")
    void unwiredValidationFailsClosed() {
        ServiceBackedChainPorts unwired = new ServiceBackedChainPorts(accessPolicy, retrievalService,
                assemblyService, generationService, ragProperties);

        assertFalse(unwired.validationWired());
        assertFalse(unwired.devModeAllowed());
        ChainPorts.ValidationTicket ticket = unwired.validate(request("报警怎么处理", null));
        assertEquals(ChainPorts.ValidationVerdict.CONFIG_MISSING, ticket.verdict());
        assertEquals("VALIDATION_UNWIRED", ticket.reasonCode());
    }

    @Test
    @DisplayName("P-28 只有一半核验件也算未接线（禁「有来源核验就跳过响应核验」）")
    void halfWiredValidationIsStillUnwired() {
        ChainPorts.ValidationTicket ticket =
                portsWithValidation(citationVerification, null, false).validate(request("报警怎么处理", null));

        assertEquals(ChainPorts.ValidationVerdict.CONFIG_MISSING, ticket.verdict());
        assertEquals("VALIDATION_UNWIRED", ticket.reasonCode());
    }

    @Test
    @DisplayName("P-29 开发模式（仅测试可达）可跳过核验件闸，但主体闸照旧")
    void devModeSkipsValidationGateButStillRequiresPrincipal() {
        doReturn(null).when(accessPolicy).requireCurrent();
        ServiceBackedChainPorts devMode = portsWith(accessPolicy, null, null, true);

        assertTrue(devMode.devModeAllowed());
        assertEquals(ChainPorts.ValidationVerdict.PRINCIPAL_MISSING,
                devMode.validate(request("报警怎么处理", null)).verdict());
    }

    @Test
    @DisplayName("P-30 全部来源在响应前失效落 ALL_REVOKED，原因码回读既有码名且不伪装成合法空集")
    void allEvidenceRevokedIsNotNoEvidence() {
        // 顺序纪律：必须先建端口（其内部装恒等核验桩），再覆盖本用例要的桩位。
        ServiceBackedChainPorts ports = ports();
        stubHitRetrieval(2);
        doReturn(new CitationVerificationService.CitationVerification(List.of(),
                List.of(new CitationVerificationService.RemovedSource("S1", "DOC-1", "chunk-1",
                        RagErrorCode.CITATION_TARGET_DELETED, "文档已删除")), Map.of()))
                .when(citationVerification).verify(anyList());

        ChainPorts.RetrievalSlice slice = ports.retrieve(
                new ChainPorts.RetrieveInput("报警怎么处理", "报警怎么处理", 5), PRINCIPAL);

        assertEquals(ChainPorts.RetrievalVerdict.ALL_REVOKED, slice.verdict());
        assertEquals(ChainVerdict.EVIDENCE_REVOKED, slice.verdict().verdict());
        assertEquals(StageOutcome.UNVERIFIED, slice.verdict().outcome());
        assertEquals("CITATION_TARGET_DELETED", slice.reasonCode());
        assertEquals(RagErrorCode.CITATION_TARGET_DELETED.name(), slice.reasonCode());
        assertFalse(slice.verdict().proceeds());
        verify(generationService, never()).generate(anyString(), any(ContextAssemblyResult.class));
    }

    @Test
    @DisplayName("P-31 部分来源剔除后证据集收敛为有效集，留样只含可用 chunk")
    void partialRevocationNarrowsEvidenceSet() {
        ServiceBackedChainPorts ports = ports();
        stubHitRetrieval(2);
        doAnswer(invocation -> {
            List<EvidenceItem> in = invocation.getArgument(0);
            return new CitationVerificationService.CitationVerification(in.subList(0, 1),
                    List.of(new CitationVerificationService.RemovedSource("S2", "DOC-2", "chunk-2",
                            RagErrorCode.CITATION_OWNERSHIP_MISMATCH, "归属不符")), Map.of());
        }).when(citationVerification).verify(anyList());

        ChainPorts.RetrievalSlice slice = ports.retrieve(
                new ChainPorts.RetrieveInput("报警怎么处理", "报警怎么处理", 5), PRINCIPAL);

        assertEquals(ChainPorts.RetrievalVerdict.HIT, slice.verdict());
        assertEquals(List.of("chunk-1"), slice.refProbe());
        assertEquals(1, slice.context().getEvidence().size());
    }

    @Test
    @DisplayName("P-32 伪造 URL 即拦：结论 FABRICATED_URL 且答案文本不外泄")
    void fabricatedUrlSuppressesAnswerText() {
        ServiceBackedChainPorts ports = ports();
        stubHitRetrieval(1);
        doReturn(GenerationResult.success("详见 http://127.0.0.1/admin", false, 88L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        doReturn(new CitationValidationResult(true, List.of(), List.of(), List.of("http://127.0.0.1/admin"),
                false)).when(responseValidation).validate(anyString(), anyList());

        ChainPorts.AnswerSlice slice = ports.generate(new ChainPorts.GenerateInput(
                "报警怎么处理", contextWith(1), PRINCIPAL));

        assertEquals(ChainPorts.AnswerVerdict.FABRICATED_URL, slice.verdict());
        assertEquals(ChainVerdict.ANSWER_FABRICATED_URL, slice.verdict().verdict());
        assertEquals(ChainVerdict.Category.UNVERIFIED, slice.verdict().verdict().category());
        assertNull(slice.answerText());
        assertEquals("FABRICATED_URL", slice.reasonCode());
        assertEquals(88L, slice.elapsedMillis());
        verify(citationVerification).markCited(anyString(), anyList());
    }

    @Test
    @DisplayName("P-33 无伪造 URL 但校验不过落 VALIDATION_FAILED，与运维故障分家")
    void validationFailureIsUnverifiedNotBackendFail() {
        ServiceBackedChainPorts ports = ports();
        stubHitRetrieval(1);
        doReturn(GenerationResult.success("温度阈值 85 度[S9]", false, 70L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        doReturn(new CitationValidationResult(false, List.of("S9"), List.of("阈值=85"), List.of(), false))
                .when(responseValidation).validate(anyString(), anyList());

        ChainPorts.AnswerSlice slice = ports.generate(new ChainPorts.GenerateInput(
                "报警怎么处理", contextWith(1), PRINCIPAL));

        assertEquals(ChainPorts.AnswerVerdict.VALIDATION_FAILED, slice.verdict());
        assertEquals(ChainVerdict.ANSWER_UNVERIFIED, slice.verdict().verdict());
        assertEquals(StageOutcome.UNVERIFIED, slice.verdict().outcome());
        assertFalse(slice.verdict().outcome().isOperationalFailure());
        assertTrue(slice.verdict().modelWasCalled());
        assertEquals("GENERATION_VALIDATION_FAILED", slice.reasonCode());
    }

    @Test
    @DisplayName("P-34 核验件抛异常收敛为后端故障，不把异常外溢也不把不可信产出当答案")
    void validationThrowConvergesToBackendFail() {
        ServiceBackedChainPorts ports = ports();
        stubHitRetrieval(1);
        doReturn(GenerationResult.success("正常答案[S1]", false, 60L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));
        doThrow(new IllegalStateException("核验面炸了")).when(responseValidation)
                .validate(anyString(), anyList());

        ChainPorts.AnswerSlice slice = ports.generate(new ChainPorts.GenerateInput(
                "报警怎么处理", contextWith(1), PRINCIPAL));

        assertEquals(ChainPorts.AnswerVerdict.BACKEND_FAIL, slice.verdict());
        assertEquals("VALIDATION_THROW", slice.reasonCode());
        assertNull(slice.answerText());
    }

    @Test
    @DisplayName("P-35 核验通过才产出答案；核验件收到的证据即收敛后的有效集")
    void validationSeesConvergedEvidenceOnly() {
        DeterministicMainChain engine = new DeterministicMainChain(ports(),
                new AtomicLong()::incrementAndGet);
        stubHitRetrieval(3);
        doAnswer(invocation -> {
            List<EvidenceItem> in = invocation.getArgument(0);
            return new CitationVerificationService.CitationVerification(in.subList(0, 2),
                    List.of(new CitationVerificationService.RemovedSource("S3", "DOC-3", "chunk-3",
                            RagErrorCode.EVIDENCE_NOT_EFFECTIVE, "未生效")), Map.of());
        }).when(citationVerification).verify(anyList());
        doReturn(GenerationResult.success("按手册处理[S1]。", false, 55L))
                .when(generationService).generate(anyString(), any(ContextAssemblyResult.class));

        ChainRun run = engine.run(request(ScriptedChainPorts.QUESTION, null));

        assertEquals(ChainVerdict.ANSWERED, run.verdict());
        assertEquals(4, run.portCallCount());

        // 核验入参必须等于剔除后的有效集（2 条，且不含 chunk-3）——这条断言证明「收敛」
        // 真的传到了生成后核验，而不是只在检索侧留了个记录。
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EvidenceItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(responseValidation).validate(eq("按手册处理[S1]。"), captor.capture());
        assertEquals(2, captor.getValue().size(), "核验入参应为有效集");
        assertEquals(List.of("chunk-1", "chunk-2"),
                captor.getValue().stream().map(EvidenceItem::getChunkId).toList());
        verify(citationVerification).markCited(eq("按手册处理[S1]。"), anyList());
    }

    /** 检索命中桩（核验用例共用）：既有检索成功＋组装含证据。 */
    private void stubHitRetrieval(int evidenceCount) {
        doReturn(new RagRetrievalResult(RetrievalStatus.SUCCESS, matches(evidenceCount), null))
                .when(retrievalService).retrieve(any(RagRetrievalQuery.class), any());
        doReturn(contextWith(evidenceCount)).when(assemblyService).assemble(anyList());
        doReturn(PRINCIPAL).when(accessPolicy).requireCurrent();
    }
}
