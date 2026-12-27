package com.zl.d74.wfentry;

import com.zl.d74.access.AuthContext;
import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.wftrace.lifecycle.WfTraceLifecycle;
import com.zl.d74.wftrace.lifecycle.WorkflowRunIds;
import com.zl.d74.wftrace.lifecycle.WorkflowRunSummary;
import com.zl.d74.workflow.AgentProposal;
import com.zl.d74.workflow.DeviceIssueWorkflow;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowRequest;
import com.zl.d74.workflow.WorkflowRun;
import com.zl.d74.workflow.WorkflowStatus;

import java.time.Clock;
import java.util.Objects;

/**
 * 设备问题工作流的生产执行门面（任务单 P0-01 的落点）。
 *
 * <p><b>本件承担的责任</b>：把「一次工作流执行」所需的观测生命周期<b>全部</b>收在一处——
 * 生成执行标识 → 绑定上下文 → 建轨迹 → 跑链 → 上报链态 → 生成摘要 → 封存 → 释放缓存槽 →
 * 清 MDC → 记审计。控制器只管参数与响应，因此不存在「某个入口忘了 begin」这种缺陷；
 * 这正是任务单点名的问题（R2 的 {@code begin/finish} 只在测试里被手工调用）。</p>
 *
 * <p><b>为什么 runId 在这里生成而不是在控制器</b>：执行标识是「一次执行」的定义，
 * 属于执行语义而非传输语义。放在控制器就会出现两个入口各自约定一套 id 规则，
 * 而放在门面上只有一条路径能起链，规则可被尺锁定（守卫 EN-02）。</p>
 *
 * <p><b>异常路径的处置</b>：引擎的 {@code ReplayMismatchException}／
 * {@code IllegalArgumentException} 一律<b>原样抛出</b>——门面不得为了「让轨迹看起来完整」
 * 而吞掉业务异常（那是把故障改成静默，比不接线更糟）；同时 finally 语义下的
 * {@link WfTraceLifecycle.Scope#close()} 保证异常路径照样封存与清键（验收项 V-2）。</p>
 *
 * <p><b>观测关闭时的行为</b>：{@link WfTraceLifecycle} 允许「无登记处」形态，
 * 本件此时全部动作退化为直通，返回值与不接观测时逐位一致（验收项 V-3）。</p>
 */
public final class DeviceIssueWorkflowRunner {

    /** 请求体自报身份被忽略时的审计原因码。 */
    public static final String SELF_DECLARED_IDENTITY_IGNORED = "SELF_DECLARED_IDENTITY_IGNORED";

    private final DeviceIssueWorkflow workflow;
    private final WfTraceLifecycle lifecycle;
    private final Clock clock;

