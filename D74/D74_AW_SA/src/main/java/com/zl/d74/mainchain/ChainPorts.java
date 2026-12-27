package com.zl.d74.mainchain;

import com.zl.d74.access.AuthContext;
import com.zl.d74.mainchain.ChainIntent;
import com.zl.d74.mainchain.ChainVerdict;
import com.zl.d74.mainchain.ServiceBackedChainPorts;
import com.zl.d74.mainchain.StageOutcome;
import com.zl.d74.rag.context.ContextAssemblyResult;

import java.util.List;
import java.util.Objects;

/**
 * 主链的外部能力端口：<b>四个方法对四个阶段</b>，一一对应，不多不少。
 *
 * <p><b>本接口不是「又一套业务逻辑」</b>：生产装配（{@link ServiceBackedChainPorts}）里
 * 身份取 {@code AccessPolicyService.requireCurrent()}、检索取 {@code RagRetrievalService} ＋
 * {@code ContextAssemblyService}、生成取 {@code GenerationService}、故障码归一取
 * {@code IdempotencyKeyFactory.normalizeFaultCode}，端口层只做三件事——调用既有实现、
 * 把结果映射成本链可判定的封闭取值、把异常收敛为显式状态而不外溢。
 * 沿 D64 {@code WorkflowPorts} 的同一手法：主链因此<b>不需要</b>复制权限判定、
 * 向量检索、Prompt 组装或模型韧性逻辑（任务书「避免再写一套工单／知识逻辑」的执行位）。</p>
 *
 * <p><b>为什么端口数压到 4 个</b>：本代交付物是「固定主流程」，其可验证性来自
 * 「一次运行＝至多四次端口调用、且顺序不可换」。端口与方法若多对少交叉，
 * 顺序断言就退化成「至少调用过」这种弱命题。身份解析刻意<b>并入校验阶段</b>
 * （见 {@link ValidationTicket}）：它在本链上就是「链能否成立」的前提判定之一，
 * 而不是独立的观测节点。</p>
 *
 * <p><b>阶段间数据用类型传递，不用字符串句柄</b>：检索产出 {@link RetrievalSlice} 直接携带
 * 既有 {@link ContextAssemblyResult}，生成入参 {@link GenerateInput} 要求该上下文
 * <b>非空且含证据</b>。于是「无证据不调模型」不再是靠约定或日志证明的行为，
 * 而是类型层面构造不出反例的不变量（本线教训：靠注释维持的不变量会在下一次改动中失守）。
 * 这里刻意不引入 {@code Object} 句柄或按链标识缓存上下文的登记表——
 * 那会把阶段间依赖变成跨请求状态，正是并发串线的入口。</p>
 *
 * <p>各返回均为<b>封闭枚举 ＋ 原因码</b>形式，禁以 {@code null}/异常表达业务态：
 * 「没查到」「不能查」「查不了」是三种不同结论（沿本线「空结果不等于失败」口径）。</p>
 */
public interface ChainPorts {

    // ───────────────────────── 阶段 1：输入校验 ─────────────────────────

    /**
     * 校验结论（三重闸的细分位，缺任一即主链不成立）。
     *
     * <p>{@link #PRINCIPAL_BACKEND_FAIL} 与 {@link #PRINCIPAL_MISSING} 必须分家：
     * 前者是身份源故障（须报警、禁按匿名降级放行），后者是本来就没登录（属预期拒绝）。
     * 混用会让凭据枚举探测与依赖故障在审计面上变成同一件事。</p>
     */
    enum ValidationVerdict {
        /** 三重前提全通过。 */
        OK,
        /** 问题空白或仅空白。 */
        INPUT_BLANK,
        /** 问题超出长度上限。 */
        INPUT_TOO_LONG,
        /** 请求的 topK 越界（既有业务上限 20，见 {@code RagQuestionRequest}）。 */
        TOPK_OUT_OF_RANGE,
        /** 无服务端主体（未认证或上下文缺失）。 */
        PRINCIPAL_MISSING,
        /** 有凭据但不可信（字段缺失、过期、禁用、角色不可识别）。 */
        PRINCIPAL_INVALID,
        /** 身份源不可用（依赖故障，fail-closed，禁降级为匿名检索）。 */
        PRINCIPAL_BACKEND_FAIL,
        /** 必要配置缺失（主链成立所需的装配项不在位）。 */
        CONFIG_MISSING;

