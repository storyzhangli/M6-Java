package com.zl.d66.mainchain;

import com.zl.d66.access.AccessDeniedException;
import com.zl.d66.access.AccessPolicyService;
import com.zl.d66.access.AuthContext;
import com.zl.d66.access.AuthContextHolder;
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
import com.zl.d66.rag.retrieval.RagRetrievalQuery;
import com.zl.d66.rag.retrieval.RagRetrievalResult;
import com.zl.d66.rag.retrieval.RagRetrievalService;
import com.zl.d66.rag.validation.CitationValidationResult;
import com.zl.d66.rag.validation.ResponseValidationService;
import com.zl.d66.tool.draft.IdempotencyKeyFactory;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 生产装配端口：四阶段全部<b>委派既有实现</b>，本类只负责调用、映射与收敛，不承载任何业务规则。
 *
 * <p>接缝一览（每个方法都只有「调用既有件 ＋ 把结论换成本链封闭取值」两段，
 * 这是 {@code MainChainBoundaryGuardTest} 逐方法扫描的对象——本类里出现权限比较式、
 * 检索谓词拼装或状态流转即判为「在链上又写了一套逻辑」）：</p>
 * <ul>
 *   <li>校验：{@code AccessPolicyService.requireCurrent()}／{@code AuthContextHolder.currentOrNull()}
 *       ＋ 长度与 topK 边界（与既有 {@code RagQuestionRequest} 的
 *       {@code @Size(max=2000)}／{@code @Max(20)} 同值）＋
 *       {@code IdempotencyKeyFactory.normalizeFaultCode}；</li>
 *   <li>分类：{@link RuleIntentClassifier}（确定性词面，零模型调用）；</li>
 *   <li>检索：{@code RagRetrievalService.retrieve(query, authContext)} ＋
 *       {@code ContextAssemblyService.assemble(matches)}；</li>
 *   <li>生成：{@code GenerationService.generate(question, context)}，
 *       其 {@code GenerationStatus}/{@code RagErrorCode} 逐一映射为本链封闭结论。</li>
 * </ul>
 *
 * <p><b>身份缺失与配置缺失的分家（D60 R2 P0 在本链的落点）</b>：
 * 权限服务 Bean 缺席时，本类默认按 {@link ChainPorts.ValidationVerdict#CONFIG_MISSING}
 * <b>fail-closed 拒绝</b>，而不是退回「无权限过滤的检索」。理由是 {@code access.enabled=false}
 * 与「权限面装配故障」在观测面上必须可分——前者是<b>明确声明的开发运行模式</b>，
 * 后者是<b>生产安全模式被破坏</b>。若两者都表现为「照样查得到」，就等于把生产环境里
 * 一次装配事故伪装成开发便利。</p>
 *
 * <p>因此本类提供 {@code devModeAllowed} 开关（<b>默认 false</b>）：仅当装配方显式声明
 * 「我知道权限面不在位，这是开发链路」时才放行，且放行后仍要求存在可用的服务端主体
 * （无主体依旧 {@code PRINCIPAL_MISSING}）。该开关不存在任何配置文件读取路径，
 * 只能由 Java 装配代码显式置真——避免「改一行配置就绕过身份闸」。</p>
 *
 * <p><b>装配状态（R2-④ 已接线）</b>：本类的生产入口是 {@link #production}，由
 * {@code com.zl.d66.mainchain.config.MainChainConfiguration} 以 {@code @Bean} 形态装配，
 * HTTP 面经 {@code com.zl.d66.mainchain.controller.ChainAskController} 接入
 * （{@code POST /api/v1/chain/ask}，只读）。本类自身<b>仍不挂任何 Spring 注解</b>——
 * 装配集中在 config 件，便于机器核对「谁能把 {@code devModeAllowed} 置真」这一问题
 * 只有一个答案：没有任何 {@code public} 入口能做到（G-17）。</p>
 *
 * <p><b>核验件的串接位（R2-⑥）</b>：来源生命周期核验挂在组装之后
 * （{@code CitationVerificationService.verify}），生成结果核验挂在生成成功之后
 * （{@code markCited} ＋ {@code ResponseValidationService.validate}），判定序与支路
 * 与既有 {@code RagOrchestrator} 一致。核验不通过即丢弃答案文本，链不对外交付；
 * 核验件缺席（未接线）在阶段 1 即按 {@code CONFIG_MISSING／VALIDATION_UNWIRED} 拒绝，
 * 不允许「静默跳过核验」成为默认行为。</p>
 */
@Slf4j
public final class ServiceBackedChainPorts implements ChainPorts {

    /** 问题长度上限（与既有 {@code RagQuestionRequest} 的 {@code @Size(max = 2000)} 同值）。 */
    public static final int MAX_QUESTION_CODE_POINTS = 2000;

    /** topK 下限（与既有 {@code @Min(1)} 同值）。 */
    public static final int MIN_TOP_K = 1;

    /** topK 上限（与既有 {@code @Max(20)} 同值，禁在本链放大）。 */
    public static final int MAX_TOP_K = 20;

    private final AccessPolicyService accessPolicy;
    private final RagRetrievalService retrievalService;
    private final ContextAssemblyService contextAssemblyService;
    private final GenerationService generationService;
    private final RagProperties ragProperties;
    private final RuleIntentClassifier intentClassifier;
    /** 权威核验件（R2-⑥）：证据侧来源核验，缺席即 {@code CONFIG_MISSING}（除非开发模式显式放行）。 */
    private final CitationVerificationService citationVerificationService;
    /** 权威核验件（R2-⑥）：生成侧引用合法性与事实支撑核验，同上。 */
    private final ResponseValidationService responseValidationService;
    /**
     * 开发模式声明位（⑧）：本代起<b>只能由同包测试代码经全参构造置真</b>，
     * 对外公开入口一律为 {@code false}——见 {@link #production}。
     */
    private final boolean devModeAllowed;

    /**
     * 最小装配（无核验件、无开发模式）：<b>在链上会被 {@code CONFIG_MISSING} 拒绝</b>。
     *
     * <p>保留本构造只为让「忘记串核验」这一装配错误在第一次调用时就显性失败，
     * 而不是静默产出一条未经核验的答案。生产装配请走 {@link #production}。</p>
     */
    public ServiceBackedChainPorts(AccessPolicyService accessPolicy,
                                   RagRetrievalService retrievalService,
                                   ContextAssemblyService contextAssemblyService,
                                   GenerationService generationService,
                                   RagProperties ragProperties) {
        this(accessPolicy, retrievalService, contextAssemblyService, generationService,
                ragProperties, new RuleIntentClassifier(), null, null, false);
    }

    /**
     * 生产装配唯一入口（R2-④／⑥／⑧）：七件协作者<b>全部必传</b>，且不提供任何开发模式开关。
     *
     * <p>本方法是 {@code public} 的装配面，{@code devModeAllowed} 在其中<b>硬编码为 false</b>；
     * 权限 Bean 或核验 Bean 缺席时，链在阶段 1 即按 {@link ChainPorts.ValidationVerdict#CONFIG_MISSING}
     * 拒绝，不会退化为「无权限过滤、无核验的检索生成」。这条纪律由
     * {@code MainChainBoundaryGuardTest}（G-06/G-07/G-17）与
     * {@code MainChainAssemblyTest}（真实上下文接线）双向钉住。</p>
     */
    public static ServiceBackedChainPorts production(AccessPolicyService accessPolicy,
                                                    RagRetrievalService retrievalService,
                                                    ContextAssemblyService contextAssemblyService,
                                                    GenerationService generationService,
                                                    RagProperties ragProperties,
                                                    CitationVerificationService citationVerificationService,
                                                    ResponseValidationService responseValidationService) {
        return new ServiceBackedChainPorts(accessPolicy, retrievalService, contextAssemblyService,
                generationService, ragProperties, new RuleIntentClassifier(),
                Objects.requireNonNull(citationVerificationService, "citationVerificationService"),
                Objects.requireNonNull(responseValidationService, "responseValidationService"),
                false);
    }

    /**
     * 全参构造（<b>包私有，仅测试可达</b>）。
     *
     * <p>{@code devModeAllowed} 与两个核验件的「缺席」组合只用于验证 fail-closed 判定本身：
     * 主源码里除 {@link #production} 外没有任何调用方能置真（G-17 机器核对），
     * 也不存在任何配置文件／环境变量读取路径（G-07 机器核对）。</p>
     */
    ServiceBackedChainPorts(AccessPolicyService accessPolicy,
                            RagRetrievalService retrievalService,
                            ContextAssemblyService contextAssemblyService,
                            GenerationService generationService,
                            RagProperties ragProperties,
                            RuleIntentClassifier intentClassifier,
                            CitationVerificationService citationVerificationService,
                            ResponseValidationService responseValidationService,
                            boolean devModeAllowed) {
        this.accessPolicy = accessPolicy;
        this.retrievalService = Objects.requireNonNull(retrievalService, "retrievalService");
        this.contextAssemblyService = Objects.requireNonNull(contextAssemblyService, "contextAssemblyService");
        this.generationService = Objects.requireNonNull(generationService, "generationService");
        this.ragProperties = ragProperties;
        this.intentClassifier = Objects.requireNonNull(intentClassifier, "intentClassifier");
        this.citationVerificationService = citationVerificationService;
        this.responseValidationService = responseValidationService;
        this.devModeAllowed = devModeAllowed;
    }

    /** 本实例是否被声明为开发模式（观测位，禁用于业务分支以外的用途）。 */
    public boolean devModeAllowed() {
        return devModeAllowed;
    }

    /** 权威核验件是否已在位（观测面：区分「未接线」与「接线但判定不通过」）。 */
    public boolean validationWired() {
        return citationVerificationService != null && responseValidationService != null;
    }

    // ───────────────────────── 阶段 1：输入校验 ─────────────────────────

    /**
     * 判定顺序为「形状 → 必要配置 → 身份」，此顺序是刻意的：
     * 先拒最外部可控的因素（调用方传错），再暴露服务端装配问题（运维须看见），
     * 最后才判身份（避免用无效入参去探测身份面行为）。
     */
    @Override
    public ChainPorts.ValidationTicket validate(ChainRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.isQuestionBlank()) {
            return ChainPorts.ValidationTicket.reject(
                    ChainPorts.ValidationVerdict.INPUT_BLANK, "QUESTION_BLANK");
        }
        if (request.questionCodePoints() > MAX_QUESTION_CODE_POINTS) {
            return ChainPorts.ValidationTicket.reject(
                    ChainPorts.ValidationVerdict.INPUT_TOO_LONG, "QUESTION_TOO_LONG");
        }
        Integer requested = request.requestedTopK();
        if (requested != null && (requested < MIN_TOP_K || requested > MAX_TOP_K)) {
            return ChainPorts.ValidationTicket.reject(
                    ChainPorts.ValidationVerdict.TOPK_OUT_OF_RANGE, "TOPK_OUT_OF_RANGE");
        }
        if (accessPolicy == null && !devModeAllowed) {
            log.error("主链装配缺权限服务 Bean，按配置缺失 fail-closed 拒绝");
            return ChainPorts.ValidationTicket.reject(
                    ChainPorts.ValidationVerdict.CONFIG_MISSING, "ACCESS_POLICY_ABSENT");
        }
        if (ragProperties == null || ragProperties.getDefaultTopK() < MIN_TOP_K) {
            log.error("主链装配缺 RAG 配置或默认 topK 非正，按配置缺失拒绝");
            return ChainPorts.ValidationTicket.reject(
                    ChainPorts.ValidationVerdict.CONFIG_MISSING, "RAG_CONFIG_UNSET");
        }
        // R2-⑥：权威核验件缺席＝「会产出未经核验的答案」，属必要配置缺失，必须比取数更早失败。
        // 位次排在 RAG 配置之后、身份之前——既有原因码优先级（形状→权限→配置→身份）原样保留。
        if (!validationWired() && !devModeAllowed) {
            log.error("主链装配缺权威核验 Bean（来源核验或响应校验），按配置缺失 fail-closed 拒绝");
            return ChainPorts.ValidationTicket.reject(
                    ChainPorts.ValidationVerdict.CONFIG_MISSING, "VALIDATION_UNWIRED");
        }
        AuthContext context;
        try {
            context = accessPolicy == null
                    ? AuthContextHolder.currentOrNull()
                    : accessPolicy.requireCurrent();
        } catch (AccessDeniedException denied) {
            ChainPorts.ValidationVerdict verdict = mapDenied(denied.reason());
            return ChainPorts.ValidationTicket.reject(verdict,
                    "ACCESS_" + (denied.reason() == null ? "UNKNOWN" : denied.reason().name()));
        }
        if (context == null) {
            return ChainPorts.ValidationTicket.reject(
                    ChainPorts.ValidationVerdict.PRINCIPAL_MISSING, "NO_CREDENTIAL");
        }
        if (isPrincipalIncomplete(context)) {
            return ChainPorts.ValidationTicket.reject(
                    ChainPorts.ValidationVerdict.PRINCIPAL_INVALID, "PRINCIPAL_INCOMPLETE");
        }
        int effectiveTopK = requested == null ? ragProperties.getDefaultTopK() : requested;
        return ChainPorts.ValidationTicket.ok(context,
                request.question().trim(),
                IdempotencyKeyFactory.normalizeFaultCode(request.rawFaultCode()),
                effectiveTopK);
    }

    /** 主体字段缺任一即视为不可信（缺字段即拒，禁按最小权限放行；口径同 D64 适配器）。 */
    private static boolean isPrincipalIncomplete(AuthContext context) {
        return context.userId() == null || context.userId().isBlank()
                || context.tenantId() == null || context.tenantId().isBlank()
                || context.role() == null;
    }

    /** 既有授权原因 → 本链校验结论（身份源故障与其他拒绝分家）。 */
    private static ChainPorts.ValidationVerdict mapDenied(AccessDeniedException.Reason reason) {
        if (reason == null) {
            return ChainPorts.ValidationVerdict.PRINCIPAL_INVALID;
        }
        return switch (reason) {
            case CREDENTIAL_MISSING, CONTEXT_MISSING -> ChainPorts.ValidationVerdict.PRINCIPAL_MISSING;
            case STORE_UNREACHABLE -> ChainPorts.ValidationVerdict.PRINCIPAL_BACKEND_FAIL;
            default -> ChainPorts.ValidationVerdict.PRINCIPAL_INVALID;
        };
    }

    // ───────────────────────── 阶段 2：意图分类 ─────────────────────────

    @Override
    public ChainPorts.IntentDecision classify(ChainPorts.ClassifyInput input) {
        return intentClassifier.classify(input.normalizedQuestion(), input.deviceModel(),
                input.faultCodeNorm(), input.candidate());
    }

    // ───────────────────────── 阶段 3：RAG 检索 ─────────────────────────

    /**
     * 检索委派既有服务：<b>权限面在位时走显式身份重载</b>，
     * 单参重载只在已声明的开发模式下使用（单参路径不带主体，等于放弃可见域过滤）。
     *
     * <p>授权异常原样上抛，由引擎映射为 {@link ChainVerdict#SCOPE_DENIED}——
     * 禁在此折叠成 {@code BACKEND_FAIL}（R03-02b 语义闸）。</p>
     */
    @Override
    public ChainPorts.RetrievalSlice retrieve(ChainPorts.RetrieveInput input, AuthContext principal) {
        Objects.requireNonNull(input, "input");
        if (principal == null) {
            throw new AccessDeniedException(AccessDeniedException.Reason.CONTEXT_MISSING);
        }
        RagRetrievalQuery query = new RagRetrievalQuery(
                input.queryText(), input.topK(), null, null, null, null);
        RagRetrievalResult result;
        try {
            result = accessPolicy == null
                    ? retrievalService.retrieve(query)
                    : retrievalService.retrieve(query, principal);
        } catch (AccessDeniedException denied) {
            throw denied;
        } catch (RuntimeException ex) {
            log.error("主链检索调用失败，异常类型: {}", ex.getClass().getSimpleName());
            return ChainPorts.RetrievalSlice.backendFail("RETRIEVAL_THROW");
        }
        if (result == null || result.status() == null) {
            return ChainPorts.RetrievalSlice.backendFail("RETRIEVAL_NULL_RESULT");
        }
        return switch (result.status()) {
            case SUCCESS -> afterAssembly(result, input);
            case EMPTY -> ChainPorts.RetrievalSlice.empty();
            case FAILED -> ChainPorts.RetrievalSlice.backendFail("RETRIEVAL_FAILED");
        };
    }

    /**
     * 组装后定论：组装可能把全部命中剔空（预算／去重／无效），此时按<b>合法空集</b>处理而非命中，
     * 否则会把「有命中但一条都进不了上下文」伪装成可生成状态。
     *
     * <p><b>R2-⑥ 的串接位</b>：组装在位后立即走既有
     * {@code CitationVerificationService.verify(证据)}（来源生命周期与归属核验），
     * 并把上下文里的证据集<b>收敛为已核验有效集</b>后再交给生成阶段——这一步只做
     * 「调用既有核验件 ＋ 用其结论替换证据」，不重述任何核验判据（判据全在核验件内，
     * 由 G-05 尺核对）。有效集为空时不再走 {@link ChainPorts.RetrievalVerdict#EMPTY}
     * （那是「库里没有」），而是 {@link ChainPorts.RetrievalVerdict#ALL_REVOKED}
     * （「库里曾有但已不可引用」），原因码回读既有 {@code RagErrorCode} 字面。</p>
     */
    private ChainPorts.RetrievalSlice afterAssembly(RagRetrievalResult result,
                                                    ChainPorts.RetrieveInput input) {
        List<SimilarityMatchView> matches = result.matches() == null
                ? List.of() : result.matches();
        ContextAssemblyResult context;
        try {
            context = contextAssemblyService.assemble(matches);
        } catch (RuntimeException ex) {
            log.error("主链上下文组装失败，异常类型: {}", ex.getClass().getSimpleName());
            return ChainPorts.RetrievalSlice.backendFail("ASSEMBLY_THROW");
        }
        if (context == null || !context.hasEvidence()) {
            return ChainPorts.RetrievalSlice.empty();
        }
        if (citationVerificationService == null) {
            // 只有开发模式（devModeAllowed=true）能走到这里：核验件缺席已留原因码，不当作已核验。
            log.warn("主链在开发模式下跳过来源核验（devModeAllowed=true）");
            return ChainPorts.RetrievalSlice.hit(result.retrievedCount(), chunkIds(context), context);
        }
        CitationVerificationService.CitationVerification verification;
        try {
            verification = citationVerificationService.verify(context.getEvidence());
        } catch (RuntimeException ex) {
            log.error("主链来源核验调用失败，异常类型: {}", ex.getClass().getSimpleName());
            return ChainPorts.RetrievalSlice.backendFail("CITATION_VERIFY_THROW");
        }
        if (verification == null || verification.validItems() == null) {
            return ChainPorts.RetrievalSlice.backendFail("CITATION_VERIFY_NULL_RESULT");
        }
        List<EvidenceItem> validItems = verification.validItems();
        if (validItems.isEmpty()) {
            return ChainPorts.RetrievalSlice.allRevoked(firstRemovalCode(verification));
        }
        context.setEvidence(validItems);
        return ChainPorts.RetrievalSlice.hit(result.retrievedCount(), chunkIds(context), context);
    }

    /**
     * 剔除原因回读（只取核验件已给出的既有 {@code RagErrorCode} 字面名，禁在本链自造判定）。
     * 顺序取核验件给出的首条剔除记录，与 {@code RagOrchestrator} 的多码并存情形一样
     * 在观测面上只留一条可核对字面，细分靠核验件自身的审计。
     */
    private static String firstRemovalCode(CitationVerificationService.CitationVerification verification) {
        if (verification.removed() == null || verification.removed().isEmpty()) {
            return "CITATION_REVOKED";
        }
        RagErrorCode code = verification.removed().get(0).reasonCode();
        return code == null ? "CITATION_REVOKED" : code.name();
    }

    /** 引用标识留样（只取 chunkId，条数上限由端口层统一控制）。 */
    private static List<String> chunkIds(ContextAssemblyResult context) {
        List<String> out = new ArrayList<>(ChainPorts.REF_PROBE_LIMIT);
        for (EvidenceItem item : context.getEvidence()) {
            if (out.size() >= ChainPorts.REF_PROBE_LIMIT) {
                break;
            }
            out.add(item.getChunkId());
        }
        return out;
    }

    // ───────────────────────── 阶段 4：答案生成 ─────────────────────────

    /**
     * 生成委派既有服务，并把既有 8 值 {@code GenerationStatus} 逐一映射为本链 5 值结论。
     *
     * <p>耗时取既有 {@code GenerationResult.elapsedMs()}（该服务自取 {@code nanoTime} 计时），
     * 本类不再另起一次计时，避免两处时钟给出两个数。
     * 原因码只<b>读回</b>既有 {@code RagErrorCode} 的字面名，本代不新增码位。</p>
     */
    @Override
    public ChainPorts.AnswerSlice generate(ChainPorts.GenerateInput input) {
        Objects.requireNonNull(input, "input");
        GenerationResult result;
        try {
            result = generationService.generate(input.normalizedQuestion(), input.context());
        } catch (RuntimeException ex) {
            log.error("主链生成调用失败，异常类型: {}", ex.getClass().getSimpleName());
            return ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.BACKEND_FAIL,
                    0L, "GENERATION_THROW");
        }
        if (result == null || result.status() == null) {
            return ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.BACKEND_FAIL,
                    0L, "GENERATION_NULL_RESULT");
        }
        GenerationStatus status = result.status();
        if (status == GenerationStatus.SUCCESS) {
            return afterGeneration(result, input);
        }
        String reason = readBackCode(result.errorCode(), status);
        if (status == GenerationStatus.FAILED_TIMEOUT) {
            return ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.TIMED_OUT, result.elapsedMs(), reason);
        }
        if (status == GenerationStatus.NOT_CONFIGURED) {
            return ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.NOT_CONFIGURED,
                    result.elapsedMs(), reason);
        }
        if (status == GenerationStatus.FAILED_ERROR
                && result.errorCode() == RagErrorCode.EMPTY_RESPONSE) {
            return ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.EMPTY_TEXT,
                    result.elapsedMs(), reason);
        }
        // 本链只在有证据时调用生成，故 SKIPPED_NO_EVIDENCE／NOT_ATTEMPTED／CLARIFY／CONFLICT
        // 出现在此即说明既有语义与本链前提不符：按后端故障收敛并在观测面留原名，禁静默当成功
        return ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.BACKEND_FAIL,
                result.elapsedMs(), reason);
    }

    /**
     * 生成后串接权威核验（R2-⑥ 唯一落点）。
     *
     * <p>支路与判定序<b>逐一对齐既有 {@code RagOrchestrator} 的生成后核验段</b>
     * （先 {@code markCited} 再 {@code validate}；{@code fabricatedUrls} 非空优先，
     * 否则落 {@code GENERATION_VALIDATION_FAILED}），本链不另立第三套核验语义、
     * 不重述任何核验判据（判据全在核验件内）。</p>
     *
     * <p>核验不通过时<b>丢弃答案文本</b>（{@link ChainPorts.AnswerSlice#of} 在非
     * {@code GENERATED} 结论上禁止携带文本，属类型不变量），故不可信内容不会进入
     * {@code ChainRun}、不会出现在 HTTP 响应与观测记录里；耗时仍取既有
     * {@code GenerationResult.elapsedMs()}，本方法不再另起计时。</p>
     */
    private ChainPorts.AnswerSlice afterGeneration(GenerationResult result,
                                                  ChainPorts.GenerateInput input) {
        if (responseValidationService == null || citationVerificationService == null) {
            log.warn("主链在开发模式下跳过生成后核验（devModeAllowed=true）");
            return ChainPorts.AnswerSlice.generated(result.content(), result.elapsedMs(),
                    result.unknownCitationDetected());
        }
        List<EvidenceItem> validItems = input.context().getEvidence();
        CitationValidationResult validation;
        try {
            citationVerificationService.markCited(result.content(), validItems);
            validation = responseValidationService.validate(result.content(), validItems);
        } catch (RuntimeException ex) {
            log.error("主链生成后核验调用失败，异常类型: {}", ex.getClass().getSimpleName());
            return ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.BACKEND_FAIL,
                    result.elapsedMs(), "VALIDATION_THROW");
        }
        if (validation == null) {
            return ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.BACKEND_FAIL,
                    result.elapsedMs(), "VALIDATION_NULL_RESULT");
        }
        if (validation.validationPassed()) {
            return ChainPorts.AnswerSlice.generated(result.content(), result.elapsedMs(),
                    result.unknownCitationDetected());
        }
        return validation.fabricatedUrls() != null && !validation.fabricatedUrls().isEmpty()
                ? ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.FABRICATED_URL,
                        result.elapsedMs(), "FABRICATED_URL")
                : ChainPorts.AnswerSlice.of(ChainPorts.AnswerVerdict.VALIDATION_FAILED,
                        result.elapsedMs(), "GENERATION_VALIDATION_FAILED");
    }

    /** 读回既有错误码字面名；无码时以既有状态名兜底（两者均为在册字面，不新增取值）。 */
    private static String readBackCode(RagErrorCode errorCode, GenerationStatus status) {
        if (errorCode != null && errorCode != RagErrorCode.NONE) {
            return errorCode.name();
        }
        return "GENERATION_" + status.name();
    }
}
