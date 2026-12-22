package com.zl.d69.workflow;

import com.zl.d69.workflow.DecisionOwner;
import com.zl.d69.workflow.NodeOutcome;
import com.zl.d69.workflow.RepeatPolicy;
import com.zl.d69.workflow.WorkflowNode;

import java.util.List;
import java.util.Objects;

/**
 * 单节点契约：把「输入 / 输出 / 失败状态 / 可重复执行条件」四项做成构造期即校验的数据，
 * 而不是文档里的段落。
 *
 * <p><b>为什么用构造期校验而不是「先写出来再测」</b>：契约表是本代的核心交付物，它的价值在于
 * 「不完整就装不出来」。若允许一个没声明失败态、或声明了写副作用却没声明幂等键来源的节点存在，
 * 那么任何后续测试都只是在描述一个本就不成立的契约。因此本 record 的紧凑构造器是<b>闸门</b>：
 * 违反下列任一条件直接抛 {@code IllegalArgumentException}，装配失败（fail-closed）。</p>
 *
 * <p>闸门清单（每条都可被测试反向验证——构造非法契约必须抛）：</p>
 * <ol>
 *   <li>输入位、输出位、成功态集合、非成功态集合皆非空，且<b>成功态与非成功态不得相交</b>
 *       （相交等于同一执行既算成功又算失败，状态机失去分辨力）；</li>
 *   <li>非成功态集合禁含 {@link NodeOutcome#ACCEPTED}，成功态集合禁含
 *       {@link NodeOutcome#NOT_REACHED}（未达不是本节点的判定结果）；</li>
 *   <li>写副作用策略必须声明 {@code keySource}；反之无写副作用节点<b>禁</b>声明键来源
 *       （声明了就是对外宣称「此节点可重放写」，属无依据扩面）；</li>
 *   <li>{@link RepeatPolicy#SINGLE_SHOT_AFTER_EFFECT} 的 {@code maxAttempts} 必须为 1；</li>
 *   <li>判定权与候选位一致：{@link DecisionOwner#WORKFLOW_ONLY} / {@link DecisionOwner#HUMAN_ONLY}
 *       禁声明 Agent 候选位且节点必须置 {@code agentForbidden}；
 *       {@link DecisionOwner#WORKFLOW_VALIDATED_AGENT} 必须声明候选位且边界位须为「可提案」。</li>
 * </ol>
 *
 * <p><b>为何成功态是集合而不是单值</b>：{@link WorkflowNode#RESOLVE} 一个节点承载两条出口——
 * 低风险直接回答（{@code ACCEPTED}）与高风险落草稿待裁决（{@code SUSPENDED}）。若强行写成单值，
 * 就只能把另一条出口塞进失败态集合，等于用数据模型宣称「回答不是本节点的成功结果」，
 * 与需求（回答/工单草稿为同一节点的两条合法出口）相悖。</p>
 *
 * @param node             节点标识
 * @param requiredInputs   该节点成立所需的输入位（服务端字段以名字表达，不含类型噪声）
 * @param declaredOutputs  该节点被契约接受的输出位
 * @param acceptedOutcomes 该节点的合法成功态集合（≥1）
 * @param altOutcomes      该节点显式声明的非成功态集合（拒绝/降级/故障/入参违规）
 * @param repeatPolicy     可重复执行条件
 * @param owner            判定权归属（本代边界设计的表达位）
 * @param maxAttempts      单次实例内允许的执行次数上限
 * @param keySource        幂等键来源；无写副作用时为 {@code null}
 * @param agentInputField  Agent 可提交的候选位；无 Agent 参与时为 {@code null}
 */