        /** 该结论在链上的阶段执行结果。 */
        public StageOutcome outcome() {
            return switch (this) {
                case OK -> StageOutcome.PASSED;
                case PRINCIPAL_BACKEND_FAIL -> StageOutcome.BACKEND_UNAVAILABLE;
                default -> StageOutcome.REJECTED;
            };
        }

        /** 该结论是否直接终止本链；{@link #OK} 返回 {@code false}（表示继续推进）。 */
        public boolean terminates() {
            return this != OK;
        }

        /** 该结论终止链时的业务结论；{@link #OK} 返回 {@code null}。 */
        public ChainVerdict verdict() {
            return switch (this) {
                case OK -> null;
                case INPUT_BLANK, INPUT_TOO_LONG, TOPK_OUT_OF_RANGE -> ChainVerdict.INPUT_REJECTED;
                case PRINCIPAL_MISSING, PRINCIPAL_INVALID, PRINCIPAL_BACKEND_FAIL ->
                        ChainVerdict.PRINCIPAL_UNTRUSTED;
                case CONFIG_MISSING -> ChainVerdict.CONFIG_MISSING;
            };
        }
    }

    /**
     * 校验产出。
     *
     * <p>构造期硬闸：<b>{@code OK} 必带服务端主体，非 {@code OK} 禁带主体</b>——
     * 前者保证「通过」一定有身份依据，后者保证拒绝路径不会留下一个可被下游误用的主体。
     * 这条闸是 D60 R2「缺可信身份不得进入业务面」在本链的类型化表达。</p>
     *
     * @param verdict            校验结论
     * @param principal          服务端主体，仅 {@link ValidationVerdict#OK} 时非空
     * @param normalizedQuestion 归一后问题（非 OK 时可为空串）
     * @param faultCodeNorm      归一后故障码（复用既有 {@code IdempotencyKeyFactory.normalizeFaultCode}
     *                           口径，未知为 {@code NA}；本链不自行实现归一）
     * @param effectiveTopK      生效检索上限（端口决定的实际值，非调用方原值）
     * @param reasonCode         审计原因码，<b>只允许封闭字面形状</b>
     *                           （{@code [A-Z][A-Z0-9_]{0,47}}），禁把上游异常文本、
     *                           身份原值或 Prompt 片段带进本位
     */
    record ValidationTicket(ValidationVerdict verdict,
                            AuthContext principal,
                            String normalizedQuestion,
                            String faultCodeNorm,
                            int effectiveTopK,
                            String reasonCode) {

        public ValidationTicket {
            Objects.requireNonNull(verdict, "verdict");
            if (verdict == ValidationVerdict.OK && principal == null) {
                throw new IllegalArgumentException("OK 结论必须携带服务端主体");
            }
            if (verdict != ValidationVerdict.OK && principal != null) {
                throw new IllegalArgumentException("非 OK 结论禁携带主体（拒绝路径不得留下可用身份）");
            }
            if (effectiveTopK < 0) {
                throw new IllegalArgumentException("effectiveTopK 禁为负: " + effectiveTopK);
            }
            requireCodeShape("reasonCode", reasonCode);
        }

        public static ValidationTicket ok(AuthContext principal, String normalizedQuestion,
                                          String faultCodeNorm, int effectiveTopK) {
            return new ValidationTicket(ValidationVerdict.OK,
                    Objects.requireNonNull(principal, "principal"),
                    normalizedQuestion, faultCodeNorm, effectiveTopK, null);
        }

        public static ValidationTicket reject(ValidationVerdict verdict, String reasonCode) {
            if (verdict == ValidationVerdict.OK) {
                throw new IllegalArgumentException("reject 工厂禁用于 OK");
            }
            return new ValidationTicket(verdict, null, "", "NA", 0, reasonCode);
        }

        /** 是否允许推进到意图分类。 */
        public boolean allowsAdvance() {
            return verdict == ValidationVerdict.OK;
        }
    }

    // ───────────────────────── 阶段 2：意图分类 ─────────────────────────

    /**
     * 模型候选位（本链「可提案」的表达）。
     *
     * <p>字段只有<b>候选</b>语义：{@code suggestedIntent} 经 {@link ChainIntent#fromValue} 收敛，
     * 不可识别即 {@link ChainIntent#UNKNOWN}；{@code suggestedQuery} 只能作检索词候选，
     * 且受 {@link RuleIntentClassifier#adoptQuery} 的长度约束。本 record <b>无</b>身份、
     * 可见域、路由开关字段——候选不可能自我提权（同 D64 {@code AgentProposal} 手法）。</p>
     */
    record IntentCandidate(String suggestedIntent, String suggestedQuery) {

