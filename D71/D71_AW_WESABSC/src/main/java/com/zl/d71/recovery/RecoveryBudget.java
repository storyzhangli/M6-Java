package com.zl.d71.recovery;

import com.zl.d71.recovery.FailureSite;
import com.zl.d71.workflow.NodeContract;
import com.zl.d71.workflow.NodeContracts;
import com.zl.d71.workflow.RepeatPolicy;
import com.zl.d71.workflow.WorkflowNode;

/**
 * 重试预算：某一位最多允许几次尝试，以及这个数字<b>从哪来</b>。
 *
 * <p>本代不发明任何预算常量——五个位全部回读前代契约，出处写进 {@link #source()} 随决策一起
 * 输出，验收时可直接对账：改前代契约，本层预算随之变；改本层常量则跨层测试红。</p>
 *
 * <ul>
 *   <li>{@link FailureSite#EVIDENCE_RETRIEVAL} ← {@code NodeContracts.EVIDENCE.maxAttempts()}＝2
 *       （前代已声明但从未被引擎消费，本代是它第一次真的起作用）；</li>
 *   <li>{@link FailureSite#CLASSIFICATION}／{@link FailureSite#DRAFT_WRITE}／
 *       {@link FailureSite#HUMAN_APPROVAL} ← 同名工作流节点契约；</li>
 *   <li>{@link FailureSite#INPUT_VALIDATION}／{@link FailureSite#ANSWER_GENERATION}／
 *       {@link FailureSite#TOOL_QUERY} ← 主链 {@code StageContract} 的构造期常量 1
 *       （原文：「禁在链上自动重试」）。</li>
 * </ul>
 *
 * @param site       故障位
 * @param maxAttempts 允许尝试次数（含首次）
 * @param source     出处字面（导出与断言用）
 */
public record RecoveryBudget(FailureSite site, int maxAttempts, String source) {

    public RecoveryBudget {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("预算须为正: " + site + "=" + maxAttempts);
        }
    }

    /** 从工作流节点契约取预算（唯一契约读取入口）。 */
    public static RecoveryBudget ofNode(WorkflowNode node, FailureSite site) {
        NodeContract contract = NodeContracts.of(node);
        RepeatPolicy policy = contract.repeatPolicy();
        if (policy.hasWriteEffect() != site.hasWriteEffect()) {
            throw new IllegalStateException("故障位副作用属性与前代契约不符: " + site + " vs " + policy);
        }
        return new RecoveryBudget(site, contract.maxAttempts(),
                "NodeContracts." + node.name() + ".maxAttempts");
    }

    /** 主链阶段位：前代契约把 maxAttempts 钉为 1，本层照抄并记出处。 */
    public static RecoveryBudget ofChainStage(FailureSite site, String stageName) {
        return new RecoveryBudget(site, 1, "StageContract." + stageName + ".maxAttempts(恒 1)");
    }

    /** 剩余可重放次数（不含已执行的首次）。 */
    public int replaysLeft(int attemptsUsed) {
        return Math.max(0, maxAttempts - attemptsUsed);
    }
}