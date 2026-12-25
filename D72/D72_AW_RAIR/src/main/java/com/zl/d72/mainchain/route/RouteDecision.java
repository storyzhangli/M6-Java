package com.zl.d72.mainchain.route;

import com.zl.d72.device.model.ConfidenceLevel;
import com.zl.d72.mainchain.ChainIntent;
import com.zl.d72.mainchain.route.BusinessBranch;
import com.zl.d72.mainchain.route.RouteFacts;
import com.zl.d72.mainchain.route.RouteOutcome;
import com.zl.d72.mainchain.route.RouteTarget;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 路由结论（的判定产物，<b>不可变 record，禁 {@code Map} 承载</b>）。
 *
 * <p>字段设计里唯一容易被写错的是 {@link #target()} 与 {@code branch().target()} 的差别：
 * 前者是<b>本次实际会触达的面</b>，后者是<b>该分支默认的执行面</b>。
 * 拒绝类结论必须把 {@code target} 落成 {@link RouteTarget#NONE}，同时保留 {@code branch}
 * 与 {@code toolName} 作证据位——这样审计既能回答「拒绝了什么」，也能回答「本来会打到哪个工具」，
 * 而不会因为把 target 留成分盘面而在下游被误读为「已经派发」。</p>
 *
 * <p>构造期不变量（违反即 {@code IllegalArgumentException}，不允许「先造出来再说」）：</p>
 * <ul>
 *   <li>{@code toolName} 必须等于 {@code branch.boundToolName()}，无绑定工具的分支禁塞工具名；</li>
 *   <li>{@code DISPATCHED} 只能配数据面目标，且不得带冲突候选集（冲突必澄清）；</li>
 *   <li>{@code CLARIFY_REQUIRED} 必配澄清面且必带澄清问题；</li>
 *   <li>{@code DENIED_OUT_OF_SCOPE} 必配越界分支；一切拒绝/阻断必配 {@code NONE} 目标；</li>
 *   <li>{@code reasonCode} 为封闭字面形状（大写字母／数字／下划线），禁自由文本或身份原值入位。</li>
 * </ul>
 *
 * @param branch           业务分支（细轴结论）
 * @param target           本次实际触达的执行面
 * @param outcome          路由终态
 * @param confidence       定性把握度
 * @param coarseIntent     主链粗轴结论（留作两轴对账位）
 * @param toolName         在册工具名（无绑定为 {@code null}）
 * @param reasonCode       判定原因码
 * @param conflictBranches 词面同现的冲突分支集（可空集）
 * @param clarifyQuestion  澄清问题（仅澄清态非空）
 */
public record RouteDecision(BusinessBranch branch,
                            RouteTarget target,
                            RouteOutcome outcome,
                            ConfidenceLevel confidence,
                            ChainIntent coarseIntent,
                            String toolName,
                            String reasonCode,
                            List<BusinessBranch> conflictBranches,
                            String clarifyQuestion) {

    private static final Pattern CODE_SHAPE = Pattern.compile("[A-Z0-9_]{1,64}");

    public RouteDecision {
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(coarseIntent, "coarseIntent");
        conflictBranches = List.copyOf(conflictBranches);

        String bound = branch.boundToolName();
        if (!Objects.equals(bound, toolName)) {
            throw new IllegalArgumentException("工具名必须与分支绑定一致: branch=" + branch + " toolName=" + toolName);
        }
        if (reasonCode == null || !CODE_SHAPE.matcher(reasonCode).matches()) {
            throw new IllegalArgumentException("reasonCode 必须是封闭字面形状: " + reasonCode);
        }
        switch (outcome) {
            case DISPATCHED -> {
                if (!target.touchesDataPlane()) {
                    throw new IllegalArgumentException("放行结论必须指向数据面: " + target);
                }
                if (branch == BusinessBranch.CLARIFY || branch == BusinessBranch.OUT_OF_SCOPE_REJECT) {
                    throw new IllegalArgumentException("澄清/越界分支不得放行: " + branch);
                }
                if (!conflictBranches.isEmpty()) {
                    throw new IllegalArgumentException("冲突集非空时禁放行: " + conflictBranches);
                }
            }
            case CLARIFY_REQUIRED -> {
                if (target != RouteTarget.CLARIFICATION) {
                    throw new IllegalArgumentException("澄清结论只能配澄清面: " + target);
                }
                if (clarifyQuestion == null || clarifyQuestion.isBlank()) {
                    throw new IllegalArgumentException("澄清结论必须给出可执行的追问文本");
                }
            }
            case DENIED_OUT_OF_SCOPE -> {
                if (branch != BusinessBranch.OUT_OF_SCOPE_REJECT || target != RouteTarget.NONE) {
                    throw new IllegalArgumentException("越界拒绝必须落越界分支与无执行面");
                }
            }
            case DENIED_UNAUTHORIZED, BLOCKED_UNBOUND, BLOCKED_CHAIN_PRECONDITION -> {
                if (target != RouteTarget.NONE) {
                    throw new IllegalArgumentException("拒绝/阻断结论的目标面必须是 NONE: " + target);
                }
            }
        }
        if (outcome != RouteOutcome.CLARIFY_REQUIRED && clarifyQuestion != null) {
            throw new IllegalArgumentException("非澄清结论禁携带追问文本（避免把拒绝写成问询）");
        }
    }

    /** 放行结论。 */
    public static RouteDecision dispatch(RouteFacts facts, BusinessBranch branch, ConfidenceLevel confidence,
                                         ChainIntent coarseIntent, String reasonCode) {
        return new RouteDecision(branch, branch.target(), RouteOutcome.DISPATCHED, confidence,
                coarseIntent, branch.boundToolName(), reasonCode, List.of(), null);
    }

    /** 澄清结论（追问文本由 {@code RouteTable#clarifyQuestionFor} 同源给出）。 */
    public static RouteDecision clarify(BusinessBranch branch, ConfidenceLevel confidence,
                                        ChainIntent coarseIntent, String reasonCode,
                                        List<BusinessBranch> conflictBranches, String question) {
        return new RouteDecision(branch == null ? BusinessBranch.CLARIFY : branch,
                RouteTarget.CLARIFICATION, RouteOutcome.CLARIFY_REQUIRED, confidence,
                coarseIntent, branch == null ? null : branch.boundToolName(),
                reasonCode, conflictBranches, question);
    }

    /** 拒绝结论（越权/越界/阻断统一入口，目标面强制 NONE）。 */
    public static RouteDecision refusal(RouteOutcome outcome, BusinessBranch branch, ConfidenceLevel confidence,
                                        ChainIntent coarseIntent, String reasonCode) {
        return new RouteDecision(branch, RouteTarget.NONE, outcome, confidence,
                coarseIntent, branch.boundToolName(), reasonCode, List.of(), null);
    }

    /** 本次结论是否授权触达业务执行面（唯一放行位）。 */
    public boolean executesBusinessSide() {
        return outcome.executesBusinessSide();
    }

    /** 是否属拒绝/阻断族。 */
    public boolean isRefusal() {
        return outcome.isRefusal();
    }

    /** 是否被派发到在册工具面（守卫与演示用）。 */
    public boolean targetsNativeTool() {
        return outcome == RouteOutcome.DISPATCHED && target == RouteTarget.NATIVE_TOOL;
    }

    /** 单行导出（路由表与误分类清单同源取此，禁各处手拼格式）。 */
    public String line() {
        return branch.name() + "|" + outcome.name() + "|" + target.name() + "|" + confidence.name()
                + "|" + coarseIntent.name() + "|" + (toolName == null ? "-" : toolName)
                + "|" + reasonCode + "|" + (conflictBranches.isEmpty() ? "-" : conflictBranches.size() + "冲突");
    }
}
