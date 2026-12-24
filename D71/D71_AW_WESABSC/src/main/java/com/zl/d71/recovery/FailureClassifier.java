package com.zl.d71.recovery;

import com.zl.d71.common.ResultCode;
import com.zl.d71.mainchain.ChainStage;
import com.zl.d71.mainchain.ChainVerdict;
import com.zl.d71.mainchain.StageOutcome;
import com.zl.d71.mainchain.route.RouteOutcome;
import com.zl.d71.recovery.FailureFamily;
import com.zl.d71.recovery.FailureSignal;
import com.zl.d71.resilience.ModelErrorCategory;
import com.zl.d71.statemachine.StateErrorKind;
import com.zl.d71.tool.ToolOutcome;
import com.zl.d71.workflow.NodeOutcome;
import com.zl.d71.workflow.WorkflowNode;

/**
 * 故障分类器：<b>全层唯一</b>的「前代结论 → 故障信号」入口。
 *
 * <p>设计立场（三条，均有对应测试）：</p>
 * <ol>
 *   <li><b>不新立判据</b>。族与性质一律由前代封闭枚举<b>一对一</b>导出，本类不含任何
 *       字符串匹配、阈值或启发式；判定逻辑仍在前代原地（如 {@code StageOutcome.EMPTY}
 *       是不是失败由 D66 决定，本层不推翻）。</li>
 *   <li><b>非故障返回 {@code null}</b>，而不是硬造一个信号。成功、降级、挂起、未达、
 *       移交、核验未通过都不属「可恢复故障」；把它们塞进族里会让恢复层获得
 *       重新裁决前代判定的权力（越权）。</li>
 *   <li><b>来源字面必填</b>（{@link FailureSignal#sourceEnum()}），取不到来源的信号
 *       不允许构造——否则进展签名失去区分力，无进展检测形同虚设。</li>
 * </ol>
 *
 * <p>{@code ModelErrorCategory.UNKNOWN} 归 {@link FailureFamily#TOOL_FAILURE}／{@code PERMANENT}
 * 而非模型超时：原因未知的失败不该被当成「再试一次也许好」，按后端失败兜底才符合
 * fail-closed 立场（由 {@code FaultInjectionTest} 钉住）。</p>
 *
 * <p>刻意<b>不</b>映射的结论（登记为边界，由 {@code CrossLayerTest} 钉住不得回流）：
 * {@code ANSWER_UNVERIFIED}、{@code ANSWER_FABRICATED_URL}、{@code EVIDENCE_REVOKED}、
 * {@code ANSWERED}、{@code NEEDS_CLARIFICATION} 之外的分流位、
 * {@code RouteOutcome.BLOCKED_CHAIN_PRECONDITION}（属「上游已终态」，由账本的
 * {@link TerminationCause#UPSTREAM_TERMINAL} 承担）、{@code NodeOutcome.NOT_REACHED}／
 * {@code DEGRADED}／{@code SUSPENDED} 之外的正常位。理由：这些是<b>判定结论</b>而非
 * <b>故障</b>，恢复层一旦接管就等于允许把「已拒」重试成「通过」。</p>
 *
 * <p>记忆简语：只翻译不裁决；非故障给空；来源不许缺。</p>
 */
public final class FailureClassifier {

    /** 工作流节点 → 故障位。{@code RESOLVE} 需由调用方指明走回答分支还是写草稿分支。 */
    public static FailureSite siteOf(WorkflowNode node, boolean draftBranch) {
        if (node == null) {
            throw new IllegalArgumentException("node 不可为空");
        }
        return switch (node) {
            case AUTHZ -> FailureSite.INPUT_VALIDATION;
            case CLASSIFY -> FailureSite.CLASSIFICATION;
            case EVIDENCE -> FailureSite.EVIDENCE_RETRIEVAL;
            case RISK -> FailureSite.INPUT_VALIDATION;
            case RESOLVE -> draftBranch ? FailureSite.DRAFT_WRITE : FailureSite.ANSWER_GENERATION;
            case APPROVAL -> FailureSite.HUMAN_APPROVAL;
        };
    }

