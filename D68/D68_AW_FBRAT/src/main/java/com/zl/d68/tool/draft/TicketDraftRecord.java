package com.zl.d68.tool.draft;

import com.zl.d68.tool.draft.TicketDraftStatus;

import java.time.Instant;
import java.util.Objects;

/**
 * 工单草稿投影（服务端内部值对象，非模型可见出参；出参白名单在
 * {@code ToolRiskMetadata.T6_TICKET_DRAFT} 另行声明）。
 *
 * @param draftId        草稿业务标识（服务端生成，全局唯一，命中时回既有值）
 * @param draftKey       幂等键（L2 派生 64 位十六进制，或 L1 调用方自持原样值）
 * @param userId         去重主体（服务端上下文注入，模型入参不含此字段）
 * @param faultCodeNorm  归一后的故障码（NA 表空值）
 * @param windowBucket   窗口起点秒
 * @param deviceModel    设备型号（可空）
 * @param symptomSummary 症状摘要（可空，长度上限由校验位负责）
 * @param ticketCategory 工单类别（可空）
 * @param status         草稿状态（<b>H26</b> 恒 PENDING_APPROVAL）
 * @param createdAt      首写时刻（命中时保留既有值，禁覆盖）
 * @param idempotentHit  是否命中既有草稿（<b>H27</b> 字段位，非新终态码）
 * @param keySource      键来源标记（DERIVED/EXPLICIT，审计与 ADR 取证用）
 */
public record TicketDraftRecord(String draftId,
                                String draftKey,
                                String userId,
                                String faultCodeNorm,
                                long windowBucket,
                                String deviceModel,
                                String symptomSummary,
                                String ticketCategory,
                                TicketDraftStatus status,
                                Instant createdAt,
                                boolean idempotentHit,
                                String keySource) {

    public TicketDraftRecord {
        Objects.requireNonNull(draftId, "draftId");
        Objects.requireNonNull(draftKey, "draftKey");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(status, "status");
    }

    /** 同键再入时返回既有行投影，仅翻转命中位（created_at/draft_id 原样保留）。 */
    public TicketDraftRecord asHit() {
        return new TicketDraftRecord(draftId, draftKey, userId, faultCodeNorm, windowBucket,
                deviceModel, symptomSummary, ticketCategory, status, createdAt, true, keySource);
    }
}