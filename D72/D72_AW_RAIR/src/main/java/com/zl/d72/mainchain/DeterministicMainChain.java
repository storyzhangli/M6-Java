package com.zl.d72.mainchain;

import com.zl.d72.access.AccessDeniedException;
import com.zl.d72.access.AuthContext;
import com.zl.d72.mainchain.ChainPorts;
import com.zl.d72.mainchain.ServiceBackedChainPorts;
import com.zl.d72.mainchain.StageContracts;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 确定性主链引擎：把「输入校验 → 意图分类 → RAG 检索 → 答案生成」实现为
 * <b>顺序固定、每阶段至多一次端口调用、失败即短路</b>的纯读链。
 *
 * <p><b>「确定性」在本类里的四条可验证含义</b>（不是形容词，是断言对象）：</p>
 * <ol>
 *   <li><b>顺序确定</b>：阶段推进只沿 {@link ChainStage#next()}，无回边、无跳转、无并发分叉；
 *       每次运行恒产出四条 {@link StageTrace}（含未达阶段），「第几步执行了什么」可逐位核对；</li>
 *   <li><b>短路确定</b>：任一阶段得出终止结论，后续阶段一律记 {@link StageOutcome#NOT_REACHED}
 *       且<b>端口零调用</b>——这正是「拒绝时检索与模型均未执行」的链上表达
 *       （沿 D60 R2 的验收范式），由 {@code portInvoked} 位而非日志文本证明；</li>
 *   <li><b>时钟确定</b>：耗时来自注入的 {@link LongSupplier}，本类内部<b>零</b>自取时钟
 *       （{@code System.currentTimeMillis()}／{@code nanoTime()}）与<b>零</b>随机数，
 *       故同一输入两次运行的阶段序列与结论逐字段相等，并发运行互不干扰
 *       （引擎无跨运行可变状态，仅四个 {@code AtomicLong} 计数位）；</li>
 *   <li><b>不重试确定</b>：每阶段至多一次端口调用（{@code maxAttempts==1}），
 *       超时不在链上被自动重试掩盖——「模型超时」必须作为可见结论浮出来，
 *       重试策略归韧性层 {@code ModelResilienceSupport} 独任。</li>
 * </ol>
 *
 * <p><b>本引擎不含任何业务判定</b>：不判权限、不拼检索谓词、不调 ChatModel、不建单——
 * 全部经 {@link ChainPorts} 委派给既有实现。引擎只做四件事：按序调用端口、
 * 把端口结论映射为 {@link StageOutcome}、按短路规则收敛 {@link ChainVerdict}、记录观测。
 * 因此「不在链上再写一套工单／知识逻辑」这条要求在本类上是结构性成立的：
 * 想在这里加业务判定，会先被 {@code MainChainBoundaryGuardTest} 的源码扫描拦下。</p>
 *
 * <p><b>授权异常不得折叠为后端故障</b>：端口收到 {@link AccessDeniedException} 时映射为
 * 拒绝类结论（阶段 1 → {@link ChainVerdict#PRINCIPAL_UNTRUSTED}，
 * 阶段 3/4 → {@link ChainVerdict#SCOPE_DENIED}），绝不落进 {@code catch (RuntimeException)}
 * 的「不可用」分支——沿本仓 R03-02b 的语义闸：「不能查」与「查不了」是两条可分别计数的结论。
 * 端口返回 {@code null} 或抛未受控异常同样 fail-closed，绝不降级为「当作通过」。</p>
 */
@Slf4j
public final class DeterministicMainChain {

    /** 端口返回 {@code null} 时的观测留样位。 */
    private static final String REASON_PORT_NULL = "PORT_NULL";

    /** 端口自称通过却不自洽时的留样位。 */
    private static final String REASON_TICKET_INCONSISTENT = "TICKET_INCONSISTENT";

    /** 授权异常留样前缀（后接既有 {@code AccessDeniedException.Reason} 字面）。 */
    private static final String REASON_ACCESS_PREFIX = "ACCESS_";

    private final ChainPorts ports;
    private final LongSupplier ticker;

    /** 运行计数（观测面：与结论分布同源，供演示输出与台账核对）。 */
    private final AtomicLong runs = new AtomicLong();
    private final AtomicLong answered = new AtomicLong();
    private final AtomicLong operationalFailures = new AtomicLong();
    private final AtomicLong businessRejections = new AtomicLong();

    /**
     * @param ports  四阶段端口（生产实现见 {@link ServiceBackedChainPorts}）
     * @param ticker 单调时钟（单位纳秒，仅取差值；单测注入步进时钟以消除真实耗时对断言的干扰）
     */
    public DeterministicMainChain(ChainPorts ports, LongSupplier ticker) {
        this.ports = Objects.requireNonNull(ports, "ports");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        StageContracts.selfCheck();
    }

    /** 以 {@code System::nanoTime} 为时钟的便捷装配（单测须改走注入构造）。 */
    public static DeterministicMainChain create(ChainPorts ports) {
        return new DeterministicMainChain(ports, System::nanoTime);
    }

    /**
     * 执行一次主链（无模型候选，纯由本链确定性判定）。
     *
     * @param request 链入参（不含身份）
     * @return 运行快照（恒非空）
     */
    public ChainRun run(ChainRequest request) {
        return run(request, ChainPorts.IntentCandidate.empty());
    }

    /**
     * 执行一次主链。
     *
     * @param request   链入参（不含身份）
     * @param candidate 模型候选位（可空，等价于无候选）
     * @return 运行快照（恒非空）
     */
    public ChainRun run(ChainRequest request, ChainPorts.IntentCandidate candidate) {
        Objects.requireNonNull(request, "request");
        ChainPorts.IntentCandidate usedCandidate =
                candidate == null ? ChainPorts.IntentCandidate.empty() : candidate;
        long chainStart = ticker.getAsLong();
        List<StageTrace> traces = new ArrayList<>(ChainStage.count());

        // ── 阶段 1：输入校验（形状＋可信身份＋必要配置三重闸，服务端主体唯一入口）
        long s1 = ticker.getAsLong();
        ChainPorts.ValidationTicket ticket;
        try {
            ticket = ports.validate(request);
        } catch (AccessDeniedException denied) {
            traces.add(StageTrace.executed(ChainStage.INPUT_VALIDATE, StageOutcome.REJECTED,
                    accessReason(denied), 0, elapsed(s1)));
            fillNotReached(traces, ChainStage.INTENT_CLASSIFY, "STAGE1_STOP");
            return converge(request, traces, null, null, ChainVerdict.PRINCIPAL_UNTRUSTED, chainStart);
        } catch (RuntimeException ex) {
            log.error("主链校验端口未受控异常，异常类型: {}", ex.getClass().getSimpleName());
            ticket = null;
        }
        if (ticket == null) {
            traces.add(StageTrace.executed(ChainStage.INPUT_VALIDATE, StageOutcome.BACKEND_UNAVAILABLE,
                    REASON_PORT_NULL, 0, elapsed(s1)));
            fillNotReached(traces, ChainStage.INTENT_CLASSIFY, "STAGE1_STOP");
            return converge(request, traces, null, null, ChainVerdict.PORT_FAILURE, chainStart);
        }
        StageOutcome o1 = ticket.verdict().outcome();
        // OK 结论必须自洽：带主体、带归一问题、带正整数 topK、阶段结论为 PASSED；否则端口越权表达
        if (ticket.allowsAdvance() && (ticket.principal() == null
                || ticket.normalizedQuestion() == null || ticket.normalizedQuestion().isBlank()
                || ticket.effectiveTopK() < 1 || o1 != StageOutcome.PASSED)) {
            traces.add(StageTrace.executed(ChainStage.INPUT_VALIDATE, StageOutcome.REJECTED,
                    REASON_TICKET_INCONSISTENT, 0, elapsed(s1)));
            fillNotReached(traces, ChainStage.INTENT_CLASSIFY, "STAGE1_STOP");
            return converge(request, traces, null, null, ChainVerdict.CONFIG_MISSING, chainStart);
        }
        traces.add(StageTrace.executed(ChainStage.INPUT_VALIDATE, o1, ticket.reasonCode(), 0, elapsed(s1)));
        if (!ticket.allowsAdvance()) {
            ChainVerdict v = ticket.verdict().verdict();
            fillNotReached(traces, ChainStage.INTENT_CLASSIFY, "STAGE1_STOP");
            return converge(request, traces, null, null,
                    v == null ? ChainVerdict.PORT_FAILURE : v, chainStart);
        }
        AuthContext principal = ticket.principal();

        // ── 阶段 2：意图分类（候选经收敛，判定权在本链）
        long s2 = ticker.getAsLong();
        ChainPorts.IntentDecision decision;
        try {
            decision = ports.classify(new ChainPorts.ClassifyInput(ticket.normalizedQuestion(),
                    request.deviceModel(), ticket.faultCodeNorm(), usedCandidate));
        } catch (RuntimeException ex) {
            log.error("主链意图分类端口未受控异常，异常类型: {}", ex.getClass().getSimpleName());
            decision = null;
        }
        if (decision == null || decision.intent() == null) {
            traces.add(StageTrace.executed(ChainStage.INTENT_CLASSIFY, StageOutcome.BACKEND_UNAVAILABLE,
                    REASON_PORT_NULL, 0, elapsed(s2)));
            fillNotReached(traces, ChainStage.RAG_RETRIEVE, "STAGE2_STOP");
            return converge(request, traces, null, null, ChainVerdict.PORT_FAILURE, chainStart);
        }
        traces.add(StageTrace.executed(ChainStage.INTENT_CLASSIFY, decision.outcome(),
                decision.reasonCode(), 0, elapsed(s2)));
        if (!decision.proceeds()) {
            ChainVerdict v = decision.verdict();
            fillNotReached(traces, ChainStage.RAG_RETRIEVE, "INTENT_" + decision.intent().name());
            return converge(request, traces, decision.intent(), null,
                    v == null ? ChainVerdict.PORT_FAILURE : v, chainStart);
        }

        // ── 阶段 3：RAG 检索（可见域过滤由端口在取数前下推；本阶段零模型调用）
        long s3 = ticker.getAsLong();
        ChainPorts.RetrievalSlice slice;
        try {
            slice = ports.retrieve(new ChainPorts.RetrieveInput(ticket.normalizedQuestion(),
                    resolveQueryText(decision, ticket), ticket.effectiveTopK()), principal);
        } catch (AccessDeniedException denied) {
            log.warn("主链检索被授权面拒绝，原因: {}", denied.reason());
            slice = new ChainPorts.RetrievalSlice(ChainPorts.RetrievalVerdict.DENIED, 0,
                    List.of(), null, accessReason(denied));
        } catch (RuntimeException ex) {
            log.error("主链检索端口未受控异常，异常类型: {}", ex.getClass().getSimpleName());
            slice = null;
        }
        if (slice == null) {
            traces.add(StageTrace.executed(ChainStage.RAG_RETRIEVE, StageOutcome.BACKEND_UNAVAILABLE,
                    REASON_PORT_NULL, 0, elapsed(s3)));
            fillNotReached(traces, ChainStage.ANSWER_GENERATE, "STAGE3_STOP");
            return converge(request, traces, decision.intent(), null,
                    ChainVerdict.RETRIEVAL_UNAVAILABLE, chainStart);
        }
        traces.add(StageTrace.executed(ChainStage.RAG_RETRIEVE, slice.verdict().outcome(),
                slice.reasonCode(), slice.hitCount(), elapsed(s3)));
        if (!slice.verdict().proceeds()) {
            ChainVerdict v = slice.verdict().verdict();
            fillNotReached(traces, ChainStage.ANSWER_GENERATE, "RETRIEVE_" + slice.verdict().name());
            return converge(request, traces, decision.intent(), null,
                    v == null ? ChainVerdict.PORT_FAILURE : v, chainStart);
        }

        // ── 阶段 4：答案生成（唯一允许触达模型的阶段；含证据的上下文由阶段 3 产出）
        long s4 = ticker.getAsLong();
        ChainPorts.AnswerSlice answer;
        try {
            answer = ports.generate(new ChainPorts.GenerateInput(
                    ticket.normalizedQuestion(), slice.context(), principal));
        } catch (AccessDeniedException denied) {
            traces.add(StageTrace.executed(ChainStage.ANSWER_GENERATE, StageOutcome.REJECTED,
                    accessReason(denied), 0, elapsed(s4)));
            return converge(request, traces, decision.intent(), null, ChainVerdict.SCOPE_DENIED, chainStart);
        } catch (RuntimeException ex) {
            log.error("主链生成端口未受控异常，异常类型: {}", ex.getClass().getSimpleName());
            answer = null;
        }
        if (answer == null) {
            traces.add(StageTrace.executed(ChainStage.ANSWER_GENERATE, StageOutcome.BACKEND_UNAVAILABLE,
                    REASON_PORT_NULL, 0, elapsed(s4)));
            return converge(request, traces, decision.intent(), null,
                    ChainVerdict.ANSWER_UNAVAILABLE, chainStart);
        }
        boolean generated = answer.verdict() == ChainPorts.AnswerVerdict.GENERATED;
        String answerText = generated ? answer.answerText() : null;
        traces.add(StageTrace.executed(ChainStage.ANSWER_GENERATE, answer.verdict().outcome(),
                answer.reasonCode(),
                answerText == null ? 0 : answerText.codePointCount(0, answerText.length()),
                answer.elapsedMillis() > 0L ? answer.elapsedMillis() : elapsed(s4)));
        return converge(request, traces, decision.intent(), answerText,
                answer.verdict().verdict(), chainStart);
    }

    /** 检索词取值：分类给出的检索词非空时采用，否则回落已归一问题（换词不改可见域）。 */
    private static String resolveQueryText(ChainPorts.IntentDecision decision,
                                           ChainPorts.ValidationTicket ticket) {
        String q = decision.queryText();
        return q == null || q.isBlank() ? ticket.normalizedQuestion() : q.trim();
    }

    /** 未达阶段填充（自 {@code from} 起至链末）；三条零位由 {@link StageTrace} 构造期强制。 */
    private static void fillNotReached(List<StageTrace> traces, ChainStage from, String reasonCode) {
        ChainStage cur = from;
        while (cur != null) {
            traces.add(StageTrace.notReached(cur, reasonCode));
            cur = cur.next();
        }
    }

    /** 授权原因码留样（既有 {@code AccessDeniedException.Reason} 字面，形状天然合规）。 */
    private static String accessReason(AccessDeniedException denied) {
        return REASON_ACCESS_PREFIX + (denied.reason() == null ? "UNKNOWN" : denied.reason().name());
    }

    private ChainRun converge(ChainRequest request, List<StageTrace> traces, ChainIntent intent,
                              String answer, ChainVerdict verdict, long chainStart) {
        ChainRun result = new ChainRun(request.chainId(), request.sessionId(), traces, verdict, intent,
                answer, elapsed(chainStart));
        runs.incrementAndGet();
        if (verdict.isAnswered()) {
            answered.incrementAndGet();
        }
        if (verdict.isOperationalFailure()) {
            operationalFailures.incrementAndGet();
        }
        if (verdict.isBusinessRejection()) {
            businessRejections.incrementAndGet();
        }
        log.info("主链运行结束: {}", result.trace());
        return result;
    }

    private long elapsed(long startNanos) {
        long delta = ticker.getAsLong() - startNanos;
        return delta <= 0L ? 0L : delta / 1_000_000L;
    }

    /** 累计运行次数。 */
    public long runs() {
        return runs.get();
    }

    /** 累计已回答次数。 */
    public long answeredCount() {
        return answered.get();
    }

    /** 累计运维故障次数（超时、依赖不可用、端口违约与模型未配置，报警口径）。 */
    public long operationalFailureCount() {
        return operationalFailures.get();
    }

    /** 累计业务拒绝次数（入参违规、身份不可信、配置缺失与可见域拒绝，安全审计口径）。 */
    public long businessRejectionCount() {
        return businessRejections.get();
    }
}
