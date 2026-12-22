package com.zl.d69.tool.draft;

import com.zl.d69.tool.draft.TicketDraftRecord;
import com.zl.d69.tool.draft.TicketDraftStore;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存镜像层草稿存储（并发语义复刻唯一键，非业务台账）。
 *
 * <p>用 {@code ConcurrentHashMap.putIfAbsent} 的原子性顶替 MySQL 的
 * {@code uk_draft_key}：胜方返回 {@code null}（=新建），败方拿到既有行（=命中）。
 * 这与真库「唯一索引冲突即败方」的裁决在<b>结果</b>上同构，故可承载同一条
 * 「N 路并发后行数恒 1 且 draftId 恒等」断言；但它<b>不能</b>证明索引真实存在，
 * 所以 {@code layerName()} 显式返回 MIRROR，留痕与门禁据此分列（L0：四码不互洗）。</p>
 */
public class InMemoryTicketDraftStore implements TicketDraftStore {

    /** 键 -> 首次写入方登记的投影（putIfAbsent 保证只有一份胜出）。 */
    private final Map<String, TicketDraftRecord> rows = new ConcurrentHashMap<>();

    @Override
    public TicketDraftRecord putIfAbsent(TicketDraftRecord candidate) {
        TicketDraftRecord winner = rows.putIfAbsent(candidate.draftKey(), candidate);
        return winner == null ? candidate : winner.asHit();
    }

    @Override
    public Optional<TicketDraftRecord> findByKey(String draftKey) {
        return Optional.ofNullable(rows.get(draftKey));
    }

    @Override
    public long countAll() {
        return rows.size();
    }

    @Override
    public String layerName() {
        return "MIRROR";
    }
}