        public static IntentCandidate empty() {
            return new IntentCandidate(null, null);
        }

        /** 收敛到封闭意图集（恒不抛）。 */
        public ChainIntent intentOrUnknown() {
            return ChainIntent.fromValue(suggestedIntent);
        }

        public boolean isEmpty() {
            return (suggestedIntent == null || suggestedIntent.isBlank())
                    && (suggestedQuery == null || suggestedQuery.isBlank());
        }
    }

    /** 分类输入（只含已归一的文本事实位，禁含主体）。 */
    record ClassifyInput(String normalizedQuestion, String deviceModel, String faultCodeNorm,
                         IntentCandidate candidate) {

        public ClassifyInput {
            Objects.requireNonNull(candidate, "candidate");
        }
    }

    /** 分类结论的证据来源（区分「规则判定」与「采信模型候选」，观测面上必须可分）。 */
    enum IntentSource {
        /** 本链确定性规则命中。 */
        RULE,
        /** 规则无命中，采信经收敛后的模型候选（属降级，非默认路径）。 */
        CANDIDATE,
        /** 无任何可用证据（落 {@link ChainIntent#UNKNOWN}）。 */
        NO_EVIDENCE
    }

    /**
     * 分类结论。
     *
     * @param intent     收敛后的封闭意图
     * @param queryText  本链实际采用的检索词（仅 {@link ChainIntent#KNOWLEDGE_QA} 必须给出）
     * @param reasonCode 判定原因（封闭字面形状，供审计与测试断言）
     * @param source     结论来源（规则／候选／无证据）
     */
    record IntentDecision(ChainIntent intent, String queryText, String reasonCode, IntentSource source) {

        public IntentDecision {
            Objects.requireNonNull(intent, "intent");
            Objects.requireNonNull(source, "source");
            requireCodeShape("reasonCode", reasonCode);
            if (intent == ChainIntent.KNOWLEDGE_QA && (queryText == null || queryText.isBlank())) {
                throw new IllegalArgumentException("KNOWLEDGE_QA 必须给出检索词");
            }
            if (intent != ChainIntent.KNOWLEDGE_QA && queryText != null) {
                throw new IllegalArgumentException("非问答意图禁携带检索词: " + intent);
            }
            if (intent == ChainIntent.UNKNOWN && source != IntentSource.NO_EVIDENCE) {
                throw new IllegalArgumentException("UNKNOWN 只能来自无证据判定");
            }
        }

        public static IntentDecision knowledgeQaByRule(String queryText, String reasonCode) {
            return new IntentDecision(ChainIntent.KNOWLEDGE_QA, queryText, reasonCode, IntentSource.RULE);
        }

        public static IntentDecision knowledgeQaByCandidate(String queryText) {
            return new IntentDecision(ChainIntent.KNOWLEDGE_QA, queryText,
                    "CANDIDATE_ADOPTED", IntentSource.CANDIDATE);
        }

        public static IntentDecision handoffWorkflow(String reasonCode) {
            return new IntentDecision(ChainIntent.TICKET_DRAFT, null, reasonCode, IntentSource.RULE);
        }

        public static IntentDecision handoffTool(String reasonCode) {
            return new IntentDecision(ChainIntent.TOOL_LOOKUP, null, reasonCode, IntentSource.RULE);
        }

        public static IntentDecision outOfScope(String reasonCode) {
            return new IntentDecision(ChainIntent.OUT_OF_SCOPE, null, reasonCode, IntentSource.RULE);
        }

        public static IntentDecision clarify(String reasonCode) {
            return new IntentDecision(ChainIntent.UNKNOWN, null, reasonCode, IntentSource.NO_EVIDENCE);
        }

        /** 本结论是否继续进入检索。 */
        public boolean proceeds() {
            return intent.proceedsToRetrieval();
        }

        /** 该结论在链上的阶段执行结果（分流属预期拒绝，候选采信属降级）。 */
        public StageOutcome outcome() {
            return switch (this.intent) {
                case KNOWLEDGE_QA -> source == IntentSource.RULE
                        ? StageOutcome.PASSED : StageOutcome.DEGRADED;
                case TICKET_DRAFT, TOOL_LOOKUP, OUT_OF_SCOPE -> StageOutcome.REJECTED;
                case UNKNOWN -> StageOutcome.DEGRADED;
            };
        }

