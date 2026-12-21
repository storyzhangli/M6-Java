package com.zl.d68.approval;

import com.zl.d68.access.AuthContext;
import com.zl.d68.approval.TicketApprovalProperties;
import com.zl.d68.common.ResultCode;
import com.zl.d68.logging.TraceIdFilter;
import com.zl.d68.one.draft.mapper.OneTicketApprovalAuditMapper;
import com.zl.d68.one.draft.mapper.OneTicketDraftMapper;
import com.zl.d68.one.draft.po.OneTicketApprovalAuditPO;
import com.zl.d68.one.draft.po.OneTicketDraftPO;
import com.zl.d68.tool.draft.TicketDraftStatus;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/**
 * 工单人工裁决服务（本代需求①②③的汇聚落点）。
 *
 * <p>本服务承担三件事：把「谁能改草稿状态」收拢到唯一入口、把状态流转压进一条 CAS 语句、
 * 把每一次裁决（无论成败）落成一行不可省略的权责记录。</p>
 *
 * <h2>四处需要显式声明的设计取舍</h2>
 *
 * <p><b>其一：审计失败即回滚业务——这是对本仓既有审计范式的有意反向。</b>
 * 继承资产 {@code AdminAuditService} 的写入策略是「失败只记日志、不回滚、不阻断」，
 * 那个语义对它自己是<b>正确</b>的：工具调用审计属观测面，观测设施故障不该让业务停摆。
 * 审批审计不同，它属<b>权责凭证</b>：没有「谁在何时把草稿判成了什么」这条记录，
 * 裁决本身就没有可信度，需求③直接落空。所以本服务反向而行——审计写不进去，
 * 裁决就当没发生过。该分歧同时写在本注释、ADR 与建表件头注释三处，
 * 防后来者按既有范式「纠正」回去。</p>
 *
 * <p><b>其二：业务拒绝用返回值表达，不用异常。</b>
 * 拒绝同样需要落一行 {@link #RESULT_DENIED} 留痕；若把它做成异常抛出，
 * 事务切面会在审计刚落库后立刻回滚，结果就是「拒绝发生了但查无此据」——
 * 恰好是需求②要测的反面。故只有「审计设施本身不可用」这一种情形走异常，
 * 因为只有它需要触发回滚。</p>
 *
 * <p><b>其三：状态流转只有 CAS 一条写路径。</b>
 * 「先读判状态、再无条件改」在两路并发下会让两边都读到待裁决、都改成功，终态被双写。
 * CAS 把判定和写入压进同一条语句，由行锁保证 N 路并发恰一胜。
 * 影响行数 0 时不直接折算成同一个响应码，而是<b>回查现状</b>区分
 * 「不存在 / 已被抢先裁决 / 源态非法」，否则「草稿不存在」会被「冲突」掩盖，
 * 调用方会误以为草稿仍在而反复重试。</p>
 *
 * <p><b>其四：{@code @Transactional} 在本服务首次出现。</b>
 * 前代草稿服务实测零事务注解（全仓业务代码同款口径），本代因「审计与业务必须同进退」
 * 成为<b>登记在案的例外</b>，非静默引入；例外范围仅此一处，
 * 工具面与草稿创建链路零事务注解。</p>
 *
 * <p><b>时钟</b>：过期判定所需的「现在」由参数注入（缺省重载取系统时钟），
 * 使时限边界可精确复现，不依赖真实时间流逝。返回体里的 {@code decisionInstant}
 * 是这个注入时刻，而审计行的落库时刻由库侧 {@code created_at} 默认值生成——
 * <b>库侧才是留痕权威</b>，两者可差毫秒级，禁以返回值时刻冒充库时刻。</p>
 */
@Slf4j
@Service
public class TicketApprovalService {

    /** 审计结果：裁决被受理。 */
    public static final String RESULT_ALLOWED = "ALLOWED";
    /** 审计结果：裁决被拒绝（权限、重复、非法源态、过期皆记此值）。 */
    public static final String RESULT_DENIED = "DENIED";

