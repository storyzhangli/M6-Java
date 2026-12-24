package com.zl.d71.mainchain.route;

import com.zl.d71.access.AuthContext;
import com.zl.d71.access.PermissionScope;
import com.zl.d71.device.model.ConfidenceLevel;
import com.zl.d71.mainchain.ChainIntent;
import com.zl.d71.mainchain.ChainRun;
import com.zl.d71.mainchain.ChainStage;
import com.zl.d71.mainchain.ChainVerdict;
import com.zl.d71.mainchain.StageTrace;
import com.zl.d71.mainchain.route.RouteExecutionReport;
import com.zl.d71.mainchain.route.RouteOutcome;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 分支路由器（内核主入口）。
 *
 * <p><b>判定序（六步，写死在代码顺序里，不是文档口号）</b>：
 * 主链前置 → 越界 → 授权 → 执行面接线 → 把握与入参 → 放行。
 * 每步产出一条封闭原因码，最终 {@link RouteDecision} 只携带<b>第一个</b>触发原因，
 * 保证「一条请求一个归因」，避免同一请求在清单里出现两种互相矛盾的解释。</p>
 *
 * <p>三条不可让的不变量（逐条有测试钉死）：</p>
 * <ol>
 *   <li><b>路由层不能救活主链已拒的请求</b>——{@code ChainRun} 落在身份不可信、配置缺失、
 *       可见域拒绝或端口故障上时，路由只登记 {@link RouteOutcome#BLOCKED_CHAIN_PRECONDITION}；</li>
 *   <li><b>非放行终态零业务调用</b>——{@link #dispatch} 在结论不是 {@link RouteOutcome#DISPATCHED}
 *       时不触碰任何执行方法（澄清只走澄清面），因此「拒绝时工具面与检索面调用数＝0」是结构性的，
 *       不依赖实现方自觉；</li>
 *   <li><b>同输入同输出</b>——本类无状态除观测计数；把握度与词面均为纯函数，
 *       时钟只用于耗时位，不参与任何判定。</li>
 * </ol>
 */
public final class BranchRouter {

    /** 可继续路由的主链结论集（其余结论一律前置阻断）。 */
    public static final Set<ChainVerdict> ROUTABLE_VERDICTS = Set.copyOf(EnumSet.of(
            ChainVerdict.ANSWERED,
            ChainVerdict.NO_EVIDENCE,
            ChainVerdict.NEEDS_CLARIFICATION,
            ChainVerdict.OUT_OF_SCOPE,
            ChainVerdict.HANDOFF_WORKFLOW,
            ChainVerdict.HANDOFF_TOOL,
            ChainVerdict.EVIDENCE_REVOKED,
            ChainVerdict.ANSWER_FABRICATED_URL,
            ChainVerdict.ANSWER_UNVERIFIED));

    /** 执行面接线视图（把「在册但被禁用」这一事实交给调用方提供，内核不读配置）。 */
    @FunctionalInterface
    public interface RouteBinding {

        /** 全绑定（纯路由测试与无配置场景使用）。 */
        RouteBinding ALL_BOUND = branch -> true;

        /** 全未绑定（用于证明「未接线不降级」）。 */
        RouteBinding NONE_BOUND = branch -> false;

        boolean supports(BusinessBranch branch);
    }

    private final BranchLexicon lexicon;
    private final RouteConfidence confidence;
    private final BranchAuthorizer authorizer;
    private final LongSupplier ticker;

    private final AtomicLong routed = new AtomicLong();
    private final AtomicLong dispatched = new AtomicLong();
    private final AtomicLong clarified = new AtomicLong();
    private final AtomicLong refused = new AtomicLong();

    public BranchRouter() {
        this(new BranchLexicon(), new RouteConfidence(), new BranchAuthorizer(), System::nanoTime);
    }

    /** 全参构造：时钟与三件判定件均为注入位（本类不 {@code getenv}、不读配置、不自取业务时钟语义）。 */
    public BranchRouter(BranchLexicon lexicon, RouteConfidence confidence,
                        BranchAuthorizer authorizer, LongSupplier ticker) {
        this.lexicon = Objects.requireNonNull(lexicon, "lexicon");
        this.confidence = Objects.requireNonNull(confidence, "confidence");
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
    }

    /**
     * 纯路由判定（不依赖链已跑过——先路由再决定要不要跑链，这是主链之外的分流点）。
     *
     * @param coarseIntent     粗轴结论（D66 链的阶段 2 产出；{@code null} 视为 {@code UNKNOWN}）
     * @param stage2ReasonCode 粗轴来源码（用于识别「模型提案被采信」）
     * @param facts            路由事实位
     * @param auth             服务端身份（可空＝缺席）
     * @param scope            服务端权限域（可空＝缺席）
     * @param binding          执行面接线视图
     * @return 路由结论
     */
    public RouteDecision decide(ChainIntent coarseIntent, String stage2ReasonCode, RouteFacts facts,
                                AuthContext auth, PermissionScope scope, RouteBinding binding) {
        Objects.requireNonNull(facts, "facts");
        Objects.requireNonNull(binding, "binding");
        routed.incrementAndGet();

        ChainIntent coarse = coarseIntent == null ? ChainIntent.UNKNOWN : coarseIntent;
        BranchLexicon.BranchMatch match = lexicon.match(facts);
        BusinessBranch primary = match.primary();
        ConfidenceLevel level = confidence.resolve(coarse, match, facts, stage2ReasonCode);

        // 步 2：越界优先于一切业务能力（含澄清）——无关请求没有索取补充信息的价值。
        if (primary == BusinessBranch.OUT_OF_SCOPE_REJECT) {
            refused.incrementAndGet();
            return RouteDecision.refusal(RouteOutcome.DENIED_OUT_OF_SCOPE,
                    BusinessBranch.OUT_OF_SCOPE_REJECT, level, coarse, "ROUTE_OUT_OF_SCOPE_MARK");
        }
        // 步 3：授权。细轴无命中时按「无分支」交澄清，不做授权判定（本就无数据可越权）。
        BranchAuthorizer.AuthorizationVerdict verdict = authorizer.authorize(primary, auth, scope, facts);
        if (primary != null && !verdict.allowed()) {
            refused.incrementAndGet();
            return RouteDecision.refusal(RouteOutcome.DENIED_UNAUTHORIZED, primary, level, coarse,
                    verdict.reasonCode());
        }
        // 步 4：在册但执行面未接线（工具被禁用位关掉等）→ 阻断，禁降级到问答面凑答案。
        if (primary != null && primary.target().touchesDataPlane() && !binding.supports(primary)) {
            refused.incrementAndGet();
            return RouteDecision.refusal(RouteOutcome.BLOCKED_UNBOUND, primary, level, coarse,
                    "ROUTE_TARGET_UNBOUND");
        }
        // 步 5：把握与入参。
        if (primary == null || match.conflicted() || !facts.satisfies(primary)
                || !RouteTable.meetsThreshold(primary, level)) {
            String reason = RouteTable.clarifyReasonOf(primary, facts, match, level);
            String question = RouteTable.clarifyQuestionOf(primary, facts, match, reason);
            clarified.incrementAndGet();
            return RouteDecision.clarify(primary, level, coarse, reason,
                    match.conflicted() ? match.candidates() : List.of(), question);
        }
        // 步 6：放行。
        dispatched.incrementAndGet();
        return RouteDecision.dispatch(facts, primary, level, coarse, "ROUTE_DISPATCH_" + primary.name());
    }

    /** 纯路由判定的缺省接线形态（视为全绑定，供样例集与内核单测使用）。 */
    public RouteDecision decide(ChainIntent coarseIntent, String stage2ReasonCode, RouteFacts facts,
                                AuthContext auth, PermissionScope scope) {
        return decide(coarseIntent, stage2ReasonCode, facts, auth, scope, RouteBinding.ALL_BOUND);
    }

    /**
     * 链后路由判定（先过主链前置闸，再走同一套六步）。
     *
     * @param run     主链运行结果（可空＝未跑链，等价于纯路由形态）
     * @param facts   路由事实位
     * @param auth    链上落定的服务端身份（{@code ValidationTicket} 产出，禁从入参取）
     * @param scope   权限域
     * @param binding 接线视图
     * @return 路由结论
     */
    public RouteDecision decideAfterChain(ChainRun run, RouteFacts facts, AuthContext auth,
                                          PermissionScope scope, RouteBinding binding) {
        if (run == null) {
            return decide(null, null, facts, auth, scope, binding);
        }
        if (!ROUTABLE_VERDICTS.contains(run.verdict())) {
            refused.incrementAndGet();
            routed.incrementAndGet();
            // 链在阶段 1 就中止时 run.intent() 为空（未分类即无粗轴），而 RouteDecision
            // 的 coarseIntent 位是硬闸必选项——直接把空值递下去会让「输入非法」这一
            // 正常业务形态在生产路径上抛 NPE（D71 评测集 W14 首轮回放暴露）。
            // 这里归一为 UNKNOWN：语义与链上「未分类」一致，且 branchOfIntent(UNKNOWN)
            // 本就收敛到澄清支，不放行任何业务面。
            ChainIntent coarse = run.intent() == null ? ChainIntent.UNKNOWN : run.intent();
            return RouteDecision.refusal(RouteOutcome.BLOCKED_CHAIN_PRECONDITION,
                    branchOfIntent(coarse), ConfidenceLevel.LOW, coarse,
                    "ROUTE_CHAIN_" + run.verdict().name());
        }
        return decide(run.intent(), stage2ReasonCode(run), facts, auth, scope, binding);
    }

    /** 派发执行（唯一可能触达业务面的方法）。 */
    public RouteExecutionReport dispatch(RouteCall call, BranchExecutors executors) {
        Objects.requireNonNull(call, "call");
        RouteDecision decision = call.decision();
        long start = ticker.getAsLong();
        if (decision.isRefusal()) {
            // 结构性保证：拒绝结论连执行面的门都不进（调用数由替身计数复核）。
            return RouteExecutionReport.notExecuted(decision);
        }
        if (executors == null) {
            throw new IllegalStateException("放行态缺执行面（装配缺陷，禁静默丢弃）: " + decision.branch());
        }
        if (decision.executesBusinessSide() && !executors.supports(decision.branch())) {
            throw new IllegalStateException("放行态执行面未支持该分支（判定与派发不一致）: " + decision.branch());
        }
        RouteExecutionReport report = executors.dispatch(call);
        long elapsed = Math.max(0L, (ticker.getAsLong() - start) / 1_000_000L);
        return report.elapsedMillis() == 0L && elapsed > 0L
                ? new RouteExecutionReport(report.branch(), report.target(), report.outcome(),
                report.toolName(), report.terminalCode(), report.executed(),
                report.sideEffectWritten(), report.summary(), elapsed)
                : report;
    }

    /** 粗轴到分支的保守映射（链被前置阻断时使用，只作登记不作执行）。 */
    public static BusinessBranch branchOfIntent(ChainIntent intent) {
        if (intent == null) {
            return BusinessBranch.CLARIFY;
        }
        return switch (intent) {
            case KNOWLEDGE_QA -> BusinessBranch.KNOWLEDGE_QA;
            case TICKET_DRAFT -> BusinessBranch.TICKET_DRAFT;
            case TOOL_LOOKUP -> BusinessBranch.DEVICE_STATUS;
            case OUT_OF_SCOPE -> BusinessBranch.OUT_OF_SCOPE_REJECT;
            case UNKNOWN -> BusinessBranch.CLARIFY;
        };
    }

    /** 从链轨迹取阶段 2 原因码（同源，禁让调用方自己传一个来路不明的字面）。 */
    public static String stage2ReasonCode(ChainRun run) {
        List<StageTrace> traces = run == null ? List.of() : run.traces();
        for (StageTrace trace : traces) {
            if (trace.stage() == ChainStage.INTENT_CLASSIFY) {
                return trace.reasonCode();
            }
        }
        return null;
    }

    /** 链结论是否允许路由层继续（供文档与测试复核，禁在别处再写一份结论集）。 */
    public static boolean chainAllowsRouting(ChainVerdict verdict) {
        return verdict != null && ROUTABLE_VERDICTS.contains(verdict);
    }

    // ───────────────────────────── 观测位 ─────────────────────────────

    /** 累计判定次数（含前置阻断）。 */
    public long routedCount() {
        return routed.get();
    }

    /** 累计放行次数。 */
    public long dispatchedCount() {
        return dispatched.get();
    }

    /** 累计澄清次数。 */
    public long clarifiedCount() {
        return clarified.get();
    }

    /** 累计拒绝/阻断次数。 */
    public long refusedCount() {
        return refused.get();
    }

    /** 计数一致性（观测位不得出现负差；演示件同源取此）。 */
    public String counters() {
        long sum = dispatched.get() + clarified.get() + refused.get();
        return "routed=" + routed.get() + " dispatched=" + dispatched.get()
                + " clarified=" + clarified.get() + " refused=" + refused.get()
                + " consistent=" + (sum == routed.get());
    }
}
