package com.zl.d69.approval.flow;

import com.zl.d69.access.AuthContext;
import com.zl.d69.access.AuthRole;
import com.zl.d69.access.PermissionScope;
import com.zl.d69.approval.TicketApprovalService;
import com.zl.d69.statemachine.InMemoryStateMachineStore;
import com.zl.d69.statemachine.WorkflowStateMachine;
import com.zl.d69.workflow.NodeOutcome;
import com.zl.d69.workflow.WorkflowNode;
import com.zl.d69.workflow.WorkflowPorts;
import com.zl.d69.workflow.WorkflowRequest;
import com.zl.d69.workflow.WorkflowRun;
import com.zl.d69.workflow.WorkflowStatus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/**
 * 审批流测试支撑件（本代唯一的挂起现场构造位）。
 *
 * <p><b>为什么不复用 {@code com.zl.d69.workflow.ScriptedWorkflowPorts}</b>：它的常量与实现都是
 * 包级可见，跨包不可见（实测：{@code USER/ADMIN/request()/workflow()} 均在
 * {@code com.zl.d69.workflow} 测试包内）。跨包复制一份会造出两套端口桩，
 * 故本代在自己的包内自建，桩的语义与本代需求（只关心 {@code decideApproval}）对齐。</p>
 *
 * <p><b>桩的三条纪律</b>（被 {@code ApprovalFlowGuardTest} 交叉核对）：</p>
 * <ol>
 *   <li>每次端口调用都记进 {@link ScriptedPorts#invocations}，用以证明「编排件只调
 *       {@code decideApproval}，不碰其余四个方法」；</li>
 *   <li>裁决结论按脚本队列出牌，队列空则回落 {@code ALLOWED}——避免各测试类为无关调用补脚本；</li>
 *   <li>时钟一律由测试显式传入（{@link #T0} 起算），本件不调用系统时钟。</li>
 * </ol>
 */
final class ApprovalFlowFixtures {

    /** 注入时钟基准（固定值，禁 {@code Instant.now()}）。 */
    static final long T0 = 1_780_000_000L;

    /** 与 {@code application.yml} 的 {@code ttl-seconds} 默认值同源（86400）。 */
    static final long TTL_YML = 86_400L;

    /** 草稿锚（合成值，前缀 {@code TD-} 便于与真库数据区分）。 */
    static final String DRAFT = "TD-D69FLOW0001";

    /** 会话锚。 */
    static final String SESSION = "SS-D69FLOW01";

    /** 链实例标识（合成值）。 */
    static final String INSTANCE = "D69W-FLOW-INSTANCE-01";

    private ApprovalFlowFixtures() {
    }

    // ───────────────────────── 主体 ─────────────────────────

    static AuthContext admin() {
        return new AuthContext("U-ADMIN-D69FLOW", "T-ONE", "D-AIOPS", Set.of("*"), AuthRole.ADMIN);
    }

    static AuthContext user() {
        return new AuthContext("U-USER-D69FLOW", "T-ONE", "D-OPS", Set.of("DEV-1"), AuthRole.USER);
    }

    /** 角色是 ADMIN 但用户名为空（服务端未解析出主体的形态，必须被拦）。 */
    static AuthContext adminWithoutUserId() {
        return new AuthContext("   ", "T-ONE", "D-AIOPS", Set.of("*"), AuthRole.ADMIN);
    }

    // ───────────────────────── 链实例 ─────────────────────────

    /** 构造一条已挂起在人工审批位的链（与 {@code DeviceIssueWorkflow} 高风险分支同型留痕）。 */
    static WorkflowRun awaitingRun(String instanceId) {
        return new WorkflowRun(instanceId, "REQ-" + instanceId, WorkflowNode.AUTHZ)
                .record(WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, "principal=admin")
                .record(WorkflowNode.CLASSIFY, NodeOutcome.ACCEPTED, "category=hardware")
                .record(WorkflowNode.EVIDENCE, NodeOutcome.ACCEPTED, "hits=3")
                .record(WorkflowNode.RISK, NodeOutcome.SUSPENDED, "risk=HIGH")
                .transition(WorkflowStatus.AWAITING_APPROVAL);
    }

    /** 未挂起的链（停在 {@code IN_PROGRESS}，用于验证挂起段的链态前置）。 */
    static WorkflowRun inProgressRun(String instanceId) {
        return new WorkflowRun(instanceId, "REQ-" + instanceId, WorkflowNode.AUTHZ)
                .record(WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, "principal=admin");
    }

    /** 已终态的链（用于验证挂起段拒绝在终态上登记）。 */
    static WorkflowRun terminalRun(String instanceId) {
        return awaitingRun(instanceId).transition(WorkflowStatus.ANSWERED);
    }