    /** 封闭原因码：草稿标识在台账中不存在。 */
    public static final String REASON_DRAFT_NOT_FOUND = "DRAFT_NOT_FOUND";
    /** 封闭原因码：已是终态，本次为重复裁决或终态互转。 */
    public static final String REASON_ALREADY_DECIDED = "ALREADY_DECIDED";
    /** 封闭原因码：源态不满足流转前提（并发抢先后的兜底分类）。 */
    public static final String REASON_SOURCE_STATE_INVALID = "SOURCE_STATE_INVALID";
    /** 封闭原因码：裁决时限已过。 */
    public static final String REASON_DRAFT_EXPIRED = "DRAFT_EXPIRED";
    /** 封闭原因码：需要管理员角色（与既有权限族原因码同名同义）。 */
    public static final String REASON_ADMIN_REQUIRED = "ADMIN_REQUIRED";
    /** 封闭原因码：无认证主体（含权限体系未启用时的 fail-closed 情形）。 */
    public static final String REASON_CONTEXT_MISSING = "CONTEXT_MISSING";

    /**
     * 「行不存在」时审计面的状态占位值。
     *
     * <p>{@code from_status}/{@code to_status} 两列 NOT NULL（只记目标态则重复裁决不可回溯），
     * 而标识不存在的场景没有真实状态可填，故需要显式哨兵。
     * 该值<b>不是</b> {@link TicketDraftStatus} 的成员——状态枚举恒三值且过期禁入库，
     * 哨兵只活在审计面，禁反向流入草稿表。</p>
     */
    public static final String STATUS_ABSENT = "ABSENT";

    /** 无认证主体时审计面的归责占位值（与既有审计面同款手法，保证 {@code actor_*} 两列非空）。 */
    public static final String ACTOR_ANONYMOUS = "ANONYMOUS";

    /** 无认证主体时审计面的角色占位值。 */
    public static final String ROLE_NONE = "NONE";

    /**
     * 裁决动作（对应审计表 {@code action} 列的封闭两值）。
     *
     * <p>与状态枚举分开的理由：动作是「外部施加的操作」，状态是「行的事实」，
     * 二者基数不同（两个动作作用在三个状态上），合成一个枚举会让「待裁决」
     * 看起来像一个可执行动作。</p>
     */
    public enum ApprovalAction {

        /** 判为准确认终态。 */
        APPROVE(TicketDraftStatus.APPROVED),

        /** 判为不予确认终态。 */
        REJECT(TicketDraftStatus.REJECTED);

        private final TicketDraftStatus targetStatus;

        ApprovalAction(TicketDraftStatus targetStatus) {
            this.targetStatus = targetStatus;
        }

        /** 本动作的目标态（CAS 的写入值）。 */
        public TicketDraftStatus targetStatus() {
            return targetStatus;
        }

        /** 字面量解析：未知值显式拒绝，禁静默回落首值（防把拼错的请求当成缺省动作）。 */
        public static ApprovalAction fromStorage(String raw) {
            if (raw == null) {
                throw new IllegalArgumentException("action 不可为空");
            }
            for (ApprovalAction a : values()) {
                if (a.name().equals(raw)) {
                    return a;
                }
            }
            throw new IllegalArgumentException("action 非封闭值: " + raw);
        }
    }

    /**
     * 一次裁决的留痕快照（与审计行同构）。
     *
     * <p><b>禁含任何请求体明文与凭据</b>——本 record 的字段集就是可对外披露的上限。</p>
     *
     * @param auditId         审计标识
     * @param draftId         草稿标识
     * @param action          动作字面量
     * @param fromStatus      流转起始态
     * @param toStatus        流转目标态（未发生流转时等于起始态）
     * @param result          ALLOWED / DENIED
     * @param reasonCode      封闭原因码；受理成功时为 null
     * @param actorUserId     服务端解析的审批人
     * @param actorRole       服务端解析的角色
     * @param decisionInstant 裁决判定时刻（注入时钟值；库侧 {@code created_at} 才是留痕权威）
     */
    public record ApprovalReceipt(String auditId,
                                  String draftId,
                                  String action,
                                  String fromStatus,
                                  String toStatus,
                                  String result,
                                  String reasonCode,
                                  String actorUserId,
                                  String actorRole,
                                  Instant decisionInstant) {
    }

