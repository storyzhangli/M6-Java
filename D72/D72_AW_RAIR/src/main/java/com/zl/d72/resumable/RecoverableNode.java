package com.zl.d72.resumable;

import com.zl.d72.workflow.DecisionOwner;
import com.zl.d72.workflow.NodeContract;
import com.zl.d72.workflow.RepeatPolicy;
import com.zl.d72.workflow.WorkflowNode;

/**
 * 可恢复节点：{@code NodeContract} 在「恢复视角」下的投影。
 *
 * <p><b>刻意不是第二份契约表</b>：本类只能由 {@link #of(NodeContract)} 从既有契约派生，
 * 不提供任何「手写一个可恢复节点」的公开入口。理由与 {@code NodeContracts} 的纪律同源——
 * 恢复语义一旦允许独立声明，就会出现契约说「单次执行」而恢复表说「可重放」的两处事实，
 * 而这正是重启后误建第二条工单草稿的直接成因。</p>
 *
 * <p><b>构造期闸门</b>（违例即抛 {@code IllegalArgumentException}，fail-closed）：
 * ① 键源声明须与写面同向（{@code hasWriteEffect()} 为真必有键源，为假必无）；
 * ② {@code SINGLE_SHOT_AFTER_EFFECT} 的 maxAttempts 必须为 1；
 * ③ {@code replayVerdict} 必须等于 {@link #defaultVerdictFor(RepeatPolicy)}——
 * 这条闸的意义是把「判定映射」锁成唯一函数，防止有人绕过映射表手写判定值。</p>
 *
 * @param node             节点标识（与前代 {@code WorkflowNode} 同源）
 * @param repeatPolicy     可重复执行条件（契约原样带入，不改写）
 * @param owner            判定权归属（恢复时须知道能否自行推进）
 * @param maxAttempts      单实例执行上限（与重试预算同源，非本代新增概念）
 * @param keySourceDeclared 契约是否声明了幂等键来源
 * @param replayVerdict    由策略唯一导出的默认续投判定
 */
public record RecoverableNode(WorkflowNode node,
                              RepeatPolicy repeatPolicy,
                              DecisionOwner owner,
                              int maxAttempts,
                              boolean keySourceDeclared,
                              ResumeVerdict replayVerdict) {

    public RecoverableNode {
        if (node == null) {
            throw new IllegalArgumentException("node 不可为空");
        }
        if (repeatPolicy == null) {
            throw new IllegalArgumentException("repeatPolicy 不可为空: " + node);
        }
        if (owner == null) {
            throw new IllegalArgumentException("owner 不可为空: " + node);
        }
        if (replayVerdict == null) {
            throw new IllegalArgumentException("replayVerdict 不可为空: " + node);
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts 须为正: " + node + "=" + maxAttempts);
        }
        if (repeatPolicy.hasWriteEffect() != keySourceDeclared) {
            throw new IllegalArgumentException("键源声明须与写面同向: " + node
                    + " hasWriteEffect=" + repeatPolicy.hasWriteEffect()
                    + " keySourceDeclared=" + keySourceDeclared);
        }
        if (repeatPolicy == RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT && maxAttempts != 1) {
            throw new IllegalArgumentException("单次执行节点 maxAttempts 须为 1: " + node + "=" + maxAttempts);
        }
        ResumeVerdict derived = defaultVerdictFor(repeatPolicy);
        if (replayVerdict != derived) {
            throw new IllegalArgumentException("续投判定须由策略导出，不得手写: " + node
                    + " policy=" + repeatPolicy + " 期望=" + derived + " 实得=" + replayVerdict);
        }
    }

    /**
     * 策略 → 默认续投判定的唯一映射函数。
     *
     * <p>映射方向刻意是「多对一」：{@code IDEMPOTENT_READ} 与 {@code REPEATABLE_NON_ANCHORING}
     * 都允许自动重放，但后者必须换成 {@code REPLAY_UNANCHORED}——因为证据检索的重放结果
     * 可能因可见域变化而与首次不同，拿它当锚等于用一次检索结果去否定库里已生效的写。
     * 两者的区别不在「能否重放」，而在「重放结果可信到什么程度」。</p>
     */
    public static ResumeVerdict defaultVerdictFor(RepeatPolicy policy) {
        if (policy == null) {
            throw new IllegalArgumentException("policy 不可为空");
        }
        return switch (policy) {
            case IDEMPOTENT_READ -> ResumeVerdict.REPLAY_SAFE_READ;
            case REPEATABLE_NON_ANCHORING -> ResumeVerdict.REPLAY_UNANCHORED;
            case KEY_GUARDED_WRITE -> ResumeVerdict.REPLAY_WITH_KEY;
            case SINGLE_SHOT_AFTER_EFFECT -> ResumeVerdict.FORBIDDEN_AFTER_EFFECT;
        };
    }

    /** 由契约表派生（唯一构造入口）。 */
    public static RecoverableNode of(NodeContract contract) {
        if (contract == null) {
            throw new IllegalArgumentException("contract 不可为空");
        }
        RepeatPolicy policy = contract.repeatPolicy();
        return new RecoverableNode(contract.node(),
                policy,
                contract.owner(),
                contract.maxAttempts(),
                contract.keySource() != null && !contract.keySource().isBlank(),
                defaultVerdictFor(policy));
    }

    /** 本节点是否带写副作用（与契约同源，供恢复层快速判读）。 */
    public boolean writeEffect() {
        return repeatPolicy.hasWriteEffect();
    }

    /** 重放是否可直接信任结果（读面为真，锚位非真，写面须有键）。 */
    public boolean replayResultTrustworthy() {
        return repeatPolicy == RepeatPolicy.IDEMPOTENT_READ;
    }

    /** 导出行（顺序与 {@code RecoverableNodeCatalog#header()} 同列序）。 */
    public String line() {
        return node.name() + "|" + repeatPolicy.name() + "|" + owner.name() + "|" + maxAttempts
                + "|" + (keySourceDeclared ? "有" : "无") + "|" + replayVerdict.name();
    }

    /** 导出表头。 */
    public static String header() {
        return "节点|重复策略|判定权|次数上限|键源|默认续投判定";
    }
}