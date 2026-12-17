package com.zl.d64.one.draft.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工单审批审计 PO（本代 A-17 授权建表 {@code one_ticket_approval_audit}）。
 *
 * <p>命名沿用既有硬契约：{@code one_} 前缀、表名无代际号。列面逐字对齐任务书 §8.1。</p>
 *
 * <p><b>与 {@code AdminAuditPO} 的关系（刻意不同，非疏漏）</b>：那张表记的是「工具调用」，
 * 属观测面，写失败可以只留日志；本表记的是「谁把这个草稿判成了什么」，属权责凭证。
 * 二者的写入语义因此相反——本表的写入失败必须让业务流转一起作废。
 * 该分歧的完整论证在 {@code TicketApprovalService} 类注释与本代 ADR 各写一处。</p>
 *
 * <p><b>三组禁字段纪律</b>：
 * ① {@code actorUserId}/{@code actorRole}/{@code tenantId} 一律服务端解析，
 * 禁从请求体取（H36）；
 * ② {@code reasonCode} 只放封闭标识，禁塞自由文本，防把用户输入写进审计面；
 * ③ 本表<b>不存请求体明文与凭据</b>（继承前代「不记凭据」红线），
 * 故这里没有 payload / token / credential 任何一列。</p>
 */
@Data
@TableName("one_ticket_approval_audit")
public class OneTicketApprovalAuditPO {

    /** 代理主键，仅物理序，禁作业务标识。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 审计对外标识（{@code AA-} + UUID v4 无横线），唯一键保护。 */
    private String auditId;

    /** 草稿业务锚。无外键，一致性由 CAS 写入路径保证。 */
    private String draftId;

    /** 幂等键快照（列宽对齐草稿表，禁收窄）。 */
    private String draftKey;

    /** 动作，封闭两值：{@code APPROVE} / {@code REJECT}。 */
    private String action;

    /** 流转起始态。与 {@code toStatus} 成对，禁只记目标态。 */
    private String fromStatus;

    /** 流转目标态；被拒时记原态（表示未发生流转）。 */
    private String toStatus;

    /** 裁决结果：{@code ALLOWED} / {@code DENIED}。拒绝同样必须留痕。 */
    private String result;

    /** 封闭原因码（权限族与冲突族），成功时为空。 */
    private String reasonCode;

    /** 审批人（服务端解析）。 */
    private String actorUserId;

    /** 服务端角色，取 {@code AuthRole} 名称值。 */
    private String actorRole;

    /** 租户（服务端解析），可空。 */
    private String tenantId;

    /** 链路标识，取 MDC 请求号，与既有审计同法。 */
    private String requestId;

    /** 留痕时刻。DDL 侧禁 ON UPDATE，行只追加。 */
    private LocalDateTime createdAt;
}