    /**
     * 裁决结论。
     *
     * @param allowed 本次是否取得流转权（仅此值为 true 时草稿状态真的变了）
     * @param code    对外业务码
     * @param receipt 留痕快照，恒非 null——拒绝也必须有据可查
     */
    public record ApprovalOutcome(boolean allowed, ResultCode code, ApprovalReceipt receipt) {

        /** 便捷取码值（响应体组装与测试断言共用）。 */
        public int codeValue() {
            return code.getCode();
        }
    }

    /**
     * 审计设施不可用（{@code audit-required=true} 时唯一会从本服务抛出的异常）。
     *
     * <p>抛出即触发事务回滚——这正是它的功能：让「裁决成功但查无留痕」不可能出现。
     * 对外由控制器折叠为 {@link ResultCode#APPROVAL_AUDIT_UNAVAILABLE}，禁回落成功码。</p>
     */
    public static class ApprovalAuditUnavailableException extends RuntimeException {

        public ApprovalAuditUnavailableException(Throwable cause) {
            super("审批审计写入失败，本次裁决已作废", cause);
        }
    }

    private final OneTicketDraftMapper draftMapper;
    private final OneTicketApprovalAuditMapper auditMapper;
    private final TicketApprovalProperties properties;

    public TicketApprovalService(OneTicketDraftMapper draftMapper,
                                 OneTicketApprovalAuditMapper auditMapper,
                                 TicketApprovalProperties properties) {
        Objects.requireNonNull(draftMapper, "draftMapper");
        Objects.requireNonNull(auditMapper, "auditMapper");
        Objects.requireNonNull(properties, "properties");
        if (properties.getTtlSeconds() <= 0L) {
            throw new IllegalArgumentException(
                    "app.ticket.approval.ttl-seconds 须为正，实取=" + properties.getTtlSeconds());
        }
        this.draftMapper = draftMapper;
        this.auditMapper = auditMapper;
        this.properties = properties;
    }

    /** 配置回读位（测试据此证时限确实来自配置而非硬编码）。 */
    public long ttlSeconds() {
        return properties.getTtlSeconds();
    }

    /** 强制度回读位（双向故障注入测据此断言当前处于哪种模式）。 */
    public boolean auditRequired() {
        return properties.isAuditRequired();
    }

    /**
     * 受理一次裁决（缺省取系统时钟）。
     *
     * @param draftId 草稿标识（路径变量，服务端按它定位行）
     * @param action  裁决动作
     * @param actor   服务端解析的认证主体；{@code null} 表示无主体，按 fail-closed 拒绝
     */
    @Transactional
    public ApprovalOutcome decide(String draftId, ApprovalAction action, AuthContext actor) {
        return decide(draftId, action, actor, Instant.now());
    }