        /** 非继续分支对应的业务结论；继续时为 {@code null}。 */
        public ChainVerdict verdict() {
            return switch (this.intent) {
                case KNOWLEDGE_QA -> null;
                case TICKET_DRAFT -> ChainVerdict.HANDOFF_WORKFLOW;
                case TOOL_LOOKUP -> ChainVerdict.HANDOFF_TOOL;
                case OUT_OF_SCOPE -> ChainVerdict.OUT_OF_SCOPE;
                case UNKNOWN -> ChainVerdict.NEEDS_CLARIFICATION;
            };
        }
    }

    // ───────────────────────── 阶段 3：RAG 检索 ─────────────────────────

    /** 检索输入（检索词与上限均来自前序产出，端口不得自行放大上限）。 */
    record RetrieveInput(String normalizedQuestion, String queryText, int topK) {

        public RetrieveInput {
            if (topK < 1) {
                throw new IllegalArgumentException("topK 须为正: " + topK);
            }
        }
    }

    /** 检索结论（封闭五态；{@link #DENIED} 与 {@link #BACKEND_FAIL} 分家，前者属安全审计、后者属运维告警）。 */
    enum RetrievalVerdict {
        /** 有命中且上下文可用。 */
        HIT,
        /** 合法空集（空≠失败，据此跳过生成）。 */
        EMPTY,
        /**
         * 来源全部失效（R2-⑥ 新增）：检索确有命中、组装确有证据，但既有
         * {@code CitationVerificationService} 在响应前把<b>全部</b>来源剔除
         * （生命周期删除／归属不符／未生效）。
         *
         * <p>本位与 {@link #EMPTY} 的分家理由与本线一贯口径同源：EMPTY 是「库里没有」，
         * 本位是「库里曾经有、但已不可引用」。把二者合写，运维面就无法分辨
         * 「该补知识库」与「知识库文档被批量删了」这两种完全相反的处置动作。</p>
         */
        ALL_REVOKED,
        /** 权限判定显式拒绝。 */
        DENIED,
        /** 检索面不可用。 */
        BACKEND_FAIL;

        /** 该结论在链上的阶段执行结果。 */
        public StageOutcome outcome() {
            return switch (this) {
                case HIT -> StageOutcome.PASSED;
                case EMPTY -> StageOutcome.EMPTY;
                case ALL_REVOKED -> StageOutcome.UNVERIFIED;
                case DENIED -> StageOutcome.REJECTED;
                case BACKEND_FAIL -> StageOutcome.BACKEND_UNAVAILABLE;
            };
        }

        /** 终止链时的业务结论；{@link #HIT} 返回 {@code null}。 */
        public ChainVerdict verdict() {
            return switch (this) {
                case HIT -> null;
                case EMPTY -> ChainVerdict.NO_EVIDENCE;
                case ALL_REVOKED -> ChainVerdict.EVIDENCE_REVOKED;
                case DENIED -> ChainVerdict.SCOPE_DENIED;
                case BACKEND_FAIL -> ChainVerdict.RETRIEVAL_UNAVAILABLE;
            };
        }

        public boolean proceeds() {
            return this == HIT;
        }
    }

