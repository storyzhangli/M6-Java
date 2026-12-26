package com.zl.d73.resumable;

/**
 * 续投判定：恢复现场上「当前这一步到底能不能再跑一次」的唯一结论位。
 *
 * <p><b>为什么需要第七个词表</b>：本代之前，恢复语义分散在三处——{@code RecoveryDisposition}
 * 说「这条记录整体怎么处置」，{@code RepeatPolicy} 说「这个节点的契约允不允许重放」，
 * {@code RecoveryAction} 说「失败之后走哪条分支」。三者都没有回答工程上真正卡人的那一问：
 * <i>进程重启后，编排器站在 currentStep 上，是重入本步、跳到后继、还是必须停下来等人</i>。
 * 缺这个结论位时，接线方只能自己去组合上面三个词表——一旦组合，就出现第二份判定规则，
 * 与 {@code NodeContracts} 的契约表各自漂移（本代主题正是防这种漂移）。</p>
 *
 * <p><b>判据来源（可核对）</b>：每个值都由 {@code RepeatPolicy} 的一个取值加一位现场事实唯一导出，
 * 映射表在 {@code RecoverableNode#defaultVerdictFor}；现场位（键是否可得、效应是否已落）
 * 由 {@code ResumeContext} 显式传入，不由本枚举自行推断。</p>
 *
 * <p><b>互斥性</b>：八个值两两不重叠。{@code autoReplayAllowed} 为真的只有前四个
 * （三种重放形态＋一次全新提交），且它们对「是否需要幂等键」的回答互不相同；
 * 后四个一律禁自动重放或禁重入本步。词表尺寸由 {@code RecoverableNodeCatalogTest} 尺住
 * （增删值必须显式改尺）。</p>
 *
 * @param autoReplayAllowed      是否允许编排器不经人工直接重入本步
 * @param keyRequired            重放是否必须携带幂等键
 * @param humanRequired          是否必须转人工（本代不做静默兜底）
 * @param advanceInsteadOfReplay 是否应「跳过本步走后继」而非重入本步
 * @param actionNote             人读动作注记（导出件直接用，禁文档另写一份）
 */
public enum ResumeVerdict {

    /** 读面：鉴权 / 分类 / 风险，可无键重放，重放结论与首次同构。 */
    REPLAY_SAFE_READ(true, false, false, false, "无键重放（读面，结果与首次执行同构）"),

    /** 可重放但结果禁作幂等锚：证据集合随可见域与索引版本漂移。 */
    REPLAY_UNANCHORED(true, false, false, false, "可重放，但结果禁作幂等锚（须以记录行自证为准）"),

    /** 写面且键可得：同键由库侧唯一约束收敛，重放安全。 */
    REPLAY_WITH_KEY(true, true, false, false, "带键重放（同键由唯一约束收敛为同一条）"),

    /** 记录已建但无任何已达步骤：按首节点正常提交，不是「重放」某步。 */
    FRESH_RESTART(true, false, false, false, "自首节点正常提交（本代无已达步骤，不构成重放）"),

    /** 效应已落库：跳过当前步直接走后继，重复执行会造第二条。 */
    SKIP_LANDED_EFFECT(false, false, false, true, "跳过本步走后继（效应位已由记录行自证为已落）"),

    /** 单次外部效应且无落库自证：禁自动重放，转人工核对。 */
    FORBIDDEN_AFTER_EFFECT(false, false, true, false, "禁自动重放，转人工核对外部效应是否已发生"),

    /** 写面但键不可得：重放等于新建一条业务对象，转人工补键。 */
    BLOCKED_KEY_MISSING(false, true, true, false, "禁自动重放，转人工补键（缺键重放会造第二条草稿）"),

    /** 处置本身不可续投：陈旧 / 留痕缺 / 行不可信 / 已终态 / 待人工。 */
    BLOCKED_NOT_RESUMABLE(false, false, true, false, "禁自动重放（恢复处置本身判定为不可续投）");

    private final boolean autoReplayAllowed;
    private final boolean keyRequired;
    private final boolean humanRequired;
    private final boolean advanceInsteadOfReplay;
    private final String actionNote;

    ResumeVerdict(boolean autoReplayAllowed,
                  boolean keyRequired,
                  boolean humanRequired,
                  boolean advanceInsteadOfReplay,
                  String actionNote) {
        this.autoReplayAllowed = autoReplayAllowed;
        this.keyRequired = keyRequired;
        this.humanRequired = humanRequired;
        this.advanceInsteadOfReplay = advanceInsteadOfReplay;
        this.actionNote = actionNote;
    }

    /** 是否允许编排器不经人工直接重入本步。 */
    public boolean autoReplayAllowed() {
        return autoReplayAllowed;
    }

    /** 重放是否必须携带幂等键。 */
    public boolean keyRequired() {
        return keyRequired;
    }

    /** 是否必须转人工。 */
    public boolean humanRequired() {
        return humanRequired;
    }

    /** 是否应跳过本步走后继（true 时禁重入本步）。 */
    public boolean advanceInsteadOfReplay() {
        return advanceInsteadOfReplay;
    }

    /** 人读动作注记。 */
    public String actionNote() {
        return actionNote;
    }

    /** 允许自动重放的取值数（供守卫核对：只有前四值）。 */
    public static long autoReplayCount() {
        return java.util.Arrays.stream(values()).filter(ResumeVerdict::autoReplayAllowed).count();
    }

    /** 词表尺寸（尺用）。 */
    public static int vocabularySize() {
        return values().length;
    }
}