    /**
     * 受理一次裁决（时钟注入版，边界测试唯一入口）。
     *
     * <p>事务边界：本方法开事务，业务写与审计写同进退。</p>
     */
    @Transactional
    public ApprovalOutcome decide(String draftId, ApprovalAction action, AuthContext actor, Instant now) {
        Objects.requireNonNull(action, "action");
        if (draftId == null || draftId.isBlank()) {
            throw new IllegalArgumentException("draftId 不可为空");
        }
        if (now == null) {
            throw new IllegalArgumentException("now 不可为空");
        }
        long ttl = properties.getTtlSeconds();

        // 无主体或非管理员：本服务不假设调用方校验过，自行 fail-closed（纵深防御，留痕后拒绝）
        if (actor == null || !actor.admin()) {
            ApprovalReceipt receipt = write(draftId, null, action, STATUS_ABSENT, STATUS_ABSENT,
                    RESULT_DENIED, REASON_ADMIN_REQUIRED, actor, now);
            return new ApprovalOutcome(false, ResultCode.APPROVAL_UNAUTHORIZED, receipt);
        }

        OneTicketDraftPO row = draftMapper.selectByDraftId(draftId);
        if (row == null) {
            ApprovalReceipt receipt = write(draftId, null, action, STATUS_ABSENT, STATUS_ABSENT,
                    RESULT_DENIED, REASON_DRAFT_NOT_FOUND, actor, now);
            return new ApprovalOutcome(false, ResultCode.TICKET_DRAFT_NOT_FOUND, receipt);
        }

        TicketDraftStatus from = TicketDraftStatus.fromValue(row.getDraftStatus());
        Instant createdAt = toInstant(row.getCreatedAt());

        // 终态优先判：终态行不存在「过期」概念，先判过期会给已裁决的行扣错原因
        if (from.terminal()) {
            ApprovalReceipt receipt = write(draftId, row.getDraftKey(), action, from.name(), from.name(),
                    RESULT_DENIED, REASON_ALREADY_DECIDED, actor, now);
            return new ApprovalOutcome(false, ResultCode.TICKET_DRAFT_CONFLICT, receipt);
        }
        if (from.expiredAt(createdAt, ttl, now)) {
            // 过期只拒绝、不改状态：过期非入库态，禁在此写库
            ApprovalReceipt receipt = write(draftId, row.getDraftKey(), action, from.name(), from.name(),
                    RESULT_DENIED, REASON_DRAFT_EXPIRED, actor, now);
            return new ApprovalOutcome(false, ResultCode.TICKET_DRAFT_EXPIRED, receipt);
        }

        int moved = draftMapper.compareAndSetStatus(draftId, from.name(), action.targetStatus().name());
        if (moved == 0) {
            return classifyCasLoss(draftId, row, action, from, actor, now);
        }

        ApprovalReceipt receipt = write(row.getDraftId(), row.getDraftKey(), action,
                from.name(), action.targetStatus().name(), RESULT_ALLOWED, null, actor, now);
        log.info("裁决受理 auditId={} draftId={} action={} actor={} {}->{}",
                receipt.auditId(), draftId, action.name(), actor.userId(),
                from.name(), action.targetStatus().name());
        return new ApprovalOutcome(true, ResultCode.SUCCESS, receipt);
    }

    /**
     * 记录一次「未进入流转判定」的权限拒绝（无凭据 / 非管理员），由控制器鉴权失败分支调用。
     *
     * <p>独立成事务：此时没有任何业务写需要保护，但拒绝本身必须留痕，
     * 否则越权尝试不可归责。</p>
     *
     * <p><b>审计写失败时禁吞</b>：连「拒绝发生过」都无法证明时，报审计不可用比报 403 更诚实，
     * 故让异常上抛，由控制器折叠为 {@link ResultCode#APPROVAL_AUDIT_UNAVAILABLE}。</p>
     */
    @Transactional
    public void recordAuthDenied(String draftId, ApprovalAction action, AuthContext actor, String reasonCode) {
        write(draftId, null, action, STATUS_ABSENT, STATUS_ABSENT, RESULT_DENIED, reasonCode, actor, Instant.now());
        log.warn("裁决被拒（权限面） draftId={} action={} reason={} actor={}",
                draftId, action == null ? "UNKNOWN" : action.name(), reasonCode,
                actor == null ? ACTOR_ANONYMOUS : actor.userId());
    }

