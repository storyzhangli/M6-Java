package com.zl.d73.approval.flow;

import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.approval.flow.ApprovalReasonDigest;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 审批链的<b>内核原因码封闭集</b>（只活在内存审计账，不入库、不进对外错误码）。
 *
 * <p><b>为什么需要一张自己的码表</b>：需求要「驳回结束并<b>保留理由</b>」，而既有的
 * {@code WorkflowPorts.ApprovalResult} 只有三位（verdict／resultCodeName／auditId），
 * 链层留痕里写的是 {@code verdict=...,code=...}——事后看不出「为什么被拒」。
 * 本类把「为什么」收敛成封闭集，使审计行的 {@code reason_code} 可枚举、可计数、可机器核对。</p>
 *
 * <p><b>与库表 {@code reason_code} 列的关系</b>：建表件对该列的注释是
 * 「封闭原因码（如 ADMIN_REQUIRED／ALREADY_DECIDED／DRAFT_EXPIRED），禁自由文本」。
 * 本集前 {@value #INHERITED_COUNT} 值<b>逐字复用</b> {@link TicketApprovalService} 的公开常量
 * （不是重打一遍字面，是引用同一常量），因此「同一含义只有一个字面」；
 * 后 {@value #GENERATION_COUNT} 值是本代新增维度，<b>仅出现在内存账</b>，
 * 永不写入该库列，故不构成对库侧封闭集的擅自扩容。</p>
 *
 * <p><b>禁止自由文本</b>：{@code ApprovalAuditTrail.append(...)} 会校验入参码必须落在本集内，
 * 越集即拒（这是「理由不可被写成任意话术」的结构保证，而非文档约定）。
 * 驳回理由的<b>原文</b>更不进本列——原文经 {@link ApprovalReasonDigest} 摘要后另位列。</p>
 *
 * <p>记忆简语：<b>老六照抄，新五只在内账</b>。</p>
 */
public final class ApprovalFlowReason {

    /** 继承自库面裁决件的取值数（守卫核对位）。 */
    public static final int INHERITED_COUNT = 6;

    /** 本代新增的取值数（只活在内存账）。 */
    public static final int GENERATION_COUNT = 5;

    // ───────── 继承位（逐字引用既有公开常量，禁重打字面） ─────────

    /** 草稿不存在（引用 {@code TicketApprovalService.REASON_DRAFT_NOT_FOUND}）。 */
    public static final String REASON_DRAFT_NOT_FOUND = TicketApprovalService.REASON_DRAFT_NOT_FOUND;

    /** 已终态仍被再次裁决（引用 {@code TicketApprovalService.REASON_ALREADY_DECIDED}）。 */
    public static final String REASON_ALREADY_DECIDED = TicketApprovalService.REASON_ALREADY_DECIDED;

    /** 源态不合法（引用 {@code TicketApprovalService.REASON_SOURCE_STATE_INVALID}）。 */
    public static final String REASON_SOURCE_STATE_INVALID = TicketApprovalService.REASON_SOURCE_STATE_INVALID;

    /** 草稿裁决时限已过（引用 {@code TicketApprovalService.REASON_DRAFT_EXPIRED}）。 */
    public static final String REASON_DRAFT_EXPIRED = TicketApprovalService.REASON_DRAFT_EXPIRED;

    /** 需要管理员主体（引用 {@code TicketApprovalService.REASON_ADMIN_REQUIRED}）。 */
    public static final String REASON_ADMIN_REQUIRED = TicketApprovalService.REASON_ADMIN_REQUIRED;

    /** 主体上下文缺失（引用 {@code TicketApprovalService.REASON_CONTEXT_MISSING}）。 */
    public static final String REASON_CONTEXT_MISSING = TicketApprovalService.REASON_CONTEXT_MISSING;

    // ───────── 本代位（暂停—恢复维度） ─────────

    /** 挂起登记不存在：恢复与裁决都要求先有挂起锚，缺锚即拒（端口零调用）。 */
    public static final String REASON_SUSPENSION_NOT_FOUND = "SUSPENSION_NOT_FOUND";

    /** 推进平面被表拒绝：状态机返回非法迁移／终态后再推／改绑关联位（属判定问题，非依赖故障）。 */
    public static final String REASON_PLANE_REJECTED_BY_TABLE = "PLANE_REJECTED_BY_TABLE";

    /** 推进平面遭遇依赖故障：端口回 {@code BACKEND_FAIL}、存储 CAS 冲突、事件乱序。 */
    public static final String REASON_PLANE_BACKEND_UNAVAILABLE = "PLANE_BACKEND_UNAVAILABLE";

    /** 审计账容量已满：写不进凭证就不调端口（对齐「审计写失败即回滚业务」的库面取舍）。 */
    public static final String REASON_AUDIT_OVERFLOW = "AUDIT_OVERFLOW";

    /** 续办段未闭合：裁决与平面推进都已生效，仅批准后的动作位失败（裁决不回滚）。 */
    public static final String REASON_FOLLOW_UP_UNAVAILABLE = "FOLLOW_UP_UNAVAILABLE";

    /** 全集（声明序＝导出序，供文档表格与守卫核对）。 */
    public static final Set<String> KNOWN;

    static {
        Set<String> set = new LinkedHashSet<>();
        set.add(REASON_DRAFT_NOT_FOUND);
        set.add(REASON_ALREADY_DECIDED);
        set.add(REASON_SOURCE_STATE_INVALID);
        set.add(REASON_DRAFT_EXPIRED);
        set.add(REASON_ADMIN_REQUIRED);
        set.add(REASON_CONTEXT_MISSING);
        set.add(REASON_SUSPENSION_NOT_FOUND);
        set.add(REASON_PLANE_REJECTED_BY_TABLE);
        set.add(REASON_PLANE_BACKEND_UNAVAILABLE);
        set.add(REASON_AUDIT_OVERFLOW);
        set.add(REASON_FOLLOW_UP_UNAVAILABLE);
        if (set.size() != INHERITED_COUNT + GENERATION_COUNT) {
            throw new IllegalStateException("原因码集合出现重名：应为 "
                    + (INHERITED_COUNT + GENERATION_COUNT) + " 值，实为 " + set.size());
        }
        KNOWN = Collections.unmodifiableSet(set);
    }

    private ApprovalFlowReason() {
    }

    /** 是否落在封闭集内（审计写入前的强制校验位）。 */
    public static boolean isKnown(String code) {
        return code != null && KNOWN.contains(code);
    }

    /** 全集快照（有序）。 */
    public static Set<String> all() {
        return KNOWN;
    }

    /** 取值数（＝{@value #INHERITED_COUNT} ＋ {@value #GENERATION_COUNT}）。 */
    public static int size() {
        return KNOWN.size();
    }

    /**
     * 文本形态（文档与证据件同源取值位）：每行 {@code 码|归属}。
     *
     * <p>归属位只有两种取值，用来在文档里一眼看出「哪些码可能进库、哪些只在内存」。</p>
     */
    public static String tableExport() {
        StringBuilder sb = new StringBuilder(KNOWN.size() * 48);
        for (String code : KNOWN) {
            sb.append(code).append('|')
                    .append(isInherited(code) ? "继承库面" : "本代内存")
                    .append('\n');
        }
        return sb.toString();
    }

    /** 是否属继承位（前 6 值）。 */
    public static boolean isInherited(String code) {
        return REASON_DRAFT_NOT_FOUND.equals(code)
                || REASON_ALREADY_DECIDED.equals(code)
                || REASON_SOURCE_STATE_INVALID.equals(code)
                || REASON_DRAFT_EXPIRED.equals(code)
                || REASON_ADMIN_REQUIRED.equals(code)
                || REASON_CONTEXT_MISSING.equals(code);
    }
}
