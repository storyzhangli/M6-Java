package com.zl.d70.execution.db;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * {@code one_workflow_execution_event} 的<b>映射对象</b>（本代 D70 新增：生效事件行的表形状）。
 *
 * <p>本表一行同时是<b>去重位</b>（{@code uk(record_id, event_id)}）、
 * <b>留痕位</b>（重建该版本快照所需的全列）与<b>序号位</b>（{@code uk(record_id, seq)}）。
 * 三者共表不是偷懒：拆开就得为「事件写了但去重位没写」这类跨表不一致付事务成本，
 * 而本代要的恰恰是「同一条语句或同一事务内要么都成、要么都不成」。</p>
 *
 * <p>登记行以 {@code event_id} 的 {@code REG:} 保留前缀＋{@code seq=0}/{@code version=0} 表达，
 * 因此本表自 v0 起即可重建完整历史，读侧不需要为「第一条」写特例。</p>
 *
 * <p>同样<b>不存在正文字段</b>；{@code error_*} 六列与前代表同形，仅承载已脱敏摘要。</p>
 */
@Data
@TableName("one_workflow_execution_event")
public class OneWorkflowExecutionEventPO {

    /** 自增代理主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属记录标识。 */
    private String recordId;

    /** 事件标识（去重键第二位；登记行带保留前缀）。 */
    private String eventId;

    /** 事件序号（单调位，与前代引擎的序号判定同源）。 */
    private Long eventSeq;

    /** 生效后版本号。 */
    private Long version;

    /** 生效后链态。 */
    private String toStatus;

    /** 生效后当前步（登记行为空）。 */
    private String toStep;

    /** 生效后结果（登记行为空）。 */
    private String toOutcome;

    /** 生效时会话关联位。 */
    private String sessionId;

    /** 生效时工单草稿关联位。 */
    private String ticketDraftId;

    /** 错误摘要类别位。 */
    private String errorKind;

    /** 错误摘要文本（已脱敏）。 */
    private String errorDigest;

    /** 原文码点数。 */
    private Integer errorRawCodePoints;

    /** 原文字符数。 */
    private Integer errorRawChars;

    /** 是否已脱敏（0／1）。 */
    private Integer errorRedacted;

    /** 原文指纹（可空）。 */
    private String errorFingerprint;

    /** 事件时刻（注入时钟）。 */
    private Long epochSecond;

    /** 首写时刻（库维护）。 */
    private LocalDateTime createdAt;
}