    /** 主链阶段 → 故障位（四阶段与工具面各归其位，禁跨段推定）。 */
    public static FailureSite siteOf(ChainStage stage) {
        if (stage == null) {
            throw new IllegalArgumentException("stage 不可为空");
        }
        return switch (stage) {
            case INPUT_VALIDATE -> FailureSite.INPUT_VALIDATION;
            case INTENT_CLASSIFY -> FailureSite.CLASSIFICATION;
            case RAG_RETRIEVE -> FailureSite.EVIDENCE_RETRIEVAL;
            case ANSWER_GENERATE -> FailureSite.ANSWER_GENERATION;
        };
    }

    /**
     * 节点结论 → 信号。
     *
     * <p>{@code ACCEPTED}／{@code DEGRADED}／{@code NOT_REACHED} 返回 {@code null}：
     * 前两个是成功或安全降级，第三个「未达」不属本节点判定（D64 契约原文如此）。</p>
     */
    public static FailureSignal fromNodeOutcome(FailureSite site, NodeOutcome outcome, int attempt) {
        if (outcome == null) {
            throw new IllegalArgumentException("outcome 不可为空");
        }
        return switch (outcome) {
            case ACCEPTED, DEGRADED, NOT_REACHED -> null;
            case EMPTY -> new FailureSignal(site, FailureFamily.RETRIEVAL_EMPTY,
                    FailureNature.TRANSIENT, attempt, "NodeOutcome.EMPTY", null);
            case SUSPENDED -> new FailureSignal(site, FailureFamily.BUSINESS_CONFLICT,
                    FailureNature.POLICY, attempt, "NodeOutcome.SUSPENDED", "待人工，非故障");
            case REJECTED_BY_POLICY -> new FailureSignal(site, FailureFamily.PRINCIPAL_DENIED,
                    FailureNature.POLICY, attempt, "NodeOutcome.REJECTED_BY_POLICY", null);
            case INPUT_REJECTED -> new FailureSignal(site, FailureFamily.INPUT_INSUFFICIENT,
                    FailureNature.POLICY, attempt, "NodeOutcome.INPUT_REJECTED", null);
            case BACKEND_UNAVAILABLE -> new FailureSignal(site, FailureFamily.TOOL_FAILURE,
                    FailureNature.TRANSIENT, attempt, "NodeOutcome.BACKEND_UNAVAILABLE", null);
        };
    }

    /** 主链阶段结论 → 信号（{@code EMPTY} 与 {@code DEGRADED} 不属失败，与前代同源）。 */
    public static FailureSignal fromStageOutcome(FailureSite site, StageOutcome outcome, int attempt) {
        if (outcome == null) {
            throw new IllegalArgumentException("outcome 不可为空");
        }
        return switch (outcome) {
            case PASSED, DEGRADED, EMPTY, NOT_REACHED -> null;
            case REJECTED -> new FailureSignal(site, FailureFamily.INPUT_INSUFFICIENT,
                    FailureNature.POLICY, attempt, "StageOutcome.REJECTED", null);
            case TIMED_OUT -> new FailureSignal(site, FailureFamily.MODEL_TIMEOUT,
                    FailureNature.PERMANENT, attempt, "StageOutcome.TIMED_OUT",
                    "韧性层已在其内重试，本层不再计数");
            case BACKEND_UNAVAILABLE -> new FailureSignal(site, FailureFamily.TOOL_FAILURE,
                    FailureNature.TRANSIENT, attempt, "StageOutcome.BACKEND_UNAVAILABLE", null);
            case UNVERIFIED -> new FailureSignal(site, FailureFamily.BUSINESS_CONFLICT,
                    FailureNature.PERMANENT, attempt, "StageOutcome.UNVERIFIED",
                    "核验未采信属结论，不自动重放");
        };
    }

