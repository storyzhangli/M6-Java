package com.zl.d68.knowledge;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * D16 最小知识库检索配置（前缀 {@code app.ai.knowledge}）。
 *
 * <p>当前实现为 classpath 语料 + 确定性关键词检索，不依赖向量数据库；
 * 配置项保留检索规模与语料位置的外部化能力，便于后续替换为真实 RAG 实现。</p>
 */
@Data
@ConfigurationProperties(prefix = "app.ai.knowledge")
public class KnowledgeProperties {

    /** 单次请求最多参与引用组装的片段数量，防止上下文无限膨胀。 */
    private int maxSources = 3;

    /** 种子语料的 classpath 位置。 */
    private String corpusLocation = "knowledge/equipment-fault-corpus.json";

    /** 封闭值域（R03-03）：corpus=离线确定性辅助链；rag_vector_store=正式 RAG 权限链。 */
    public static final String SOURCE_CORPUS = "corpus";
    public static final String SOURCE_RAG = "rag_vector_store";

    /**
     * T2 工具数据路（协议冻结键，H1 追加新键）：{@code corpus}（默认，确定性命中可证）
     * 或 {@code rag_vector_store}（委托 RagRetrievalService，权限谓词路）。
     *
     * <p><b>R03-03 整改</b>：未知取值由「按 corpus 处理并 WARN」升级为<b>启动 fail-fast</b>——
     * 静默回落 corpus 会让配置错误伪装成离线链成功（任务书 R03 §6.3 禁自动降级）。
     * 正式验收配置必须显式 {@code D68_TOOL_KB_SOURCE=rag_vector_store} +
     * {@code ACCESS_ENABLED=true}；corpus 仅用于离线/测试配置（文档口径 01 §配置矩阵）。</p>
     */
    private String toolDataSource = SOURCE_CORPUS;

    /** 封闭值域校验（fail-fast，禁未知值静默落 corpus）。 */
    @PostConstruct
    public void validate() {
        if (!SOURCE_CORPUS.equals(toolDataSource) && !SOURCE_RAG.equals(toolDataSource)) {
            throw new IllegalStateException(
                    "app.ai.knowledge.tool-data-source 非法值: " + toolDataSource
                            + "（封闭值域 {corpus, rag_vector_store}；未知值拒绝启动，禁静默降级冒充）");
        }
    }
}