    /** 七分量请求（仅用于端口桩入参，本代编排件不消费）。 */
    static WorkflowRequest request(String runId) {
        return new WorkflowRequest(runId, "SN-D69FLOW", "MODEL-X", "E-7012",
                "设备重启后无法联网", "RK-" + runId, T0);
    }

    // ───────────────────────── 端口桩 ─────────────────────────

    /**
     * 脚本化端口：记录调用序列，按队列出牌裁决结论。
     *
     * <p>{@link #thrower} 用于注入「审计不可用」等异常，验证编排件不吞异常、也不误判生效。</p>
     */
    static final class ScriptedPorts implements WorkflowPorts {

        /** 全部端口调用序列（方法名，顺序即调用序）。 */
        final List<String> invocations = new ArrayList<>();
        /** 裁决命令序列（用于核对 draftId／action／actor／epoch 是否同源）。 */
        final List<WorkflowPorts.ApprovalCommand> approvalCalls = new ArrayList<>();
        /** 预置裁决结论队列。 */
        final Deque<WorkflowPorts.ApprovalResult> verdicts = new ArrayDeque<>();
        /** 队列耗尽后的回落结论。 */
        WorkflowPorts.ApprovalResult fallback =
                new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.ALLOWED,
                        "SUCCESS", "AA-SCRIPT-0001");
        /** 非空则裁决调用直接抛出。 */
        RuntimeException thrower;

        @Override
        public PrincipalResolution resolvePrincipal(WorkflowRequest req) {
            invocations.add("resolvePrincipal");
            return PrincipalResolution.anonymous();
        }

        @Override
        public PermissionScope scopeOf(AuthContext context) {
            invocations.add("scopeOf");
            return null;
        }

