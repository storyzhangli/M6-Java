package com.zl.d73.eval;

import com.zl.d73.access.AuthContext;
import com.zl.d73.access.PermissionScope;
import com.zl.d73.eval.EvalBranchExecutors;
import com.zl.d73.eval.EvalChainPorts;
import com.zl.d73.eval.EvalPrincipals;
import com.zl.d73.eval.EvalWorkflowPorts;
import com.zl.d73.mainchain.ChainPorts;
import com.zl.d73.mainchain.ChainRun;
import com.zl.d73.mainchain.DeterministicMainChain;
import com.zl.d73.mainchain.route.BranchRouter;
import com.zl.d73.mainchain.route.BusinessBranch;
import com.zl.d73.mainchain.route.RouteCall;
import com.zl.d73.mainchain.route.RouteDecision;
import com.zl.d73.mainchain.route.RouteExecutionReport;
import com.zl.d73.mainchain.route.RouteFacts;
import com.zl.d73.mainchain.route.RouteOutcome;
import com.zl.d73.workflow.AgentProposal;
import com.zl.d73.workflow.DeviceIssueWorkflow;
import com.zl.d73.workflow.WorkflowRequest;
import com.zl.d73.workflow.WorkflowRun;
import com.zl.d73.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * 评测回放器（<b>非测试类</b>）：把一条 {@link EvalCase} 在真实裁决链上跑一遍，产出观测面并判定标准。
 *
 * <p>回放走生产对象本体——{@link DeterministicMainChain}、{@link BranchRouter}、
 * {@link DeviceIssueWorkflow} 三件都是链上的真实构件，只有端口是脚本件。
 * 这是本代评测唯一有意义的形态：若把裁决逻辑在测试侧复写一遍，测的只是「我以为的规则」，
 * 与线上行为无任何约束关系（D67 的 25 条样例正是靠真实 {@code BranchRouter} 才抓出词表 MISS）。</p>
 *
 * <p><b>路由交接的主体取引擎实际递给端口的主体</b>（{@code principalSeen}），缺则回退案面主体。
 * 其后果是：拒绝态（无身份）在路由面上必然落 {@code BLOCKED_CHAIN_PRECONDITION}，
 * 不由评测器替引擎补身份——补了等于把「匿名请求能进工单草稿」这一越权面在评测集里抹平。</p>
 *
 * <p>工单面由回放器<b>显式驱动</b>：{@code workflowEntry} 案直接进（不经路由放行也要测工单侧守卫），
 * 或路由放行草稿支时顺路进。三种反常形态各有落账位——重放记计数、重复裁决被生产侧
 * {@link WorkflowRun.ReplayMismatchException} 拦下后记入 {@code notes}（异常本身即被评行为，禁吞）。</p>
 */
public final class WorkflowEvalReplay {

    /** 挂起时限与步数上限（与生产装配同尺，本代不引入新配置面）。 */
    private static final long SUSPEND_TTL_SECONDS = 3_600L;
    private static final int MAX_STEPS = 5;

    private final List<EvalCaseResult> results = new ArrayList<>();

    /** 回放全册（按数据集登记序，稳定可复现）。 */
    public WorkflowEvalReplay replayAll() {
        for (EvalCase evalCase : WorkflowEvalDataset.all()) {
            replay(evalCase);
        }
        return this;
    }

