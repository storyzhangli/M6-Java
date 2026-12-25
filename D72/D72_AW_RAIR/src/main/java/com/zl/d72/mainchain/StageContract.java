package com.zl.d72.mainchain;

import com.zl.d72.mainchain.ChainStage;
import com.zl.d72.mainchain.StageOutcome;
import com.zl.d72.workflow.DecisionOwner;
import com.zl.d72.workflow.RepeatPolicy;

import java.util.List;
import java.util.Objects;

/**
 * 单阶段契约：把任务书要求的「输入 / 输出 / 失败状态 / 可重复执行条件」四项做成
 * 构造期即校验的数据（沿用本仓 D64 {@code NodeContract} 的闸门手法，字段口径独立声明）。
 *
 * <p><b>为什么仍然用构造期闸门而不是「先写出来再测」</b>：契约表是本代交付物之一，
 * 它的价值在于「不完整就装不出来」。允许一个没声明失败态、或声明了写副作用的阶段存在，
 * 后续测试就只是在描述一个本就不成立的契约。</p>
 *
 * <p>闸门清单（每条都可被测试反向验证——构造非法契约必须抛）：</p>
 * <ol>
 *   <li>输入位、输出位、成功态集合、非成功态集合皆非空，且成功态与非成功态不相交；</li>
 *   <li>成功态禁含 {@link StageOutcome#NOT_REACHED}（未达不是本阶段的判定结果）；
 *       非成功态禁含 {@code PASSED} 与 {@code NOT_REACHED}；</li>
 *   <li><b>本链阶段一律禁声明写副作用</b>：{@code repeatPolicy} 必须是读类
 *       （{@link RepeatPolicy#IDEMPOTENT_READ} ／ {@link RepeatPolicy#REPEATABLE_NON_ANCHORING}），
 *       且 {@code keySource} 恒为 {@code null}。这是「确定性主流程＝纯读链、
 *       建单与裁决不在此发生」的机器表达，而不是注释里的约定；</li>
 *   <li>{@code maxAttempts} 恒为 1：本代<b>不自动重试</b>。理由与既有实现同源——
 *       模型超时若由链上自动重试掩盖，「超时」这条需求就永远测不到，
 *       重试策略属韧性层（{@code ModelResilienceSupport}），禁在两处各写一套；</li>
 *   <li>判定权与边界位一致（同 D64）：{@link DecisionOwner#WORKFLOW_ONLY} 禁声明候选位且须置
 *       {@code agentForbidden}；{@link DecisionOwner#WORKFLOW_VALIDATED_AGENT} 必须声明候选位
 *       且边界位须为「可提案」；本链不出现 {@link DecisionOwner#HUMAN_ONLY}（无审批位）；</li>
 *   <li>{@code modelCallAllowed} 为真只允许出现在 {@link ChainStage#ANSWER_GENERATE}：
 *       检索与校验阶段触碰模型即违反既有「无证据不调模型／检索不调模型」不变量。</li>
 * </ol>
 *
 * @param stage            阶段标识
 * @param requiredInputs   本阶段成立所需的输入位（以名字表达，不含类型噪声）
 * @param declaredOutputs  本阶段被契约接受的输出位
 * @param acceptedOutcomes 合法成功态集合（≥1）
 * @param altOutcomes      显式声明的非成功态集合（拒绝/降级/空集/超时/故障）
 * @param repeatPolicy     可重复执行条件（读类二值之一）
 * @param owner            判定权归属
 * @param maxAttempts      单次运行内允许的执行次数上限（本链恒为 1）
 * @param keySource        幂等键来源（本链恒为 {@code null}）
 * @param agentInputField  Agent 可提交的候选位；无模型参与时为 {@code null}
 * @param modelCallAllowed 本阶段是否允许触达 ChatModel
 */
