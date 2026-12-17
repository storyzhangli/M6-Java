package com.zl.d64.workflow;

/**
 * 节点可重复执行策略（D64 状态枚举草案的<b>重放层</b>）。
 *
 * <p>任务书要求「对每个节点定义输入、输出、失败状态<b>和可重复执行条件</b>」。本枚举即
 * 「可重复执行条件」的可判定形式：不是写「可重试/不可重试」这种口头描述，而是给出
 * 引擎在重放与失败恢复时必须遵守的机器可校验规则。</p>
 *
 * <p>取值依据全部来自本仓既有不变式，不是新造概念：</p>
 * <ul>
 *   <li>{@link #IDEMPOTENT_READ} ← 鉴权/分类/风险为纯函数，同入参同结果，无副作用；</li>
 *   <li>{@link #REPEATABLE_NON_ANCHORING} ← 证据检索可重放，但其结果随语料版本变化，
 *       故<b>禁作为幂等锚</b>（若以命中条数为键，语料一变就造出第二张草稿）；</li>
 *   <li>{@link #KEY_GUARDED_WRITE} ← 草稿写入的重复保护由 {@code uk_draft_key} 与
 *       {@code IdempotencyKeyFactory} 三段键承担，重复执行命中同键即复用（H24/H28）；</li>
 *   <li>{@link #SINGLE_SHOT_AFTER_EFFECT} ← 裁决一旦生效草稿即入终态，重复执行必然撞
 *       {@code TICKET_DRAFT_CONFLICT}（H34 终态不可逆）。</li>
 * </ul>
 */
public enum RepeatPolicy {

    /** 无副作用、同入参同结果：可任意次重放，含失败后原样重试。 */
    IDEMPOTENT_READ,

    /** 可重放，但<b>结果不得作为去重锚</b>（数据面时效性所限）。 */
    REPEATABLE_NON_ANCHORING,

    /** 有写副作用，重复必须由调用方自持键或服务端派生键兜住；无键则禁重复执行。 */
    KEY_GUARDED_WRITE,

    /** 产生不可逆副作用，本实例内<b>只允许执行一次</b>；再次提交须按幂等冲突处理。 */
    SINGLE_SHOT_AFTER_EFFECT;

    /** 是否允许在无外部键的情况下直接重放。 */
    public boolean isSafeToReplayWithoutKey() {
        return this == IDEMPOTENT_READ || this == REPEATABLE_NON_ANCHORING;
    }

    /** 是否涉及写副作用（守卫据此核对「写副作用节点的键来源必须已声明」）。 */
    public boolean hasWriteEffect() {
        return this == KEY_GUARDED_WRITE || this == SINGLE_SHOT_AFTER_EFFECT;
    }
}
