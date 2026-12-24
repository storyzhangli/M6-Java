package com.zl.d71.approval.flow;

import com.zl.d71.access.AuthContext;
import com.zl.d71.approval.TicketApprovalService;
import com.zl.d71.approval.flow.ApprovalFlowReason;
import com.zl.d71.approval.flow.ApprovalFollowUpPort;
import com.zl.d71.approval.flow.ApprovalReasonDigest;
import com.zl.d71.statemachine.ExecutionRecord;
import com.zl.d71.tool.draft.IdempotencyKeyFactory;
import com.zl.d71.tool.draft.TicketDraftStatus;
import com.zl.d71.workflow.WorkflowRun;
import com.zl.d71.workflow.WorkflowStatus;

import java.time.Instant;
import java.util.Objects;

/**
 * 一条<b>挂起登记</b>：把「链停在待办位」这件事变成有身份、有期限、有推进记录的对象。
 *
 * <p><b>为什么需要它</b>：既有实现里，链进入 {@code AWAITING_APPROVAL} 之后，
 * 「谁挂了起、挂的是哪张草稿、对应哪条状态机记录、什么时候必须失效、裁决之后推进到哪一段」
 * 全部散落在调用方的局部变量里。挂起一旦跨方法（人侧通道与对话通道不在同一次调用里），
 * 这些信息就丢了——于是「恢复」无从谈起。本件就是这条边的载体。</p>
 *
 * <p><b>字段分两半，规则不同</b>：</p>
 * <ul>
 *   <li><b>绑定半区（final）</b>：{@code suspensionId/instanceId/recordId/draftId/sessionId/
 *       operatorUserId/ttlSeconds}。改绑等于把一个人的待办接到另一个人的工单上，
 *       属本代最严重的一类错误，因此结构上不可变（同 D65「关联位只绑不改」的取舍）。</li>
 *   <li><b>推进半区（可变，同步保护）</b>：裁决动作、生效时刻、理由摘要、两平面落点、
 *       待恢复位、恢复尝试数、续办结论。恢复段必须能更新它，否则「重推」无处记录。</li>
 * </ul>
 *
 * <p><b>标识派生复用唯一事实源</b>：三个 id 全部经
 * {@link IdempotencyKeyFactory#sha256HexLower(String)} 派生（与链实例标识、建单键同一构造规则），
 * 本代不自造哈希。因此同一实例同一草稿重复挂起必然命中同一 {@code suspensionId}——
 * 「重复挂起」的幂等性由此是<b>算出来的</b>，不是靠额外的去重表。</p>
 *
 * <p><b>过期口径只有一处实现</b>：{@link #expiredAt(long)} 直接调用
 * {@link TicketDraftStatus#expiredAt(Instant, long, Instant)}，即库面「读时派生、闭区间取真、
 * 终态无过期概念」的同一判据；本代不再复制一份时间比较，避免两处口径分家。</p>
 */
public final class ApprovalSuspension {

    /** 挂起标识前缀（与库面审计前缀 {@code AA-} 区分：本标识只活在内存链账）。 */
    public static final String ID_PREFIX = "AS-";

    /** 状态机记录标识前缀。 */
    public static final String RECORD_PREFIX = "SR-";

    /** 派生标识保留的十六进制位数（32 位＝128 bit 截断，够防撞且不超关联位上限）。 */
    public static final int DERIVED_HEX_LENGTH = 32;

    /** 挂起态（尚未裁决）。 */
    public static final String STATE_SUSPENDED = "SUSPENDED";

    /** 挂起段未闭合（状态机侧没推上去，链已在待办位；可由恢复段重推）。 */
    public static final String STATE_SUSPEND_UNCLOSED = "SUSPEND_UNCLOSED";

    /** 裁决已生效、推进段未闭合（待恢复）。 */
    public static final String STATE_AWAITING_RESUME = "AWAITING_RESUME";

    /** 批准且推进闭合（含续办段结论）。 */
    public static final String STATE_APPROVED_CLOSED = "APPROVED_CLOSED";

