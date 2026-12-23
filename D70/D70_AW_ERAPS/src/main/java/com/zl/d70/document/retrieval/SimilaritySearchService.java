package com.zl.d70.document.retrieval;

import com.zl.d70.access.AccessPolicyService;
import com.zl.d70.access.AuthContext;
import com.zl.d70.document.embedding.config.EmbeddingProperties;
import com.zl.d70.document.embedding.support.VectorValidator;
import com.zl.d70.document.retrieval.dto.SimilarityMatchView;
import com.zl.d70.document.retrieval.dto.SimilaritySearchRequest;
import com.zl.d70.document.retrieval.dto.SimilaritySearchResultView;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 相似度检索应用服务：打通“用户问题 → Query Embedding → VectorStore 相似度检索 → Top-K 结果”。
 *
 * <p>职责：</p>
 * <ol>
 *   <li>查询校验：空白拒绝、超长拒绝（不静默截断）；</li>
 *   <li>Query Embedding：用与入库<b>同一</b>的 {@link EmbeddingModel} 显式向量化并校验，
 *       处理调用失败、空向量、维度不符，保证查询与入库处于同一 384 向量空间；</li>
 *   <li>统一走 {@link VectorStore#similaritySearch}：元数据/版本过滤通过
 *       {@link FilterExpressionBuilder} 构造 {@link Filter.Expression}，由 PgVectorStore
 *       渲染为 PostgreSQL SQL/JSON Path 谓词并在 WHERE 内真实下推（非内存过滤）；</li>
 *   <li>映射真实分数：similarity 与 distance 分开，不编造、不自行归一化。</li>
 * </ol>
 */
@Slf4j
@Service
public class SimilaritySearchService {

    private final VectorStore vectorStore;

    private final EmbeddingModel embeddingModel;

    private final EmbeddingProperties embeddingProperties;

    private final VectorValidator vectorValidator;

    /**
     * P3 追加（H1 白名单最小改）：权限谓词服务。<b>可选依赖</b>——
     * app.access.enabled=false（缺省）时 Bean 不存在 → getIfAvailable()=null → 过滤链
     * 与本对象引入前逐语句等价（C05 零差异）。
     */
    private final ObjectProvider<AccessPolicyService> accessPolicyProvider;

    public SimilaritySearchService(VectorStore vectorStore,
                                   EmbeddingModel embeddingModel,
                                   EmbeddingProperties embeddingProperties,
                                   VectorValidator vectorValidator,
                                   ObjectProvider<AccessPolicyService> accessPolicyProvider) {
        this.vectorStore = vectorStore;
        this.embeddingModel = embeddingModel;
        this.embeddingProperties = embeddingProperties;
        this.vectorValidator = vectorValidator;
        this.accessPolicyProvider = accessPolicyProvider;
    }

    /**
     * 执行相似度检索（请求线程同步链路：身份经 AuthContextHolder 隐式获取）。
     *
     * @param request 检索请求（已通过 Bean Validation，服务层再做权威归一与 fail-closed 校验）
     * @return 检索结果视图
     */
    public SimilaritySearchResultView search(SimilaritySearchRequest request) {
        return doSearch(request, null);
    }

    /**
     * R03（R03-02）：显式身份重载——<b>虚拟线程/异步链路唯一合法入口</b>。
     *
     * <p>身份闭环：HTTP 过滤器 → AuthContext 不可变快照 → ToolContext 受控键 → 虚拟线程闭包
     * → 本参数。内部<b>零</b> {@code AuthContextHolder} 读取（虚拟线程不继承 inheritable
     * ThreadLocal，JEP 444，隐式获取必 CONTEXT_MISSING）。fail-closed 双闸：
     * ①authContext=null → CONTEXT_MISSING；②显式身份即 enabled 链路，权限服务缺席 →
     * POLICY_BROKEN（绝不退回无权限过滤检索）。谓词仍复用
     * {@link AccessPolicyService#andWithAccess} 单一代数源，Top-K 之前下推。</p>
     */
    public SimilaritySearchResultView search(SimilaritySearchRequest request, AuthContext authContext) {
        if (authContext == null) {
            throw new com.zl.d70.access.AccessDeniedException(
                    com.zl.d70.access.AccessDeniedException.Reason.CONTEXT_MISSING);
        }
        if (accessPolicyProvider.getIfAvailable() == null) {
            // 显式身份=声明处于权限链路内；权限 Bean 缺席属不变式破坏，禁降级为无过滤检索（任务书 R03 §5.3-6）
            throw new com.zl.d70.access.AccessDeniedException(
                    com.zl.d70.access.AccessDeniedException.Reason.POLICY_BROKEN);
        }
        return doSearch(request, authContext);
    }

    private SimilaritySearchResultView doSearch(SimilaritySearchRequest request, AuthContext explicitAuth) {
        long totalStart = System.nanoTime();
        String query = normalizeQuery(request.getQuery());
        int topK = normalizeTopK(request.getTopK());
        double threshold = normalizeThreshold(request.getThreshold());
        boolean filtered = hasFilter(request);

        // 1) 超长校验：长度口径为 UTF-16 code unit（字符），与 Embedding 配置一致，非 Token。
        validateLength(query);

        // 2) 显式 Query Embedding + 校验：与入库同一模型/空间；失败在此 fail-closed。
        long embedStart = System.nanoTime();
        float[] queryVector = embedAndValidate(query);
        long embedNanos = System.nanoTime() - embedStart;

        // 3) 构造检索请求：过滤表达式由框架渲染为 SQL/JSON Path 并在 PG WHERE 内下推。
        SearchRequest.Builder builder = SearchRequest.builder()
                .query(query)
                .topK(topK)
                .similarityThreshold(threshold);
        // P3（H4）：权限谓词在 Top-K 之前与业务过滤 AND 组合下推；
        // 同步路（explicitAuth=null）：enabled 时无服务端上下文 → requireCurrent 抛
        //   AccessDeniedException（H3/H5 fail-closed，本方法无 catch 不外吞）；
        //   disabled 时 policy=null，与原逻辑逐语句一致（C05 零差异）。
        // 显式路（explicitAuth≠null，R03）：谓词身份=入参快照，policy 非空已在前置双闸校验，
        //   零 Holder 依赖——虚拟线程内可用（A1 测试锁）。
        Filter.Expression business = filtered ? buildFilterExpression(request) : null;
        AccessPolicyService policy = accessPolicyProvider.getIfAvailable();
        Filter.Expression effective = explicitAuth != null
                ? policy.andWithAccess(business, explicitAuth)
                : policy == null
                        ? business
                        : policy.andWithAccess(business, policy.requireCurrent());
        if (effective != null) {
            builder.filterExpression(effective);
        }
        long searchStart = System.nanoTime();
        List<Document> documents = vectorStore.similaritySearch(builder.build());
        long searchNanos = System.nanoTime() - searchStart;

        // 4) 映射真实 Document 分数。
        List<SimilarityMatchView> matches = new ArrayList<>(documents.size());
        for (Document document : documents) {
            Map<String, Object> metadata = document.getMetadata();
            Double distance = toDouble(metadata == null ? null : metadata.get("distance"));
            Double similarity = toDouble(document.getScore());
            matches.add(SimilarityMatchView.from(
                    document.getId(), document.getText(), metadata, distance, similarity));
        }

        // 5) 组装结果。
        SimilaritySearchResultView view = new SimilaritySearchResultView();
        view.setQuery(query);
        view.setTopK(topK);
        view.setThreshold(threshold);
        view.setVectorSpaceId(embeddingProperties.vectorSpaceId());
        view.setFiltered(filtered);
        view.setMatches(matches);
        view.setTotal(matches.size());
        // 实验计时：三段拆分（毫秒，3 位小数），仅新增字段，不改变既有契约语义。
        view.setQueryEmbeddingMs(toMillis(embedNanos));
        view.setVectorSearchMs(toMillis(searchNanos));
        view.setRetrievalTotalMs(toMillis(System.nanoTime() - totalStart));

        log.info("相似度检索完成: queryLength={}, topK={}, threshold={}, filtered={}, total={}, queryVectorDim={}",
                query.length(), topK, threshold, filtered, matches.size(), queryVector.length);
        return view;
    }

    /**
     * 把过滤字段构造为框架 {@link Filter.Expression}：多个条件以 AND 连接。
     */
    private Filter.Expression buildFilterExpression(SimilaritySearchRequest request) {
        FilterExpressionBuilder expressionBuilder = new FilterExpressionBuilder();
        List<FilterExpressionBuilder.Op> conditions = new ArrayList<>();
        if (isNotBlank(request.getDocumentId())) {
            conditions.add(expressionBuilder.eq("documentId", request.getDocumentId().trim()));
        }
        if (isNotBlank(request.getTitle())) {
            conditions.add(expressionBuilder.eq("title", request.getTitle().trim()));
        }
        if (request.getVersion() != null) {
            conditions.add(expressionBuilder.eq("version", request.getVersion()));
        }
        if (isNotBlank(request.getStrategy())) {
            conditions.add(expressionBuilder.eq("strategy", request.getStrategy().trim()));
        }

        FilterExpressionBuilder.Op combined = conditions.get(0);
        for (int i = 1; i < conditions.size(); i++) {
            combined = expressionBuilder.and(combined, conditions.get(i));
        }
        return combined.build();
    }

    /**
     * 显式向量化并校验：调用失败、空向量、维度不符均 fail-closed。
     */
    private float[] embedAndValidate(String query) {
        float[] vector;
        try {
            vector = embeddingModel.embed(query);
        } catch (RuntimeException ex) {
            // 不回显上游细节，仅记录异常类型；对外由统一异常处理给出稳定提示。
            log.error("Query Embedding 调用失败，异常类型: {}", ex.getClass().getSimpleName());
            throw new IllegalArgumentException("查询向量化失败，请稍后重试或检查问题内容");
        }
        int expected = embeddingProperties.getDimensions();
        // 复用统一校验：非空、维度一致、无 NaN/Infinity。
        vectorValidator.validate(vector, expected);
        // 额外拦截全零向量（语义上的“空向量”，本地模型对无特征文本会保留零向量）。
        if (isZeroVector(vector)) {
            throw new IllegalArgumentException("查询向量为空向量（全零），无法进行相似度检索");
        }
        return vector;
    }

    private void validateLength(String query) {
        int max = embeddingProperties.getMaxInputLength();
        if (query.length() > max) {
            throw new IllegalArgumentException(
                    "query 长度超过最大输入长度 " + max + "（UTF-16 字符，非 Token），拒绝静默截断");
        }
    }

    private String normalizeQuery(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("query 不能为空");
        }
        return raw.trim();
    }

    private int normalizeTopK(Integer raw) {
        if (raw == null) {
            return SimilaritySearchRequest.DEFAULT_TOP_K;
        }
        if (raw < SimilaritySearchRequest.MIN_TOP_K) {
            return SimilaritySearchRequest.MIN_TOP_K;
        }
        if (raw > SimilaritySearchRequest.MAX_TOP_K) {
            return SimilaritySearchRequest.MAX_TOP_K;
        }
        return raw;
    }

    private double normalizeThreshold(Double raw) {
        if (raw == null) {
            return 0.0d;
        }
        if (raw < 0.0d) {
            return 0.0d;
        }
        if (raw > 1.0d) {
            return 1.0d;
        }
        return raw;
    }

    private boolean hasFilter(SimilaritySearchRequest request) {
        return isNotBlank(request.getDocumentId())
                || request.getVersion() != null
                || isNotBlank(request.getStrategy())
                || isNotBlank(request.getTitle());
    }

    private boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }

    private boolean isZeroVector(float[] vector) {
        for (float v : vector) {
            if (v != 0.0f) {
                return false;
            }
        }
        return true;
    }

    private Double toDouble(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.valueOf(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** nanoTime 差值 → 毫秒（3 位小数），仅用于实验计时字段。 */
    private double toMillis(long nanos) {
        return Math.round(nanos / 1_000.0d) / 1_000.0d;
    }
}