public record StageContract(ChainStage stage,
                            List<String> requiredInputs,
                            List<String> declaredOutputs,
                            List<StageOutcome> acceptedOutcomes,
                            List<StageOutcome> altOutcomes,
                            RepeatPolicy repeatPolicy,
                            DecisionOwner owner,
                            int maxAttempts,
                            String keySource,
                            String agentInputField,
                            boolean modelCallAllowed) {

    public StageContract {
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(repeatPolicy, "repeatPolicy");
        Objects.requireNonNull(owner, "owner");
        requiredInputs = List.copyOf(Objects.requireNonNull(requiredInputs, "requiredInputs"));
        declaredOutputs = List.copyOf(Objects.requireNonNull(declaredOutputs, "declaredOutputs"));
        acceptedOutcomes = List.copyOf(Objects.requireNonNull(acceptedOutcomes, "acceptedOutcomes"));
        altOutcomes = List.copyOf(Objects.requireNonNull(altOutcomes, "altOutcomes"));
        if (requiredInputs.isEmpty()) {
            throw new IllegalArgumentException("阶段输入位不得为空: " + stage);
        }
        if (declaredOutputs.isEmpty()) {
            throw new IllegalArgumentException("阶段输出位不得为空: " + stage);
        }
        if (acceptedOutcomes.isEmpty()) {
            throw new IllegalArgumentException("阶段必须声明至少一个合法成功态: " + stage);
        }
        if (altOutcomes.isEmpty()) {
            throw new IllegalArgumentException("阶段必须声明至少一个非成功态: " + stage);
        }
        if (acceptedOutcomes.contains(StageOutcome.PASSED) && altOutcomes.contains(StageOutcome.PASSED)) {
            throw new IllegalArgumentException("成功态与非成功态不得相交: " + stage);
        }
        for (StageOutcome o : altOutcomes) {
            if (o == StageOutcome.PASSED || o == StageOutcome.NOT_REACHED) {
                throw new IllegalArgumentException("非成功态集合禁含 " + o + ": " + stage);
            }
            if (acceptedOutcomes.contains(o)) {
                throw new IllegalArgumentException("同一执行不得既算成功又算失败: " + stage + " " + o);
            }
        }
        if (acceptedOutcomes.contains(StageOutcome.NOT_REACHED)) {
            throw new IllegalArgumentException("成功态禁含 NOT_REACHED（未达非本阶段判定）: " + stage);
        }
        if (maxAttempts != 1) {
            throw new IllegalArgumentException("本链阶段 maxAttempts 须为 1（禁在链上自动重试）: "
                    + stage + "=" + maxAttempts);
        }
        if (repeatPolicy.hasWriteEffect() || keySource != null) {
            throw new IllegalArgumentException("主链阶段禁声明写副作用与键来源: " + stage);
        }
        if (owner == DecisionOwner.HUMAN_ONLY) {
            throw new IllegalArgumentException("主链无人工裁决位: " + stage);
        }
        boolean agentCandidate = agentInputField != null && !agentInputField.isBlank();
        if (owner == DecisionOwner.WORKFLOW_ONLY) {
            if (agentCandidate) {
                throw new IllegalArgumentException("WORKFLOW_ONLY 阶段禁声明候选位: " + stage);
            }
            if (!stage.agentForbidden()) {
                throw new IllegalArgumentException("判定权与边界位矛盾：owner=" + owner + " 却未置 agentForbidden: " + stage);
            }
        } else {
            if (!agentCandidate) {
                throw new IllegalArgumentException("Agent 候选阶段必须声明候选位: " + stage);
            }
            if (!stage.agentMayPropose() || stage.agentForbidden()) {
                throw new IllegalArgumentException("判定权与边界位矛盾：owner=" + owner + " 边界位非「可提案」: " + stage);
            }
        }
        if (modelCallAllowed && stage != ChainStage.ANSWER_GENERATE) {
            throw new IllegalArgumentException("模型调用只允许出现在答案生成阶段: " + stage);
        }
    }

    /** 该阶段本次执行是否算成功（引擎据此决定继续推进还是收敛）。 */
    public boolean isAccepted(StageOutcome outcome) {
        return acceptedOutcomes.contains(outcome);
    }

    /** 该阶段是否禁止模型参与判定（与 {@link #owner} 同源的第二个视图，供守卫交叉核对）。 */
    public boolean rejectsAgentDecision() {
        return owner != DecisionOwner.WORKFLOW_VALIDATED_AGENT;
    }

    /** 本阶段是否为纯读（无写副作用），供文档与守卫核对。 */
    public boolean isReadonly() {
        return !repeatPolicy.hasWriteEffect() && keySource == null;
    }
}