    /** 驳回且推进闭合。 */
    public static final String STATE_REJECTED_CLOSED = "REJECTED_CLOSED";

    /** 链实例引用（只读；恢复段需据它推链，故必须随挂起一起绑定，禁事后靠 instanceId 反查全局表）。 */
    private final WorkflowRun run;

    private final String suspensionId;
    private final String instanceId;
    private final String recordId;
    private final String draftId;
    private final String sessionId;
    private final String operatorUserId;
    private final String operatorRole;
    private final long suspendedAtEpochSecond;
    private final long ttlSeconds;
    private final int reservedAuditRows;

    private TicketApprovalService.ApprovalAction decisionAction;
    private long decidedAtEpochSecond;
    private ApprovalReasonDigest reasonDigest = ApprovalReasonDigest.EMPTY;
    private String decisionReasonCode;
    private WorkflowStatus chainStatus;
    private WorkflowStatus planeStatus;
    private boolean resumePending;
    private String lastFailureReason;
    private int resumeAttempts;
    private ApprovalFollowUpPort.FollowUpVerdict followUpVerdict;
    private String followUpReference;
    private String followUpNote;

    private ApprovalSuspension(WorkflowRun run,
                               String draftId,
                               String sessionId,
                               AuthContext operator,
                               long suspendedAtEpochSecond,
                               long ttlSeconds,
                               int reservedAuditRows) {
        Objects.requireNonNull(run, "run 不可为空（挂起必须绑定链实例）");
        this.run = run;
        this.instanceId = requireShort("instanceId", run.instanceId());
        this.draftId = requireShort("draftId", draftId);
        this.sessionId = (sessionId == null || sessionId.isBlank())
                ? null : requireShort("sessionId", sessionId.trim());
        this.suspensionId = ID_PREFIX + IdempotencyKeyFactory.sha256HexLower(
                this.instanceId + '|' + this.draftId).substring(0, DERIVED_HEX_LENGTH);
        this.recordId = RECORD_PREFIX + IdempotencyKeyFactory.sha256HexLower(
                this.instanceId).substring(0, DERIVED_HEX_LENGTH);
        Objects.requireNonNull(operator, "operator 不可为空（挂起登记必须有服务端主体）");
        this.operatorUserId = requireShort("operatorUserId",
                IdempotencyKeyFactory.requireUserId(operator.userId()));
        this.operatorRole = (operator.role() == null)
                ? TicketApprovalService.ROLE_NONE : operator.role().name();
        if (suspendedAtEpochSecond <= 0L) {
            throw new IllegalArgumentException("suspendedAt 须为正（注入时钟）: " + suspendedAtEpochSecond);
        }
        if (ttlSeconds <= 0L) {
            throw new IllegalArgumentException("ttlSeconds 须为正: " + ttlSeconds);
        }
        if (reservedAuditRows < 1) {
            throw new IllegalArgumentException("reservedAuditRows 须 >= 1: " + reservedAuditRows);
        }
        this.suspendedAtEpochSecond = suspendedAtEpochSecond;
        this.ttlSeconds = ttlSeconds;
        this.reservedAuditRows = reservedAuditRows;
        this.chainStatus = WorkflowStatus.AWAITING_APPROVAL;
        this.planeStatus = WorkflowStatus.AWAITING_APPROVAL;
    }

    /**
     * 登记一条挂起。
     *
     * <p>调用方必须已经由工作流引擎把链推到 {@code AWAITING_APPROVAL}：本件不推进链，
     * 只<b>记录</b>链已挂起。若在此处再推链，就形成第二条链层写路径。</p>
     */
    public static ApprovalSuspension open(WorkflowRun run,
                                          String draftId,
                                          String sessionId,
                                          AuthContext operator,
                                          long epochSecond,
                                          long ttlSeconds,
                                          int reservedAuditRows) {
        Objects.requireNonNull(run, "run 不可为空");
        return new ApprovalSuspension(run, draftId, sessionId, operator,
                epochSecond, ttlSeconds, reservedAuditRows);
    }

