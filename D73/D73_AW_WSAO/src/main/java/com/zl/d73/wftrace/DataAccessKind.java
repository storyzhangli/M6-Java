package com.zl.d73.wftrace;

/**
 * 数据访问性质（审计面的第四轴，封闭四值）。
 *
 * <p>本枚举回答的是审计里最贵的那个问题：<b>这一步到底碰没碰数据、碰的是读还是写</b>。
 * 它刻意不描述「碰了哪些数据」——数据标识属于业务面，进观测行就等于把
 * 可见域原值写进日志，那是脱敏要防的事（沿 D65「不存不必要的敏感内容」与
 * {@code WorkflowRun#trace()} 对锚值禁入出参的裁决口径）。</p>
 *
 * <p>四值的划分依据是「副作用可否被重放抹平」：</p>
 * <ul>
 *   <li>{@link #NONE}：不触数据源（身份解析、可见域取源）；</li>
 *   <li>{@link #READ}：只读，重复执行不改变世界；</li>
 *   <li>{@link #WRITE}：产生新记录，重复执行须由幂等键兜住；</li>
 *   <li>{@link #DECISION}：改变既有记录的状态（人工裁决），终态不可逆，
 *       与写并列而非归入写——因为「重复裁决」的正确结论是冲突而非新建。</li>
 * </ul>
 */
public enum DataAccessKind {

    /** 不访问数据源。 */
    NONE,

    /** 只读访问。 */
    READ,

    /** 写入新记录。 */
    WRITE,

    /** 改判既有记录状态。 */
    DECISION;

    /** 本性质是否要求「必须留痕」（写与改判漏痕即审计断链）。 */
    public boolean mustBeTraced() {
        return this == WRITE || this == DECISION;
    }

    /** 词表规模尺。 */
    public static int vocabularySize() {
        return values().length;
    }
}
