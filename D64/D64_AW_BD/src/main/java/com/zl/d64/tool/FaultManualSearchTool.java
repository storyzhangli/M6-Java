package com.zl.d64.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d64.access.AccessProperties;
import com.zl.d64.access.AuthContext;
import com.zl.d64.access.PermissionScope;
import com.zl.d64.document.retrieval.dto.SimilarityMatchView;
import com.zl.d64.knowledge.KnowledgeChunk;
import com.zl.d64.knowledge.KnowledgeProperties;
import com.zl.d64.knowledge.KnowledgeRetrievalService;
import com.zl.d64.rag.model.RetrievalStatus;
import com.zl.d64.rag.retrieval.RagRetrievalQuery;
import com.zl.d64.rag.retrieval.RagRetrievalResult;
import com.zl.d64.rag.retrieval.RagRetrievalService;
import com.zl.d64.rag.citation.SnippetExtractor;
import com.zl.d64.tool.ToolContextKeys;
import com.zl.d64.tool.ToolOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T2 只读故障知识检索<b>执行体</b>（R01；H2 第一红线：Tool 是入口，不是第二套 RAG）。
 *
 * <p><b>复用</b>：本类<b>零</b> EmbeddingModel/VectorStore/SearchRequest/Reranker 注入与引用
 * （C03 结构断言对象），只委托仓内既有检索服务——corpus 路
 * {@link KnowledgeRetrievalService#search(String)}、向量路
 * {@link RagRetrievalService#retrieve(RagRetrievalQuery)}（其内部复用
 * {@code SimilaritySearchService}，权限谓词 Top-K 前下推）。同一 query 两入口命中序对一致
 * 由 C12 行为锁证明。</p>
 *
 * <p><b>出参</b>：严格 D45 catalog {@code allowedFields} 六字段
 * （chunkId/documentId/section/page/excerpt/similarity，H4 禁增删）；excerpt 经
 * {@link SnippetExtractor#extract} 封顶 400 UTF-16 字符（协议冻结），载荷经 Jackson 序列化
 * （R03-FIX3 教训：不再手写 JSON 拼接，转义债务归零）。信封位 resultCount/truncated/dataSource
 * 属响应壳（CC-3 登记），白名单只约束 chunk 内字段。</p>
 *
 * <p><b>身份与权限（H3）</b>：服务端唯一决策边界——ctx 受控键判型 fail-closed（enabled 态
 * 缺 AuthContext/PermissionScope = DENIED，禁降级匿名）；corpus chunk 实测无 tenant/dept/device
 * 字段（D6），本路只能证<b>工具级门禁</b>，片段级过滤仅在向量谓词路结构成立，证据分层禁互相
 * 顶替（熔断 5）。</p>
 *
 * <p><b>空/失败语义（D7/Y3）</b>：无匹配=EMPTY(200, errorCode=null, resultCount=0)；后端不可达=
 * BACKEND_FAIL(5000) <b>禁降级全表</b>；0 行向量表导致的 EMPTY 属数据面事实，非权限生效证据。</p>
 */
@Component
public class FaultManualSearchTool {

    private static final Logger log = LoggerFactory.getLogger(FaultManualSearchTool.class);

    /** 协议冻结：excerpt 单条字符上限（UTF-16，SnippetExtractor 同口径）。 */
    static final int EXCERPT_MAX_CHARS = 400;

    /** 协议冻结：出参载荷 UTF-8 字节封顶（超限尾部裁剪并置信封 truncated=true）。 */
    static final int RESULT_BYTES_CAP = 6000;

    /** Schema topK.maximum=5 的服务端封顶（LLM06，模型输入不可越过）。 */
    static final int TOP_K_CAP = 5;

    /** D45 T2 Schema documentId.enum 三值（执行体内二次核对，禁旁路；C06 测试锁与 Schema 一致）。 */
    static final Set<String> DOCUMENT_ID_ENUM = Set.of(
            "DOC-CNC-COOLING-001", "DOC-SERVO-TROUBLE-002", "DOC-WORKORDER-SPEC-003");

    /** 审计 dataSource 封闭值（catalog auditEvent：corpus|rag_vector_store）。 */
    static final String SOURCE_CORPUS = "corpus";
    static final String SOURCE_RAG = "rag_vector_store";

    /** T2 入参（与 Schema properties 同名同型；Jackson record 反序列化）。 */
    public record FaultManualArgs(String query, Integer topK, String documentId, String faultCode) {
    }

    /**
     * 执行体业务结果。dataSource 恒为<b>实际命中路</b>（D8/H7：审计串值缺陷的结构化防回退；
     * DENIED/失败终态为 null，由边界回落注册值）。
     */
    public record SearchOutcome(ToolOutcome outcome, String errorCode, String payloadJson,
                                Integer resultCount, Integer resultBytes, boolean contextFailure,
                                String dataSource) {
    }

    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final RagRetrievalService ragRetrievalService;
    private final KnowledgeProperties properties;
    private final AccessProperties accessProperties;
    private final ObjectMapper mapper = new ObjectMapper();

    public FaultManualSearchTool(KnowledgeRetrievalService knowledgeRetrievalService,
                                 RagRetrievalService ragRetrievalService,
                                 KnowledgeProperties properties,
                                 AccessProperties accessProperties) {
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.ragRetrievalService = ragRetrievalService;
        this.properties = properties;
        this.accessProperties = accessProperties;
        // R03-03：权限体系开启但数据路仍为 corpus=「正式 RAG 权限链未启用」的配置组合——
        // 不静默：WARN 留痕（corpus 无片段级权限维度，只能证工具级门禁，两路证据不可互替）
        if (accessProperties.isEnabled()
                && !KnowledgeProperties.SOURCE_RAG.equals(properties.getToolDataSource())) {
            log.warn("ACCESS_ENABLED=true 但 tool-data-source={} —— T2 正式 RAG 权限检索链未启用，"
                    + "当前为离线辅助链（验收需显式D64_TOOL_KB_SOURCE=rag_vector_store）",
                    properties.getToolDataSource());
        }
    }

    /**
     * 业务执行入口（ToolRegistry 装配面与 ToolExecutionService 边界层委托<b>同一方法</b>，C12）。
     */
    public SearchOutcome search(FaultManualArgs args, ToolContext toolContext) {
        Map<String, Object> ctx = toolContext == null ? Map.of() : toolContext.getContext();

        // H3 判型 fail-closed（与 T1 同型）：enabled 态受控键缺失/非法=DENIED，禁静默降级
        Object rawAuth = ctx.get(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT);
        Object rawScope = ctx.get(ToolContextKeys.TOOL_CTX_PERMISSION_SCOPE);
        boolean enabled = accessProperties.isEnabled();
        if (enabled && (!(rawAuth instanceof AuthContext) || !(rawScope instanceof PermissionScope))) {
            return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                    "缺少或非法的服务端授权上下文（fail-closed）", null, true);
        }
        // R03（R03-02）：可信身份快照从受控键取出后<b>显式</b>下传检索链——虚拟线程内
        // 禁止任何 AuthContextHolder 隐式读取（JEP 444）；disabled 开发态 auth=null 走上游旧重载
        AuthContext auth = rawAuth instanceof AuthContext a ? a : null;

        String route = SOURCE_RAG.equals(properties.getToolDataSource()) ? SOURCE_RAG : SOURCE_CORPUS;
        try {
            return SOURCE_RAG.equals(route) ? viaRag(args, route, auth) : viaCorpus(args, route);
        } catch (com.zl.d64.access.AccessDeniedException denied) {
            // R03-02b（任务书 R03 §8）：授权拒绝= DENIED 4030 语义，
            // 绝不折叠进下方 BACKEND_FAIL 5000（伪装后端故障=掩盖授权失败），也禁降级 EMPTY
            log.warn("知识检索授权拒绝 reason={}", denied.reason());
            return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                    "缺少或非法的服务端授权上下文（fail-closed）", null, true);
        } catch (Exception ex) {
            // Y3：后端异常=BACKEND_FAIL 5000 族，禁降级全表/禁冒充 EMPTY（熔断 2/6）
            log.warn("知识检索执行异常 route={} :: {}", route, ex.getClass().getSimpleName());
            return failure(ToolOutcome.BACKEND_FAIL, "5000", "知识检索服务暂不可用", null, false);
        }
    }

    /** corpus 路：委托既有确定性检索（无 Embedding/无向量库），documentId 白名单二次过滤。 */
    private SearchOutcome viaCorpus(FaultManualArgs args, String route) {
        String term = args.faultCode() == null || args.faultCode().isBlank()
                ? args.query()
                : args.query() + " " + args.faultCode(); // Schema description：faultCode 为检索词非等值过滤
        List<KnowledgeChunk> hits = knowledgeRetrievalService.search(term);
        List<Map<String, Object>> rows = new ArrayList<>();
        int cap = capTopK(args.topK());
        for (KnowledgeChunk c : hits) {
            if (args.documentId() != null && !args.documentId().equals(c.documentId())) {
                continue; // documentId 定向（enum 已由 Schema 前置，此处禁旁路二次核对）
            }
            if (!DOCUMENT_ID_ENUM.contains(c.documentId())) {
                continue; // 越 enum 数据一律不入出参（H4 封闭）
            }
            rows.add(row(c.chunkId(), c.documentId(), c.section(), c.page(),
                    SnippetExtractor.extract(c.excerpt(), EXCERPT_MAX_CHARS), null));
            if (rows.size() >= cap) {
                break;
            }
        }
        return succeed(rows, route);
    }

    /**
     * 向量路：委托 RagRetrievalService（谓词在其内部 Top-K 前下推；FAILED 不降级）。
     *
     * <p>R03：auth 非空（enabled 生产/验收链，含虚拟线程）走<b>显式身份重载</b>；
     * auth=null 仅可能出现在 disabled 开发态——无服务端身份可传，退旧重载保持 H1 零差异。
     * 链内授权拒绝（CONTEXT_MISSING/POLICY_BROKEN）由 search() 的 AccessDeniedException
     * 分支映射 DENIED，不落 BACKEND_FAIL。</p>
     */
    private SearchOutcome viaRag(FaultManualArgs args, String route, AuthContext auth) {
        RagRetrievalQuery query = new RagRetrievalQuery(
                args.query(), capTopK(args.topK()), args.documentId(), null, null, null);
        RagRetrievalResult result = auth != null
                ? ragRetrievalService.retrieve(query, auth)
                : ragRetrievalService.retrieve(query);
        if (result.status() == RetrievalStatus.FAILED) {
            return failure(ToolOutcome.BACKEND_FAIL, "5000", "知识检索服务暂不可用", route, false);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (SimilarityMatchView v : result.matches()) {
            if (v.getDocumentId() != null && !DOCUMENT_ID_ENUM.contains(v.getDocumentId())) {
                continue; // 同 enum 封闭纪律
            }
            Object section = v.getMetadata() == null ? null : v.getMetadata().get("section");
            rows.add(row(v.getChunkId(), v.getDocumentId(),
                    section instanceof String s ? s : null, v.getPage(),
                    SnippetExtractor.extract(v.getContent(), EXCERPT_MAX_CHARS),
                    v.getSimilarity())); // similarity=真实分数，框架未提供时 null 如实（禁编造）
        }
        return succeed(rows, route);
    }

    private SearchOutcome succeed(List<Map<String, Object>> rows, String route) {
        boolean truncated = false;
        List<Map<String, Object>> kept = new ArrayList<>(rows);
        String payload = envelope(kept, false, route);
        while (kept.size() > 0 && payload.getBytes(StandardCharsets.UTF_8).length > RESULT_BYTES_CAP) {
            kept.remove(kept.size() - 1); // 尾部裁剪（命中序=相关性序，保留头部）
            truncated = true;
            payload = envelope(kept, truncated, route);
        }
        int count = kept.size();
        if (count == 0) {
            // EMPTY：空结果≠失败（D7）；errorCode=null、resultCount=0；0 行向量表属数据面归因
            String empty = envelope(List.of(), false, route);
            return new SearchOutcome(ToolOutcome.EMPTY, null, empty, 0,
                    empty.getBytes(StandardCharsets.UTF_8).length, false, route);
        }
        return new SearchOutcome(ToolOutcome.SUCCESS, null, payload, count,
                payload.getBytes(StandardCharsets.UTF_8).length, false, route);
    }

    /** 六字段行（键序=catalog allowedFields 声明序；值 null 如实保留，缺字段纪律）。 */
    private Map<String, Object> row(String chunkId, String documentId, String section,
                                    Integer page, String excerpt, Double similarity) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chunkId", chunkId);
        m.put("documentId", documentId);
        m.put("section", section);
        m.put("page", page);
        m.put("excerpt", excerpt);
        m.put("similarity", similarity);
        return m;
    }

    private String envelope(List<Map<String, Object>> results, boolean truncated, String route) {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("results", results);
        env.put("resultCount", results.size());
        env.put("truncated", truncated);
        env.put("dataSource", route);
        try {
            return mapper.writeValueAsString(env);
        } catch (Exception e) {
            // Jackson 序列化对 Map/List/String/Integer/Double 组合不可能失败；兜底仍走 fail-closed 语义
            throw new IllegalStateException("payload serialization failure", e);
        }
    }

    private int capTopK(Integer topK) {
        if (topK == null || topK <= 0) {
            return TOP_K_CAP;
        }
        return Math.min(topK, TOP_K_CAP);
    }

    private SearchOutcome failure(ToolOutcome outcome, String code, String message,
                                  String route, boolean contextFailure) {
        String payload = "{\"error\":\"" + outcome.name() + "\",\"code\":\"" + code
                + "\",\"message\":\"" + message + "\"}";
        return new SearchOutcome(outcome, code, payload, null,
                payload.getBytes(StandardCharsets.UTF_8).length, contextFailure, route);
    }
}