        @Override
        public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
            invocations.add("retrieveEvidence");
            return EvidenceResolution.empty();
        }

        @Override
        public DraftResult writeDraft(DraftCommand command, AuthContext context) {
            invocations.add("writeDraft");
            return null;
        }

        @Override
        public ApprovalResult decideApproval(ApprovalCommand command) {
            invocations.add("decideApproval");
            approvalCalls.add(command);
            if (thrower != null) {
                throw thrower;
            }
            return verdicts.isEmpty() ? fallback : verdicts.removeFirst();
        }

        int approvalCallCount() {
            return approvalCalls.size();
        }

        List<String> nonApprovalInvocations() {
            List<String> out = new ArrayList<>();
            for (String name : invocations) {
                if (!"decideApproval".equals(name)) {
                    out.add(name);
                }
            }
            return out;
        }
    }

    /** 续办动作位桩。 */
    static final class ScriptedFollowUp implements ApprovalFollowUpPort {

        final List<FollowUpCommand> commands = new ArrayList<>();
        FollowUpVerdict verdict = FollowUpVerdict.DISABLED;
        String reference = "FT-D69FLOW-0001";
        String note = "script";
        RuntimeException thrower;

        @Override
        public FollowUpResult execute(FollowUpCommand command) {
            commands.add(command);
            if (thrower != null) {
                throw thrower;
            }
            return switch (verdict) {
                case EXECUTED -> FollowUpResult.executed(reference);
                case DISABLED -> FollowUpResult.disabled();
                case FAILED -> FollowUpResult.failed(note == null ? "STUB" : note);
            };
        }

        void succeed(String ref) {
            this.verdict = FollowUpVerdict.EXECUTED;
            this.reference = ref;
        }

        void fail(String why) {
            this.verdict = FollowUpVerdict.FAILED;
            this.note = why;
        }

        /** EXECUTED 但引用缺失（本代视为失败）。 */
        void executedWithoutReference() {
            this.verdict = FollowUpVerdict.EXECUTED;
            this.reference = "  ";
        }

        int callCount() {
            return commands.size();
        }
    }

    // ───────────────────────── 现场 ─────────────────────────

    // ───────────────────────── 存储故障桩 ─────────────────────────

    /**
     * 存储端口故障桩：只坏 {@code compareAndSwap}（恒返 {@code false}，等价后端写失败或并发抢先），
     * 其余方法全量透传内存实现。
     *
     * <p>为什么坏 CAS 而不是坏读：坏 {@code find} 会让状态机在「登记失败但记录不可读」处直接抛
     * {@link IllegalStateException}（那是存储契约被破坏，不是后端不可用），无法表达
     * 「写不进去但读得到」这一真实故障形态。</p>
     */
    static final class FlakyStore implements com.zl.d69.statemachine.StateMachineStore {

        private final InMemoryStateMachineStore delegate = new InMemoryStateMachineStore();
        boolean writeBroken;
        int casAttempts;

        @Override
        public java.util.Optional<com.zl.d69.statemachine.ExecutionRecord> find(String recordId) {
            return delegate.find(recordId);
        }

        @Override
        public boolean register(com.zl.d69.statemachine.ExecutionRecord initial) {
            return delegate.register(initial);
        }

        @Override
        public boolean compareAndSwap(com.zl.d69.statemachine.ExecutionRecord expected,
                                      com.zl.d69.statemachine.ExecutionRecord next,
                                      String newEventId) {
            casAttempts++;
            if (writeBroken) {
                return false;
            }
            return delegate.compareAndSwap(expected, next, newEventId);
        }

        @Override
        public boolean isEventApplied(String recordId, String eventId) {
            return delegate.isEventApplied(recordId, eventId);
        }

        @Override
        public List<com.zl.d69.statemachine.ExecutionRecord> history(String recordId) {
            return delegate.history(recordId);
        }

        @Override
        public int size() {
            return delegate.size();
        }
    }

    // ───────────────────────── 现场 ─────────────────────────

    /**
     * 挂起现场：账＋端口桩＋续办桩＋状态机＋链，一次构造到位。
     *
     * <p>{@link #suspend()} 之后 {@link #suspensionId} 才有值；未挂起时为空串。</p>
     */
    static final class Harness {

        final ScriptedPorts ports = new ScriptedPorts();
        /** 续办桩；{@code null} 表示现场用的是生产默认桩（见 {@link #harnessDisabledPort()}）。 */
        final ScriptedFollowUp followUp;
        final ApprovalAuditTrail trail = new ApprovalAuditTrail();
        /** 故障存储位；非空即可切断写面（{@link #flakyStore} 现场专用）。 */
        final FlakyStore flakyStore;
        final com.zl.d69.statemachine.StateMachineStore store;
        final WorkflowStateMachine machine;
        final WorkflowRun run;
        final ApprovalFlowLedger ledger;
        final long ttlSeconds;
        String suspensionId = "";

        Harness(String instanceId, long ttlSeconds, ScriptedFollowUp scripted,
                FlakyStore flaky) {
            this.ttlSeconds = ttlSeconds;
            this.followUp = scripted;
            this.flakyStore = flaky;
            this.store = flaky == null ? new InMemoryStateMachineStore() : flaky;
            this.machine = new WorkflowStateMachine(store);
            this.run = awaitingRun(instanceId);
            this.ledger = new ApprovalFlowLedger(ports, machine, trail,
                    scripted == null ? new ApprovalDisabledFollowUpPort() : scripted, ttlSeconds);
        }

        /** 挂起登记并记下标识（多数用例的第一步）。 */
        ApprovalFlowResult suspend() {
            ApprovalFlowResult result = ledger.suspend(run, DRAFT, SESSION, admin(), T0);
            if (result.suspensionId() != null) {
                this.suspensionId = result.suspensionId();
            }
            return result;
        }

        ApprovalFlowResult suspendOn(WorkflowRun target, String draftId, long epochSecond) {
            ApprovalFlowResult result = ledger.suspend(target, draftId, SESSION, admin(), epochSecond);
            if (result.suspensionId() != null) {
                this.suspensionId = result.suspensionId();
            }
            return result;
        }

        ApprovalFlowResult suspendAt(long epochSecond, AuthContext operator) {
            ApprovalFlowResult result = ledger.suspend(run, DRAFT, SESSION, operator, epochSecond);
            if (result.suspensionId() != null) {
                this.suspensionId = result.suspensionId();
            }
            return result;
        }

        ApprovalFlowResult decide(TicketApprovalService.ApprovalAction action,
                                  AuthContext actor,
                                  long now,
                                  String reason) {
            return ledger.decide(suspensionId, action, actor, now, reason);
        }

        ApprovalFlowResult decideOn(String id, TicketApprovalService.ApprovalAction action,
                                    long now, String reason) {
            return ledger.decide(id, action, admin(), now, reason);
        }

        ApprovalFlowResult approve(String reason) {
            return decide(TicketApprovalService.ApprovalAction.APPROVE, admin(), T0 + 60L, reason);
        }

        ApprovalFlowResult reject(String reason) {
            return decide(TicketApprovalService.ApprovalAction.REJECT, admin(), T0 + 60L, reason);
        }

        ApprovalFlowResult resume(AuthContext actor, long now) {
            return ledger.resume(suspensionId, actor, now);
        }

        ApprovalSuspension suspension() {
            return ledger.find(suspensionId);
        }

        ApprovalSuspension suspensionOf(String id) {
            return ledger.find(id);
        }

        /** 在册挂起数（账的容量现场）。 */
        int liveCount() {
            return ledger.liveCount();
        }

        /** 同源对账结果（空＝三平面无分叉）。 */
        List<String> selfCheck() {
            return ledger.selfCheck();
        }

        /** 分叉笔数。 */
        int divergenceCount() {
            return ledger.divergenceCount();
        }

        WorkflowStatus chain() {
            return run.status();
        }

        WorkflowStatus plane() {
            return machine.current(suspension().recordId())
                    .map(com.zl.d69.statemachine.ExecutionRecord::status).orElse(null);
        }

        WorkflowStatus planeOf(String recordId) {
            return machine.current(recordId)
                    .map(com.zl.d69.statemachine.ExecutionRecord::status).orElse(null);
        }

        /** 该链在账上的全部行（按序）。 */
        List<ApprovalAuditTrail.Entry> rows() {
            return trail.ofDraft(DRAFT);
        }

        List<String> actions() {
            List<String> out = new ArrayList<>();
            for (ApprovalAuditTrail.Entry entry : rows()) {
                out.add(entry.action());
            }
            return out;
        }

        /** 端口只被裁决调用过（其余四方法零命中）。 */
        boolean portsOnlyApproval() {
            return ports.nonApprovalInvocations().isEmpty();
        }

        /** 切断／恢复写面（故障注入开关）。 */
        void breakWrites(boolean broken) {
            if (flakyStore == null) {
                throw new IllegalStateException("本现场未挂故障存储桩");
            }
            flakyStore.writeBroken = broken;
        }

        /**
         * 由「他方」直接把平面推进一格（模拟并发对手已推，或运维手工补推）。
         */
        void pushPlane(com.zl.d69.statemachine.StateEventKind kind,
                       NodeOutcome outcome,
                       long epochSecond) {
            ApprovalSuspension s = suspension();
            com.zl.d69.statemachine.ExecutionRecord base = machine.current(s.recordId()).orElseThrow();
            machine.submit(s.recordId(), new com.zl.d69.statemachine.StateEvent(
                    "SE-DIRECT-" + kind.name(), base.lastEventSeq() + 1L, kind,
                    WorkflowNode.APPROVAL, outcome, SESSION, s.draftId(), null, null, epochSecond));
        }

        void pushPlaneOf(String id, com.zl.d69.statemachine.StateEventKind kind,
                         NodeOutcome outcome, long epochSecond) {
            this.suspensionId = id;
            pushPlane(kind, outcome, epochSecond);
        }
    }

    /** 默认时限＋桩续办的现场（续办桩默认结论＝DISABLED，与生产默认语义同形）。 */
    static Harness harness() {
        return new Harness(INSTANCE, TTL_YML, new ScriptedFollowUp(), null);
    }

    /** 指定续办桩的现场（桩同时作为账的端口，禁出现「桩与账两套对象」）。 */
    static Harness harness(ScriptedFollowUp scripted) {
        return new Harness(INSTANCE, TTL_YML, scripted, null);
    }

    /** 生产默认续办桩（{@link ApprovalDisabledFollowUpPort}）的现场，用于证「不接续办也能闭环」。 */
    static Harness harnessDisabledPort() {
        return new Harness(INSTANCE, TTL_YML, null, null);
    }

    /** 指定时限的现场（过期用例用）。 */
    static Harness harnessWithTtl(long ttlSeconds) {
        return new Harness(INSTANCE, ttlSeconds, new ScriptedFollowUp(), null);
    }

    /** 指定链实例与时限的现场（多挂起共存用例用）。 */
    static Harness harness(String instanceId, long ttlSeconds) {
        return new Harness(instanceId, ttlSeconds, new ScriptedFollowUp(), null);
    }

    /** 挂故障存储桩的现场（恢复失败用例用；{@link Harness#breakWrites(boolean)} 控制开关）。 */
    static Harness harnessFlaky() {
        return new Harness(INSTANCE, TTL_YML, new ScriptedFollowUp(), new FlakyStore());
    }


    /** 已挂起的现场（一步到位，减少每个用例的样板）。 */
    static Harness suspended() {
        Harness h = harness();
        ApprovalFlowResult result = h.suspend();
        if (result.outcome() != ApprovalFlowOutcome.SUSPENDED) {
            throw new IllegalStateException("挂起现场构造失败: " + result.traceLine());
        }
        return h;
    }

    /** 库面既有原因码字面（测试引用常量而非字符串，防手抄漂移）。 */
    static String inherited(String which) {
        return switch (which) {
            case "admin" -> TicketApprovalService.REASON_ADMIN_REQUIRED;
            case "expired" -> TicketApprovalService.REASON_DRAFT_EXPIRED;
            case "decided" -> TicketApprovalService.REASON_ALREADY_DECIDED;
            case "absent" -> TicketApprovalService.REASON_DRAFT_NOT_FOUND;
            case "state" -> TicketApprovalService.REASON_SOURCE_STATE_INVALID;
            case "context" -> TicketApprovalService.REASON_CONTEXT_MISSING;
            default -> throw new IllegalArgumentException("未知继承位: " + which);
        };
    }
}
