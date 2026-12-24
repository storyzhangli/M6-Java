package com.zl.d71.mainchain.route;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 分支执行面替身（测试支撑件，<b>不是生产实现</b>）。
 *
 * <p>它存在的唯一理由是把「这次到底有没有打到业务面」变成可直接读取的整数，
 * 而不是靠日志行数或 mock 库的隐式校验。沿 D66 {@code ScriptedChainPorts} 的同一手法：
 * 计数位、身份位、可配置拒绝位三样齐全，任何「拒绝时零副作用」的断言都能落到具体数字上。</p>
 */
final class ScriptedBranchExecutors implements BranchExecutors {

    /** 每个分支的调用次数（含澄清一路）。 */
    private final Map<BusinessBranch, AtomicInteger> calls = new EnumMap<>(BusinessBranch.class);
    /** 每次调用观察到的身份（用于并发串线检测）。 */
    private final Map<BusinessBranch, String> principalSeen = new EnumMap<>(BusinessBranch.class);
    private final Set<BusinessBranch> unsupported;
    private final String terminalCode;
    private final boolean writeSideEffect;

    ScriptedBranchExecutors() {
        this(Set.of(), "SUCCESS", false);
    }

    ScriptedBranchExecutors(Set<BusinessBranch> unsupported, String terminalCode, boolean writeSideEffect) {
        this.unsupported = unsupported;
        this.terminalCode = terminalCode;
        this.writeSideEffect = writeSideEffect;
    }

    @Override
    public boolean supports(BusinessBranch branch) {
        return branch != null && !unsupported.contains(branch);
    }

    @Override
    public RouteExecutionReport knowledgeQa(RouteCall call) {
        return report(call, BusinessBranch.KNOWLEDGE_QA, false);
    }

    @Override
    public RouteExecutionReport deviceStatus(RouteCall call) {
        return report(call, BusinessBranch.DEVICE_STATUS, false);
    }

    @Override
    public RouteExecutionReport ticketQuery(RouteCall call) {
        return report(call, BusinessBranch.TICKET_QUERY, false);
    }

    @Override
    public RouteExecutionReport spareManual(RouteCall call) {
        return report(call, BusinessBranch.SPARE_MANUAL, false);
    }

    @Override
    public RouteExecutionReport spareStock(RouteCall call) {
        return report(call, BusinessBranch.SPARE_STOCK, false);
    }

    @Override
    public RouteExecutionReport ticketDraft(RouteCall call) {
        return report(call, BusinessBranch.TICKET_DRAFT, writeSideEffect);
    }

    @Override
    public RouteExecutionReport clarify(RouteCall call) {
        return report(call, BusinessBranch.CLARIFY, false);
    }

    private RouteExecutionReport report(RouteCall call, BusinessBranch slot, boolean written) {
        calls.computeIfAbsent(slot, key -> new AtomicInteger()).incrementAndGet();
        principalSeen.put(slot, call.auth() == null ? "-" : call.auth().userId());
        RouteDecision decision = call.decision();
        if (decision.outcome() == RouteOutcome.CLARIFY_REQUIRED) {
            return RouteExecutionReport.clarified(decision, 1L);
        }
        return RouteExecutionReport.executed(decision, terminalCode, written, "替身执行", 1L);
    }

    /** 某分支被调用次数。 */
    int times(BusinessBranch branch) {
        AtomicInteger value = calls.get(branch);
        return value == null ? 0 : value.get();
    }

    /** 全部业务面（不含澄清）调用总数——拒绝态必须为 0。 */
    int businessCallCount() {
        int total = 0;
        for (BusinessBranch branch : BusinessBranch.values()) {
            if (branch != BusinessBranch.CLARIFY) {
                total += times(branch);
            }
        }
        return total;
    }

    /** 含澄清在内的总调用数。 */
    int totalCallCount() {
        int total = 0;
        for (AtomicInteger value : calls.values()) {
            total += value.get();
        }
        return total;
    }

    /** 该分支上观察到的身份位。 */
    String principalAt(BusinessBranch branch) {
        return principalSeen.get(branch);
    }
}
