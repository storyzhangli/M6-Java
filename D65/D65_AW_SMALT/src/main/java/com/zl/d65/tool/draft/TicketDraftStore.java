package com.zl.d65.tool.draft;

import com.zl.d65.tool.draft.TicketDraftRecord;

import java.util.Optional;

/**
 * 工单草稿存储端口（ 幂等终裁面的抽象）。
 *
 * <p>存在两个实现：{@code MybatisTicketDraftStore}（真库 {@code one_ticket_draft} +
 * {@code uk_draft_key} 唯一索引，<b>H28</b> 终裁者）与
 * {@code InMemoryTicketDraftStore}（并发语义镜像层，真库不可达时的同套断言载体）。
 * 两实现必须给出<b>同一</b>「首次创建 / 幂等命中」判定语义，否则镜像层 PASS 会失真——
 * 镜像层的合法用途仅是复现唯一键的并发裁决，不是替代真库存在性证据。</p>
 */
public interface TicketDraftStore {

    /**
     * 幂等落库：键不存在则创建（返回 {@code idempotentHit=false}）；
     * 已存在则返回既有行（{@code idempotentHit=true}，{@code draftId}/{@code createdAt} 原样）。
     *
     * @param candidate 待写草稿（其 draftId 为本次提议值，命中时须被既有值顶替）
     */
    TicketDraftRecord putIfAbsent(TicketDraftRecord candidate);

    /** 按幂等键回读（H28 并发败方回查路径）。 */
    Optional<TicketDraftRecord> findByKey(String draftKey);

    /** 台账总行数（并发测试终态断言：N 路并发后恒为 1）。 */
    long countAll();

    /** 实现层标签（留痕用：区分「真库层」与「镜像层」，禁互洗）。 */
    String layerName();
}