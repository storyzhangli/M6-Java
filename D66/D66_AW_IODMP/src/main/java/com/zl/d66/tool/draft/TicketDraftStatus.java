package com.zl.d66.tool.draft;

import java.time.Duration;
import java.time.Instant;

/**
 * 工单草稿状态（前代单值封闭枚举，本代经契约演进扩为三值封闭枚举）。
 *
 * <p><b>为什么前代只有一个值</b>：前代需求 R1 明确 T6 只产出「待审批草稿」，
 * 通过审批后的正式建单属 D45 期 D18 契约的正式工单面（该面至今恒禁用，
 * 且本枚举不得作为其入参）。若当时预放终态值，等于在实现里许诺一条尚不存在的流转，
 * 并会让「草稿面」与「正式面」的边界重新粘连（H23 物理分离令）。</p>
 *
 * <p><b>本代为何扩到三值</b>：本代需求 R1 就是把人工裁决这一步补上——草稿必须能够
 * 被认证用户判为终态。三个值构成完整封闭集：待人工裁决、裁决为准、裁决不予。
 * 本枚举<b>仍然</b>不作为正式建单口的入参，草稿面与正式面的物理分离不变（H23 继承）。</p>
 *
 * <p><b>三条写死在本件里的纪律</b>：</p>
 * <ol>
 *   <li><b>值序敏感</b>：{@code values()} 必须恒为
 *       {@code PENDING_APPROVAL → APPROVED → REJECTED}，且 {@code length == 3}。
 *       ordinal 参与测试断言，禁重排（H34 机器锁）。</li>
 *   <li><b>过期不是状态</b>：过期是「读时派生」而非「入库态」。草稿表没有任何过期列，
 *       若把过期做成第四个枚举值，就必须为它写库——一次写库需要事件源，
 *       而本系统没有定时任务也没有行级触发器，写不出正确的「谁在何时把它置为过期」，
 *       还会连带污染 {@code uk_draft_key} 的语义（H34）。故过期只由
 *       {@link #isExpired} 纯函数在读取时刻现算，永不落库。</li>
 *   <li><b>终态不可逆</b>：{@code APPROVED} 与 {@code REJECTED} 互斥且均为终态，
 *       禁从终态改回待裁决，也禁终态之间互转。幂等命中路径同样禁改写状态。</li>
 * </ol>
 *
 * <p>扩值属经授权的契约演进（本代任务书 A-16），并连带触发前代守卫同步义务（H41）：
 * 前代锁 {@code length == 1} 的断言在本代必然转红，已按清单逐项同步，不留隐性红灯。</p>
 */
public enum TicketDraftStatus {

    /** 已落草稿台账，等待人工裁决；唯一可被流转的源态。 */
    PENDING_APPROVAL,

    /** 认证管理员裁决为准（终态，不可逆）。 */
    APPROVED,

    /** 认证管理员裁决不予（终态，不可逆）。 */
    REJECTED;

    /**
     * 过期时限的读时派生判定（纯函数，无副作用、无状态、不读库、不取系统时钟）。
     *
     * <p>本方法是 H34「过期非入库态」的唯一实现位：调用方传入行创建时刻、
     * 时限秒数与「现在」，返回是否已超期。时钟由调用方注入使边界可测（KP36）。</p>
     *
     * <p><b>边界口径</b>：{@code now - createdAt >= ttlSeconds} 即判过期，
     * 即恰好等于时限的一刻<b>算作已过期</b>（闭区间上界取真），禁在实现处偷换成开区间。</p>
     *
     * <p><b>时间锚缺失 fail-closed</b>：{@code createdAt} 为 null 时判「已过期」而非「未过期」。
     * 理由是本函数服务于裁决面——无法证明一件事还没过期时，安全的答案是拒绝对其作出
     * 有利裁决。真库该列 NOT NULL，null 只可能来自内存桩或映射缺漏，属必须暴露的异常态。</p>
     *
     * <p><b>非待裁决态永不算过期</b>：已是终态的行不存在「过期」概念，
     * 该分支由 {@link #expiredAt} 承担，禁把终态行的历史时间戳误判成过期。</p>
     *
     * @param createdAt  行创建时刻（null 视为不可判定 → 判过期）
     * @param ttlSeconds 时限秒数（须为正；非正在此显式拒绝，禁静默当作永不过期）
     * @param now        当前时刻（由调用方注入）
     * @return 是否已超期
     */
    public static boolean isExpired(Instant createdAt, long ttlSeconds, Instant now) {
        if (ttlSeconds <= 0L) {
            throw new IllegalArgumentException("审批时限秒数须为正，实取=" + ttlSeconds);
        }
        if (createdAt == null) {
            return true;
        }
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不可为空");
        }
        return Duration.between(createdAt, now).getSeconds() >= ttlSeconds;
    }

    /**
     * 结合本行状态的过期判定：仅待裁决态参与过期语义，终态恒返回 false。
     *
     * @param createdAt  行创建时刻
     * @param ttlSeconds 时限秒数
     * @param now        当前时刻
     * @return 本行是否处于「待裁决且已超期」
     */
    public boolean expiredAt(Instant createdAt, long ttlSeconds, Instant now) {
        return this == PENDING_APPROVAL && isExpired(createdAt, ttlSeconds, now);
    }

    /** 是否终态（终态禁再流转，亦禁被幂等命中路径复活）。 */
    public boolean terminal() {
        return this == APPROVED || this == REJECTED;
    }

    /** 字面量解析（入库值回读用）：未知值显式拒绝，禁静默回落首值。 */
    public static TicketDraftStatus fromValue(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("draft_status 不可为空");
        }
        for (TicketDraftStatus s : values()) {
            if (s.name().equals(raw)) {
                return s;
            }
        }
        throw new IllegalArgumentException("draft_status 非封闭值: " + raw);
    }
}
