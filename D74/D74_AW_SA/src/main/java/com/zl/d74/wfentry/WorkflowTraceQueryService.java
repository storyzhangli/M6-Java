package com.zl.d74.wfentry;

import com.zl.d74.access.AuthContext;
import com.zl.d74.wftrace.FlowTraceRecord;
import com.zl.d74.wftrace.FlowTraceRecorder;
import com.zl.d74.wftrace.assembly.WfTraceRegistry;
import com.zl.d74.wftrace.audit.SecurityAuditEntry;
import com.zl.d74.wftrace.audit.SecurityAuditLedger;

import java.util.List;
import java.util.Objects;

/**
 * 轨迹查询口（任务单 P0-04 的越权面：读轨迹这件事本身必须被鉴权并留痕）。
 *
 * <p><b>归属判定为什么只能靠审计账</b>：轨迹行为脱敏刻意<b>不记</b>主体原值
 * （只记身份结论名，见 R1 的闸门 3）。于是「这条轨迹属于谁」无法从轨迹自身推出——
 * 硬推就会倒逼观测层去存 userId，把脱敏纪律拆掉。本件改用审计账做归属锚：
 * 每次执行在审计账里都有 {@code (workflowRunId, actorId, tenantId)}，
 * 因此「谁能读这条轨迹」有权威依据，且这条依据本身就是被审计的对象。</p>
 *
 * <p><b>无主即拒（fail-closed）</b>：审计账里查不到该执行标识的主体时，
 * 非管理员一律拒绝——「查不到归属」不等于「谁都能看」，
 * 那是把记账缺失洗成公开可读，正是审计面最该防的滑坡。</p>
 *
 * <p><b>本件不夸大</b>：判定发生在进程内的账本与门面层，
 * <b>不是</b>数据库级租户隔离（现库无轨迹与审计列，见 R3 evidence 实查件）。
 * 交付文档与汇报口径同样只写「服务层判定」，不得外推为库层保证（P0-04 第 5 条）。</p>
 */
public final class WorkflowTraceQueryService {

    /** 无请求身份。 */
    public static final String CONTEXT_MISSING = "CONTEXT_MISSING";

    /** 非本人且非管理员。 */
    public static final String NOT_OWNER = "TRACE_NOT_OWNER";

    /** 审计账里没有该执行的归属记录。 */
    public static final String OWNER_UNKNOWN = "TRACE_OWNER_UNKNOWN";

    /** 观测层未启用（无轨迹可读，但读取动作本身合规）。 */
    public static final String OBSERVATION_DISABLED = "OBSERVATION_DISABLED";

    /** 放行且取到数据。 */
    public static final String TRACE_FOUND = "TRACE_FOUND";

    /** 放行但该执行没有在册轨迹（已按容量淘汰）。 */
    public static final String TRACE_EVICTED = "TRACE_EVICTED";

    private final WfTraceRegistry registry;
    private final SecurityAuditLedger auditLedger;

    public WorkflowTraceQueryService(WfTraceRegistry registry, SecurityAuditLedger auditLedger) {
        this.registry = registry;
        this.auditLedger = auditLedger;
    }

    /**
     * 按执行标识读取轨迹。
     *
     * @param workflowRunId 执行标识
     * @param subject       服务端可信身份上下文（null 即拒）
     */
    public QueryResult query(String workflowRunId, AuthContext subject) {
        Objects.requireNonNull(workflowRunId, "workflowRunId");
        if (subject == null || subject.userId() == null || subject.userId().isBlank()) {
            deny(workflowRunId, CONTEXT_MISSING, null);
            return QueryResult.denied(CONTEXT_MISSING, workflowRunId);
        }
        SecurityAuditEntry owner = ownerOf(workflowRunId);
        if (owner == null && !subject.admin()) {
            deny(workflowRunId, OWNER_UNKNOWN, subject);
            return QueryResult.denied(OWNER_UNKNOWN, workflowRunId);
        }
        if (owner != null && !subject.admin() && !ownedBy(owner, subject)) {
            deny(workflowRunId, NOT_OWNER, subject);
            return QueryResult.denied(NOT_OWNER, workflowRunId);
        }
        if (registry == null) {
            auditLedgerAllow(workflowRunId, subject, OBSERVATION_DISABLED);
            return QueryResult.allowed(OBSERVATION_DISABLED, workflowRunId, List.of(), List.of());
        }
        FlowTraceRecorder recorder = registry.find(workflowRunId);
        if (recorder == null) {
            auditLedgerAllow(workflowRunId, subject, TRACE_EVICTED);
            return QueryResult.allowed(TRACE_EVICTED, workflowRunId, List.of(), List.of());
        }
        List<FlowTraceRecord> rows = recorder.rows();
        List<SecurityAuditEntry> auditRows = auditLedger == null
                ? List.of() : auditLedger.byRun(workflowRunId);
        auditLedgerAllow(workflowRunId, subject, TRACE_FOUND);
        return QueryResult.allowed(TRACE_FOUND, workflowRunId, rows, auditRows);
    }

