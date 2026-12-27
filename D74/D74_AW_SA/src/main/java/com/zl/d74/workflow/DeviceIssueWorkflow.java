package com.zl.d74.workflow;

import com.zl.d74.access.AuthContext;
import com.zl.d74.access.PermissionScope;
import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.tool.draft.IdempotencyKeyFactory;
import com.zl.d74.workflow.AgentProposal;
import com.zl.d74.workflow.RepeatPolicy;
import com.zl.d74.workflow.RiskLevel;
import com.zl.d74.workflow.WorkflowPorts;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 设备问题处理工作流引擎（鉴权 → 问题分类 → 证据检索 → 风险判断 → 回答/工单草稿 → 审批）。
 *
 * <p><b>本代边界设计（Workflow 与 Agent）的三条硬规则</b>：</p>
 * <ol>
 *   <li><b>身份与权限域不可由 Agent 提供</b>。主体只经 {@link WorkflowPorts#resolvePrincipal}
 *       由服务端解析，权限域只经 {@link WorkflowPorts#scopeOf} 取源；
 *       {@link AgentProposal} 类型上无身份字段，因此「模型自称管理员」不可表达。
 *       主体缺失、或权限域与主体不同主时，整链在首节点即止，下游节点显式记
 *       {@link NodeOutcome#NOT_REACHED}，且检索与建单端口的调用次数必须为 0（测试机器锁）。</li>
 *   <li><b>路由权在 Workflow</b>。风险级由 {@link #assessRisk} 纯函数给出，输入只有类别、
 *       命中数与归一故障码，<b>不含</b>模型输出；故模型无法靠措辞把本应审批的路径改成自动回答。
 *       低风险直接回答（零写），高风险必须落草稿并转人工。</li>
 *   <li><b>终态权在人</b>。裁决只从 {@link #submitApproval} 这一人侧入口进入，且每实例至多生效一次
 *       （{@link RepeatPolicy#SINGLE_SHOT_AFTER_EFFECT}）：实例已终态时再次提交直接拒绝，
 *       既不重复调用裁决端口，也不把已终态改回待审批。</li>
 * </ol>
 *
 * <p>引擎<b>不复制</b>任何既有业务逻辑：故障码归一与幂等键构成走 {@code IdempotencyKeyFactory}
 * （唯一事实源），建单走 {@code TicketDraftService}，裁决走 {@code TicketApprovalService}，
 * 检索走 {@code RagRetrievalService}，权限域走 {@code AccessPolicyService}。
 * 本类只做编排、状态收敛与留痕。</p>
 *
 * <p>实例登记采用进程内 {@link ConcurrentHashMap}：本代交付的是工作流边界与节点契约，
 * 跨进程实例恢复需持久化面，属后续代际（登记待裁 D-4，本代不擅自建表）。</p>
 */
public final class DeviceIssueWorkflow {

    /** 在册实例上限（防无界增长；超限即拒绝新实例，属可用性侧的 fail-closed）。 */
    static final int MAX_LIVE_RUNS = 512;

    /** 安全类类别字面（与既有 {@code TicketCategory.SAFETY} 同源，禁在本代另设类别名）。 */
    private static final String CATEGORY_SAFETY = "SAFETY";

    /** 不可识别类别字面（同上，取 {@code TicketCategory.UNKNOWN}）。 */
    private static final String CATEGORY_UNKNOWN = "UNKNOWN";

    private final WorkflowPorts ports;
    private final long windowSeconds;
    private final int evidenceTopK;

    private final ConcurrentMap<String, WorkflowRun> runs = new ConcurrentHashMap<>();

    /** 同锚重放被复用的次数（链级幂等的可观测位）。 */
    private final java.util.concurrent.atomic.AtomicInteger replayReused =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 因后端故障而在同锚重开的次数。 */
    private final java.util.concurrent.atomic.AtomicInteger replayReplaced =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * @param ports         外部能力端口
     * @param windowSeconds 幂等窗口秒，须 &gt; 0（与 {@code IdempotencyKeyFactory.windowBucket} 同约束）
     * @param evidenceTopK  证据取数上限，须 &gt; 0
     */
    public DeviceIssueWorkflow(WorkflowPorts ports, long windowSeconds, int evidenceTopK) {
        this.ports = Objects.requireNonNull(ports, "ports");
        if (windowSeconds <= 0L) {
            throw new IllegalArgumentException("windowSeconds 须为正: " + windowSeconds);
        }
        if (evidenceTopK <= 0) {
            throw new IllegalArgumentException("evidenceTopK 须为正: " + evidenceTopK);
        }
        this.windowSeconds = windowSeconds;
        this.evidenceTopK = evidenceTopK;
    }

    /**
     * 推进一次设备问题处理（首节点至第五节点）。
     *
     * <p>{@code proposal} 允许为 {@code null}，语义等价于空提案——即模型完全不可用时，
     * 工作流仍须给出确定性降级结论（分类收敛为 {@code UNKNOWN}、风险由规则给出），
     * 而不是抛异常中断整链。</p>
     */
    public WorkflowRun start(WorkflowRequest request, AgentProposal proposal) {
        Objects.requireNonNull(request, "request");
        AgentProposal agent = proposal == null ? AgentProposal.empty() : proposal;
        Launch launch = newRun(request);
        if (launch.reused()) {
            // 幂等命中的实例已是既有结论（多数为终态）：必须整段短路返回，
            // 否则下面的 record 会撞上「终态禁追加执行」硬闸——同锚重放这一
            // 最普通的客户端行为会变成异常（评测集 W07 首轮暴露）。
            return launch.run();
        }
        WorkflowRun run = launch.run();

        // 鉴权：唯一身份入口。缺可信身份即整链未达。
        WorkflowPorts.PrincipalResolution principal = ports.resolvePrincipal(request);
        NodeOutcome authz = outcomeOfPrincipal(principal);
        if (authz != NodeOutcome.ACCEPTED) {
            run.record(WorkflowNode.AUTHZ, authz, reasonOfPrincipal(principal));
            haltAfter(run, WorkflowNode.AUTHZ, statusOfPrincipal(authz));
            return run;
        }
        AuthContext ctx = principal.context();
        // 权限域同源性：域由端口（生产即线程绑定上下文）给出，与刚解析的主体不同主即拒。
        // 引擎不自造域——of(ctx) 的产物对同一 ctx 恒满足 derivedFrom，自造自验会使闸门成死码。
        PermissionScope scope = ports.scopeOf(ctx);
        if (scope == null || !scope.derivedFrom(ctx)) {
            run.record(WorkflowNode.AUTHZ, NodeOutcome.REJECTED_BY_POLICY, "SCOPE_NOT_DERIVED");
            haltAfter(run, WorkflowNode.AUTHZ, WorkflowStatus.ACCESS_DENIED);
            return run;
        }
        run.record(WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, "PRINCIPAL_TRUSTED");

        // 问题分类：模型只给候选，服务端收敛到封闭枚举；故障码归一走唯一事实源。
        if (request.hasNoFacts()) {
            run.record(WorkflowNode.CLASSIFY, NodeOutcome.INPUT_REJECTED, "NO_FACTS");
            haltAfter(run, WorkflowNode.CLASSIFY, WorkflowStatus.ABORTED_INPUT);
            return run;
        }
        String faultCodeNorm = IdempotencyKeyFactory.normalizeFaultCode(request.rawFaultCode());
        String category = agent.categoryOrUnknown().name();
        run.record(WorkflowNode.CLASSIFY,
                isBlank(agent.suggestedCategory()) ? NodeOutcome.DEGRADED : NodeOutcome.ACCEPTED,
                "category=" + category + ",faultCode=" + faultCodeNorm);

        // 证据检索：可见域过滤在取数前由服务端下推（本类不自行过滤，以免形成第二套判定）。
        WorkflowPorts.EvidenceResolution evidence = ports.retrieveEvidence(
                new WorkflowPorts.EvidenceQuery(faultCodeNorm, category,
                        isBlank(agent.suggestedQuery()) ? faultCodeNorm : agent.suggestedQuery(),
                        evidenceTopK),
                ctx);
        NodeOutcome evidenceOutcome = switch (evidence.status()) {
            case HIT -> NodeOutcome.ACCEPTED;
            case EMPTY -> NodeOutcome.EMPTY;
            case DENIED -> NodeOutcome.REJECTED_BY_POLICY;
            case BACKEND_FAIL -> NodeOutcome.BACKEND_UNAVAILABLE;
        };
        run.record(WorkflowNode.EVIDENCE, evidenceOutcome,
                "hits=" + evidence.hitCount() + (evidence.note() == null ? "" : "," + evidence.note()));
        if (evidenceOutcome == NodeOutcome.REJECTED_BY_POLICY) {
            haltAfter(run, WorkflowNode.EVIDENCE, WorkflowStatus.ACCESS_DENIED);
            return run;
        }
        if (evidenceOutcome == NodeOutcome.BACKEND_UNAVAILABLE) {
            haltAfter(run, WorkflowNode.EVIDENCE, WorkflowStatus.ABORTED_BACKEND);
            return run;
        }

        // 风险判断：确定性纯函数，输入不含任何模型输出。
        RiskLevel risk = assessRisk(category, evidence.hitCount(), faultCodeNorm);
        run.record(WorkflowNode.RISK, NodeOutcome.ACCEPTED, "risk=" + risk.name());

        // 回答 / 工单草稿：低风险直接回答（零写）；高风险落草稿并转人工。
        if (!risk.requiresHumanApproval()) {
            run.record(WorkflowNode.RESOLVE, NodeOutcome.ACCEPTED, "route=ANSWER,draftCreated=false");
            run.record(WorkflowNode.APPROVAL, NodeOutcome.NOT_REACHED, "LOW_RISK_NO_APPROVAL");
            run.transition(WorkflowStatus.ANSWERED);
            return run;
        }
        if (!run.commitEffect(WorkflowNode.RESOLVE, draftEffectKey(request, ctx, faultCodeNorm))) {
            // 同实例内该写副作用已提交：复用既有结果，禁再写一次。
            run.record(WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED, "EFFECT_ALREADY_COMMITTED");
            run.record(WorkflowNode.APPROVAL, NodeOutcome.NOT_REACHED, "AWAITING_HUMAN");
            run.transition(WorkflowStatus.AWAITING_APPROVAL);
            return run;
        }
        WorkflowPorts.DraftResult draft = ports.writeDraft(new WorkflowPorts.DraftCommand(
                ctx.userId(), faultCodeNorm, request.deviceModel(), request.symptomText(),
                category, request.requestKey(), request.epochSecond()), ctx);
        switch (draft.verdict()) {
            case CREATED -> run.record(WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED,
                    "route=DRAFT,verdict=CREATED,draftState=" + draft.draftStateName());
            case DUPLICATE_HIT -> run.record(WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED,
                    "route=DRAFT,verdict=IDEMPOTENT_HIT,draftState=" + draft.draftStateName());
            case REJECTED -> {
                run.record(WorkflowNode.RESOLVE, NodeOutcome.REJECTED_BY_POLICY, "DRAFT_REJECTED");
                haltAfter(run, WorkflowNode.RESOLVE, WorkflowStatus.ACCESS_DENIED);
                return run;
            }
            case BACKEND_FAIL -> {
                run.record(WorkflowNode.RESOLVE, NodeOutcome.BACKEND_UNAVAILABLE, "DRAFT_BACKEND_FAIL");
                haltAfter(run, WorkflowNode.RESOLVE, WorkflowStatus.ABORTED_BACKEND);
                return run;
            }
        }
        run.record(WorkflowNode.APPROVAL, NodeOutcome.NOT_REACHED, "AWAITING_HUMAN");
        run.transition(WorkflowStatus.AWAITING_APPROVAL);
        return run;
    }

    /**
     * 人工裁决入口（第六节点，与对话链分离）。
     *
     * <p>引擎在调用裁决端口<b>之前</b>校验主体为管理员：非管理员<b>不触库</b>——
     * 与鉴权节点同一口径，使「拒绝时下游副作用为 0」在两个入口上都成立。</p>
     *
     * @param instanceId  待裁决实例（由 {@link #start} 返回）
     * @param draftId     草稿标识（来自 {@code RESOLVE} 留痕，禁由 Agent 侧提供）
     * @param action      裁决动作（既有封闭二值，本代不新增）
     * @param actor       裁决主体（服务端解析）
     * @param epochSecond 注入时钟
     * @throws WorkflowRun.ReplayMismatchException 实例已终态、已裁决过，或裁决入参非法
     */
    public WorkflowRun submitApproval(String instanceId,
                                      String draftId,
                                      TicketApprovalService.ApprovalAction action,
                                      AuthContext actor,
                                      long epochSecond) {
        WorkflowRun run = findRun(instanceId);
        if (run == null) {
            throw new IllegalArgumentException("实例不存在或已回收: " + instanceId);
        }
        if (run.status().isTerminal()) {
            throw new WorkflowRun.ReplayMismatchException("实例已终态，禁再次裁决: " + run.status());
        }
        // 单次性锚在「已生效」而非「已尝试」：未生效的拒绝（非管理员、入参违规、审计故障）不该占用名额，
        // 否则一次误操作就把待办永久封死——这正是 SINGLE_SHOT_AFTER_EFFECT 与「试一次即封」的区别。
        if (run.hasEffectCommitted(WorkflowNode.APPROVAL)) {
            throw new WorkflowRun.ReplayMismatchException("本实例裁决已生效，禁再次生效");
        }
        if (isBlank(draftId) || action == null) {
            run.record(WorkflowNode.APPROVAL, NodeOutcome.INPUT_REJECTED, "DRAFT_ID_OR_ACTION_MISSING");
            throw new WorkflowRun.ReplayMismatchException("裁决入参非法，实例保持待审批");
        }
        if (actor == null || !actor.admin() || isBlank(actor.userId())) {
            run.record(WorkflowNode.APPROVAL, NodeOutcome.REJECTED_BY_POLICY, "ACTOR_NOT_ADMIN");
            return run;
        }
        WorkflowPorts.ApprovalResult result = ports.decideApproval(
                new WorkflowPorts.ApprovalCommand(draftId, action, actor, epochSecond));
        NodeOutcome outcome = switch (result.verdict()) {
            case ALLOWED -> NodeOutcome.ACCEPTED;
            case DENIED, CONFLICT -> NodeOutcome.REJECTED_BY_POLICY;
            case BACKEND_FAIL -> NodeOutcome.BACKEND_UNAVAILABLE;
        };
        run.record(WorkflowNode.APPROVAL, outcome,
                "verdict=" + result.verdict() + ",code=" + Objects.toString(result.resultCodeName(), "NONE"));
        if (result.verdict() == WorkflowPorts.ApprovalVerdict.ALLOWED) {
            run.commitEffect(WorkflowNode.APPROVAL, draftId);
            run.transition(action == TicketApprovalService.ApprovalAction.APPROVE
                    ? WorkflowStatus.APPROVED
                    : WorkflowStatus.REJECTED_BY_APPROVER);
        }
        return run;
    }

    /**
     * 风险判级（确定性纯函数；可重复执行条件即 {@link RepeatPolicy#IDEMPOTENT_READ}）。
     *
     * <p>判据只取三项服务端事实，书写顺序即优先级，禁引入模型文本、置信度等不可复现输入：</p>
     * <ol>
     *   <li>类别 {@code SAFETY} → {@link RiskLevel#HIGH}（安全类不接受自动结单）；</li>
     *   <li>无命中且故障码为 {@code NA} → {@link RiskLevel#HIGH}（既无据可引又无码可查，须人来判断）；</li>
     *   <li>无命中，或类别 {@code UNKNOWN} → {@link RiskLevel#MEDIUM}；</li>
     *   <li>其余 → {@link RiskLevel#LOW}。</li>
     * </ol>
     */
    public static RiskLevel assessRisk(String category, int hitCount, String faultCodeNorm) {
        if (CATEGORY_SAFETY.equals(category)) {
            return RiskLevel.HIGH;
        }
        if (hitCount <= 0 && IdempotencyKeyFactory.FAULT_CODE_UNK.equals(faultCodeNorm)) {
            return RiskLevel.HIGH;
        }
        if (hitCount <= 0 || CATEGORY_UNKNOWN.equals(category)) {
            return RiskLevel.MEDIUM;
        }
        return RiskLevel.LOW;
    }

    /** 按实例标识取回仍在册的运行实例（供裁决通道与只读观测使用）。 */
    public WorkflowRun findRun(String instanceId) {
        return instanceId == null ? null : runs.get(instanceId);
    }

    /** 同锚重放复用次数（链级幂等生效证据）。 */
    public int replayReused() {
        return replayReused.get();
    }

    /** 后端故障同锚重开次数。 */
    public int replayReplaced() {
        return replayReplaced.get();
    }

    /** 在册实例数（资源上限核对用）。 */
    public int liveRunCount() {
        return runs.size();
    }

    /** 幂等窗口回读位（证「窗口来自装配而非硬编码」）。 */
    public long windowSeconds() {
        return windowSeconds;
    }

    /** 证据取数上限回读位（同上）。 */
    public int evidenceTopK() {
        return evidenceTopK;
    }

    /** 启动句柄：实例＋本次是否为幂等复用（复用即禁再推进节点迹）。 */
    private record Launch(WorkflowRun run, boolean reused) {
    }

    private Launch newRun(WorkflowRequest request) {
        String runId = isBlank(request.runId()) ? "auto-" + request.epochSecond() : request.runId();
        long bucket = IdempotencyKeyFactory.windowBucket(request.epochSecond(), windowSeconds);
        // 锚位取窗口桶而非原始时刻：同窗口内重放收敛到同一实例，跨窗口才允许新实例，
        // 与建单键分桶同源，避免「链上复用一条、建单键另算一条」的键面分裂。
        String instanceId = "D74W-" + IdempotencyKeyFactory.sha256HexLower(runId + '|' + bucket);
        WorkflowRun existing = runs.get(instanceId);
        if (existing != null) {
            if (existing.status() == WorkflowStatus.ABORTED_BACKEND) {
                // 后端故障不是业务结论：允许同锚重开，否则一次瞬时故障就永久占住该 runId。
                replayReplaced.incrementAndGet();
            } else {
                replayReused.incrementAndGet();
                return new Launch(existing, true);
            }
        }
        if (runs.size() >= MAX_LIVE_RUNS) {
            throw new IllegalStateException("在册工作流实例已达上限 " + MAX_LIVE_RUNS + "，拒绝新实例");
        }
        WorkflowRun run = new WorkflowRun(instanceId, runId, WorkflowNode.first());
        runs.put(instanceId, run);
        return new Launch(run, false);
    }

    private static NodeOutcome outcomeOfPrincipal(WorkflowPorts.PrincipalResolution p) {
        return switch (p.status()) {
            case RESOLVED -> NodeOutcome.ACCEPTED;
            case ANONYMOUS, INVALID -> NodeOutcome.REJECTED_BY_POLICY;
            case BACKEND_FAIL -> NodeOutcome.BACKEND_UNAVAILABLE;
        };
    }

    private static String reasonOfPrincipal(WorkflowPorts.PrincipalResolution p) {
        return p.reasonCode() == null ? "STATUS=" + p.status() : p.reasonCode();
    }

    private static WorkflowStatus statusOfPrincipal(NodeOutcome authzOutcome) {
        return authzOutcome == NodeOutcome.BACKEND_UNAVAILABLE
                ? WorkflowStatus.ABORTED_BACKEND
                : WorkflowStatus.ACCESS_DENIED;
    }

    /** 中止：把该节点之后所有未执行节点显式记为未达，使「未执行」可被核对。 */
    private static void haltAfter(WorkflowRun run, WorkflowNode failed, WorkflowStatus terminal) {
        boolean after = false;
        for (WorkflowNode node : WorkflowNode.values()) {
            if (node == failed) {
                after = true;
                continue;
            }
            if (after && !run.executed(node)) {
                run.record(node, NodeOutcome.NOT_REACHED, "UPSTREAM_HALTED_AT_" + failed.name());
            }
        }
        run.transition(terminal);
    }

    /** 草稿写副作用的幂等依据（显式键优先，派生键复用既有三段构成，本代不自造键规则）。 */
    private String draftEffectKey(WorkflowRequest request, AuthContext ctx, String faultCodeNorm) {
        if (!isBlank(request.requestKey())) {
            return "EXPLICIT|" + request.requestKey();
        }
        return "DERIVED|" + IdempotencyKeyFactory.canonicalSegmentString(
                ctx.userId(), faultCodeNorm, request.epochSecond(), windowSeconds);
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }
}