    /**
     * 检索产出。
     *
     * @param verdict    检索结论
     * @param hitCount   命中条数（风险与观测输入）
     * @param refProbe   引用标识留样（≤{@link #REF_PROBE_LIMIT} 条，禁把整轮命中列表抄进观测面）
     * @param context    已组装上下文（仅 {@link RetrievalVerdict#HIT} 非空，且必须含证据）
     * @param reasonCode 封闭字面原因码（禁含上游异常文本）
     */
    record RetrievalSlice(RetrievalVerdict verdict,
                          int hitCount,
                          List<String> refProbe,
                          ContextAssemblyResult context,
                          String reasonCode) {

        public RetrievalSlice {
            Objects.requireNonNull(verdict, "verdict");
            refProbe = List.copyOf(Objects.requireNonNull(refProbe, "refProbe"));
            if (hitCount < 0) {
                throw new IllegalArgumentException("hitCount 禁为负: " + hitCount);
            }
            if (refProbe.size() > REF_PROBE_LIMIT) {
                throw new IllegalArgumentException("留样条数超上限: " + refProbe.size());
            }
            if (verdict == RetrievalVerdict.HIT
                    && (context == null || !context.hasEvidence() || hitCount < 1)) {
                throw new IllegalArgumentException("HIT 必须携带含证据的上下文与正命中数");
            }
            if (verdict != RetrievalVerdict.HIT && context != null) {
                throw new IllegalArgumentException("非 HIT 禁携带上下文: " + verdict);
            }
            if (verdict != RetrievalVerdict.HIT && hitCount != 0) {
                throw new IllegalArgumentException("非 HIT 的命中数须为 0: " + verdict + "=" + hitCount);
            }
            requireCodeShape("reasonCode", reasonCode);
        }

        public static RetrievalSlice hit(int count, List<String> refs, ContextAssemblyResult context) {
            return new RetrievalSlice(RetrievalVerdict.HIT, count, probe(refs), context, null);
        }

        public static RetrievalSlice empty() {
            return new RetrievalSlice(RetrievalVerdict.EMPTY, 0, List.of(), null, "NO_EVIDENCE");
        }

        /**
         * 来源全部失效（R2-⑥）：{@code reasonCode} 必须是既有 {@code RagErrorCode} 的字面名
         * （{@code CITATION_TARGET_DELETED}／{@code CITATION_OWNERSHIP_MISMATCH}／
         * {@code EVIDENCE_NOT_EFFECTIVE}），由端口从核验结果回读，禁自造字面。
         */
        public static RetrievalSlice allRevoked(String reasonCode) {
            return new RetrievalSlice(RetrievalVerdict.ALL_REVOKED, 0, List.of(), null,
                    reasonCode == null ? "CITATION_REVOKED" : reasonCode);
        }

        public static RetrievalSlice denied() {
            return new RetrievalSlice(RetrievalVerdict.DENIED, 0, List.of(), null, "SCOPE_DENIED");
        }

        public static RetrievalSlice backendFail(String reasonCode) {
            return new RetrievalSlice(RetrievalVerdict.BACKEND_FAIL, 0, List.of(), null,
                    reasonCode == null ? "RETRIEVAL_FAILED" : reasonCode);
        }
    }

    // ───────────────────────── 阶段 4：答案生成 ─────────────────────────

    /** 生成结论（与既有 {@code GenerationStatus} 的对应关系见各值注记）。 */
    enum AnswerVerdict {
        /** 已产出答案（既有 {@code SUCCESS}）。 */
        GENERATED,
        /** 调用成功但内容为空（既有 {@code FAILED_ERROR} ＋ {@code EMPTY_RESPONSE}）。 */
        EMPTY_TEXT,
        /** 模型超时（既有 {@code FAILED_TIMEOUT} ＋ {@code GENERATION_TIMEOUT}）。 */
        TIMED_OUT,
        /** 无可用 ChatModel（既有 {@code NOT_CONFIGURED}）。 */
        NOT_CONFIGURED,
        /** 模型面其他故障（既有 {@code FAILED_ERROR} ＋ {@code GENERATION_FAILED}）。 */
        BACKEND_FAIL,
        /**
         * 伪造引用（R2-⑥）：模型有产出，但 {@code ResponseValidationService} 判其
         * {@code fabricatedUrls} 非空——对齐既有 {@code RagOrchestrator} 的受控拦截支。
         */
        FABRICATED_URL,
        /**
         * 核验未通过（R2-⑥）：{@code validationPassed=false} 且无伪造 URL，
         * 对应既有 {@code GENERATION_VALIDATION_FAILED}（断言无据／引用与断言错配）。
         */
        VALIDATION_FAILED;

        /** 该结论在链上的阶段执行结果。 */
        public StageOutcome outcome() {
            return switch (this) {
                case GENERATED -> StageOutcome.PASSED;
                case TIMED_OUT -> StageOutcome.TIMED_OUT;
                case FABRICATED_URL, VALIDATION_FAILED -> StageOutcome.UNVERIFIED;
                case EMPTY_TEXT, NOT_CONFIGURED, BACKEND_FAIL -> StageOutcome.BACKEND_UNAVAILABLE;
            };
        }

        /** 该结论对应的业务结论（一一对应，禁折叠）。 */
        public ChainVerdict verdict() {
            return switch (this) {
                case GENERATED -> ChainVerdict.ANSWERED;
                case TIMED_OUT -> ChainVerdict.ANSWER_TIMEOUT;
                case EMPTY_TEXT -> ChainVerdict.ANSWER_EMPTY;
                case NOT_CONFIGURED -> ChainVerdict.MODEL_UNCONFIGURED;
                case BACKEND_FAIL -> ChainVerdict.ANSWER_UNAVAILABLE;
                case FABRICATED_URL -> ChainVerdict.ANSWER_FABRICATED_URL;
                case VALIDATION_FAILED -> ChainVerdict.ANSWER_UNVERIFIED;
            };
        }