    /** 关联位统一校核（长度上限复用 {@code ExecutionRecord.MAX_CORRELATION_LENGTH}）。 */
    private static String requireShort(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不可为空");
        }
        if (value.length() > ExecutionRecord.MAX_CORRELATION_LENGTH) {
            throw new IllegalArgumentException(field + " 超关联位上限 "
                    + ExecutionRecord.MAX_CORRELATION_LENGTH + "，实取 " + value.length());
        }
        return value;
    }

    // ───────────────────── 绑定半区（只读） ─────────────────────

    public String suspensionId() {
        return suspensionId;
    }

    public String instanceId() {
        return instanceId;
    }

    public String recordId() {
        return recordId;
    }

    public String draftId() {
        return draftId;
    }

    public String sessionId() {
        return sessionId;
    }

    public String operatorUserId() {
        return operatorUserId;
    }

    public String operatorRole() {
        return operatorRole;
    }

    public long suspendedAtEpochSecond() {
        return suspendedAtEpochSecond;
    }

    public long ttlSeconds() {
        return ttlSeconds;
    }

    /** 本条挂起全程预计占用的审计行数（容量预留位，见账件的 {@code hasCapacity}）。 */
    public int reservedAuditRows() {
        return reservedAuditRows;
    }

    // ───────────────────── 推进半区（同步） ─────────────────────

    /** 是否已超裁决时限（口径同库面，闭区间取真）。 */
    public synchronized boolean expiredAt(long nowEpochSecond) {
        if (nowEpochSecond <= 0L) {
            throw new IllegalArgumentException("now 须为正（注入时钟）: " + nowEpochSecond);
        }
        return TicketDraftStatus.PENDING_APPROVAL.expiredAt(
                Instant.ofEpochSecond(suspendedAtEpochSecond), ttlSeconds,
                Instant.ofEpochSecond(nowEpochSecond));
    }

    /** 是否已作出生效裁决（注意：生效指库面裁决成立，不含推进段闭合）。 */
    public synchronized boolean decided() {
        return decisionAction != null;
    }

    /** 是否存在待推进欠账（挂起段未闭合<b>或</b>裁决后推进未闭合，皆算）。 */
    public synchronized boolean awaitingResume() {
        return resumePending;
    }

    /**
     * 本条挂起是否已完全闭合（裁决生效<b>且</b>推进无欠账）。
     *
     * <p>刻意不等于 {@code !resumePending}：正常挂起中（尚未裁决）时 {@code resumePending}
     * 亦为假，若只看欠账位就会把「正在待办」误判成「已闭合」，恢复段将永远无事可做。</p>
     */
    public synchronized boolean closed() {
        return decisionAction != null && !resumePending;
    }

    /** 推进段是否已闭合（不论有没有裁决；恢复与重试续办的共用前置位）。 */
    public synchronized boolean converged() {
        return !resumePending;
    }

    /** 生命周期态（五值，全部由两个半区推导，禁外部另设一套）。 */
    public synchronized String state() {
        if (decisionAction == null) {
            return resumePending ? STATE_SUSPEND_UNCLOSED : STATE_SUSPENDED;
        }
        if (resumePending) {
            return STATE_AWAITING_RESUME;
        }
        return decisionAction == TicketApprovalService.ApprovalAction.APPROVE
                ? STATE_APPROVED_CLOSED : STATE_REJECTED_CLOSED;
    }

    /** 链实例引用（包内只读；恢复段据此推链，禁外部拿它绕过编排件改状态）。 */
    WorkflowRun runRef() {
        return run;
    }

    public synchronized TicketApprovalService.ApprovalAction decisionAction() {
        return decisionAction;
    }

    public synchronized long decidedAtEpochSecond() {
        return decidedAtEpochSecond;
    }

    public synchronized ApprovalReasonDigest reasonDigest() {
        return reasonDigest;
    }

    public synchronized String decisionReasonCode() {
        return decisionReasonCode;
    }

    public synchronized WorkflowStatus chainStatus() {
        return chainStatus;
    }

    public synchronized WorkflowStatus planeStatus() {
        return planeStatus;
    }

    public synchronized String lastFailureReason() {
        return lastFailureReason;
    }

    public synchronized int resumeAttempts() {
        return resumeAttempts;
    }

    public synchronized ApprovalFollowUpPort.FollowUpVerdict followUpVerdict() {
        return followUpVerdict;
    }

    public synchronized String followUpReference() {
        return followUpReference;
    }

    public synchronized String followUpNote() {
        return followUpNote;
    }

    /** 库面裁决生效（推进段随后单独记账，故此处不闭合）。 */
    synchronized void markDecisionApplied(TicketApprovalService.ApprovalAction action,
                                          long epochSecond,
                                          String reasonCode,
                                          ApprovalReasonDigest digest) {
        Objects.requireNonNull(action, "action 不可为空");
        if (decisionAction != null) {
            throw new IllegalStateException("裁决已生效，禁改写: " + decisionAction);
        }
        if (epochSecond < suspendedAtEpochSecond) {
            throw new IllegalArgumentException("生效时刻早于挂起时刻: " + epochSecond
                    + " < " + suspendedAtEpochSecond);
        }
        this.decisionAction = action;
        this.decidedAtEpochSecond = epochSecond;
        this.decisionReasonCode = reasonCode;
        this.reasonDigest = digest == null ? ApprovalReasonDigest.EMPTY : digest;
        this.resumePending = true;
    }

    /** 推进段闭合（两平面落点由调用方回读实值传入，禁由本件猜测）。 */
    synchronized void markAdvanced(WorkflowStatus chain, WorkflowStatus plane) {
        Objects.requireNonNull(chain, "chain 不可为空");
        Objects.requireNonNull(plane, "plane 不可为空");
        this.chainStatus = chain;
        this.planeStatus = plane;
        this.resumePending = false;
        this.lastFailureReason = null;
    }

    /** 推进段未闭合：保留待恢复位并累计尝试数。 */
    synchronized void markAdvanceFailed(String reasonCode, WorkflowStatus chain, WorkflowStatus plane) {
        if (!ApprovalFlowReason.isKnown(reasonCode)) {
            throw new IllegalArgumentException("推进失败原因越出封闭集: " + reasonCode);
        }
        this.resumePending = true;
        this.lastFailureReason = reasonCode;
        this.resumeAttempts++;
        if (chain != null) {
            this.chainStatus = chain;
        }
        if (plane != null) {
            this.planeStatus = plane;
        }
    }

    /** 续办段结论。 */
    synchronized void markFollowUp(ApprovalFollowUpPort.FollowUpVerdict verdict,
                                   String reference,
                                   String note) {
        Objects.requireNonNull(verdict, "verdict 不可为空");
        this.followUpVerdict = verdict;
        this.followUpReference = reference;
        this.followUpNote = note;
    }

    /** 两平面是否已与本记录一致（自校位；不等即说明有欠账）。 */
    public synchronized boolean aligned(WorkflowStatus chainNow, WorkflowStatus planeNow) {
        return chainNow != null && chainNow == planeNow
                && chainNow == chainStatus && planeNow == planeStatus;
    }

    /** 单行台账（文档与证据同源；禁含理由原文）。 */
    public synchronized String stateLine() {
        return suspensionId + '|' + instanceId + '|' + draftId
                + '|' + state()
                + "|chain=" + chainStatus.name()
                + "|plane=" + planeStatus.name()
                + "|resumePending=" + resumePending
                + "|attempts=" + resumeAttempts
                + "|decision=" + (decisionAction == null ? "-" : decisionAction.name())
                + "|reason=" + (decisionReasonCode == null ? "-" : decisionReasonCode)
                + "|digest=" + reasonDigest.describe()
                + "|follow=" + (followUpVerdict == null ? "-" : followUpVerdict.name());
    }
}