    /**
     * CAS 未取得流转权后的现状回查（把「一律冲突码」拆成可分辨三型）。
     *
     * <p>CAS 返回 0 只说明「条件没匹配」，不说明为什么没匹配。并发抢先、重复点击、
     * 行已消失三种情形对外需要的处置不同，故必须回查定性。</p>
     */
    private ApprovalOutcome classifyCasLoss(String draftId,
                                            OneTicketDraftPO snapshot,
                                            ApprovalAction action,
                                            TicketDraftStatus from,
                                            AuthContext actor,
                                            Instant now) {
        OneTicketDraftPO current = draftMapper.selectByDraftId(draftId);
        if (current == null) {
            ApprovalReceipt receipt = write(draftId, snapshot.getDraftKey(), action, from.name(), STATUS_ABSENT,
                    RESULT_DENIED, REASON_DRAFT_NOT_FOUND, actor, now);
            return new ApprovalOutcome(false, ResultCode.TICKET_DRAFT_NOT_FOUND, receipt);
        }
        TicketDraftStatus live = TicketDraftStatus.fromValue(current.getDraftStatus());
        String reason = live.terminal() ? REASON_ALREADY_DECIDED : REASON_SOURCE_STATE_INVALID;
        ApprovalReceipt receipt = write(draftId, snapshot.getDraftKey(), action, from.name(), live.name(),
                RESULT_DENIED, reason, actor, now);
        return new ApprovalOutcome(false, ResultCode.TICKET_DRAFT_CONFLICT, receipt);
    }

    /**
     * 写审计行并返回快照。审计不可用时是否阻断由 {@code audit-required} 决定（默认阻断）。
     *
     * <p>本方法是「拒绝也必须留痕」的唯一实现位，也是
     * {@link ResultCode#APPROVAL_AUDIT_UNAVAILABLE} 的唯一触发源。
     * {@code created_at} 应用侧<b>不写</b>，由 DDL 默认值生成——双源写时刻会让留痕时间与库时不一致。
     * {@code requestId} 缺失时保留 null（本列可空），以便区分「无链路上下文」与「上下文为空串」，
     * 这是与既有审计面「缺失折成空串」的一处刻意差异。</p>
     */
    private ApprovalReceipt write(String draftId,
                                  String draftKey,
                                  ApprovalAction action,
                                  String fromStatus,
                                  String toStatus,
                                  String result,
                                  String reasonCode,
                                  AuthContext actor,
                                  Instant now) {
        String auditId = newAuditId();
        String actorUserId = (actor == null || actor.userId() == null || actor.userId().isBlank())
                ? ACTOR_ANONYMOUS : actor.userId();
        String actorRole = (actor == null || actor.role() == null) ? ROLE_NONE : actor.role().name();
        String tenantId = actor == null ? null : actor.tenantId();

        OneTicketApprovalAuditPO po = new OneTicketApprovalAuditPO();
        po.setAuditId(auditId);
        po.setDraftId(draftId);
        po.setDraftKey(draftKey);
        po.setAction(action.name());
        po.setFromStatus(fromStatus);
        po.setToStatus(toStatus);
        po.setResult(result);
        po.setReasonCode(reasonCode);
        po.setActorUserId(actorUserId);
        po.setActorRole(actorRole);
        po.setTenantId(tenantId);
        po.setRequestId(MDC.get(TraceIdFilter.MDC_REQUEST_ID));

        try {
            auditMapper.insert(po);
        } catch (RuntimeException ex) {
            if (properties.isAuditRequired()) {
                // 上抛触发回滚：业务状态与审计留痕必须同进退（需求③的硬保障）
                log.error("审计写入失败，裁决作废 draftId={} action={} type={}",
                        draftId, po.getAction(), ex.getClass().getName());
                throw new ApprovalAuditUnavailableException(ex);
            }
            // 显式降级路径：审计缺失但裁决保留，必须留下 WARN 可检痕迹（禁静默）
            log.warn("审计写入失败且 audit-required=false，降级放行 draftId={} action={} type={}",
                    draftId, po.getAction(), ex.getClass().getName());
        }
        return new ApprovalReceipt(auditId, draftId, po.getAction(), fromStatus, toStatus,
                result, reasonCode, actorUserId, actorRole, now);
    }

    /**
     * 审计标识：{@code AA-} + UUID v4 无横线，与草稿标识的 {@code TD-} 同族手法。
     * 服务端生成，禁外部供值（防顶替既有留痕）。
     */
    private static String newAuditId() {
        return "AA-" + UUID.randomUUID().toString().replace("-", "");
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }
}