        /**
         * 本结论是否<b>确实调用过模型</b>（安全账的取值源，与
         * {@link ChainVerdict#modelNotCalled()} 必须互逆，由用例逐值钉住）。
         */
        public boolean modelWasCalled() {
            return this != NOT_CONFIGURED;
        }
    }

    /**
     * 生成产出。
     *
     * @param verdict             生成结论
     * @param answerText          答案文本（仅 {@link AnswerVerdict#GENERATED} 非空）
     * @param elapsedMillis       本阶段耗时（端口未给正值时由引擎以注入时钟补算）
     * @param reasonCode          封闭字面原因码（禁含上游异常文本）
     * @param unknownCitationUsed 是否引用了上下文之外的来源标识
     *                            （既有 {@code GenerationResult#unknownCitationDetected} 的读回位）
     */
    record AnswerSlice(AnswerVerdict verdict,
                       String answerText,
                       long elapsedMillis,
                       String reasonCode,
                       boolean unknownCitationUsed) {

        public AnswerSlice {
            Objects.requireNonNull(verdict, "verdict");
            if (verdict == AnswerVerdict.GENERATED && (answerText == null || answerText.isBlank())) {
                throw new IllegalArgumentException("GENERATED 必须携带答案文本");
            }
            if (verdict != AnswerVerdict.GENERATED && answerText != null) {
                throw new IllegalArgumentException("非 GENERATED 禁携带答案文本（失败不得伪装产出）");
            }
            if (elapsedMillis < 0) {
                throw new IllegalArgumentException("elapsedMillis 禁为负: " + elapsedMillis);
            }
            requireCodeShape("reasonCode", reasonCode);
        }

        public static AnswerSlice generated(String text, long elapsedMillis, boolean unknownCitation) {
            return new AnswerSlice(AnswerVerdict.GENERATED, text, elapsedMillis, null, unknownCitation);
        }

        public static AnswerSlice of(AnswerVerdict verdict, long elapsedMillis, String reasonCode) {
            return new AnswerSlice(verdict, null, elapsedMillis, reasonCode, false);
        }
    }

    /**
     * 生成输入。
     *
     * <p>硬闸：主体与上下文均非空，且上下文必须已含证据——
     * 「先检索到东西再生成」由此变成类型约束，而非需要人守的约定。</p>
     */
    record GenerateInput(String normalizedQuestion, ContextAssemblyResult context, AuthContext principal) {

        public GenerateInput {
            Objects.requireNonNull(principal, "principal");
            Objects.requireNonNull(context, "context");
            if (!context.hasEvidence()) {
                throw new IllegalArgumentException("无证据禁进入生成阶段（既有不变量的类型化）");
            }
        }
    }

    // ───────────────────────────── 端口方法 ─────────────────────────────

    /** 校验三重前提（形状／可信身份／必要配置），服务端主体唯一入口。 */
    ValidationTicket validate(ChainRequest request);

    /** 意图分类：候选经收敛后产出封闭结论。 */
    IntentDecision classify(ClassifyInput input);

    /** 取证据；实现须在取数前下推可见域过滤，{@code principal} 缺失即抛（fail-closed）。 */
    RetrievalSlice retrieve(RetrieveInput input, AuthContext principal);

    /** 生成答案；引擎仅在检索 HIT 时调用本方法。 */
    AnswerSlice generate(GenerateInput input);

    // ───────────────────────────── 共用闸 ─────────────────────────────

    /** 观测面上限：引用标识最多留样条数（防把整轮命中列表抄进记录）。 */
    int REF_PROBE_LIMIT = 8;

    /** 原因码字符域闸：只接受封闭字面形状，禁自由文本入观测面。 */
    static void requireCodeShape(String field, String value) {
        if (value == null) {
            return;
        }
        if (!value.matches("[A-Z][A-Z0-9_]{0,47}")) {
            throw new IllegalArgumentException(field + " 必须是封闭字面形状（禁自由文本/身份原值）: " + value);
        }
    }

    /** 引用标识留样（端口实现与引擎共用，避免两处各写一套截断逻辑）。 */
    static List<String> probe(List<String> refs) {
        if (refs == null || refs.isEmpty()) {
            return List.of();
        }
        return refs.size() <= REF_PROBE_LIMIT
                ? List.copyOf(refs)
                : List.copyOf(refs.subList(0, REF_PROBE_LIMIT));
    }
}