    /** 某请求关联下的全部执行标识（P0-03 的「允许关联」侧）。 */
    public List<String> runIdsOfTrace(String traceId) {
        return registry == null ? List.of() : registry.runIdsOfTrace(traceId);
    }

    /** 归属锚：该执行在审计账里的第一条带主体的条目。 */
    private SecurityAuditEntry ownerOf(String workflowRunId) {
        if (auditLedger == null) {
            return null;
        }
        for (SecurityAuditEntry entry : auditLedger.byRun(workflowRunId)) {
            if (!SecurityAuditEntry.UNKNOWN.equals(entry.actorId())) {
                return entry;
            }
        }
        return null;
    }

    private boolean ownedBy(SecurityAuditEntry owner, AuthContext subject) {
        return Objects.equals(owner.actorId(), subject.userId())
                && Objects.equals(owner.tenantId(), subject.tenantId());
    }

    private void deny(String workflowRunId, String reasonCode, AuthContext subject) {
        if (auditLedger != null) {
            auditLedger.deny(workflowRunId, null, SecurityAuditEntry.AuditAction.TRACE_QUERY,
                    SecurityAuditEntry.ResourceType.TRACE_RECORDS,
                    SecurityAuditEntry.resourceRef(workflowRunId), reasonCode, subject);
        }
    }

    private void auditLedgerAllow(String workflowRunId, AuthContext subject, String reasonCode) {
        if (auditLedger != null) {
            auditLedger.allow(workflowRunId, null, SecurityAuditEntry.AuditAction.TRACE_QUERY,
                    SecurityAuditEntry.ResourceType.TRACE_RECORDS,
                    SecurityAuditEntry.resourceRef(workflowRunId), reasonCode, subject);
        }
    }

    /**
     * 查询结果投影。
     *
     * <p>{@code rows} 为<b>不可变</b>快照：把采集器本身交出去，等于给调用方一个可继续追加行的活对象，
     * 「已封存」的语义会在下一步被绕过。</p>
     */
    public record QueryResult(boolean allowed,
                              String reasonCode,
                              String workflowRunId,
                              List<FlowTraceRecord> rows,
                              List<SecurityAuditEntry> auditRows) {

        public QueryResult {
            rows = List.copyOf(rows);
            auditRows = List.copyOf(auditRows);
        }

        static QueryResult denied(String reasonCode, String workflowRunId) {
            return new QueryResult(false, reasonCode, workflowRunId, List.of(), List.of());
        }

        static QueryResult allowed(String reasonCode, String workflowRunId,
                                   List<FlowTraceRecord> rows, List<SecurityAuditEntry> auditRows) {
            return new QueryResult(true, reasonCode, workflowRunId, rows, auditRows);
        }

        /** 放行但无数据（观测关闭或已按容量淘汰）。 */
        public boolean empty() {
            return rows.isEmpty();
        }

        /** 表格投影（拒绝时只给一行说明，绝不给部分数据）。 */
        public String tableExport() {
            if (!allowed) {
                return "查询被拒绝:" + reasonCode;
            }
            StringBuilder sb = new StringBuilder(1_024);
            sb.append(FlowTraceRecord.header()).append('\n');
            for (FlowTraceRecord r : rows) {
                sb.append(r.tableRow()).append('\n');
            }
            return sb.toString();
        }
    }
}
