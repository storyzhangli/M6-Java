package com.zl.d69.approval.flow;

import com.zl.d69.common.ResultCode;

/**
 * 审批暂停—恢复的<b>结果词表</b>（D69 本代新建维度；不是第二套状态语言）。
 *
 * <p><b>为什么要新建一个枚举，而不直接用链态</b>：链层 {@code WorkflowStatus}（9 值）描述
 * 「这条请求此刻处于哪」，本枚举描述「<b>这一次操作有没有被接受、按哪条判定序被拒</b>」。
 * 两者不可合并：同一条链处于 {@code AWAITING_APPROVAL} 时，可能是「正在重复裁决」「正在用
 * 非管理员身份裁决」「裁决已过期被拒」三种截然不同的调用结论；若只回链态，调用方无法区分
 * 「我这次操作生效了」与「链还在那儿但没我的事」。</p>
 *
 * <p><b>三套词表的分工（本代刻意不重名）</b>：</p>
 * <ul>
 *   <li>{@code WorkflowStatus}（9 值）＝链层平面态；</li>
 *   <li>{@code TicketDraftStatus}（3 值）＝草稿库面态；</li>
 *   <li>{@code StateEventKind}（8 值）＝状态机事件；</li>
 *   <li>本枚举（11 值）＝<b>操作结论</b>，取值名全部避开上述三套的字面，
 *       跨层同名会让调用方把「操作被拒」误读成「状态已变更」。</li>
 * </ul>
 *
 * <p><b>错误码零新增</b>：每个值单向映射到既有 11 个 {@link ResultCode} 之一
 * （见 {@link #resultCode()}）。本代不新增码位、不复制码值数字（由
 * {@code ApprovalFlowGuardTest} 以源码扫描锁定），对外出参码值一律经
 * {@code ResultCode#getCode()} 现取。</p>
 *
 * <p><b>映射取舍说明（两处非直觉选择，理由写在这里而非散在实现里）</b>：</p>
 * <ol>
 *   <li>{@link #ADVANCE_FAILED} 取 {@code SYSTEM_ERROR} 而<b>不取</b>
 *       {@code APPROVAL_AUDIT_UNAVAILABLE}：后者的既有文案明说「本次裁决已作废」，
 *       而本值是「裁决已在库面生效、推进平面未完成」——语义相反，复用会误导调用方重试整笔裁决
 *       （重试必然撞上终态不可逆）。{@code SYSTEM_ERROR} 的「请稍后重试」恰好匹配
 *       「裁决不必重下、恢复段待重推」的正确动作。</li>
 *   <li>{@link #NOTHING_TO_RESUME} 取 {@code SUCCESS}：恢复段无事发生是幂等的正常结局，
 *       把它报成错误会诱导调用方无限重试。</li>
 * </ol>
 *
 * <p>记忆简语：<b>三挂起、两生效、四被拒、两无事、一未闭合</b>——
 * 挂起类（{@code SUSPENDED}/{@code ALREADY_SUSPENDED}/{@code SUSPEND_REJECTED_STATE}）、
 * 生效类（{@code RESUMED_APPROVED}/{@code CLOSED_REJECTED}）、
 * 被拒类（{@code DUPLICATE_DECISION}/{@code UNAUTHORIZED}/{@code EXPIRED}/{@code NOT_SUSPENDED}）、
 * 无事类（{@code NOTHING_TO_RESUME} 与本值在重复推进时的等价形态）、
 * 未闭合类（{@code ADVANCE_FAILED}）。</p>
 */
public enum ApprovalFlowOutcome {

    /** 挂起登记首次生效：链在待办位，记录已推至 {@code AWAITING_APPROVAL}，审计已留 {@code SUSPEND} 行。 */
    SUSPENDED("挂起登记生效", ResultCode.SUCCESS, true),

    /** 同一实例同一草稿重复挂起：幂等命中，既有挂起被复用，不产生第二条记录与第二行审计。 */
    ALREADY_SUSPENDED("挂起已存在（幂等复用）", ResultCode.SUCCESS, false),

    /** 链层此刻不在待办位（既非 {@code AWAITING_APPROVAL}）：挂起前提不成立，零写入。 */
    SUSPEND_REJECTED_STATE("挂起前提不成立", ResultCode.TICKET_DRAFT_CONFLICT, false),

    /** 批准并继续：库面生效＋状态机 {@code GRANT}＋链层推进 {@code APPROVED}＋续办段已处置。 */
    RESUMED_APPROVED("批准并已继续推进", ResultCode.SUCCESS, true),

    /** 驳回并结束：库面生效＋状态机 {@code REFUSE}＋链层推进 {@code REJECTED_BY_APPROVER}，理由已留摘要。 */
    CLOSED_REJECTED("驳回并已结束（理由已保留）", ResultCode.SUCCESS, true),

    /** 重复裁决：本挂起已裁决生效，或库面回读为「已终态」；端口调用次数不得因此增加。 */
    DUPLICATE_DECISION("重复裁决被拒", ResultCode.TICKET_DRAFT_CONFLICT, false),

    /** 无权限裁决：主体缺失或非管理员；判定序第 5 位拦下，端口调用必须为 0。 */
    UNAUTHORIZED("无权限裁决", ResultCode.APPROVAL_UNAUTHORIZED, false),

    /** 审批过期：挂起时长已达 TTL（闭区间取真）；只拒不改三平面状态（沿库面「只拒不改状态」口径）。 */
    EXPIRED("裁决时限已过", ResultCode.TICKET_DRAFT_EXPIRED, false),

    /** 找不到该挂起登记：标识非法或已被容量淘汰；端口调用必须为 0。 */
    NOT_SUSPENDED("无此挂起登记", ResultCode.TICKET_DRAFT_NOT_FOUND, false),

    /** 该挂起此刻没有待推进的恢复段（已闭合，或裁决尚未生效）。 */
    NOTHING_TO_RESUME("无待恢复事项", ResultCode.SUCCESS, false),

    /** 推进平面未闭合：库面裁决已生效，但状态机／链层／审计任一段失败，可经恢复段重推。 */
    ADVANCE_FAILED("裁决已生效但推进未闭合", ResultCode.SYSTEM_ERROR, false);

    private final String label;
    private final ResultCode resultCode;
    private final boolean effective;

    ApprovalFlowOutcome(String label, ResultCode resultCode, boolean effective) {
        this.label = label;
        this.resultCode = resultCode;
        this.effective = effective;
    }

    /** 中文名（状态表与文档同源取值位，禁在文档另写字面）。 */
    public String label() {
        return label;
    }

    /** 单向映射的既有结果码（本代不新增码位）。 */
    public ResultCode resultCode() {
        return resultCode;
    }

    /** 对外的数字码（现取自既有码，禁在本类写死数字字面）。 */
    public int codeValue() {
        return resultCode.getCode();
    }

    /** 本次操作是否构成一次生效推进（决定审计行的 {@code ALLOWED} 位与计数器归属）。 */
    public boolean effective() {
        return effective;
    }

    /** 取值数（守卫与文档核对位＝11）。 */
    public static int vocabularySize() {
        return values().length;
    }
}
