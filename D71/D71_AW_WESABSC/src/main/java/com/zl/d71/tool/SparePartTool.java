package com.zl.d71.tool;

import com.zl.d71.tool.MaintenanceTicketTool;
import com.zl.d71.tool.ToolContextKeys;
import com.zl.d71.tool.meta.ToolDescriptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d71.access.AccessProperties;
import com.zl.d71.access.AuthContext;
import com.zl.d71.access.PermissionScope;
import com.zl.d71.document.mapper.DocumentChunkIndexMapper;
import com.zl.d71.document.mapper.KnowledgeDocumentMapper;
import com.zl.d71.document.po.DocumentChunkIndexPO;
import com.zl.d71.document.po.KnowledgeDocumentPO;
import com.zl.d71.knowledge.KnowledgeChunk;
import com.zl.d71.knowledge.KnowledgeProperties;
import com.zl.d71.knowledge.KnowledgeRetrievalService;
import com.zl.d71.rag.model.RetrievalStatus;
import com.zl.d71.rag.retrieval.RagRetrievalQuery;
import com.zl.d71.rag.retrieval.RagRetrievalResult;
import com.zl.d71.rag.retrieval.RagRetrievalService;
import com.zl.d71.rag.citation.SnippetExtractor;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.zl.d71.tool.ToolOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T4 备件<b>手册摘录</b>检索执行体（P2；catalog 冻结身份=「在手册语料中检索备件相关条目
 * 文本（<b>非库存查询、非价格查询</b>）」）。
 *
 * <p><b>契约锚（H2/H13 双轨互斥）</b>：出参键集=catalog {@code allowedFields} 原 6 项
 * （chunkId/documentId/section/page/excerpt/origin）+ 授权①追加时效三元组
 * （docVersion/docUpdatedAt/excerptStaleness，D12 扩展键，<b>文档侧语义</b>）。
 * {@code stockQuantity/price/availableStatus/stockUnit/stockUpdatedAt} 及别名变体
 * <b>永久禁入</b>（C-6 字面，KP4 全仓零命中扫描对象）；库存面全部由 T5 承接。
 * 「手册未记载」≠「没有货」——EMPTY 只表述为手册未记载（H10 双向禁令，NEG-02）。</p>
 *
 * <p><b>复用（T2 同型，authzRule 逐字「同 T2」）</b>：零 EmbeddingModel/VectorStore 注入，
 * corpus 路 {@link KnowledgeRetrievalService#search(String)}、向量路
 * {@link RagRetrievalService#retrieve(RagRetrievalQuery)}；时效三元组真值取自
 * {@code document_chunk_index}（version/updated_at）与 {@code knowledge_document}
 * （lifecycle_status）——<b>禁取记录写入时刻顶替</b>（C-08），载体缺失=UNKNOWN 禁默认
 * ACTIVE。corpus 路（classpath JSON）无 DB 行对应，三元组如实 UNKNOWN/null（证据分层，
 * 禁伪造时效）。</p>
 *
 * <p><b>三态开关（C-5/KP6）</b>：{@code app.tool.t4.enabled}（环境变量 TOOL_T4_ENABLED，
 * H12 新规键）DISABLED 位序先于身份检查与一切读取——禁用态显式回断，禁降级 EMPTY（NEG-05）。</p>
 */
@Component
public class SparePartTool {

    private static final Logger log = LoggerFactory.getLogger(SparePartTool.class);

    /** 与 T2 同口径的协议冻结位（excerpt 400 UTF-16 / 载荷 6000B / topK 封顶 5）。 */
    static final int EXCERPT_MAX_CHARS = 400;
    static final int RESULT_BYTES_CAP = 6000;
    static final int TOP_K_CAP = 5;

    /** catalog outputInvariant 逐字：origin=MANUAL_EXCERPT（H7 反冒充位，非库存语义）。 */
    static final String ORIGIN_MANUAL_EXCERPT = "MANUAL_EXCERPT";

    /** 时效三态（D12）：载体缺失/不可判=UNKNOWN，禁默认 ACTIVE。 */
    static final String STALENESS_ACTIVE = "ACTIVE";
    static final String STALENESS_DEPRECATED = "DEPRECATED";
    static final String STALENESS_UNKNOWN = "UNKNOWN";

    /** D45 T2 Schema documentId.enum 同源封闭（T4 检索域=同一手册族，越 enum 数据不入出参）。 */
    static final Set<String> DOCUMENT_ID_ENUM = Set.of(
            "DOC-CNC-COOLING-001", "DOC-SERVO-TROUBLE-002", "DOC-WORKORDER-SPEC-003");

    static final String SOURCE_CORPUS = "corpus";
    static final String SOURCE_RAG = "rag_vector_store";

    /** T4 入参（与 D45 Schema properties 同名同型，required=partKeyword）。 */
    public record SparePartArgs(String partKeyword, String deviceModel, String faultCode) {
    }

    /** 执行体业务结果（T2 同型：dataSource=实际命中路）。 */
    public record SearchOutcome(ToolOutcome outcome, String errorCode, String payloadJson,
                                Integer resultCount, Integer resultBytes, boolean contextFailure,
                                String dataSource) {
    }

    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final RagRetrievalService ragRetrievalService;
    private final KnowledgeProperties properties;
    private final AccessProperties accessProperties;
    private final DocumentChunkIndexMapper chunkIndexMapper;
    private final KnowledgeDocumentMapper knowledgeDocumentMapper;
    private final boolean toolEnabled;
    private final ObjectMapper mapper = new ObjectMapper();

    public SparePartTool(KnowledgeRetrievalService knowledgeRetrievalService,
                         RagRetrievalService ragRetrievalService,
                         KnowledgeProperties properties,
                         AccessProperties accessProperties,
                         DocumentChunkIndexMapper chunkIndexMapper,
                         KnowledgeDocumentMapper knowledgeDocumentMapper,
                         @Value("${" + ToolDescriptor.T4_ENABLED_KEY + ":false}") boolean toolEnabled) {
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.ragRetrievalService = ragRetrievalService;
        this.properties = properties;
        this.accessProperties = accessProperties;
        this.chunkIndexMapper = chunkIndexMapper;
        this.knowledgeDocumentMapper = knowledgeDocumentMapper;
        this.toolEnabled = toolEnabled;
    }

    /**
     * 开关只读位（三态探测/测试用；true/false 语义=执行体启用与否，与装配面存在性正交）。
     *
     * <p>裁决 W-6 补入，与 {@link MaintenanceTicketTool#isToolEnabled()} 同型：路由层的
     * 执行面支持位此前只能对 T3 如实回读，T4 无公开读点，等于逼调用方去猜禁用态。
     * 本方法<b>只读不改</b>语义，禁用判定仍在 {@link #search} 的开关位，不新增分支。</p>
     */
    public boolean isToolEnabled() {
        return toolEnabled;
    }

    /**
     * 业务执行入口（ToolRegistry 装配面与 ToolExecutionService 边界层委托同一方法，C12）。
     */
    public SearchOutcome search(SparePartArgs args, ToolContext toolContext) {
        Map<String, Object> ctx = toolContext == null ? Map.of() : toolContext.getContext();

        // ① D6/C-5 开关：DISABLED 先于身份检查与一切读取（禁静默空、禁先读后拒）
        if (!toolEnabled) {
            String payload = "{\"error\":\"TOOL_DISABLED\",\"outcome\":\"DISABLED\","
                    + "\"message\":\"query_spare_part 执行体处于默认禁用态（app.tool.t4.enabled=false，"
                    + "C-5）；启用须用户授权\"}";
            return new SearchOutcome(ToolOutcome.DISABLED, null, payload, null,
                    payload.getBytes(StandardCharsets.UTF_8).length, false, null);
        }

        // ② 判型 fail-closed（H3，T2 同型）：受控键缺失/型不符=DENIED，禁降级匿名放行
        Object rawAuth = ctx.get(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT);
        Object rawScope = ctx.get(ToolContextKeys.TOOL_CTX_PERMISSION_SCOPE);
        boolean enabled = accessProperties.isEnabled();
        if (enabled && (!(rawAuth instanceof AuthContext) || !(rawScope instanceof PermissionScope))) {
            return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                    "缺少或非法的服务端授权上下文（fail-closed）", null, true);
        }
        AuthContext auth = rawAuth instanceof AuthContext a ? a : null;

        String route = SOURCE_RAG.equals(properties.getToolDataSource()) ? SOURCE_RAG : SOURCE_CORPUS;
        try {
            return SOURCE_RAG.equals(route) ? viaRag(args, route, auth) : viaCorpus(args, route);
        } catch (com.zl.d71.access.AccessDeniedException denied) {
            // 授权拒绝= DENIED 4030，绝不折叠 5000/EMPTY（T2 R03-02b 同律）
            log.warn("备件摘录检索授权拒绝 reason={}", denied.reason());
            return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                    "缺少或非法的服务端授权上下文（fail-closed）", null, true);
        } catch (Exception ex) {
            // NEG-06：后端异常=BACKEND_FAIL 5000 族，禁转 EMPTY/NOT_FOUND（笔记 §三）
            log.warn("备件摘录检索执行异常 route={} :: {}", route, ex.getClass().getSimpleName());
            return failure(ToolOutcome.BACKEND_FAIL, "5000", "手册检索服务暂不可用", null, false);
        }
    }

    /** corpus 路：检索词=partKeyword(+faultCode 拼接，Schema description 检索词非等值过滤同 T2)。 */
    private SearchOutcome viaCorpus(SparePartArgs args, String route) {
        String term = args.faultCode() == null || args.faultCode().isBlank()
                ? args.partKeyword()
                : args.partKeyword() + " " + args.faultCode();
        List<KnowledgeChunk> hits = knowledgeRetrievalService.search(term);
        List<Map<String, Object>> rows = new ArrayList<>();
        int cap = capTopK(null);
        for (KnowledgeChunk c : hits) {
            if (!DOCUMENT_ID_ENUM.contains(c.documentId())) {
                continue; // enum 封闭（T2 同源纪律）
            }
            if (!deviceModelMatches(args.deviceModel(), c)) {
                continue; // deviceModel 文本谓词（下注）
            }
            rows.add(row(c.chunkId(), c.documentId(), c.section(), c.page(),
                    SnippetExtractor.extract(c.excerpt(), EXCERPT_MAX_CHARS),
                    // corpus classpath 路无 DB 行：时效如实缺省（证据分层，禁伪造 ACTIVE/写入时刻）
                    null, null, STALENESS_UNKNOWN));
            if (rows.size() >= cap) {
                break;
            }
        }
        return succeed(rows, route);
    }

    /** 向量路：委托 RagRetrievalService（chunk 谓词在其内部 Top-K 前下推，authzRule「同 T2」）。 */
    private SearchOutcome viaRag(SparePartArgs args, String route, AuthContext auth) {
        RagRetrievalQuery query = new RagRetrievalQuery(
                args.partKeyword(), capTopK(null), null, null, null, null);
        RagRetrievalResult result = auth != null
                ? ragRetrievalService.retrieve(query, auth)
                : ragRetrievalService.retrieve(query);
        if (result.status() == RetrievalStatus.FAILED) {
            return failure(ToolOutcome.BACKEND_FAIL, "5000", "手册检索服务暂不可用", route, false);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (com.zl.d71.document.retrieval.dto.SimilarityMatchView v : result.matches()) {
            if (v.getDocumentId() != null && !DOCUMENT_ID_ENUM.contains(v.getDocumentId())) {
                continue;
            }
            Object section = v.getMetadata() == null ? null : v.getMetadata().get("section");
            rows.add(row(v.getChunkId(), v.getDocumentId(),
                    section instanceof String s ? s : null, v.getPage(),
                    SnippetExtractor.extract(v.getContent(), EXCERPT_MAX_CHARS),
                    null, null, null)); // 时效三元组下方统一回填（DB 真值）
        }
        fillStalenessFromDb(rows); // C-08：仅本路有 DB 行可回填；禁顶替
        rows.removeIf(r -> args.deviceModel() != null && !args.deviceModel().isBlank()
                && !containsIgnoreCase(String.valueOf(r.get("excerpt"))
                        + String.valueOf(r.get("section")), args.deviceModel()));
        return succeed(rows, route);
    }

    /**
     * 时效三元组 DB 真值回填（C-08）：document_chunk_index.version/updated_at（取 MAX(version)
     * 现行 chunk 行）+ knowledge_document.lifecycle_status。查得失败/无行=UNKNOWN/null 如实，
     * <b>禁取记录写入时刻顶替、禁默认 ACTIVE</b>；回填链自身异常向上抛（NEG-06 fail-closed）。
     */
    private void fillStalenessFromDb(List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return;
        }
        for (Map<String, Object> r : rows) {
            String chunkId = (String) r.get("chunkId");
            String documentId = (String) r.get("documentId");
            if (chunkId == null || documentId == null) {
                r.put("excerptStaleness", STALENESS_UNKNOWN);
                continue;
            }
            DocumentChunkIndexPO ci = chunkIndexMapper.selectOne(
                    new QueryWrapper<DocumentChunkIndexPO>()
                            .eq("document_id", documentId).eq("chunk_id", chunkId)
                            .orderByDesc("version").last("LIMIT 1"));
            if (ci == null) {
                r.put("docVersion", null);
                r.put("docUpdatedAt", null);
                r.put("excerptStaleness", STALENESS_UNKNOWN);
                continue;
            }
            r.put("docVersion", ci.getVersion());
            r.put("docUpdatedAt", ci.getUpdatedAt() == null ? null
                    : ci.getUpdatedAt().atZone(ZoneId.systemDefault())
                            .toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            KnowledgeDocumentPO doc = knowledgeDocumentMapper.selectOne(
                    new QueryWrapper<KnowledgeDocumentPO>()
                            .eq("document_id", documentId).eq("version", ci.getVersion())
                            .last("LIMIT 1"));
            String lifecycle = doc == null ? null : doc.getLifecycleStatus();
            r.put("excerptStaleness", STALENESS_ACTIVE.equalsIgnoreCase(lifecycle)
                    ? STALENESS_ACTIVE
                    : STALENESS_DEPRECATED.equalsIgnoreCase(lifecycle)
                            ? STALENESS_DEPRECATED : STALENESS_UNKNOWN);
        }
    }

    /**
     * deviceModel 文本谓词（裁决登记：KnowledgeChunk 无 deviceModel 结构位，
     * 候选态按 excerpt/title <b>大小写不敏感包含</b>过滤——与 D48 F-06 教训同源防静默吞；
     * 台账化后可升级为结构化谓词）。不谓词化=传空跳过。
     */
    private boolean deviceModelMatches(String deviceModel, KnowledgeChunk c) {
        if (deviceModel == null || deviceModel.isBlank()) {
            return true;
        }
        return containsIgnoreCase(c.excerpt(), deviceModel)
                || containsIgnoreCase(c.title(), deviceModel);
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        return haystack != null && needle != null
                && haystack.toLowerCase(java.util.Locale.ROOT)
                        .contains(needle.toLowerCase(java.util.Locale.ROOT));
    }

    private SearchOutcome succeed(List<Map<String, Object>> rows, String route) {
        boolean truncated = false;
        List<Map<String, Object>> kept = new ArrayList<>(rows);
        String payload = envelope(kept, false, route);
        while (!kept.isEmpty() && payload.getBytes(StandardCharsets.UTF_8).length > RESULT_BYTES_CAP) {
            kept.remove(kept.size() - 1); // 相关性序保头裁尾，truncated 显式声明
            truncated = true;
            payload = envelope(kept, truncated, route);
        }
        if (kept.isEmpty()) {
            // EMPTY=「手册未记载」（H10：禁表述无货/缺货/库存为 0，NEG-02；空结果≠失败）
            String empty = envelope(List.of(), false, route);
            return new SearchOutcome(ToolOutcome.EMPTY, null, empty, 0,
                    empty.getBytes(StandardCharsets.UTF_8).length, false, route);
        }
        return new SearchOutcome(ToolOutcome.SUCCESS, null, payload, kept.size(),
                payload.getBytes(StandardCharsets.UTF_8).length, false, route);
    }

    /**
     * 九字段行（键序=catalog allowedFields 原 6 项 + D12 追加 3 项；Jackson 序列化转义，
     * R03-FIX3 纪律同 T2——禁手写 JSON 拼接）。
     */
    private Map<String, Object> row(String chunkId, String documentId, String section,
                                    Integer page, String excerpt,
                                    Integer docVersion, String docUpdatedAt, String excerptStaleness) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chunkId", chunkId);
        m.put("documentId", documentId);
        m.put("section", section);
        m.put("page", page);
        m.put("excerpt", excerpt);
        m.put("origin", ORIGIN_MANUAL_EXCERPT);
        m.put("docVersion", docVersion);
        m.put("docUpdatedAt", docUpdatedAt);
        m.put("excerptStaleness", excerptStaleness);
        return m;
    }

    private String envelope(List<Map<String, Object>> results, boolean truncated, String route) {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("origin", ORIGIN_MANUAL_EXCERPT);
        env.put("results", results);
        env.put("resultCount", results.size());
        env.put("truncated", truncated);
        env.put("dataSource", route);
        env.put("note", "仅手册摘录；「手册未记载」不构成任何备件供给、数量或价格判断（C-6/H10）");
        try {
            return mapper.writeValueAsString(env);
        } catch (Exception e) {
            throw new IllegalStateException("payload serialization failure", e);
        }
    }

    private int capTopK(Integer topK) {
        // T4 Schema 无 topK 入参（原 1017B 冻结 properties 三件），服务端恒用封顶值（LLM06）
        if (topK == null || topK <= 0) {
            return TOP_K_CAP;
        }
        return Math.min(topK, TOP_K_CAP);
    }

    private SearchOutcome failure(ToolOutcome outcome, String code, String message,
                                  String route, boolean contextFailure) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", outcome.name());
        m.put("code", code);
        m.put("message", message);
        String payload;
        try {
            payload = mapper.writeValueAsString(m);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return new SearchOutcome(outcome, code, payload, null,
                payload.getBytes(StandardCharsets.UTF_8).length, contextFailure, route);
    }
}