public record NodeContract(WorkflowNode node,
                           List<String> requiredInputs,
                           List<String> declaredOutputs,
                           List<NodeOutcome> acceptedOutcomes,
                           List<NodeOutcome> altOutcomes,
                           RepeatPolicy repeatPolicy,
                           DecisionOwner owner,
                           int maxAttempts,
                           String keySource,
                           String agentInputField) {

    public NodeContract {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(repeatPolicy, "repeatPolicy");
        Objects.requireNonNull(owner, "owner");
        requiredInputs = List.copyOf(Objects.requireNonNull(requiredInputs, "requiredInputs"));
        declaredOutputs = List.copyOf(Objects.requireNonNull(declaredOutputs, "declaredOutputs"));
        acceptedOutcomes = List.copyOf(Objects.requireNonNull(acceptedOutcomes, "acceptedOutcomes"));
        altOutcomes = List.copyOf(Objects.requireNonNull(altOutcomes, "altOutcomes"));
        if (requiredInputs.isEmpty()) {
            throw new IllegalArgumentException("节点输入位不得为空: " + node);
        }
        if (declaredOutputs.isEmpty()) {
            throw new IllegalArgumentException("节点输出位不得为空: " + node);
        }
        if (acceptedOutcomes.isEmpty()) {
            throw new IllegalArgumentException("节点必须声明至少一个合法成功态: " + node);
        }
        if (altOutcomes.isEmpty()) {
            throw new IllegalArgumentException("节点必须声明至少一个非成功态: " + node);
        }
        if (acceptedOutcomes.contains(NodeOutcome.ACCEPTED) && altOutcomes.contains(NodeOutcome.ACCEPTED)) {
            throw new IllegalArgumentException("成功态与非成功态不得相交: " + node);
        }
        if (acceptedOutcomes.contains(NodeOutcome.NOT_REACHED)) {
            throw new IllegalArgumentException("成功态禁含 NOT_REACHED（未达非本节点判定）: " + node);
        }
        for (NodeOutcome o : altOutcomes) {
            if (o == NodeOutcome.ACCEPTED || o == NodeOutcome.NOT_REACHED) {
                throw new IllegalArgumentException("非成功态集合禁含 " + o + ": " + node);
            }
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts 须为正: " + node + "=" + maxAttempts);
        }
        if (repeatPolicy.hasWriteEffect() && (keySource == null || keySource.isBlank())) {
            throw new IllegalArgumentException("写副作用节点必须声明幂等键来源: " + node);
        }
        if (!repeatPolicy.hasWriteEffect() && keySource != null) {
            throw new IllegalArgumentException("无写副作用节点禁声明键来源: " + node);
        }
        if (repeatPolicy == RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT && maxAttempts != 1) {
            throw new IllegalArgumentException("单次执行节点 maxAttempts 须为 1: " + node + "=" + maxAttempts);
        }
        boolean agentCandidate = agentInputField != null && !agentInputField.isBlank();
        if (owner == DecisionOwner.WORKFLOW_ONLY || owner == DecisionOwner.HUMAN_ONLY) {
            if (agentCandidate) {
                throw new IllegalArgumentException(owner + " 节点禁声明 Agent 候选位: " + node);
            }
            if (!node.agentForbidden()) {
                throw new IllegalArgumentException("判定权与边界位矛盾：owner=" + owner + " 却未置 agentForbidden: " + node);
            }
        } else {
            if (!agentCandidate) {
                throw new IllegalArgumentException("Agent 候选节点必须声明候选位: " + node);
            }
            if (!node.agentMayPropose() || node.agentForbidden()) {
                throw new IllegalArgumentException("判定权与边界位矛盾：owner=" + owner + " 边界位非「可提案」: " + node);
            }
        }
    }

    /** 该节点是否禁止 Agent 参与判定（与 {@link #owner} 同源的第二个视图，供守卫交叉核对）。 */
    public boolean rejectsAgentDecision() {
        return owner != DecisionOwner.WORKFLOW_VALIDATED_AGENT;
    }

    /** 该节点本次执行是否算成功（用于引擎决定继续推进还是收敛）。 */
    public boolean isAccepted(NodeOutcome outcome) {
        return acceptedOutcomes.contains(outcome);
    }
}
