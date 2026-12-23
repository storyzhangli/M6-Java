package com.zl.d70.mainchain.route;

import com.zl.d70.mainchain.route.BusinessBranch;
import com.zl.d70.mainchain.route.RouteDecision;
import com.zl.d70.mainchain.route.RouteOutcome;
import com.zl.d70.mainchain.route.RouteTarget;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 分支执行报告（路由层回收的唯一结果形状）。
 *
 * <p>本 record 的设计意图有两条，都是为了把「说了什么」和「做了什么」分开：</p>
 * <ul>
 *   <li>{@link #executed()} 记录业务面是否真被调用——它与 {@link RouteDecision#outcome()}
 *       的乘积就是审计要的那个数：<b>拒绝态必须恒为 {@code false}</b>，
 *       这条不变量在构造期即锁死（非 {@link RouteOutcome#DISPATCHED} 且非澄清，
 *       却声称已执行，直接抛异常）；</li>
 *   <li>{@link #sideEffectWritten()} 只在工单草稿分支真落草稿时为真。
 *       「路由到了写面」与「写了单」是两件事，混成一个布尔位就再也回答不了
 *       「这次越权请求到底建没建单」。</li>
 * </ul>
 *
 * <p>{@link #terminalCode()} 承载下游终态<b>名称</b>（如工具面的 {@code ToolOutcome} 名、
 * 链层的 {@code ChainVerdict} 名），以字符串而非枚举入位：本代不扩 {@code ToolOutcome}、
 * 不新增错误码（线规 §6.3），只做名称透传与留证。</p>
 *
 * @param branch            被服务（或被拒）的分支
 * @param target            实际触达面
 * @param outcome           路由终态（与决策同源，禁二次改判）
 * @param toolName          在册工具名（无绑定为 {@code null}）
 * @param terminalCode      下游终态名（可空）
 * @param executed          业务面是否真被调用
 * @param sideEffectWritten 是否真落了业务写副作用
 * @param summary           人读摘要（禁含凭据、身份原值与完整 Prompt）
 * @param elapsedMillis     本次执行耗时
 */
public record RouteExecutionReport(BusinessBranch branch,
                                   RouteTarget target,
                                   RouteOutcome outcome,
                                   String toolName,
                                   String terminalCode,
                                   boolean executed,
                                   boolean sideEffectWritten,
                                   String summary,
                                   long elapsedMillis) {

    private static final Pattern CODE_SHAPE = Pattern.compile("[A-Z0-9_]{1,64}");

    public RouteExecutionReport {
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(outcome, "outcome");
        if (elapsedMillis < 0) {
            throw new IllegalArgumentException("elapsedMillis 禁为负: " + elapsedMillis);
        }
        if (terminalCode != null && !CODE_SHAPE.matcher(terminalCode).matches()) {
            throw new IllegalArgumentException("terminalCode 必须是封闭字面形状: " + terminalCode);
        }
        if (sideEffectWritten && !branch.isWriteSide()) {
            throw new IllegalArgumentException("只读分支不得声称写了业务数据: " + branch);
        }
        if (sideEffectWritten && outcome != RouteOutcome.DISPATCHED) {
            throw new IllegalArgumentException("非放行结论不得有业务写副作用: " + outcome);
        }
        if (!executed && sideEffectWritten) {
            throw new IllegalArgumentException("未执行却声称写了数据（自相矛盾的报告）");
        }
        if (!executed && outcome == RouteOutcome.DISPATCHED) {
            throw new IllegalArgumentException("放行结论必须报告已执行（否则放行是空承诺）");
        }
        if (outcome != RouteOutcome.DISPATCHED && !sideEffectWritten && summary == null) {
            summary = "未执行业务面";
        }
    }

    /** 拒绝/阻断报告：业务面零调用、零写。 */
    public static RouteExecutionReport notExecuted(RouteDecision decision) {
        Objects.requireNonNull(decision, "decision");
        return new RouteExecutionReport(decision.branch(), RouteTarget.NONE, decision.outcome(),
                decision.toolName(), decision.outcome().code(), false, false,
                "路由拒绝，业务面零调用（" + decision.reasonCode() + "）", 0L);
    }

    /** 澄清投递报告：只走澄清面，数据面零调用。 */
    public static RouteExecutionReport clarified(RouteDecision decision, long elapsedMillis) {
        Objects.requireNonNull(decision, "decision");
        return new RouteExecutionReport(decision.branch(), RouteTarget.CLARIFICATION,
                RouteOutcome.CLARIFY_REQUIRED, decision.toolName(), "ROUTE_CLARIFY_DELIVERED",
                true, false, decision.clarifyQuestion(), elapsedMillis);
    }

    /** 业务面执行报告。 */
    public static RouteExecutionReport executed(RouteDecision decision, String terminalCode,
                                               boolean sideEffectWritten, String summary, long elapsedMillis) {
        Objects.requireNonNull(decision, "decision");
        return new RouteExecutionReport(decision.branch(), decision.target(), RouteOutcome.DISPATCHED,
                decision.toolName(), terminalCode, true, sideEffectWritten, summary, elapsedMillis);
    }

    /** 单行导出（演示与清单同源取此）。 */
    public String line() {
        return branch.name() + "|" + outcome.name() + "|executed=" + executed + "|write=" + sideEffectWritten
                + "|tool=" + (toolName == null ? "-" : toolName)
                + "|terminal=" + (terminalCode == null ? "-" : terminalCode)
                + "|" + elapsedMillis + "ms";
    }
}
