package com.zl.d74.approval.flow;

import com.zl.d74.access.AuthContext;
import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.approval.flow.ApprovalAuditTrail.AuditIntent;
import com.zl.d74.approval.flow.ApprovalAuditTrail.AuditOverflowException;
import com.zl.d74.approval.flow.ApprovalAuditTrail.Entry;
import com.zl.d74.approval.flow.ApprovalFlowReason;
import com.zl.d74.approval.flow.ApprovalFlowResult;
import com.zl.d74.approval.flow.ApprovalFlowResult.ApprovalFlowPhase;
import com.zl.d74.approval.flow.ApprovalFollowUpPort.FollowUpCommand;
import com.zl.d74.approval.flow.ApprovalFollowUpPort.FollowUpResult;
import com.zl.d74.approval.flow.ApprovalFollowUpPort.FollowUpVerdict;
import com.zl.d74.approval.flow.ApprovalReasonDigest;
import com.zl.d74.approval.flow.ApprovalSuspension;
import com.zl.d74.statemachine.ExecutionRecord;
import com.zl.d74.statemachine.StateEvent;
import com.zl.d74.statemachine.StateEventKind;
import com.zl.d74.statemachine.WorkflowStateMachine;
import com.zl.d74.tool.draft.IdempotencyKeyFactory;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowRun;
import com.zl.d74.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 审批<b>暂停—恢复编排件</b>（本代主件：工单草稿进入人工审批后暂停；批准继续，驳回结束并保留理由）。
 *
 * <h2>本件解决的具体问题</h2>
 * <p>本模块此前存在<b>三个互不引用的平面</b>（实测见 {@code 扫描留痕.md} §六）：
 * 链层（{@code WorkflowRun}／{@code DeviceIssueWorkflow}）、状态机层（{@code WorkflowStateMachine}
 * ＋ 14 行迁移表）、库面层（{@code TicketApprovalService}＋草稿表／审计表）。
 * 链会停在 {@code AWAITING_APPROVAL}，状态机有 {@code SUSPEND/GRANT/REFUSE} 三个事件，
 * 库面有完整的裁决与凭证——但<b>没有任何一处把三者绑成一笔</b>：
 * 批准后链不会继续，驳回后理由无处回溯，恢复失败无法被观测，
 * 而 {@code resume} 一词在全仓 main 侧命中 <b>0 件</b>。本件就是这条缺失的边。</p>
 *
 * <h2>判定序（顺序即语义，改动顺序会改结论）</h2>
 * <ol>
 *   <li>入参违规 → {@link IllegalArgumentException}（与既有件同型，不混用异常口径）；</li>
 *   <li>无挂起锚 → {@code NOT_SUSPENDED}，端口零调用、审计零行（无草稿可绑，不编造锚）；</li>
 *   <li>已裁决 → {@code DUPLICATE_DECISION}，端口零调用；</li>
 *   <li>审计容量不足 → {@code ADVANCE_FAILED}＋{@code AUDIT_OVERFLOW}，端口零调用
 *       （<b>先验凭证再产生业务副作用</b>，对齐库面「审计写失败即回滚业务」的取舍）；</li>
 *   <li>主体非管理员 → {@code UNAUTHORIZED}＋{@code ADMIN_REQUIRED}，端口零调用
 *       （同引擎 {@code submitApproval} 的「拒绝不触库」纪律）；</li>
 *   <li>挂起超期 → {@code EXPIRED}＋{@code DRAFT_EXPIRED}，端口零调用，<b>三平面一律不动</b>
 *       （沿库面「只拒不改状态」口径）；</li>
 *   <li>端口裁决：{@code BACKEND_FAIL} → {@code ADVANCE_FAILED}（可整笔重试）；
 *       {@code CONFLICT} → 必须回读 {@code resultCodeName} 分流
 *       （实测 {@code ServiceBackedWorkflowPorts.verdictOfFailure} 把
 *       {@code TICKET_DRAFT_EXPIRED} 与 {@code TICKET_DRAFT_CONFLICT} <b>折叠为同一个 CONFLICT</b>，
 *       故只看 verdict 会把「过期」误判成「重复」）；</li>
 *   <li>生效段：状态机事件（{@code GRANT/REFUSE}）→ 链层（唯一一次 record＋transition）
 *       → 续办段（仅批准）。</li>
 * </ol>
 *
 * <h2>恢复段为什么不能再调端口</h2>
 * <p>库面草稿状态是<b>终态不可逆</b>的（{@code TicketDraftStatus.terminal()}）。
 * 若恢复时重下裁决，第二次必然落 {@code ALREADY_DECIDED}/{@code CONFLICT}，
 * 于是「恢复」永远失败——这是把「重试」误用成「重下」的经典事故。
 * 本件在生效瞬间即写 {@code decisionApplied}，恢复段只重推平面（判定见 {@link #resume}）。</p>
 *
 * <h2>本件的边界（不做的事）</h2>
 * <ul>
 *   <li>不调 {@code DeviceIssueWorkflow.submitApproval}：那会第二次调用裁决端口，形成双写
 *       （由守卫用例锁定本包内 {@code submitApproval(} 命中数为 0）；两条通道的分工登记在文档；</li>
 *   <li>不引 DB：本件只依赖 {@link WorkflowPorts} 抽象；真实库面对应 {@code ServiceBackedWorkflowPorts}，
 *       本代不做 DB 写面验证（待裁 Q-5，标 {@code NOT RUN}）；</li>
 *   <li>不新建表、不改 {@code ResultCode}/{@code ToolOutcome}/{@code WorkflowStatus}/迁移表；</li>
 *   <li>不取系统时钟：时刻一律由入参注入（同 D64 引擎纪律，由守卫锁定）。</li>
 * </ul>
 */
public final class ApprovalFlowLedger {

    /** 在册挂起上限（同 {@code DeviceIssueWorkflow.MAX_LIVE_RUNS} 的可用性侧处置：满即拒新）。 */
    public static final int MAX_LIVE_SUSPENSIONS = 256;

    /** 一笔挂起—裁决—恢复—续办闭环预计占用的审计行数（容量预留位）。 */
    public static final int AUDIT_ROWS_PER_CYCLE = 4;

    /** 事件标识前缀（与 D65 测试件同型命名，禁与链实例标识混用）。 */
    public static final String EVENT_PREFIX = "SE-";

    private final WorkflowPorts ports;
    private final WorkflowStateMachine machine;
    private final ApprovalAuditTrail trail;
    private final ApprovalFollowUpPort followUpPort;
    private final long ttlSeconds;

    private final ConcurrentMap<String, ApprovalSuspension> suspensions = new ConcurrentHashMap<>();

    private final AtomicInteger suspendCount = new AtomicInteger();
    private final AtomicInteger duplicateSuspendCount = new AtomicInteger();
    private final AtomicInteger approvedCount = new AtomicInteger();
    private final AtomicInteger rejectedCount = new AtomicInteger();
    private final AtomicInteger duplicateDecisionCount = new AtomicInteger();
    private final AtomicInteger unauthorizedCount = new AtomicInteger();
    private final AtomicInteger expiredCount = new AtomicInteger();
    private final AtomicInteger notFoundCount = new AtomicInteger();
    private final AtomicInteger advanceFailedCount = new AtomicInteger();
    private final AtomicInteger resumeAttemptCount = new AtomicInteger();
    private final AtomicInteger resumeConvergedCount = new AtomicInteger();
    private final AtomicInteger followUpExecutedCount = new AtomicInteger();
    private final AtomicInteger followUpDisabledCount = new AtomicInteger();
    private final AtomicInteger followUpFailedCount = new AtomicInteger();
    private final AtomicInteger portCallCount = new AtomicInteger();

    /**
     * @param ports        工作流端口（裁决只经此进入库面，禁直连服务）
     * @param machine      状态机（推进只经此，禁直改记录）
     * @param trail        内核审计账
     * @param followUpPort 续办动作位（为空取 {@link ApprovalDisabledFollowUpPort}）
     * @param ttlSeconds   挂起可裁决时长，须为正（同 {@code TicketApprovalService} 构造约束）
     */
    public ApprovalFlowLedger(WorkflowPorts ports,
                              WorkflowStateMachine machine,
                              ApprovalAuditTrail trail,
                              ApprovalFollowUpPort followUpPort,
                              long ttlSeconds) {
        this.ports = Objects.requireNonNull(ports, "ports 不可为空");
        this.machine = Objects.requireNonNull(machine, "machine 不可为空");
        this.trail = Objects.requireNonNull(trail, "trail 不可为空");
        this.followUpPort = followUpPort == null ? new ApprovalDisabledFollowUpPort() : followUpPort;
        if (ttlSeconds <= 0L) {
            throw new IllegalArgumentException("ttlSeconds 须为正: " + ttlSeconds);
        }
        this.ttlSeconds = ttlSeconds;
    }

    /** 时限回读位（证「时长来自装配而非硬编码」，同 {@code DeviceIssueWorkflow#windowSeconds()}）。 */
    public long ttlSeconds() {
        return ttlSeconds;
    }

    // ═════════════════════════ 段一：挂起登记 ═════════════════════════

    /**
     * 登记一次挂起（需求「工单草稿进入人工审批后暂停」）。
     *
     * <p>链必须已由引擎推到 {@code AWAITING_APPROVAL}；本件<b>不推链</b>，只绑定
     * 「链实例—状态机记录—草稿锚」并推进状态机侧的 {@code SUSPEND} 事件。
     * 同一实例同一草稿重复登记落 {@code ALREADY_SUSPENDED}（标识由哈希派生，非另设去重表）。</p>
     */
    public ApprovalFlowResult suspend(WorkflowRun run,
                                      String draftId,
                                      String sessionId,
                                      AuthContext operator,
                                      long epochSecond) {
        Objects.requireNonNull(run, "run 不可为空");
        if (draftId == null || draftId.isBlank()) {
            throw new IllegalArgumentException("draftId 不可为空（挂起必须绑定草稿锚）");
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + epochSecond);
        }
        if (operator == null || operator.userId() == null || operator.userId().isBlank()) {
            unauthorizedCount.incrementAndGet();
            return result(ApprovalFlowOutcome.UNAUTHORIZED, ApprovalFlowPhase.SUSPEND, null,
                    draftId, ApprovalFlowReason.REASON_CONTEXT_MISSING, run.status(),
                    planeStatusOf(null), false, "OPERATOR_MISSING");
        }
        if (run.status() != WorkflowStatus.AWAITING_APPROVAL) {
            return result(ApprovalFlowOutcome.SUSPEND_REJECTED_STATE, ApprovalFlowPhase.SUSPEND,
                    null, draftId, ApprovalFlowReason.REASON_SOURCE_STATE_INVALID,
                    run.status(), run.status(), false, "CHAIN_NOT_AWAITING");
        }
        if (suspensions.size() >= MAX_LIVE_SUSPENSIONS) {
            throw new IllegalStateException("在册挂起已达上限 " + MAX_LIVE_SUSPENSIONS + "，拒绝新挂起");
        }
        ApprovalSuspension probe = ApprovalSuspension.open(run, draftId, sessionId, operator,
                epochSecond, ttlSeconds, AUDIT_ROWS_PER_CYCLE);
        ApprovalSuspension existing = suspensions.putIfAbsent(probe.suspensionId(), probe);
        if (existing != null) {
            duplicateSuspendCount.incrementAndGet();
            return result(ApprovalFlowOutcome.ALREADY_SUSPENDED, ApprovalFlowPhase.SUSPEND,
                    existing.suspensionId(), existing.draftId(), null, existing.chainStatus(),
                    planeStatusOf(existing.recordId()), false, "IDEMPOTENT_HIT");
        }
        if (!trail.hasCapacity(AUDIT_ROWS_PER_CYCLE)) {
            suspensions.remove(probe.suspensionId());
            advanceFailedCount.incrementAndGet();
            return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.SUSPEND,
                    probe.suspensionId(), probe.draftId(), ApprovalFlowReason.REASON_AUDIT_OVERFLOW,
                    run.status(), planeStatusOf(probe.recordId()), false,
                    "TRAIL=" + trail.size() + "/" + ApprovalAuditTrail.MAX_ENTRIES);
        }
        AdvanceOutcome advance = advanceSuspendPlane(probe, epochSecond);
        if (advance.failed()) {
            probe.markAdvanceFailed(advance.reasonCode(), run.status(), advance.planeStatus());
            appendDenied(ApprovalAuditTrail.ACTION_RESUME, probe.draftId(), run.status(),
                    advance.planeStatus(), advance.reasonCode(), operator, epochSecond);
            advanceFailedCount.incrementAndGet();
            return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.SUSPEND,
                    probe.suspensionId(), probe.draftId(), advance.reasonCode(), run.status(),
                    advance.planeStatus(), false, advance.note());
        }
        trail.append(new AuditIntent(probe.draftId(), null, ApprovalAuditTrail.ACTION_SUSPEND,
                run.status().name(), WorkflowStatus.AWAITING_APPROVAL.name(),
                TicketApprovalService.RESULT_ALLOWED, null, operator, epochSecond));
        suspendCount.incrementAndGet();
        return result(ApprovalFlowOutcome.SUSPENDED, ApprovalFlowPhase.SUSPEND,
                probe.suspensionId(), probe.draftId(), null, run.status(),
                advance.planeStatus(), true, advance.note());
    }

    /** 挂起段的状态机推进（幂等：记录已在待办位则视为已闭合）。 */
    private AdvanceOutcome advanceSuspendPlane(ApprovalSuspension suspension,
                                               long epochSecond) {
        WorkflowStatus before = planeStatusOf(suspension.recordId());
        machine.open(suspension.recordId(), runIdOf(suspension), epochSecond, suspension.sessionId());
        ExecutionRecord base = machine.current(suspension.recordId()).orElse(null);
        if (base == null) {
            return AdvanceOutcome.fail(ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE,
                    WorkflowStatus.CREATED, "RECORD_UNREADABLE");
        }
        if (base.status() == WorkflowStatus.AWAITING_APPROVAL) {
            suspension.markAdvanced(WorkflowStatus.AWAITING_APPROVAL, base.status());
            return AdvanceOutcome.ok(base.status(), "PLANE_ALREADY_SUSPENDED");
        }
        if (!base.status().nextStates().contains(WorkflowStatus.AWAITING_APPROVAL)) {
            return AdvanceOutcome.fail(ApprovalFlowReason.REASON_PLANE_REJECTED_BY_TABLE,
                    base.status(), "PLANE_NOT_SUSPENDABLE:" + base.status().name());
        }
        try {
            WorkflowStateMachine.SubmitResult submitted = machine.submit(suspension.recordId(),
                    new StateEvent(suspendEventId(suspension), base.lastEventSeq() + 1L,
                            StateEventKind.SUSPEND, WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED,
                            suspension.sessionId(), suspension.draftId(), null, null, epochSecond));
            WorkflowStatus after = submitted.record().status();
            suspension.markAdvanced(WorkflowStatus.AWAITING_APPROVAL, after);
            return AdvanceOutcome.ok(after, "PLANE=" + submitted.outcome().name());
        } catch (WorkflowStateMachine.IllegalTransitionException ex) {
            return AdvanceOutcome.fail(ApprovalFlowReason.REASON_PLANE_REJECTED_BY_TABLE,
                    planeStatusOf(suspension.recordId()), "TABLE:" + ex.reasonCode());
        } catch (WorkflowStateMachine.VersionConflictException
                 | WorkflowStateMachine.StaleEventException
                 | WorkflowStateMachine.RecordNotFoundException ex) {
            return AdvanceOutcome.fail(ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE,
                    planeStatusOf(suspension.recordId()), ex.getClass().getSimpleName());
        }
    }

    /** 挂起事件标识：同一挂起锚恒定，故重放落状态机幂等位而非第二个终态。 */
    private static String suspendEventId(ApprovalSuspension suspension) {
        return EVENT_PREFIX + IdempotencyKeyFactory.sha256HexLower(
                suspension.suspensionId() + "|" + StateEventKind.SUSPEND.name());
    }

    /** 决策事件标识（批准／驳回各一枚，与挂起锚绑定）。 */
    private static String decisionEventId(ApprovalSuspension suspension, StateEventKind kind) {
        return EVENT_PREFIX + IdempotencyKeyFactory.sha256HexLower(
                suspension.suspensionId() + "|" + kind.name());
    }

    // ═════════════════════════ 段二：人工裁决 ═════════════════════════

    /**
     * 人侧裁决（需求「批准继续，驳回结束并保留理由」）。
     *
     * @param suspensionId 挂起标识（{@link #suspend} 产出，禁由模型或请求体构造）
     * @param action       既有封闭二值（{@code APPROVE}/{@code REJECT}，本代不新增）
     * @param actor        服务端解析主体（非管理员在判定序第 5 位拦下，端口零调用）
     * @param epochSecond  注入时钟（TTL 判定与审计时刻同源）
     * @param reasonText   理由原文——<b>只在本次调用栈内存在</b>，落账的是
     *                     {@link ApprovalReasonDigest} 三数摘要
     */
    public ApprovalFlowResult decide(String suspensionId,
                                     TicketApprovalService.ApprovalAction action,
                                     AuthContext actor,
                                     long epochSecond,
                                     String reasonText) {
        if (suspensionId == null || suspensionId.isBlank()) {
            throw new IllegalArgumentException("suspensionId 不可为空");
        }
        if (action == null) {
            throw new IllegalArgumentException("action 不可为空（既有封闭二值，禁回落）");
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + epochSecond);
        }
        ApprovalSuspension suspension = suspensions.get(suspensionId);
        if (suspension == null) {
            notFoundCount.incrementAndGet();
            return result(ApprovalFlowOutcome.NOT_SUSPENDED, ApprovalFlowPhase.DECIDE,
                    suspensionId, null, ApprovalFlowReason.REASON_SUSPENSION_NOT_FOUND,
                    null, null, false, "NO_ANCHOR");
        }
        String draftId = suspension.draftId();
        WorkflowStatus chainNow = chainStatusOf(suspension);
        WorkflowStatus planeNow = planeStatusOf(suspension.recordId());

        if (suspension.decided()) {
            duplicateDecisionCount.incrementAndGet();
            appendDenied(decisionActionOf(action), draftId, chainNow, planeNow,
                    ApprovalFlowReason.REASON_ALREADY_DECIDED, actor, epochSecond);
            return result(ApprovalFlowOutcome.DUPLICATE_DECISION, ApprovalFlowPhase.DECIDE,
                    suspensionId, draftId, ApprovalFlowReason.REASON_ALREADY_DECIDED,
                    chainNow, planeNow, false, "ALREADY_APPLIED="
                            + (suspension.decisionAction() == null ? "-" : suspension.decisionAction().name()));
        }
        if (!trail.hasCapacity(AUDIT_ROWS_PER_CYCLE)) {
            advanceFailedCount.incrementAndGet();
            return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.DECIDE,
                    suspensionId, draftId, ApprovalFlowReason.REASON_AUDIT_OVERFLOW,
                    chainNow, planeNow, false,
                    "TRAIL=" + trail.size() + "/" + ApprovalAuditTrail.MAX_ENTRIES);
        }
        if (actor == null || !actor.admin() || actor.userId() == null || actor.userId().isBlank()) {
            unauthorizedCount.incrementAndGet();
            appendDenied(decisionActionOf(action), draftId, chainNow, planeNow,
                    ApprovalFlowReason.REASON_ADMIN_REQUIRED, actor, epochSecond);
            return result(ApprovalFlowOutcome.UNAUTHORIZED, ApprovalFlowPhase.DECIDE,
                    suspensionId, draftId, ApprovalFlowReason.REASON_ADMIN_REQUIRED,
                    chainNow, planeNow, false, "ACTOR_NOT_ADMIN");
        }
        if (suspension.expiredAt(epochSecond)) {
            expiredCount.incrementAndGet();
            appendDenied(decisionActionOf(action), draftId, chainNow, planeNow,
                    ApprovalFlowReason.REASON_DRAFT_EXPIRED, actor, epochSecond);
            return result(ApprovalFlowOutcome.EXPIRED, ApprovalFlowPhase.DECIDE,
                    suspensionId, draftId, ApprovalFlowReason.REASON_DRAFT_EXPIRED,
                    chainNow, planeNow, false, "SUSPENDED_AT=" + suspension.suspendedAtEpochSecond());
        }

        WorkflowPorts.ApprovalResult portResult;
        try {
            portCallCount.incrementAndGet();
            portResult = ports.decideApproval(new WorkflowPorts.ApprovalCommand(
                    draftId, action, actor, epochSecond));
        } catch (TicketApprovalService.ApprovalAuditUnavailableException ex) {
            advanceFailedCount.incrementAndGet();
            appendDenied(decisionActionOf(action), draftId, chainNow, planeNow,
                    ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE, actor, epochSecond);
            return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.DECIDE,
                    suspensionId, draftId, ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE,
                    chainNow, planeNow, false, "AUDIT_UNAVAILABLE_ROLLED_BACK");
        } catch (RuntimeException ex) {
            advanceFailedCount.incrementAndGet();
            appendDenied(decisionActionOf(action), draftId, chainNow, planeNow,
                    ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE, actor, epochSecond);
            return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.DECIDE,
                    suspensionId, draftId, ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE,
                    chainNow, planeNow, false, "PORT_THROW=" + ex.getClass().getSimpleName());
        }
        if (portResult == null || portResult.verdict() == null) {
            advanceFailedCount.incrementAndGet();
            appendDenied(decisionActionOf(action), draftId, chainNow, planeNow,
                    ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE, actor, epochSecond);
            return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.DECIDE,
                    suspensionId, draftId, ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE,
                    chainNow, planeNow, false, "PORT_NO_RESULT");
        }
        if (portResult.verdict() != WorkflowPorts.ApprovalVerdict.ALLOWED) {
            return refusedByPort(portResult, suspension, action, actor, epochSecond);
        }

        suspension.markDecisionApplied(action, epochSecond, null,
                ApprovalReasonDigest.of(reasonText));
        trail.append(new AuditIntent(draftId, null, decisionActionOf(action),
                chainNow == null ? TicketApprovalService.STATUS_ABSENT : chainNow.name(),
                targetOf(action).name(), TicketApprovalService.RESULT_ALLOWED, null,
                actor, epochSecond));
        return advance(suspension, action, actor, epochSecond, "PORT=ALLOWED");
    }

    /** 端口非允许分支：verdict 与 resultCodeName 双读，禁只看 verdict 下结论。 */
    private ApprovalFlowResult refusedByPort(WorkflowPorts.ApprovalResult portResult,
                                             ApprovalSuspension suspension,
                                             TicketApprovalService.ApprovalAction action,
                                             AuthContext actor,
                                             long epochSecond) {
        WorkflowStatus chainNow = chainStatusOf(suspension);
        WorkflowStatus planeNow = planeStatusOf(suspension.recordId());
        String codeName = portResult.resultCodeName();
        ApprovalFlowOutcome outcome;
        String reason;
        switch (portResult.verdict()) {
            case DENIED -> {
                outcome = ApprovalFlowOutcome.UNAUTHORIZED;
                reason = ApprovalFlowReason.REASON_ADMIN_REQUIRED;
                unauthorizedCount.incrementAndGet();
            }
            case CONFLICT -> {
                // 端口把过期与重复折叠成同一个 CONFLICT，故此处必须回读码名（实测依据见类注释）。
                if (TicketApprovalService.REASON_DRAFT_EXPIRED.equals(codeName)
                        || "TICKET_DRAFT_EXPIRED".equals(codeName)) {
                    outcome = ApprovalFlowOutcome.EXPIRED;
                    reason = ApprovalFlowReason.REASON_DRAFT_EXPIRED;
                    expiredCount.incrementAndGet();
                } else if ("TICKET_DRAFT_NOT_FOUND".equals(codeName)) {
                    outcome = ApprovalFlowOutcome.NOT_SUSPENDED;
                    reason = ApprovalFlowReason.REASON_DRAFT_NOT_FOUND;
                    notFoundCount.incrementAndGet();
                } else {
                    outcome = ApprovalFlowOutcome.DUPLICATE_DECISION;
                    reason = ApprovalFlowReason.REASON_ALREADY_DECIDED;
                    duplicateDecisionCount.incrementAndGet();
                }
            }
            default -> {
                outcome = ApprovalFlowOutcome.ADVANCE_FAILED;
                reason = ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE;
                advanceFailedCount.incrementAndGet();
            }
        }
        appendDenied(decisionActionOf(action), suspension.draftId(), chainNow, planeNow,
                reason, actor, epochSecond);
        return result(outcome, ApprovalFlowPhase.DECIDE, suspension.suspensionId(),
                suspension.draftId(), reason, chainNow, planeNow, false,
                "PORT=" + portResult.verdict().name() + ",CODE=" + Objects.toString(codeName, "NONE"));
    }

    // ═════════════════════════ 段三：推进与恢复 ═════════════════════════

    /**
     * 恢复未闭合的推进段（需求「恢复失败」的可重入面）。
     *
     * <p>两条路径，互斥且都在本件内：</p>
     * <ul>
     *   <li><b>裁决未生效</b>（挂起段平面失败）：重推状态机 {@code SUSPEND}，
     *       审计补 {@code SUSPEND} 行；不调裁决端口（此时根本没有裁决）。</li>
     *   <li><b>裁决已生效</b>：只重推平面（{@code GRANT/REFUSE}＋链层），<b>禁再调端口</b>——
     *       库面终态不可逆，重下必然 {@code ALREADY_DECIDED}（类注释已登记该取舍）。</li>
     * </ul>
     */
    public ApprovalFlowResult resume(String suspensionId, AuthContext actor, long epochSecond) {
        if (suspensionId == null || suspensionId.isBlank()) {
            throw new IllegalArgumentException("suspensionId 不可为空");
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + epochSecond);
        }
        ApprovalSuspension suspension = suspensions.get(suspensionId);
        if (suspension == null) {
            notFoundCount.incrementAndGet();
            return result(ApprovalFlowOutcome.NOT_SUSPENDED, ApprovalFlowPhase.RESUME,
                    suspensionId, null, ApprovalFlowReason.REASON_SUSPENSION_NOT_FOUND,
                    null, null, false, "NO_ANCHOR");
        }
        if (actor == null || !actor.admin() || actor.userId() == null || actor.userId().isBlank()) {
            unauthorizedCount.incrementAndGet();
            return result(ApprovalFlowOutcome.UNAUTHORIZED, ApprovalFlowPhase.RESUME,
                    suspension.suspensionId(), suspension.draftId(),
                    ApprovalFlowReason.REASON_ADMIN_REQUIRED, chainStatusOf(suspension),
                    planeStatusOf(suspension.recordId()), false, "ACTOR_NOT_ADMIN");
        }
        resumeAttemptCount.incrementAndGet();
        if (!trail.hasCapacity(AUDIT_ROWS_PER_CYCLE)) {
            advanceFailedCount.incrementAndGet();
            return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.RESUME,
                    suspension.suspensionId(), suspension.draftId(),
                    ApprovalFlowReason.REASON_AUDIT_OVERFLOW, chainStatusOf(suspension),
                    planeStatusOf(suspension.recordId()), false,
                    "TRAIL=" + trail.size() + "/" + ApprovalAuditTrail.MAX_ENTRIES);
        }
        if (!suspension.awaitingResume()) {
            return result(ApprovalFlowOutcome.NOTHING_TO_RESUME, ApprovalFlowPhase.RESUME,
                    suspension.suspensionId(), suspension.draftId(), null,
                    chainStatusOf(suspension), planeStatusOf(suspension.recordId()),
                    false, "NOTHING_PENDING:" + suspension.state());
        }
        if (!suspension.decided()) {
            AdvanceOutcome advance = advanceSuspendPlane(suspension, epochSecond);
            if (advance.failed()) {
                suspension.markAdvanceFailed(advance.reasonCode(), chainStatusOf(suspension),
                        advance.planeStatus());
                advanceFailedCount.incrementAndGet();
                return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.RESUME,
                        suspension.suspensionId(), suspension.draftId(), advance.reasonCode(),
                        chainStatusOf(suspension), advance.planeStatus(), false, advance.note());
            }
            trail.append(new AuditIntent(suspension.draftId(), null, ApprovalAuditTrail.ACTION_SUSPEND,
                    WorkflowStatus.AWAITING_APPROVAL.name(), WorkflowStatus.AWAITING_APPROVAL.name(),
                    TicketApprovalService.RESULT_ALLOWED, null, actor, epochSecond));
            suspendCount.incrementAndGet();
            resumeConvergedCount.incrementAndGet();
            return result(ApprovalFlowOutcome.SUSPENDED, ApprovalFlowPhase.RESUME,
                    suspension.suspensionId(), suspension.draftId(), null,
                    chainStatusOf(suspension), advance.planeStatus(), true, advance.note());
        }
        ApprovalFlowResult outcome = advance(suspension, suspension.decisionAction(),
                actor, epochSecond, "RESUME_RETRY");
        if (outcome.effective()) {
            // 欠账真正补齐才计一次「收敛」，与 RESUME_ATTEMPT 配对即为恢复成功率。
            resumeConvergedCount.incrementAndGet();
        }
        return outcome;
    }

    /**
     * 推进段执行体（{@code decide} 生效后与 {@code resume} 共用同一实现，杜绝两处写法）。
     */
    private ApprovalFlowResult advance(ApprovalSuspension suspension,
                                       TicketApprovalService.ApprovalAction action,
                                       AuthContext actor,
                                       long epochSecond,
                                       String entryNote) {
        String draftId = suspension.draftId();
        WorkflowStatus target = targetOf(action);
        StateEventKind kind = action == TicketApprovalService.ApprovalAction.APPROVE
                ? StateEventKind.GRANT : StateEventKind.REFUSE;
        NodeOutcome stepOutcome = action == TicketApprovalService.ApprovalAction.APPROVE
                ? NodeOutcome.ACCEPTED : NodeOutcome.REJECTED_BY_POLICY;
        WorkflowStatus planeBefore = planeStatusOf(suspension.recordId());

        ExecutionRecord base = machine.current(suspension.recordId()).orElse(null);
        if (base == null) {
            return failAdvance(suspension, actor, epochSecond,
                    ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE,
                    chainStatusOf(suspension), planeBefore, "RECORD_MISSING");
        }
        if (base.status() == target) {
            // 平面已到位（上一次恢复真的写成功了）：不再提交事件，只闭合挂起位。
            return converge(suspension, action, actor, epochSecond, target,
                    base.status(), "PLANE_ALREADY_AT_TARGET");
        }
        if (!base.status().nextStates().contains(target)) {
            return failAdvance(suspension, actor, epochSecond,
                    ApprovalFlowReason.REASON_PLANE_REJECTED_BY_TABLE,
                    chainStatusOf(suspension), base.status(),
                    "TABLE_EDGE_ABSENT:" + base.status().name() + "->" + target.name());
        }
        String machineNote;
        try {
            WorkflowStateMachine.SubmitResult submitted = machine.submit(suspension.recordId(),
                    new StateEvent(decisionEventId(suspension, kind), base.lastEventSeq() + 1L,
                            kind, WorkflowNode.APPROVAL, stepOutcome, suspension.sessionId(),
                            draftId, null, null, epochSecond));
            machineNote = submitted.outcome().name();
        } catch (WorkflowStateMachine.IllegalTransitionException ex) {
            return failAdvance(suspension, actor, epochSecond,
                    ApprovalFlowReason.REASON_PLANE_REJECTED_BY_TABLE,
                    chainStatusOf(suspension), planeStatusOf(suspension.recordId()),
                    "TABLE:" + ex.reasonCode());
        } catch (WorkflowStateMachine.VersionConflictException
                 | WorkflowStateMachine.StaleEventException
                 | WorkflowStateMachine.RecordNotFoundException ex) {
            return failAdvance(suspension, actor, epochSecond,
                    ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE,
                    chainStatusOf(suspension), planeStatusOf(suspension.recordId()),
                    ex.getClass().getSimpleName());
        }
        return converge(suspension, action, actor, epochSecond, target,
                planeStatusOf(suspension.recordId()), entryNote + ",MACHINE=" + machineNote);
    }

    /** 平面到位后推链层（链层唯一一次 record＋transition），随后进入续办段。 */
    private ApprovalFlowResult converge(ApprovalSuspension suspension,
                                        TicketApprovalService.ApprovalAction action,
                                        AuthContext actor,
                                        long epochSecond,
                                        WorkflowStatus target,
                                        WorkflowStatus planeNow,
                                        String note) {
        WorkflowRun run = suspension.runRef();
        WorkflowStatus chainBefore = chainStatusOf(suspension);
        NodeOutcome stepOutcome = action == TicketApprovalService.ApprovalAction.APPROVE
                ? NodeOutcome.ACCEPTED : NodeOutcome.REJECTED_BY_POLICY;
        try {
            if (run != null && !run.status().isTerminal()) {
                run.record(WorkflowNode.APPROVAL, stepOutcome,
                        "flow=" + suspension.suspensionId() + ",digest="
                                + suspension.reasonDigest().describe());
                run.transition(target);
            }
        } catch (WorkflowRun.ReplayMismatchException | IllegalArgumentException ex) {
            return failAdvance(suspension, actor, epochSecond,
                    ApprovalFlowReason.REASON_PLANE_REJECTED_BY_TABLE,
                    run == null ? null : run.status(), planeNow,
                    "CHAIN:" + ex.getClass().getSimpleName());
        }
        WorkflowStatus chainNow = run == null ? chainBefore : run.status();
        suspension.markAdvanced(chainNow, planeNow);
        trail.append(new AuditIntent(suspension.draftId(), null, ApprovalAuditTrail.ACTION_RESUME,
                chainBefore == null ? TicketApprovalService.STATUS_ABSENT : chainBefore.name(),
                chainNow == null ? TicketApprovalService.STATUS_ABSENT : chainNow.name(),
                TicketApprovalService.RESULT_ALLOWED, null, actor, epochSecond));
        if (action == TicketApprovalService.ApprovalAction.APPROVE) {
            return runFollowUp(suspension, actor, epochSecond,
                    ApprovalFlowOutcome.RESUMED_APPROVED, note);
        }
        rejectedCount.incrementAndGet();
        return result(ApprovalFlowOutcome.CLOSED_REJECTED, ApprovalFlowPhase.ADVANCE,
                suspension.suspensionId(), suspension.draftId(), null, chainNow, planeNow,
                true, note + ",REASON=" + suspension.reasonDigest().describe());
    }

    /** 批准后续办段（失败不回滚已生效的裁决——撤销裁决会造成双终态冲突）。 */
    private ApprovalFlowResult runFollowUp(ApprovalSuspension suspension,
                                           AuthContext actor,
                                           long epochSecond,
                                           ApprovalFlowOutcome successOutcome,
                                           String note) {
        FollowUpResult fu;
        try {
            fu = followUpPort.execute(new FollowUpCommand(suspension.suspensionId(),
                    suspension.draftId(), suspension.instanceId(),
                    actor == null ? TicketApprovalService.ACTOR_ANONYMOUS : actor.userId(),
                    epochSecond));
        } catch (RuntimeException ex) {
            fu = FollowUpResult.failed(ApprovalFollowUpPort.NOTE_EXCEPTION);
        }
        if (fu == null || fu.verdict() == null) {
            fu = FollowUpResult.failed(ApprovalFollowUpPort.NOTE_NULL_RESULT);
        }
        if (fu.verdict() == FollowUpVerdict.EXECUTED
                && (fu.reference() == null || fu.reference().isBlank())) {
            fu = FollowUpResult.failed(ApprovalFollowUpPort.NOTE_MISSING_REFERENCE);
        }
        suspension.markFollowUp(fu.verdict(), fu.reference(), fu.note());
        approvedCount.incrementAndGet();
        switch (fu.verdict()) {
            case EXECUTED -> followUpExecutedCount.incrementAndGet();
            case DISABLED -> followUpDisabledCount.incrementAndGet();
            case FAILED -> followUpFailedCount.incrementAndGet();
        }
        String reason = fu.verdict() == FollowUpVerdict.FAILED
                ? ApprovalFlowReason.REASON_FOLLOW_UP_UNAVAILABLE : null;
        trail.append(new AuditIntent(suspension.draftId(), null, ApprovalAuditTrail.ACTION_FOLLOW_UP,
                WorkflowStatus.APPROVED.name(), WorkflowStatus.APPROVED.name(),
                fu.verdict() == FollowUpVerdict.FAILED
                        ? TicketApprovalService.RESULT_DENIED : TicketApprovalService.RESULT_ALLOWED,
                reason, actor, epochSecond));
        WorkflowStatus chainNow = chainStatusOf(suspension);
        return new ApprovalFlowResult(successOutcome, ApprovalFlowPhase.FOLLOW_UP,
                suspension.suspensionId(), suspension.draftId(), reason, chainNow,
                planeStatusOf(suspension.recordId()), fu.verdict(), true,
                note + ",FOLLOW=" + fu.verdict().name()
                        + (fu.note() == null ? "" : "/" + fu.note()));
    }

    /** 独立重试续办段（裁决与推进都已闭合时才允许）。 */
    public ApprovalFlowResult retryFollowUp(String suspensionId, AuthContext actor, long epochSecond) {
        if (suspensionId == null || suspensionId.isBlank()) {
            throw new IllegalArgumentException("suspensionId 不可为空");
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + epochSecond);
        }
        ApprovalSuspension suspension = suspensions.get(suspensionId);
        if (suspension == null) {
            notFoundCount.incrementAndGet();
            return result(ApprovalFlowOutcome.NOT_SUSPENDED, ApprovalFlowPhase.FOLLOW_UP,
                    suspensionId, null, ApprovalFlowReason.REASON_SUSPENSION_NOT_FOUND,
                    null, null, false, "NO_ANCHOR");
        }
        if (!suspension.decided()
                || suspension.decisionAction() != TicketApprovalService.ApprovalAction.APPROVE
                || !suspension.converged()) {
            return result(ApprovalFlowOutcome.NOTHING_TO_RESUME, ApprovalFlowPhase.FOLLOW_UP,
                    suspension.suspensionId(), suspension.draftId(), null,
                    chainStatusOf(suspension), planeStatusOf(suspension.recordId()),
                    false, "FOLLOW_UP_NOT_RETRYABLE:" + suspension.state());
        }
        if (actor == null || !actor.admin() || actor.userId() == null || actor.userId().isBlank()) {
            unauthorizedCount.incrementAndGet();
            return result(ApprovalFlowOutcome.UNAUTHORIZED, ApprovalFlowPhase.FOLLOW_UP,
                    suspension.suspensionId(), suspension.draftId(),
                    ApprovalFlowReason.REASON_ADMIN_REQUIRED, chainStatusOf(suspension),
                    planeStatusOf(suspension.recordId()), false, "ACTOR_NOT_ADMIN");
        }
        // 先减后加：runFollowUp 内部固定自增一次，此处抵消，使 approvedCount 恒等于
        // 「批准生效的挂起数」而不是「续办调用次数」——重试不该让批准数虚高。
        approvedCount.decrementAndGet();
        return runFollowUp(suspension, actor, epochSecond, ApprovalFlowOutcome.RESUMED_APPROVED,
                "FOLLOW_UP_RETRY");
    }

    private ApprovalFlowResult failAdvance(ApprovalSuspension suspension,
                                           AuthContext actor,
                                           long epochSecond,
                                           String reasonCode,
                                           WorkflowStatus chainNow,
                                           WorkflowStatus planeNow,
                                           String note) {
        suspension.markAdvanceFailed(reasonCode, chainNow, planeNow);
        advanceFailedCount.incrementAndGet();
        appendDenied(ApprovalAuditTrail.ACTION_RESUME, suspension.draftId(), chainNow, planeNow,
                reasonCode, actor, epochSecond);
        return result(ApprovalFlowOutcome.ADVANCE_FAILED, ApprovalFlowPhase.ADVANCE,
                suspension.suspensionId(), suspension.draftId(), reasonCode, chainNow, planeNow,
                false, note);
    }

    // ═════════════════════════ 只读观测 ═════════════════════════

    /** 按标识取挂起（不存在返回 {@code null}，禁造空对象冒充）。 */
    public ApprovalSuspension find(String suspensionId) {
        return suspensionId == null ? null : suspensions.get(suspensionId);
    }

    /** 在册挂起数。 */
    public int liveCount() {
        return suspensions.size();
    }

    /** 时限值回读（装配核对位）。 */
    public long resumeTtlSeconds() {
        return ttlSeconds;
    }

    /** 审计账引用（只读入口，禁由此绕开本件写链）。 */
    public ApprovalAuditTrail trail() {
        return trail;
    }

    /** 链层实时态（挂起未绑链或链已回收时为登记快照）。 */
    public WorkflowStatus chainStatusOf(ApprovalSuspension suspension) {
        if (suspension == null) {
            return null;
        }
        WorkflowRun run = suspension.runRef();
        return run == null ? suspension.chainStatus() : run.status();
    }

    /** 状态机层实时态（记录未登记返回 {@code null}，不冒充）。 */
    public WorkflowStatus planeStatusOf(String recordId) {
        if (recordId == null) {
            return null;
        }
        return machine.current(recordId).map(ExecutionRecord::status).orElse(null);
    }

    /**
     * 三平面对账（交付物②的可核对形态）。
     *
     * <p>返回不一致清单，<b>空清单＝一致</b>。逐项比较：链层实时态、状态机记录态、挂起登记快照、
     * 审计末行 {@code to_status}。之所以把审计末行也纳入，是因为「平面都对但账没记」
     * 同样是审批链上不可接受的静默差异。</p>
     */
    public List<String> selfCheck() {
        List<String> issues = new ArrayList<>();
        for (ApprovalSuspension s : suspensions.values()) {
            WorkflowStatus chain = chainStatusOf(s);
            WorkflowStatus plane = planeStatusOf(s.recordId());
            if (chain == null || plane == null) {
                issues.add("缺平面:" + s.suspensionId() + " chain=" + chain + " plane=" + plane);
                continue;
            }
            if (chain != plane) {
                issues.add("平面分叉:" + s.suspensionId() + " chain=" + chain.name()
                        + " plane=" + plane.name());
            }
            if (chain != s.chainStatus()) {
                issues.add("登记落后:" + s.suspensionId() + " now=" + chain.name()
                        + " book=" + s.chainStatus().name());
            }
            if (s.closed() && s.decided()) {
                Entry last = trail.lastOf(s.draftId(), ApprovalAuditTrail.ACTION_RESUME);
                String expected = s.decisionAction() == TicketApprovalService.ApprovalAction.APPROVE
                        ? WorkflowStatus.APPROVED.name()
                        : WorkflowStatus.REJECTED_BY_APPROVER.name();
                if (last == null || !expected.equals(last.toStatus())) {
                    issues.add("账末行不符:" + s.suspensionId() + " expect=" + expected
                            + " got=" + (last == null ? "NONE" : last.toStatus()));
                }
            }
        }
        return issues;
    }

    /** 分叉条数（观测位）。 */
    public int divergenceCount() {
        return selfCheck().size();
    }

    /**
     * 挂起台账行（文档与证据同源）。
     *
     * <p>在册容器是 {@code ConcurrentHashMap}（并发登记位），<b>不保证遍历序</b>。
     * 本方法按挂起标识升序输出，使同一现场重复导出可比对；
     * <b>时间序不在此处</b>——追责看审计账的 {@code seq}（只追加、严格 +1）。</p>
     */
    public List<String> ledgerLines() {
        List<ApprovalSuspension> live = new ArrayList<>(suspensions.values());
        live.sort(java.util.Comparator.comparing(ApprovalSuspension::suspensionId));
        List<String> lines = new ArrayList<>(live.size());
        for (ApprovalSuspension s : live) {
            lines.add(s.stateLine());
        }
        return lines;
    }

    /** 计数分布（零命中也列全，禁「空即无」）。 */
    public Map<String, Integer> counters() {
        Map<String, Integer> out = new LinkedHashMap<>();
        out.put("SUSPEND", suspendCount.get());
        out.put("SUSPEND_DUPLICATE", duplicateSuspendCount.get());
        out.put("APPROVED", approvedCount.get());
        out.put("REJECTED", rejectedCount.get());
        out.put("DUPLICATE_DECISION", duplicateDecisionCount.get());
        out.put("UNAUTHORIZED", unauthorizedCount.get());
        out.put("EXPIRED", expiredCount.get());
        out.put("SUSPENSION_NOT_FOUND", notFoundCount.get());
        out.put("ADVANCE_FAILED", advanceFailedCount.get());
        out.put("RESUME_ATTEMPT", resumeAttemptCount.get());
        out.put("RESUME_CONVERGED", resumeConvergedCount.get());
        out.put("FOLLOW_UP_EXECUTED", followUpExecutedCount.get());
        out.put("FOLLOW_UP_DISABLED", followUpDisabledCount.get());
        out.put("FOLLOW_UP_FAILED", followUpFailedCount.get());
        out.put("PORT_CALL", portCallCount.get());
        out.put("LIVE_SUSPENSIONS", suspensions.size());
        out.put("AUDIT_ROWS", trail.size());
        return out;
    }

    // ═════════════════════════ 内部小工具 ═════════════════════════

    /** 链目标态（唯一映射位；与 {@code TransitionTable} 的两条出边一致，由守卫交叉核对）。 */
    public static WorkflowStatus targetOf(TicketApprovalService.ApprovalAction action) {
        return action == TicketApprovalService.ApprovalAction.APPROVE
                ? WorkflowStatus.APPROVED : WorkflowStatus.REJECTED_BY_APPROVER;
    }

    /** 审计动作位（复用库表 {@code action} 列的封闭字面）。 */
    public static String decisionActionOf(TicketApprovalService.ApprovalAction action) {
        return action == TicketApprovalService.ApprovalAction.APPROVE
                ? ApprovalAuditTrail.ACTION_APPROVE : ApprovalAuditTrail.ACTION_REJECT;
    }

    private static String runIdOf(ApprovalSuspension suspension) {
        return "FLOW|" + suspension.instanceId();
    }

    private void appendDenied(String action,
                              String draftId,
                              WorkflowStatus from,
                              WorkflowStatus to,
                              String reasonCode,
                              AuthContext actor,
                              long epochSecond) {
        if (!trail.hasCapacity(1)) {
            return;
        }
        trail.append(new AuditIntent(draftId, null, action,
                from == null ? TicketApprovalService.STATUS_ABSENT : from.name(),
                to == null ? TicketApprovalService.STATUS_ABSENT : to.name(),
                TicketApprovalService.RESULT_DENIED, reasonCode, actor, epochSecond));
    }

    private static ApprovalFlowResult result(ApprovalFlowOutcome outcome,
                                             ApprovalFlowPhase phase,
                                             String suspensionId,
                                             String draftId,
                                             String reasonCode,
                                             WorkflowStatus chainStatus,
                                             WorkflowStatus planeStatus,
                                             boolean effective,
                                             String note) {
        return new ApprovalFlowResult(outcome, phase, suspensionId, draftId, reasonCode,
                chainStatus, planeStatus, null, effective, note);
    }

    /** 推进段的内部结果（平面态＋原因＋注记）。 */
    private record AdvanceOutcome(WorkflowStatus planeStatus, String reasonCode, String note) {

        static AdvanceOutcome ok(WorkflowStatus plane, String note) {
            return new AdvanceOutcome(plane, null, note);
        }

        static AdvanceOutcome fail(String reason, WorkflowStatus plane, String note) {
            return new AdvanceOutcome(plane, reason, note);
        }

        boolean failed() {
            return reasonCode != null;
        }
    }
}