    /** 工具结论 → 信号。{@code SUCCESS} 返回 {@code null}。 */
    public static FailureSignal fromToolOutcome(FailureSite site, ToolOutcome outcome, int attempt) {
        if (outcome == null) {
            throw new IllegalArgumentException("outcome 不可为空");
        }
        return switch (outcome) {
            case SUCCESS -> null;
            case EMPTY -> new FailureSignal(site, FailureFamily.RETRIEVAL_EMPTY,
                    FailureNature.TRANSIENT, attempt, "ToolOutcome.EMPTY", null);
            case TIMEOUT -> new FailureSignal(site, FailureFamily.MODEL_TIMEOUT,
                    FailureNature.PERMANENT, attempt, "ToolOutcome.TIMEOUT", null);
            case DENIED -> new FailureSignal(site, FailureFamily.PRINCIPAL_DENIED,
                    FailureNature.POLICY, attempt, "ToolOutcome.DENIED", null);
            case INVALID_ARGS -> new FailureSignal(site, FailureFamily.INPUT_INSUFFICIENT,
                    FailureNature.USER_INPUT, attempt, "ToolOutcome.INVALID_ARGS", null);
            case BACKEND_FAIL -> new FailureSignal(site, FailureFamily.TOOL_FAILURE,
                    FailureNature.TRANSIENT, attempt, "ToolOutcome.BACKEND_FAIL", null);
            case DISABLED -> new FailureSignal(site, FailureFamily.TOOL_FAILURE,
                    FailureNature.POLICY, attempt, "ToolOutcome.DISABLED",
                    "与路由层 BLOCKED_UNBOUND 同源，不降级问答");
        };
    }

    /**
     * 模型错误分类 → 信号。
     *
     * <p>{@code nature} 取前代 {@code ModelErrorCategory.isRetryable()} 原值，<b>不</b>读
     * {@code retryOnReadTimeout} 配置位——那个开关属韧性层，本层读了就会形成第二套重试规则源。
     * 无论性质是瞬时还是永久，族为 {@link FailureFamily#MODEL_TIMEOUT} 的行都把归属
     * 钉在 {@link RetryOwnership#RESILIENCE_LAYER}，本层最终不重放（见策略表注）。</p>
     */
    public static FailureSignal fromModelErrorCategory(FailureSite site, ModelErrorCategory category,
                                                      int attempt) {
        if (category == null) {
            throw new IllegalArgumentException("category 不可为空");
        }
        FailureFamily family = switch (category) {
            case READ_TIMEOUT, RATE_LIMIT_RECOVERABLE, UPSTREAM_UNAVAILABLE, CONNECT_FAILURE ->
                    FailureFamily.MODEL_TIMEOUT;
            case AUTH_ERROR, MODEL_NOT_FOUND, CONTENT_POLICY_REJECT, PARAM_ERROR,
                    RESPONSE_PARSE_ERROR, UNKNOWN -> FailureFamily.TOOL_FAILURE;
            case CLIENT_CANCELLED -> null;
        };
        if (family == null) {
            return null;
        }
        FailureNature nature = category.isRetryable() ? FailureNature.TRANSIENT : FailureNature.PERMANENT;
        if (category == ModelErrorCategory.CONTENT_POLICY_REJECT || category == ModelErrorCategory.AUTH_ERROR) {
            nature = FailureNature.POLICY;
        }
        return new FailureSignal(site, family, nature, attempt, "ModelErrorCategory." + category.name(), null);
    }

    /** 状态机错误种类 → 信号（11 值全覆盖，无 {@code null} 分支：落到状态机的错误都是故障）。 */
    public static FailureSignal fromStateErrorKind(FailureSite site, StateErrorKind kind, int attempt) {
        if (kind == null) {
            throw new IllegalArgumentException("kind 不可为空");
        }
        FailureFamily family;
        FailureNature nature;
        switch (kind) {
            case INPUT_INSUFFICIENT -> {
                family = FailureFamily.INPUT_INSUFFICIENT;
                nature = FailureNature.USER_INPUT;
            }
            case PRINCIPAL_UNTRUSTED, SCOPE_NOT_DERIVED -> {
                family = FailureFamily.PRINCIPAL_DENIED;
                nature = FailureNature.POLICY;
            }
            case EVIDENCE_SOURCE_DOWN -> {
                family = FailureFamily.TOOL_FAILURE;
                nature = FailureNature.TRANSIENT;
            }
            case DRAFT_WRITE_FAILED, APPROVAL_AUDIT_FAILED, SYSTEM_FAILURE -> {
                family = FailureFamily.TOOL_FAILURE;
                nature = FailureNature.PERMANENT;
            }
            case DRAFT_NOT_FOUND, APPROVAL_EXPIRED -> {
                family = FailureFamily.BUSINESS_CONFLICT;
                nature = FailureNature.PERMANENT;
            }
            case APPROVAL_CONFLICT -> {
                family = FailureFamily.BUSINESS_CONFLICT;
                nature = FailureNature.POLICY;
            }
            case MODEL_UNAVAILABLE -> {
                family = FailureFamily.MODEL_TIMEOUT;
                nature = FailureNature.TRANSIENT;
            }
            default -> throw new IllegalStateException("状态机错误种类未登记映射: " + kind);
        }
        // 前代 StateErrorKind 自带 resultCodeName()，本层据此携带提示码，禁由表内兜底码覆盖
        return new FailureSignal(site, family, nature, attempt, "StateErrorKind." + kind.name(), null)
                .withHint(ResultCode.valueOf(kind.resultCodeName()));
    }