    public DeviceIssueWorkflowRunner(DeviceIssueWorkflow workflow, WfTraceLifecycle lifecycle, Clock clock) {
        this.workflow = Objects.requireNonNull(workflow, "workflow");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 起一条设备问题链。
     *
     * @param request  链入参；{@code runId} 位为空或非法时由本件另发
     * @param proposal 模型候选，可为 null（等价空提案，链须给出确定性降级结论）
     * @param subject  服务端可信身份上下文，可为 null（审计记 UNKNOWN，链在鉴权节点自然终止）
     */
    public RunResult start(WorkflowRequest request, AgentProposal proposal, AuthContext subject) {
        Objects.requireNonNull(request, "request");
        String runId = WorkflowRunIds.normalize(request.runId());
        boolean supplied = runId != null;
        if (!supplied) {
            runId = WorkflowRunIds.newRunId();
        }
        WorkflowRequest effective = new WorkflowRequest(runId, request.deviceSerial(),
                request.deviceModel(), request.rawFaultCode(), request.symptomText(),
                request.requestKey(), request.epochSecond() <= 0L ? nowEpochSecond() : request.epochSecond());
        try (WfTraceLifecycle.Scope scope = lifecycle.open(runId, subject)) {
            WorkflowRun run = workflow.start(effective, proposal);
            scope.reportStatus(run.status());
            WorkflowRunSummary summary = scope.publish(run);
            if (WfTraceLifecycle.deniedStatus(run.status())) {
                scope.markDenied(WfTraceLifecycle.reasonOf(run.status()));
            } else {
                scope.markFinished(WfTraceLifecycle.reasonOf(run.status()));
            }
            return new RunResult(runId, scope.traceId(), run, summary, scope.observed(), !supplied);
        }
    }

    /**
     * 提交人工裁决（同一引擎实例上的<b>新一次执行</b>，因此分配新的执行标识）。
     *
     * <p>这不是把一次链拆成两段轨迹：裁决本身就是独立的一次执行，有独立的端口调用与耗时。
     * 两者靠 {@code engineInstance}（引擎实例 id）与 {@code traceId} 关联，
     * 而不是靠共用一个执行标识——后者会让「同实例两次执行」重新变成一笔糊涂账。</p>
     */
    public RunResult submitApproval(String engineInstanceId,
                                    String draftId,
                                    TicketApprovalService.ApprovalAction action,
                                    AuthContext actor,
                                    Long epochSecondOverride) {
        String runId = WorkflowRunIds.newRunId();
        long epochSecond = epochSecondOverride == null ? nowEpochSecond() : epochSecondOverride;
        try (WfTraceLifecycle.Scope scope = lifecycle.open(runId, actor)) {
            WorkflowRun run;
            try {
                run = workflow.submitApproval(engineInstanceId, draftId, action, actor, epochSecond);
            } catch (RuntimeException rejected) {
                // 业务异常原样上抛，但审计必须留下「有人试过并被拒」的痕迹（P0-04 第 3 条）。
                scope.markDenied(reasonOfThrow(rejected));
                throw rejected;
            }
            scope.reportStatus(run.status());
            WorkflowRunSummary summary = scope.publish(run);
            NodeOutcome approvalOutcome = run.outcomeOf(WorkflowNode.APPROVAL);
            if (approvalOutcome == NodeOutcome.REJECTED_BY_POLICY
                    || approvalOutcome == NodeOutcome.INPUT_REJECTED) {
                scope.markDenied("APPROVAL_" + approvalOutcome.name());
            } else {
                scope.markFinished(WfTraceLifecycle.reasonOf(run.status()));
            }
            return new RunResult(runId, scope.traceId(), run, summary, scope.observed(), true);
        }
    }

    /** 当前注入时钟秒（时钟单点，控制器与测试不得各自取系统时间）。 */
    public long nowEpochSecond() {
        return clock.instant().getEpochSecond();
    }

    /** 观测面是否启用。 */
    public boolean observationEnabled() {
        return lifecycle.observationEnabled();
    }

    /**
     * 一次执行的结果投影。
     *
     * @param workflowRunId 本次执行标识（恒合法，非入参原值时说明已被规整）
     * @param traceId       请求关联标识（可与执行标识不同）
     * @param run           引擎返回的运行实例
     * @param summary       运行摘要；观测未启用时为 null
     * @param observed      本次是否产出轨迹
     * @param generatedRunId 执行标识是否由本件生成（true＝调用方没给或给的非法）
     */
    public record RunResult(String workflowRunId,
                            String traceId,
                            WorkflowRun run,
                            WorkflowRunSummary summary,
                            boolean observed,
                            boolean generatedRunId) {

        /** 链的终态或当前态（观测缺席时也能读到）。 */
        public WorkflowStatus status() {
            return run == null ? WorkflowStatus.CREATED : run.status();
        }

        /** 链是否已进入终态。 */
        public boolean terminal() {
            return status().isTerminal();
        }

        /** 引擎实例 id（与工单/执行记录对账用）。 */
        public String engineInstanceId() {
            return run == null ? null : run.instanceId();
        }
    }

    private static String reasonOfThrow(RuntimeException rejected) {
        if (rejected instanceof WorkflowRun.ReplayMismatchException) {
            return "REPLAY_REJECTED";
        }
        if (rejected instanceof IllegalArgumentException) {
            return "INPUT_REJECTED";
        }
        return "RUNTIME_FAILURE";
    }
}
