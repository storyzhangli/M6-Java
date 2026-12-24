package com.zl.d71.recovery;

import com.zl.d71.common.ResultCode;
import com.zl.d71.recovery.FailureSignal;
import com.zl.d71.recovery.RecoveryBudget;
import com.zl.d71.workflow.WorkflowStatus;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * 恢复账本：一个运行实例内的尝试计数、进展签名与全局步限。
 *
 * <p>「禁止无限循环」在本层不是靠策略表写对，而是靠<b>三重独立闸</b>——任一条成立即终止：</p>
 * <ol>
 *   <li><b>预算闸</b>：每位尝试数达前代契约上限即止（上限来自 {@link RecoveryBudget}，
 *       本层不得放大）；</li>
 *   <li><b>进展闸</b>：同一 {@link FailureSignal#signature()} 第二次出现即止——重放没带来
 *       任何可观测变化就是原地打转，比预算闸更早收口；</li>
 *   <li><b>步限闸</b>：单实例判定总步数超 {@link #DEFAULT_STEP_LIMIT} 即止，
 *       防的是「后人把策略行改错」这一类无法预见的情形。</li>
 * </ol>
 *
 * <p>判定序与 {@link RecoveryPolicy#DECISION_STEP_TEXTS} 严格同序（步 1 查表 → 步 2 上游已终
 * → 步 3 归属 → 步 4 性质 → 步 5 写位 → 步 6 预算 → 步 7 放行）。<b>步 2 必须早于步 6</b>：
 * 否则一个已收口的位会因剩余预算为正而再次拿到重放。</p>
 *
 * <p>本类有状态、非线程安全，作用域是「单个运行实例」；跨实例复用由
 * {@code RecoveryRunner} 每次新建保证。时钟经 {@link LongSupplier} 注入，
 * 只影响 {@code elapsedMillis} 位，不参与任何判定——同输入同输出由此成立。</p>
 *
 * <p>记忆简语：三闸独立，预算封顶、无进展即止、步数兜底；先判已终，再谈剩余。</p>
 */
public final class RecoveryLedger {

    /** 全局判定步限（推导：7 个故障位 × 每位最多「1 次重放判定 ＋ 1 次收口判定」＝ 14）。 */
    public static final int DEFAULT_STEP_LIMIT =
            FailureSite.values().length * 2;

    /** 预算总表（前代契约现读，本层零自造常量）。 */
    public static Map<FailureSite, RecoveryBudget> contractBudgets() {
        Map<FailureSite, RecoveryBudget> m = new EnumMap<>(FailureSite.class);
        m.put(FailureSite.EVIDENCE_RETRIEVAL,
                RecoveryBudget.ofNode(com.zl.d71.workflow.WorkflowNode.EVIDENCE,
                        FailureSite.EVIDENCE_RETRIEVAL));
        m.put(FailureSite.CLASSIFICATION,
                RecoveryBudget.ofNode(com.zl.d71.workflow.WorkflowNode.CLASSIFY,
                        FailureSite.CLASSIFICATION));
        m.put(FailureSite.DRAFT_WRITE,
                RecoveryBudget.ofNode(com.zl.d71.workflow.WorkflowNode.RESOLVE,
                        FailureSite.DRAFT_WRITE));
        m.put(FailureSite.HUMAN_APPROVAL,
                RecoveryBudget.ofNode(com.zl.d71.workflow.WorkflowNode.APPROVAL,
                        FailureSite.HUMAN_APPROVAL));
        m.put(FailureSite.INPUT_VALIDATION,
                RecoveryBudget.ofChainStage(FailureSite.INPUT_VALIDATION, "INPUT_VALIDATE"));
        m.put(FailureSite.ANSWER_GENERATION,
                RecoveryBudget.ofChainStage(FailureSite.ANSWER_GENERATION, "ANSWER_GENERATE"));
        m.put(FailureSite.TOOL_QUERY,
                RecoveryBudget.ofChainStage(FailureSite.TOOL_QUERY, "RAG_RETRIEVE"));
        return Collections.unmodifiableMap(m);
    }

    private final Map<FailureSite, RecoveryBudget> budgets;
    private final int stepLimit;
    private final LongSupplier ticker;

    private final Map<FailureSite, Integer> attempts = new EnumMap<>(FailureSite.class);
    private final Map<FailureSite, Boolean> closed = new EnumMap<>(FailureSite.class);
    private final Map<FailureSite, RecoveryDecision> terminations = new EnumMap<>(FailureSite.class);
    private final Set<String> signatures = new LinkedHashSet<>();
    private final java.util.List<String> trace = new java.util.ArrayList<>();

    private final AtomicInteger decisions = new AtomicInteger();
    private final AtomicInteger replays = new AtomicInteger();
    private final AtomicInteger budgetStops = new AtomicInteger();
    private final AtomicInteger noProgressStops = new AtomicInteger();
    private final AtomicInteger forbiddenStops = new AtomicInteger();
    private final AtomicInteger upstreamStops = new AtomicInteger();
    private final AtomicInteger stepLimitStops = new AtomicInteger();
    private RecoveryDecision lastTermination;

    public RecoveryLedger(Map<FailureSite, RecoveryBudget> budgets, int stepLimit, LongSupplier ticker) {
        this.budgets = Objects.requireNonNull(budgets, "budgets");
        if (stepLimit < 1) {
            throw new IllegalArgumentException("stepLimit 须为正: " + stepLimit);
        }
        this.stepLimit = stepLimit;
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        for (FailureSite site : FailureSite.values()) {
            attempts.put(site, 0);
            closed.put(site, false);
            if (!budgets.containsKey(site)) {
                throw new IllegalArgumentException("缺该位预算，禁默认放大: " + site);
            }
        }
    }

    /** 按前代契约建账本（生产与测试共用同一构造入口，避免两套预算）。 */
    public static RecoveryLedger fromContract(LongSupplier ticker) {
        return new RecoveryLedger(contractBudgets(), DEFAULT_STEP_LIMIT, ticker);
    }

    /**
     * 对一个故障信号做一次判定（判定序七步的唯一实现处）。
     *
     * @throws IllegalStateException 策略表缺行，或同一信号被重复喂入同一位置超过设计
     */
    public RecoveryDecision decide(FailureSignal signal) {
        Objects.requireNonNull(signal, "signal");
        long start = ticker.getAsLong();
        // 步 1：查表（缺行即抛，无兜底）
        RecoveryPolicy.Row row = RecoveryPolicy.rowOf(signal.family(), signal.nature());
        FailureSite site = signal.site();
        RecoveryBudget budget = budgets.get(site);
        int used = Math.max(signal.attempt(), attempts.get(site));
        attempts.put(site, used);
        int left = budget.replaysLeft(used);

        // 步 2：该位是否已收口（上游已终态优先于一切）
        if (Boolean.TRUE.equals(closed.get(site))) {
            return terminate(signal, row, TerminationCause.UPSTREAM_TERMINAL, used, budget,
                    "该位已收口（前代实例已终止或本层已收口），禁再推进", start);
        }
        // 全局步限闸（先于重放判定，保证越限必止）
        if (decisions.get() >= stepLimit) {
            return terminate(signal, row, TerminationCause.STEP_LIMIT, used, budget,
                    "判定步数已达全局上限 " + stepLimit + "，兜底收口", start);
        }
        // 步 3／4／5：归属、性质、写位三道禁试
        if (!row.ownership().mayReplayHere()) {
            return terminate(signal, row, TerminationCause.REPLAY_FORBIDDEN, used, budget,
                    "重试权归" + row.ownership().label() + "，本层只判收口", start);
        }
        if (!row.nature().replayCandidate()) {
            return terminate(signal, row, TerminationCause.REPLAY_FORBIDDEN, used, budget,
                    "性质为" + row.nature().label() + "，重放必同果", start);
        }
        if (site.hasWriteEffect()) {
            return terminate(signal, row, TerminationCause.REPLAY_FORBIDDEN, used, budget,
                    "写副作用位无幂等键禁重放（防重复建单／重复审计）", start);
        }
        // 进展闸：同签名第二次出现即无进展
        if (signatures.contains(signal.signature())) {
            return terminate(signal, row, TerminationCause.NO_PROGRESS, used, budget,
                    "同签名重复，重放未带来可观测变化", start);
        }
        // 步 6：预算闸
        if (left < 1) {
            return terminate(signal, row, TerminationCause.BUDGET_EXHAUSTED, used, budget,
                    "该位预算 " + budget.maxAttempts() + " 次已用尽（出处 " + budget.source() + "）", start);
        }
        // 步 7：放行重放
        signatures.add(signal.signature());
        decisions.incrementAndGet();
        replays.incrementAndGet();
        long elapsed = Math.max(0L, ticker.getAsLong() - start);
        String note = "放行" + row.replayAction().label() + "，决策时剩余额度 " + left
                + " 次（上限 " + budget.maxAttempts() + "，本次占用 1 次，出处 " + budget.source() + "）";
        RecoveryDecision decision = new RecoveryDecision(signal, row.replayAction(), null, used,
                budget.maxAttempts(), left, row.ownership(), null, null, null, note, elapsed);
        trace.add(decision.brief());
        return decision;
    }

    private RecoveryDecision terminate(FailureSignal signal, RecoveryPolicy.Row row,
                                       TerminationCause cause, int used, RecoveryBudget budget,
                                       String why, long start) {
        signatures.add(signal.signature());
        decisions.incrementAndGet();
        closed.put(signal.site(), true);
        switch (cause) {
            case BUDGET_EXHAUSTED -> budgetStops.incrementAndGet();
            case NO_PROGRESS -> noProgressStops.incrementAndGet();
            case REPLAY_FORBIDDEN -> forbiddenStops.incrementAndGet();
            case UPSTREAM_TERMINAL -> upstreamStops.incrementAndGet();
            case STEP_LIMIT -> stepLimitStops.incrementAndGet();
        }
        long elapsed = Math.max(0L, ticker.getAsLong() - start);
        RecoveryAction action = row.terminalAction();
        WorkflowStatus status = row.terminalStatus();
        ResultCode code = signal.effectiveCode(row.resultCode());
        String inherit = "";
        if (cause == TerminationCause.UPSTREAM_TERMINAL) {
            RecoveryDecision prev = terminations.get(signal.site());
            if (prev != null) {
                // 已收口的位沿用首次结论：同一位不得因后来换了个故障族就报出第二个答案
                action = prev.action();
                status = prev.terminalStatus();
                code = prev.resultCode();
                inherit = "，沿用该位首次收口";
            }
        }
        String hintNote = code == row.resultCode() ? "" : "，码取前代提示";
        RecoveryDecision decision = new RecoveryDecision(signal, action, cause, used,
                budget.maxAttempts(), budget.replaysLeft(used), row.ownership(),
                status, code, cause.code(),
                why + "（收口 " + action.label() + " → " + status.name()
                        + "，码 " + code.name() + hintNote + inherit + "）", elapsed);
        trace.add(decision.brief());
        terminations.putIfAbsent(signal.site(), decision);
        if (lastTermination == null) {
            lastTermination = decision;
        }
        return decision;
    }

    /** 该位首次收口决策（未收口为 {@code null}）。 */
    public RecoveryDecision terminationOf(FailureSite site) {
        return terminations.get(site);
    }

    /** 已收口的位集合（快照，禁外部改写）。 */
    public Set<FailureSite> closedSites() {
        Set<FailureSite> out = new LinkedHashSet<>();
        for (Map.Entry<FailureSite, Boolean> e : closed.entrySet()) {
            if (Boolean.TRUE.equals(e.getValue())) {
                out.add(e.getKey());
            }
        }
        return Collections.unmodifiableSet(out);
    }

    public int attemptsOf(FailureSite site) {
        return attempts.get(site);
    }

    public int budgetOf(FailureSite site) {
        return budgets.get(site).maxAttempts();
    }

    public int replaysLeftOf(FailureSite site) {
        return budgets.get(site).replaysLeft(attempts.get(site));
    }

    public int decisions() {
        return decisions.get();
    }

    public int stepLimit() {
        return stepLimit;
    }

    public boolean isStepLimitReached() {
        return decisions.get() >= stepLimit;
    }

    public RecoveryDecision lastTermination() {
        return lastTermination;
    }

    /** 执行留痕（有序、单行、无正文）。 */
    public java.util.List<String> trace() {
        return java.util.List.copyOf(trace);
    }

    /** 计数摘要（演示与断言同源；不含耗时，保证同输入同输出可字符串比等）。 */
    public String counters() {
        int totalBudget = budgets.values().stream().mapToInt(RecoveryBudget::maxAttempts).sum();
        return "decisions=" + decisions.get() + " replays=" + replays.get()
                + " stops=" + (decisions.get() - replays.get())
                + " budgetStops=" + budgetStops.get()
                + " noProgress=" + noProgressStops.get()
                + " forbidden=" + forbiddenStops.get()
                + " upstream=" + upstreamStops.get()
                + " stepLimitStops=" + stepLimitStops.get()
                + " stepLimit=" + stepLimit + " totalBudget=" + totalBudget
                + " closed=" + closedSites().size();
    }
}