    /**
     * 路由终态 → 信号。{@code DISPATCHED} 与 {@code BLOCKED_CHAIN_PRECONDITION} 返回
     * {@code null}（后者属上游已终态，由账本 {@code UPSTREAM_TERMINAL} 承担）。
     */
    public static FailureSignal fromRouteOutcome(FailureSite site, RouteOutcome outcome, int attempt) {
        if (outcome == null) {
            throw new IllegalArgumentException("outcome 不可为空");
        }
        return switch (outcome) {
            case DISPATCHED, BLOCKED_CHAIN_PRECONDITION -> null;
            case CLARIFY_REQUIRED -> new FailureSignal(site, FailureFamily.BUSINESS_CONFLICT,
                    FailureNature.USER_INPUT, attempt, "RouteOutcome.CLARIFY_REQUIRED", "多分支同现");
            case DENIED_UNAUTHORIZED -> new FailureSignal(site, FailureFamily.PRINCIPAL_DENIED,
                    FailureNature.POLICY, attempt, "RouteOutcome.DENIED_UNAUTHORIZED", null);
            case DENIED_OUT_OF_SCOPE -> new FailureSignal(site, FailureFamily.BUSINESS_CONFLICT,
                    FailureNature.POLICY, attempt, "RouteOutcome.DENIED_OUT_OF_SCOPE", "越界不重放");
            case BLOCKED_UNBOUND -> new FailureSignal(site, FailureFamily.TOOL_FAILURE,
                    FailureNature.POLICY, attempt, "RouteOutcome.BLOCKED_UNBOUND", null);
        };
    }

    /** 链结论 → 信号（只登记四类＋两闭合族对应的结论位，其余返回 {@code null}）。 */
    public static FailureSignal fromChainVerdict(FailureSite site, ChainVerdict verdict, int attempt) {
        if (verdict == null) {
            throw new IllegalArgumentException("verdict 不可为空");
        }
        FailureFamily family;
        FailureNature nature;
        switch (verdict) {
            case NO_EVIDENCE -> {
                family = FailureFamily.RETRIEVAL_EMPTY;
                nature = FailureNature.TRANSIENT;
            }
            case INPUT_REJECTED -> {
                family = FailureFamily.INPUT_INSUFFICIENT;
                nature = FailureNature.POLICY;
            }
            case PRINCIPAL_UNTRUSTED, SCOPE_DENIED -> {
                family = FailureFamily.PRINCIPAL_DENIED;
                nature = FailureNature.POLICY;
            }
            case CONFIG_MISSING, MODEL_UNCONFIGURED -> {
                family = FailureFamily.TOOL_FAILURE;
                nature = FailureNature.POLICY;
            }
            case PORT_FAILURE, RETRIEVAL_UNAVAILABLE -> {
                family = FailureFamily.TOOL_FAILURE;
                nature = FailureNature.TRANSIENT;
            }
            case ANSWER_TIMEOUT -> {
                family = FailureFamily.MODEL_TIMEOUT;
                nature = FailureNature.PERMANENT;
            }
            default -> {
                return null;
            }
        }
        return new FailureSignal(site, family, nature, attempt, "ChainVerdict." + verdict.name(), null);
    }

    private FailureClassifier() {
    }
}
