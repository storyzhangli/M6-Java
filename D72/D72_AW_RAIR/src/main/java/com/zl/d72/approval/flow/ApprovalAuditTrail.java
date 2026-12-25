package com.zl.d72.approval.flow;

import com.zl.d72.access.AuthContext;
import com.zl.d72.approval.TicketApprovalService;
import com.zl.d72.approval.flow.ApprovalFlowReason;
import com.zl.d72.logging.TraceIdFilter;
import com.zl.d72.tool.draft.IdempotencyKeyFactory;
import com.zl.d72.workflow.WorkflowStatus;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 审批链的<b>内核操作审计账</b>（交付物②「操作审计」的落点）。
 *
 * <p><b>为什么不直接复用库面审计</b>：{@code TicketApprovalService} 已经写了
 * {@code one_ticket_approval_audit}，但那一行的粒度是「一次草稿裁决」。本代要记的是
 * 「一次挂起—恢复闭环」里的<b>多笔操作</b>：挂起登记、裁决拦下原因、平面推进结果、续办动作结论。
 * 若把这些塞进库表，就得为它们新增列或新增取值——那是对既有契约与库结构的改动（未授权）。
 * 因此本账活在内存，<b>列名与库表逐字对齐</b>（由 {@code ApprovalFlowGuardTest} 解析建表件核对），
 * 使「内存账」与「库凭证」可以逐列对照，而库表结构一字不动。</p>
 *
 * <p><b>三条硬纪律</b>：</p>
 * <ol>
 *   <li><b>只追加，不改写</b>：无 update／delete 入口（对齐建表注记
 *       「{@code created_at} 禁 {@code ON UPDATE}——审计行只追加」）。</li>
 *   <li><b>有界</b>：上限 {@value #MAX_ENTRIES} 行，写满即抛 {@link AuditOverflowException}。
 *       无界审计在长生命周期进程里等于慢性泄漏，且「账写不进去还继续放行」是凭证缺失。</li>
 *   <li><b>封闭取值</b>：{@code action} 限本代五值、{@code result} 限
 *       {@code ALLOWED}/{@code DENIED}（逐字复用 {@link TicketApprovalService} 常量）、
 *       {@code reason_code} 限 {@link ApprovalFlowReason} 集、状态位限
 *       {@code WorkflowStatus} 名或库面哨兵 {@code ABSENT}。越集即拒，禁自由文本。</li>
 * </ol>
 *
 * <p><b>链态与草稿态的区别（本账最容易踩的坑）</b>：库表 {@code from_status/to_status} 记
 * {@code TicketDraftStatus}（3 值）；本账同名列记 <b>链态</b> {@code WorkflowStatus}（9 值）。
 * 同名不同层，靠 {@code action} 列区分：{@code APPROVE/REJECT} 行是链层投影
 * （{@code APPROVED}／{@code REJECTED_BY_APPROVER}），与草稿行的 {@code APPROVED}/{@code REJECTED}
 * 字面在驳回时必然不同——这正是要保留链态的原因：库面看不出链有没有被推进。</p>
 *
 * <p><b>审计标识与库面同构</b>：{@code AA- + UUID(v4 去横线)}，服务端生成，
 * 与 {@code TicketApprovalService} 的构造规则一致，使两侧标识可比对（不是同一行，是同一格式）。</p>
 */
public final class ApprovalAuditTrail {

    /** 账内最大行数（超出即拒写；调用方据此拒绝继续产生副作用）。 */
    public static final int MAX_ENTRIES = 256;

    /** 派生摘要保留十六进制位数。 */
    public static final int DIGEST_HEX_LENGTH = 16;

    /** 审计标识前缀（与库面同构）。 */
    public static final String AUDIT_ID_PREFIX = "AA-";

    /** 库表业务列（除自增 {@code id} 外的全部列，逐字对齐建表件；顺序＝建表声明序）。 */
    public static final List<String> DDL_COLUMNS = List.of(
            "audit_id", "draft_id", "draft_key", "action", "from_status", "to_status",
            "result", "reason_code", "actor_user_id", "actor_role", "tenant_id",
            "request_id", "created_at");

    /** 内存账导出列（首列 {@code seq} 为内存序号，非库列）。 */
    public static final List<String> EXPORT_COLUMNS;

    static {
        List<String> cols = new ArrayList<>(DDL_COLUMNS.size() + 1);
        cols.add("seq");
        cols.addAll(DDL_COLUMNS);
        EXPORT_COLUMNS = Collections.unmodifiableList(cols);
    }

    /** 动作封闭集（本代五值）。 */
    public static final String ACTION_SUSPEND = "SUSPEND";

    /** 裁决动作（与库表 {@code action} 列封闭值同字面）。 */
    public static final String ACTION_APPROVE = "APPROVE";

    /** 裁决动作（同上）。 */
    public static final String ACTION_REJECT = "REJECT";

    /** 平面推进（状态机＋链层）。 */
    public static final String ACTION_RESUME = "RESUME";

    /** 批准后续办段。 */
    public static final String ACTION_FOLLOW_UP = "FOLLOW_UP";

    /** 动作全集（声明序）。 */
    public static final Set<String> ACTIONS;

    static {
        Set<String> set = new LinkedHashSet<>();
        set.add(ACTION_SUSPEND);
        set.add(ACTION_APPROVE);
        set.add(ACTION_REJECT);
        set.add(ACTION_RESUME);
        set.add(ACTION_FOLLOW_UP);
        ACTIONS = Collections.unmodifiableSet(set);
    }

    private final List<Entry> entries = new ArrayList<>();
    private long seqCounter;
    private int overflowCount;

    /** 一行审计（分量与 {@link #EXPORT_COLUMNS} 一一对应）。 */
    public record Entry(long seq,
                        String auditId,
                        String draftId,
                        String draftKey,
                        String action,
                        String fromStatus,
                        String toStatus,
                        String result,
                        String reasonCode,
                        String actorUserId,
                        String actorRole,
                        String tenantId,
                        String requestId,
                        long createdAtEpochSecond) {

        /** 与导出列同序的行值（文档表格与证据件同源取值位）。 */
        public List<String> toRow() {
            return List.of(String.valueOf(seq), auditId, nullSafe(draftId), nullSafe(draftKey),
                    action, nullSafe(fromStatus), nullSafe(toStatus), result, nullSafe(reasonCode),
                    nullSafe(actorUserId), nullSafe(actorRole), nullSafe(tenantId),
                    nullSafe(requestId), String.valueOf(createdAtEpochSecond));
        }

        private static String nullSafe(String v) {
            return v == null ? "-" : v;
        }
    }

    /** 一次写入的意图（时钟与主体由调用方注入，本件绝不取系统时钟）。 */
    public record AuditIntent(String draftId,
                              String draftKey,
                              String action,
                              String fromStatus,
                              String toStatus,
                              String result,
                              String reasonCode,
                              AuthContext actor,
                              long epochSecond) {
    }

    /** 审计账已满：调用方必须停止后续副作用（对齐库面「审计写失败即回滚业务」的取舍）。 */
    public static final class AuditOverflowException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        AuditOverflowException(int size) {
            super("审批审计账已达上限 " + MAX_ENTRIES + " 行（现存 " + size + "），拒绝继续写入");
        }
    }

    /**
     * 追加一行。
     *
     * @return 落账后的行
     * @throws AuditOverflowException 账满
     * @throws IllegalArgumentException 取值越出封闭集
     */
    public synchronized Entry append(AuditIntent intent) {
        Objects.requireNonNull(intent, "intent 不可为空");
        if (!ACTIONS.contains(intent.action())) {
            throw new IllegalArgumentException("审计动作越出封闭集: " + intent.action());
        }
        if (!TicketApprovalService.RESULT_ALLOWED.equals(intent.result())
                && !TicketApprovalService.RESULT_DENIED.equals(intent.result())) {
            throw new IllegalArgumentException("审计结果位须复用库面 ALLOWED/DENIED 常量，实取 "
                    + intent.result());
        }
        if (intent.reasonCode() != null && !ApprovalFlowReason.isKnown(intent.reasonCode())) {
            throw new IllegalArgumentException("审计原因码越出封闭集: " + intent.reasonCode()
                    + "（禁自由文本）");
        }
        checkStatusColumn("from_status", intent.fromStatus());
        checkStatusColumn("to_status", intent.toStatus());
        if (intent.epochSecond() <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + intent.epochSecond());
        }
        if (entries.size() >= MAX_ENTRIES) {
            overflowCount++;
            throw new AuditOverflowException(entries.size());
        }
        AuthContext actor = intent.actor();
        Entry row = new Entry(++seqCounter,
                newAuditId(),
                intent.draftId(),
                intent.draftKey(),
                intent.action(),
                intent.fromStatus(),
                intent.toStatus(),
                intent.result(),
                intent.reasonCode(),
                // 主体位与库面同法：无身份或空白身份位一律归一为 ANONYMOUS 哨兵，
                // 禁把「空格」当作用户标识落账（那样既不可追责也不可 JOIN）。
                (actor == null || actor.userId() == null || actor.userId().isBlank())
                        ? TicketApprovalService.ACTOR_ANONYMOUS : actor.userId().trim(),
                (actor == null || actor.role() == null)
                        ? TicketApprovalService.ROLE_NONE : actor.role().name(),
                actor == null ? null : actor.tenantId(),
                MDC.get(TraceIdFilter.MDC_REQUEST_ID),
                intent.epochSecond());
        entries.add(row);
        return row;
    }

    /** 状态列取值校核：限链态名或库面哨兵 {@code ABSENT}。 */
    private static void checkStatusColumn(String column, String value) {
        if (value == null) {
            throw new IllegalArgumentException(column + " 不可为空（重复裁决不可回溯的根因）");
        }
        if (TicketApprovalService.STATUS_ABSENT.equals(value)) {
            return;
        }
        for (WorkflowStatus status : WorkflowStatus.values()) {
            if (status.name().equals(value)) {
                return;
            }
        }
        throw new IllegalArgumentException(column + " 非链态字面: " + value);
    }

    /** 服务端生成审计标识（与库面同构，禁由入参提供）。 */
    private static String newAuditId() {
        return AUDIT_ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    // ───────────────────── 读侧 ─────────────────────

    /** 行数。 */
    public synchronized int size() {
        return entries.size();
    }

    /** 被拒写次数（容量核对位）。 */
    public int overflowCount() {
        return overflowCount;
    }

    /** 是否还能容纳若干行（编排件据此预留容量，做到「写不进就不调端口」）。 */
    public synchronized boolean hasCapacity(int rows) {
        if (rows < 1) {
            throw new IllegalArgumentException("rows 须 >= 1: " + rows);
        }
        return entries.size() + rows <= MAX_ENTRIES;
    }

    /** 全账快照（禁外部改写）。 */
    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }

    /** 某草稿的全部行（声明序）。 */
    public synchronized List<Entry> ofDraft(String draftId) {
        List<Entry> list = new ArrayList<>();
        for (Entry e : entries) {
            if (draftId != null && draftId.equals(e.draftId())) {
                list.add(e);
            }
        }
        return Collections.unmodifiableList(list);
    }

    /** 某动作的全部行。 */
    public synchronized List<Entry> ofAction(String action) {
        List<Entry> list = new ArrayList<>();
        for (Entry e : entries) {
            if (e.action().equals(action)) {
                list.add(e);
            }
        }
        return Collections.unmodifiableList(list);
    }

    /** 某草稿某动作的最新一行（取 auditId 与落点用）。 */
    public synchronized Entry lastOf(String draftId, String action) {
        Entry found = null;
        for (Entry e : entries) {
            if (e.draftId() != null && e.draftId().equals(draftId) && e.action().equals(action)) {
                found = e;
            }
        }
        return found;
    }

    /** 是否已存在某草稿某动作的 ALLOWED 行（恢复段据此判定「库面已生效，禁再调端口」）。 */
    public synchronized boolean hasAllowed(String draftId, String action) {
        return lastOf(draftId, action) != null
                && TicketApprovalService.RESULT_ALLOWED.equals(lastOf(draftId, action).result());
    }

    /** 计数分布（按 {@code 动作|结果|原因} 聚合，键序固定）。 */
    public synchronized Map<String, Integer> counters() {
        Map<String, Integer> out = new TreeMap<>();
        for (Entry e : entries) {
            String key = e.action() + "|" + e.result() + "|"
                    + (e.reasonCode() == null ? "NONE" : e.reasonCode());
            out.merge(key, 1, Integer::sum);
        }
        return out;
    }

    /** 动作计数（五值全列，零命中也列出，禁「空即无」的误读）。 */
    public synchronized Map<String, Integer> actionCounts() {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String action : ACTIONS) {
            out.put(action, 0);
        }
        for (Entry e : entries) {
            out.merge(e.action(), 1, Integer::sum);
        }
        return out;
    }

    /** 逐行留痕串（日志与断言用；{@code -} 表示空位）。 */
    public synchronized String trace() {
        StringBuilder sb = new StringBuilder(entries.size() * 64);
        for (Entry e : entries) {
            sb.append('|').append(e.seq()).append('|').append(e.action()).append('|')
                    .append(e.result()).append('|')
                    .append(e.fromStatus()).append("->").append(e.toStatus()).append('|')
                    .append(e.reasonCode() == null ? "-" : e.reasonCode()).append('\n');
        }
        return sb.toString();
    }

    /** 表体导出（列头由 {@link #EXPORT_COLUMNS} 给出，行列数必须相等）。 */
    public synchronized String tableExport() {
        StringBuilder sb = new StringBuilder(entries.size() * 96);
        for (Entry e : entries) {
            List<String> row = e.toRow();
            if (row.size() != EXPORT_COLUMNS.size()) {
                throw new IllegalStateException("审计行列数与列头不等: " + row.size()
                        + " vs " + EXPORT_COLUMNS.size());
            }
            sb.append(String.join("|", row)).append('\n');
        }
        return sb.toString();
    }

    /** 列头行（文档表格与证据件同源取值位）。 */
    public static String headerExport() {
        return String.join("|", EXPORT_COLUMNS);
    }

    /**
     * 账本摘要（行数＋内容哈希）：用于跨运行核对「留痕有没有被改写」。
     *
     * <p>只哈希 {@code seq|auditId|action|result|reason}，不含时刻（同秒重复构造会变哈希，
     * 使对照失去意义）。</p>
     */
    public synchronized String digest() {
        StringBuilder sb = new StringBuilder(entries.size() * 48);
        for (Entry e : entries) {
            sb.append(e.seq()).append('|').append(e.auditId()).append('|')
                    .append(e.action()).append('|').append(e.result()).append('|')
                    .append(e.reasonCode() == null ? "-" : e.reasonCode()).append('\n');
        }
        return IdempotencyKeyFactory.sha256HexLower(sb.toString()).substring(0, DIGEST_HEX_LENGTH);
    }
}
