package com.zl.d73.recovery;

import com.zl.d73.recovery.RecoveryBudget;
import com.zl.d73.workflow.RepeatPolicy;

/**
 * 故障位（本层自己的位置轴，<b>不</b>复用 {@code WorkflowNode}／{@code ChainStage}）。
 *
 * <p>为什么不复用：一条链上同一个 {@code WorkflowNode.RESOLVE} 有两个语义完全不同的出口
 * ——「回答生成」（读，可降级）与「草稿写入」（写，重放即重复建单）。把它们并成一个位，
 * 策略表就无法区分「降级回答」与「禁重放」，写副作用保护会当场失效。故本层按<b>副作用形态</b>
 * 切位，与 {@link RepeatPolicy} 的切法同源，但比节点更细。</p>
 *
 * <p>每个位的预算上限都有明确出处（{@link RecoveryBudget} 逐位回读前代契约），
 * 本枚举只声明「是否带写副作用」这一结构性事实——它同样来自前代 {@code RepeatPolicy}，
 * 不是本层新立的规则。</p>
 *
 * <p>记忆简语：七位三分——读位可试、写位禁试、人位等。</p>
 */
public enum FailureSite {

    /** 证据检索位（工作流 {@code EVIDENCE} ＋ 主链 {@code RAG_RETRIEVE}）：非锚定读，前代契约给 2 次。 */
    EVIDENCE_RETRIEVAL("证据检索", false),

    /** 分类位（工作流 {@code CLASSIFY} ＋ 主链 {@code INTENT_CLASSIFY}）：幂等读，契约 1 次。 */
    CLASSIFICATION("问题分类", false),

    /** 入参校验位（主链 {@code INPUT_VALIDATE}）：纯函数，契约 1 次。 */
    INPUT_VALIDATION("入参校验", false),

    /** 答案生成位（工作流 {@code RESOLVE} 回答分支 ＋ 主链 {@code ANSWER_GENERATE}）：读，模型面。 */
    ANSWER_GENERATION("答案生成", false),

    /** 结构化查询位（工具面 T2～T5 只读）：幂等读，但受主链「禁链上自动重试」约束为 1 次。 */
    TOOL_QUERY("结构化查询", false),

    /** 草稿写入位（工作流 {@code RESOLVE} 写分支）：写副作用，无键禁重放。 */
    DRAFT_WRITE("草稿写入", true),

    /** 人工裁决位（工作流 {@code APPROVAL}）：单次执行且有终态副作用，禁自动重放。 */
    HUMAN_APPROVAL("人工裁决", true);

    private final String label;
    private final boolean writeEffect;

    FailureSite(String label, boolean writeEffect) {
        this.label = label;
        this.writeEffect = writeEffect;
    }

    public String label() {
        return label;
    }

    /** 是否带写副作用（与 {@code RepeatPolicy.hasWriteEffect()} 同口径，禁在此之外另判）。 */
    public boolean hasWriteEffect() {
        return writeEffect;
    }

    /** 该位是否允许「无幂等键的原位重放」。写位为假——这是防重复建单的结构位。 */
    public boolean allowsBlindReplay() {
        return !writeEffect;
    }
}