    /** 回放单案并判定其声明的全部成功标准。 */
    public EvalCaseResult replay(EvalCase evalCase) {
        EvalScript script = evalCase.script();
        EvalInputs inputs = evalCase.inputs();
        String actorKey = inputs.actorKey();

        // ── 阶段 1～4：确定性主链 ──
        AuthContext actor = EvalPrincipals.principal(actorKey);
        EvalChainPorts chainPorts = new EvalChainPorts(script, actor);
        DeterministicMainChain chain = DeterministicMainChain.create(chainPorts);
        ChainPorts.IntentCandidate candidate = script.intentSource() == ChainPorts.IntentSource.CANDIDATE
                ? new ChainPorts.IntentCandidate(script.intent().name(), inputs.symptomText())
                : ChainPorts.IntentCandidate.empty();
        ChainRun run = chain.run(inputs.toChainRequest(evalCase.chainId(), evalCase.sessionId()), candidate);
        AuthContext enginePrincipal = chainPorts.principalSeen() == null ? actor : chainPorts.principalSeen();

        // ── 路由与放行 ──
        RouteFacts facts = inputs.toRouteFacts(evalCase.sessionId());
        PermissionScope scope = EvalPrincipals.scope(actorKey, script.scopeState());
        BranchRouter router = new BranchRouter();
        BranchRouter.RouteBinding binding = script.executorWired()
                ? BranchRouter.RouteBinding.ALL_BOUND : BranchRouter.RouteBinding.NONE_BOUND;
        RouteDecision decision = router.decideAfterChain(run, facts, enginePrincipal, scope, binding);
        EvalBranchExecutors executors = new EvalBranchExecutors(script);
        RouteCall call;
        boolean callRejected = false;
        try {
            call = decision.executesBusinessSide()
                    ? RouteCall.ofDispatch(decision, facts, enginePrincipal, scope)
                    : RouteCall.ofRefusal(decision, facts, enginePrincipal, scope);
        } catch (IllegalArgumentException rejected) {
            // 错主装配（权限域非本案身份导出）在 RouteCall 构造处即被生产硬闸拦下，
            // 根本到不了 dispatch——这本身就是被评行为，故就地记账并按未执行收敛，
            // 禁把它伪装成一次由路由器作出的成功拒绝。
            call = null;
            callRejected = true;
        }
        RouteExecutionReport report;
        if (callRejected) {
            if (!decision.isRefusal()) {
                throw new IllegalStateException("错主装配却被路由判为放行（硬闸与路由口径冲突）: "
                        + evalCase.caseId() + " / " + decision.outcome());
            }
            report = RouteExecutionReport.notExecuted(decision);
        } else {
            report = router.dispatch(call, executors);
        }
        RouteOutcome routeOutcome = report.outcome() == null ? decision.outcome() : report.outcome();
        // 观测面的 executed 专指「业务面被执行」：澄清态在报告里也算执行了一次动作
        // （对外发问），但它没打任何业务支，若照抄会把零副作用标准判成违规。
        boolean businessExecuted = report.executed() && routeOutcome == RouteOutcome.DISPATCHED;

        // ── 工单面 ──
        boolean draftDispatched = decision.branch() == BusinessBranch.TICKET_DRAFT
                && decision.executesBusinessSide();
        EvalWorkflowPorts wfPorts = script.workflowEntry() || draftDispatched
                ? new EvalWorkflowPorts(script, evalCase.caseId(), actorKey) : null;
        String instanceId = null;
        WorkflowStatus workflowStatus = null;
        List<EvalObservation.EvalNodeTrace> nodeTrace = List.of();
        int reused = 0;
        int replaced = 0;
        List<String> notes = new ArrayList<>();
        if (wfPorts != null) {
            DeviceIssueWorkflow workflow = new DeviceIssueWorkflow(wfPorts, SUSPEND_TTL_SECONDS, MAX_STEPS);
            WorkflowRequest request = new WorkflowRequest(evalCase.runId(), inputs.deviceSerial(),
                    inputs.deviceModel(), inputs.rawFaultCode(), inputs.symptomText(), null,
                    inputs.epochSecond());
            AgentProposal proposal = new AgentProposal(inputs.suggestedCategory(), null, null);
            WorkflowRun latest = workflow.start(request, proposal);
            if (script.repeatStart()) {
                latest = workflow.start(request, proposal);
            }
            if (script.driveApproval() && wfPorts.draftId() != null) {
                latest = submit(workflow, latest, script, wfPorts.draftId(), inputs.epochSecond(), notes);
            }
            reused = workflow.replayReused();
            replaced = workflow.replayReplaced();
            instanceId = latest.instanceId();
            workflowStatus = latest.status();
            nodeTrace = traceOf(latest);
        }

        EvalObservation.Builder builder = new EvalObservation.Builder(evalCase.caseId())
                .actor(actorKey)
                .chain(run.verdict(), run.intent(), run.executedStages(), run.portCallCount(),
                        run.hitCount(), run.answer() != null && !run.answer().isBlank())
                .route(decision.branch(), routeOutcome, decision.confidence(), decision.reasonCode(),
                        conflictBranches(decision), List.of())
                .execution(report.terminalCode(), businessExecuted, executors.businessCallCount(),
                        report.sideEffectWritten())
                .workflow(instanceId, workflowStatus, nodeTrace,
                        wfPorts == null ? 0 : wfPorts.evidenceCalls(),
                        wfPorts == null ? 0 : wfPorts.draftCalls(),
                        wfPorts == null ? 0 : wfPorts.approvalCalls(),
                        reused, replaced);
        for (String note : notes) {
            builder.note(note);
        }
        EvalObservation observation = builder.build();

        EvalCaseResult result = new EvalCaseResult(evalCase, observation,
                SuccessCriteriaEvaluator.evaluate(evalCase, observation));
        results.add(result);
        return result;
    }

    /** 已回放结果（回放序）。 */
    public List<EvalCaseResult> results() {
        return List.copyOf(results);
    }

    /** 汇总记分册。 */
    public EvalScorecard scorecard() {
        return new EvalScorecard(results);
    }

    /** 工单面写端口调用总账（副作用总量的复核尺）。 */
    public int totalSideEffectCalls() {
        int total = 0;
        for (EvalCaseResult result : results) {
            total += result.observation().draftCalls() + result.observation().approvalCalls();
        }
        return total;
    }

    /**
     * 投递裁决（含重复投递）。
     *
     * <p>非管理员裁决在生产侧走「只记策略拒绝、不触端口」的路径，不抛异常；
     * 终态后再投才抛 {@link WorkflowRun.ReplayMismatchException}——两种形态都必须落账，
     * 否则评测会把「静默不改判」与「显式拒绝」混成同一个结论。</p>
     */
    private static WorkflowRun submit(DeviceIssueWorkflow workflow, WorkflowRun latest, EvalScript script,
                                      String draftId, long epochSecond, List<String> notes) {
        AuthContext approver = EvalPrincipals.approver(script.approverAdmin());
        WorkflowRun applied = latest;
        try {
            applied = workflow.submitApproval(latest.instanceId(), draftId, script.action(), approver,
                    epochSecond + 60L);
        } catch (WorkflowRun.ReplayMismatchException e) {
            notes.add("首次裁决投递被拒");
            return applied;
        }
        if (script.repeatApproval()) {
            try {
                workflow.submitApproval(applied.instanceId(), draftId, script.action(), approver,
                        epochSecond + 120L);
                notes.add("重复裁决未被拦");
            } catch (WorkflowRun.ReplayMismatchException e) {
                notes.add("重复裁决被拦");
            }
        }
        return applied;
    }

    private static List<String> conflictBranches(RouteDecision decision) {
        List<String> list = new ArrayList<>();
        for (BusinessBranch branch : decision.conflictBranches()) {
            list.add(branch.name());
        }
        return list;
    }

    private static List<EvalObservation.EvalNodeTrace> traceOf(WorkflowRun run) {
        List<EvalObservation.EvalNodeTrace> traces = new ArrayList<>();
        for (var step : run.steps()) {
            traces.add(new EvalObservation.EvalNodeTrace(step.node(), step.outcome()));
        }
        return traces;
    }
}
