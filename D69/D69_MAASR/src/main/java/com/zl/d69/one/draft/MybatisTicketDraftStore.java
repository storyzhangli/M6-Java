package com.zl.d69.one.draft;

import com.zl.d69.one.draft.mapper.OneTicketDraftMapper;
import com.zl.d69.one.draft.po.OneTicketDraftPO;
import com.zl.d69.tool.draft.IdempotencyKeyFactory;
import com.zl.d69.tool.draft.TicketDraftRecord;
import com.zl.d69.tool.draft.TicketDraftStatus;
import com.zl.d69.tool.draft.TicketDraftStore;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

/**
 * 真库草稿存储（{@code one_ticket_draft} + {@code uk_draft_key}；<b>H28</b> 并发终裁者）。
 *
 * <p>写入策略是「<b>直接 INSERT，唯一索引裁决，冲突即回查</b>」而非
 * {@code ON DUPLICATE KEY UPDATE}：草稿语义要求命中时<b>既有行一字不改</b>
 * （{@code created_at} 与 {@code draft_id} 必须属于首写方），而 upsert 的
 * 「重复事件覆盖状态字段」范式（{@code DocumentSyncMapper#upsertOnNaturalKey} 先例）
 * 会把 {@code updated_at} 乃至内容覆盖掉。此处正确性优先于照抄范式，差异已在
 * ADR 与 DDL 注释点名。</p>
 */
@Repository
public class MybatisTicketDraftStore implements TicketDraftStore {

    private final OneTicketDraftMapper mapper;

    public MybatisTicketDraftStore(OneTicketDraftMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public TicketDraftRecord putIfAbsent(TicketDraftRecord candidate) {
        OneTicketDraftPO po = toPO(candidate);
        po.setCreatedAt(LocalDateTime.now());
        po.setUpdatedAt(po.getCreatedAt());
        try {
            mapper.insert(po);
            return candidate;
        } catch (DuplicateKeyException concurrentCreate) {
            // H28：唯一约束为终裁。败方不报错、不改行，回查胜出行按命中返回。
            OneTicketDraftPO winner = mapper.selectByKey(candidate.draftKey());
            if (winner == null) {
                // 回查为空=冲突并非来自 uk_draft_key（如 uk_draft_id），禁吞异常，原样上抛
                throw concurrentCreate;
            }
            return toRecord(winner, true);
        }
    }

    @Override
    public Optional<TicketDraftRecord> findByKey(String draftKey) {
        OneTicketDraftPO po = mapper.selectByKey(draftKey);
        return po == null ? Optional.empty() : Optional.of(toRecord(po, false));
    }

    @Override
    public long countAll() {
        return mapper.selectCount(null);
    }

    @Override
    public String layerName() {
        return "REAL_DB";
    }

    private static OneTicketDraftPO toPO(TicketDraftRecord r) {
        OneTicketDraftPO po = new OneTicketDraftPO();
        po.setDraftId(r.draftId());
        po.setDraftKey(r.draftKey());
        po.setUserId(r.userId());
        po.setFaultCode(IdempotencyKeyFactory.normalizeFaultCode(r.faultCodeNorm()));
        po.setWindowBucket(r.windowBucket());
        po.setDeviceModel(r.deviceModel());
        po.setSymptomSummary(r.symptomSummary());
        po.setTicketCategory(r.ticketCategory());
        po.setDraftStatus(r.status().name());
        po.setKeySource(r.keySource());
        return po;
    }

    private static TicketDraftRecord toRecord(OneTicketDraftPO po, boolean hit) {
        return new TicketDraftRecord(
                po.getDraftId(),
                po.getDraftKey(),
                po.getUserId(),
                po.getFaultCode(),
                po.getWindowBucket() == null ? 0L : po.getWindowBucket(),
                po.getDeviceModel(),
                po.getSymptomSummary(),
                po.getTicketCategory(),
                TicketDraftStatus.fromValue(po.getDraftStatus()),
                po.getCreatedAt() == null ? null
                        : po.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant(),
                hit,
                po.getKeySource());
    }
}