package com.zl.d73.recovery;

import com.zl.d73.recovery.FailureClassifier;
import com.zl.d73.recovery.RecoveryPolicy;

/**
 * 故障族（新增的第三根轴，与前代 {@code WorkflowNode}／{@code NodeOutcome}、
 * {@code ChainStage}／{@code StageOutcome}、{@code RouteOutcome} 并存不合并）。
 *
 * <p>本枚举只回答「这是哪一类失败」，<b>不</b>回答「该怎么办」——处置由
 * {@link RecoveryPolicy} 的（族 × 性质）行决定，避免把策略写进枚举（那样每加一条
 * 恢复规则都要改枚举，且无法与契约预算对账）。任务书点名的四类是前四个值，
 * 后两个值为闭合位：真实链上「身份被拒」与「事实不足」同样需要明确的终止态，
 * 若不入库，它们会被硬塞进 {@link #BUSINESS_CONFLICT} 而失去各自的恢复语义。</p>
 *
 * <p>与既有语义的对应关系（唯一分类入口在 {@link FailureClassifier}，本处不重复判定）：</p>
 * <ul>
 *   <li>{@link #RETRIEVAL_EMPTY} ← {@code NodeOutcome.EMPTY}／{@code StageOutcome.EMPTY}／
 *       {@code ToolOutcome.EMPTY}／{@code ChainVerdict.NO_EVIDENCE}——前代一致认定
 *       <b>空 ≠ 失败</b>（{@code StageOutcome.isTerminalFailure()} 不含 EMPTY），
 *       本族把它当「可改进的未达成」，而不是「故障」。</li>
 *   <li>{@link #TOOL_FAILURE} ← {@code ToolOutcome} 的非 SUCCESS／非 EMPTY 四值。</li>
 *   <li>{@link #MODEL_TIMEOUT} ← {@code ModelErrorCategory.READ_TIMEOUT}、
 *       {@code StageOutcome.TIMED_OUT}、{@code ChainVerdict.ANSWER_TIMEOUT}。</li>
 *   <li>{@link #BUSINESS_CONFLICT} ← {@code StateErrorKind.APPROVAL_CONFLICT}、
 *       幂等命中、D67 的多分支同现。</li>
 *   <li>{@link #PRINCIPAL_DENIED} ← {@code NodeOutcome.REJECTED_BY_POLICY}、
 *       {@code RouteOutcome.DENIED_UNAUTHORIZED}、{@code ToolOutcome.DENIED}。</li>
 *   <li>{@link #INPUT_INSUFFICIENT} ← {@code NodeOutcome.INPUT_REJECTED}、
 *       {@code StageOutcome.REJECTED}（入参面）、{@code ToolOutcome.INVALID_ARGS}。</li>
 * </ul>
 *
 * <p>记忆简语：一族六值，四点名两闭合；族只定性，怎么办看策略表。</p>
 */
public enum FailureFamily {

    /** 检索为空：查询成功但零命中（合法出口，非故障，可改写重试一次）。 */
    RETRIEVAL_EMPTY("检索为空"),

    /** 工具失败：结构化查询面返回非成功结论。 */
    TOOL_FAILURE("工具失败"),

    /** 模型超时：生成或分类调用超过韧性层预算。 */
    MODEL_TIMEOUT("模型超时"),

    /** 业务冲突：同一事实的两次判定不可兼得（裁决冲突、幂等命中、多分支同现）。 */
    BUSINESS_CONFLICT("业务冲突"),

    /** 身份或可见域被拒：重放必然同果，属终止族。 */
    PRINCIPAL_DENIED("身份或可见域拒绝"),

    /** 事实或入参不足：不能自动补，只能向用户澄清。 */
    INPUT_INSUFFICIENT("事实或入参不足");

    private final String label;

    FailureFamily(String label) {
        this.label = label;
    }

    /** 中文名（文档与导出同源取值位，禁在文档里另写一套字面）。 */
    public String label() {
        return label;
    }

    /**
     * 是否属「运维故障」口径——与前代 {@code StageOutcome.isOperationalFailure()} 同向：
     * 只有工具失败与模型超时计故障告警；检索为空属正常分流，冲突与拒绝属业务预期，
     * 事实不足属入参面。把它们混计会让「幻觉率／故障率」两条指标互相污染。
     */
    public boolean isOperationalFailure() {
        return this == TOOL_FAILURE || this == MODEL_TIMEOUT;
    }

    /** 是否可由用户补信息恢复（仅事实不足族；检索为空的「补」是改写查询而非问用户）。 */
    public boolean isUserRecoverable() {
        return this == INPUT_INSUFFICIENT;
    }
}
