package com.zl.d71.one.draft.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工单草稿 PO（ 授权建表 {@code one_ticket_draft}；既有命名硬契约：{@code one_} 前缀、表名无代际号）。
 *
 * <p>列面= 任务书 §8.2 草案逐列。<b>语义红线</b>：
 * {@code draft_key} 是幂等终裁锚（{@code uk_draft_key} UNIQUE）；
 * {@code session_id} 仅为观测列，<b>禁进唯一键</b>（L3 不参与去重）；
 * {@code created_at} 首写不可覆盖、{@code updated_at} 由 DB 维护，两列语义分离禁互替。</p>
 */
@Data
@TableName("one_ticket_draft")
public class OneTicketDraftPO {

    /** 代理主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 草稿业务标识（服务端生成，唯一）。 */
    private String draftId;

    /** 幂等键（SHA-256 十六进制小写，或 L1 显式键原样值）。 */
    private String draftKey;

    /** 去重主体（服务端注入）。 */
    private String userId;

    /** 会话标识（观测列，非去重锚）。 */
    private String sessionId;

    /** 归一后故障码（空值已折叠 NA，NOT NULL——禁以 NULL 参与唯一键）。 */
    private String faultCode;

    /** 窗口起点秒。 */
    private Long windowBucket;

    /** 设备型号。 */
    private String deviceModel;

    /** 症状摘要（列宽 1000，但校验位仍 500——列宽不构成放宽理由）。 */
    private String symptomSummary;

    /** 工单类别。 */
    private String ticketCategory;

    /** 草稿状态（H26 恒 PENDING_APPROVAL）。 */
    private String draftStatus;

    /** 键来源（DERIVED/EXPLICIT）。 */
    private String keySource;

    /** 行创建时刻。 */
    private LocalDateTime createdAt;

    /** 行修改时刻。 */
    private LocalDateTime updatedAt;
}