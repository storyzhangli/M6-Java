package com.zl.d70.workflow;

import com.zl.d70.workflow.NodeOutcome;
import com.zl.d70.workflow.WorkflowNode;

/**
 * 节点执行留痕：一次实例内某节点的判定记录。
 *
 * <p>留痕的意义在于可核对「<b>未执行</b>」——被拒的实例里，下游节点必须显式记为
 * {@link NodeOutcome#NOT_REACHED} 而不是干脆没有记录。缺记录与未执行在审计面上是两件事：
 * 前者看不出是被拦还是漏跑，后者能。{@code DeviceIssueWorkflow} 在整链中止时会把剩余节点
 * 一律补成 {@code NOT_REACHED}，测试据此断言「越权时检索与建单端口调用数为 0」。</p>
 *
 * @param sequence 执行序号（从 1 起，与本实例节点推进顺序一致）
 * @param node     节点
 * @param outcome  节点结果
 * @param detail   脱敏说明（禁含身份原值、幂等键原值、密钥）
 */
public record WorkflowStep(int sequence, WorkflowNode node, NodeOutcome outcome, String detail) {
}
