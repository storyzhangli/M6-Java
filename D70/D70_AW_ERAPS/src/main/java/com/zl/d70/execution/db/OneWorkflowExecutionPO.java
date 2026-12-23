package com.zl.d70.execution.db;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * {@code one_workflow_execution} 的<b>映射对象</b>（本代 D70 新增：记录行的表形状，与
 * {@code ExecutionRow} 逐列对应）。
 *
 * <p><b>为什么需要 PO 而不让 {@code ExecutionRow} 直接带注解</b>：本线既有范式
 * （前代 {@code OneTicketDraftPO}）是「值对象不带框架注解、PO 专职映射」，
 * 且 record 的字段名一旦和列名绑死，日后列改名会同时打断领域层。
 * 本 PO 的唯一职责是<b>被映射</b>：不校验、不派生、不承载不变式——
 * 校验一律在 {@code ExecutionRow} 构造期完成，转换在 {@code MybatisExecutionRowGateway} 显式书写。</p>
 *
 * <p><b>可空列的取向</b>：包装类型（{@code Long}/{@code String}）用于「库里确实可以为 null」的列；
 * 基本类型只用于业务上不可能缺的位（版本、序号、时刻）。这不是风格选择：
 * 用 {@code long} 表达可空列，读回时 null 会被拆成 0，
 * 而 0 在本代是<b>合法值</b>（版本 0＝登记后未推进），二者必须能区分。</p>
 *
 * <p><b>无正文字段</b>：本 PO 的列集与 {@code ExecutionRow} 同形，类型面上不存在
 * 可放 Prompt 的位；{@code error_digest} 是前代已脱敏的摘要文本，不是原文。
 * 该约束由 {@code ExecutionSqlShapeGuardTest} 从源码面锁定（列集对照＋禁敏感列名）。</p>
 */
@Data
@TableName("one_workflow_execution")
public class OneWorkflowExecutionPO {

    /** 自增代理主键（业务唯一键是 {@code record_id}，本列仅为符合本线建表惯例）。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 记录标识（业务唯一键）。 */
    private String recordId;

    /** 运行锚标识。 */
    private String runId;

    /** 链态，取既有 {@code WorkflowStatus} 枚举名。 */
    private String status;

    /** 当前步，取既有 {@code WorkflowNode} 枚举名；未推进时为空。 */
    private String currentStep;

    /** 上次结果，取既有 {@code NodeOutcome} 枚举名；未推进时为空。 */
    private String lastOutcome;

    /** 会话关联位（可空）。 */
    private String sessionId;

    /** 工单草稿关联位（可空）。 */
    private String ticketDraftId;

    /** 版本号（乐观锁的第一位，基本类型：本列不可能缺）。 */
    private Long version;

    /** 最后生效事件标识；版本 0 时为空。 */
    private String lastEventId;

    /** 最后生效事件序号；版本 0 时为 0。 */
    private Long lastEventSeq;

    /** 错误摘要的类别位。 */
    private String errorKind;

    /** 错误摘要文本（已脱敏，禁含原文）。 */
    private String errorDigest;

    /** 原文码点数。 */
    private Integer errorRawCodePoints;

    /** 原文字符数。 */
    private Integer errorRawChars;

    /** 是否已脱敏（0／1）。 */
    private Integer errorRedacted;

    /** 原文指纹（可空，仅脱敏态非空）。 */
    private String errorFingerprint;

    /** 最后推进时刻（由调用方注入的秒级时钟，非库时钟）。 */
    private Long epochSecond;

    /** 行指纹（整值锁位，{@code WHERE record_id + version + row_digest} 的第三位）。 */
    private String rowDigest;

    /** 首写时刻（库维护，禁应用侧覆盖）。 */
    private LocalDateTime createdAt;

    /** 最后改动时刻（库维护 {@code ON UPDATE}）。 */
    private LocalDateTime updatedAt;
}
