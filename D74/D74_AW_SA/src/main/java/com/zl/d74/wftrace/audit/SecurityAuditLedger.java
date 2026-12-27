package com.zl.d74.wftrace.audit;

import com.zl.d74.access.AuthContext;
import com.zl.d74.wftrace.TraceIds;
import com.zl.d74.wftrace.audit.SecurityAuditEntry;
import com.zl.d74.wftrace.lifecycle.WorkflowRunIds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 安全审计账本（有界、可查、拒绝必留痕）。
 *
 * <p><b>为什么审计要独立于轨迹</b>：轨迹行按「端口调用」组织，为脱敏刻意不记主体原值；
 * 审计要回答「谁被拒了、拒在哪、什么时候」，两者字段面冲突，硬塞进同一张表只会
 * 让脱敏纪律出现例外（而例外会被复制）。</p>
 *
 * <p><b>溢出策略（可测的设计，不是权宜）</b>：容量满时先淘汰<b>最旧的 ALLOW 条目</b>——
 * 放行记录的价值随时间衰减，拒绝记录是追责锚点，不能先被挤掉；
 * 整账本已全是 DENY 时才淘汰最旧 DENY 并计入 {@link #evictedDeny()}，
 * 让「审计被挤掉过」本身可观测，而不是静默丢。</p>
 *
 * <p><b>身份取值口径</b>：{@code tenantId}／{@code actorId} 只允许来自服务端可信
 * {@link AuthContext}；缺席即记 {@code UNKNOWN} 并照常留痕——「查不到是谁」必须是可见事实，
 * 不是丢弃条目的理由。入站请求体自报的 userId 在本件没有入口（无对应参数）。</p>
 *
 * <p><b>边界声明（不夸大）</b>：本件是<b>进程内</b>账本，落盘为可选导出，
 * 不写数据库，也不声称实现了数据库级租户隔离——现库无审计列
 * （R2 四模式列面扫描 0 命中，R3 再补 audit／actor／tenant 三模式，见 evidence 实查件）。
 * 越权判定发生在 Service 层与门面层，交付结论必须与这一事实一致（任务单 P0-04 第 5 条）。</p>
 *
 * <p>线程安全：全部可变操作在同一监视器内完成；条目本身不可变，快照读出后无需再加保护。</p>
 */
public final class SecurityAuditLedger {

    /** 缺省容量（与观测层保活上限同量级，够一天演示与用例）。 */
    public static final int DEFAULT_CAPACITY = 512;

    /** 容量上界（防「一百万条审计」吃穿堆）。 */
    public static final int MAX_CAPACITY = 65_536;

    /** 入站 runId 不合法时另发新号的原因码。 */
    public static final String RUN_ID_REPLACED = "RUN_ID_REPLACED";

    /** 序号位宽（审计 id 形如 {@code AU-000001}）。 */
    private static final int SEQUENCE_WIDTH = 6;

    private final int capacity;
    private final Clock clock;

    /** 在册条目（插入序，即淘汰序）。 */
    private final List<SecurityAuditEntry> entries = new ArrayList<>();

    private long sequence;
    private int totalAppended;
    private int liveDeny;
    private int evictedAllow;
    private int evictedDeny;
    private int exportFailures;
    private String lastExportFailure = "NONE";

    public SecurityAuditLedger(int capacity, Clock clock) {
        if (capacity < 1 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("审计容量须在 1.." + MAX_CAPACITY + " 之间：" + capacity);
        }
        this.capacity = capacity;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** 缺省容量 ＋ UTC 时钟（容器装配用；测试请显式注入时钟）。 */
    public static SecurityAuditLedger defaults() {
        return new SecurityAuditLedger(DEFAULT_CAPACITY, Clock.systemUTC());
    }

    /**
     * 记一条审计。
     *
     * @param workflowRunId 执行标识（必须过 {@link WorkflowRunIds} 形状闸，非法即另发新号并改写原因码）
     * @param traceId       请求关联标识；不合形即记 {@code UNKNOWN}（不伪造关联，不留空）
     * @param subject       可信身份上下文，可空（空即 UNKNOWN）
     */
    public synchronized SecurityAuditEntry append(String workflowRunId,
                                                 String traceId,
                                                 SecurityAuditEntry.AuditAction action,
                                                 SecurityAuditEntry.ResourceType resourceType,
                                                 String resourceIdRef,
                                                 SecurityAuditEntry.Decision decision,
                                                 String reasonCode,
                                                 AuthContext subject) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(resourceType, "resourceType");
        Objects.requireNonNull(decision, "decision");
        // 关联号不合形时记 UNKNOWN 而<b>不是</b>另取一个：审计是证据面，
        // 伪造一个当前上下文里的 TraceId 会让这条审计「看起来能并回某次请求」，
        // 而那次请求其实与它无关。留 UNKNOWN 才是可复盘的事实。
        String effectiveTrace = TraceIds.isValid(traceId) ? traceId : SecurityAuditEntry.UNKNOWN;
        String effectiveRun = WorkflowRunIds.normalize(workflowRunId);
        if (effectiveRun == null) {
            effectiveRun = WorkflowRunIds.newRunId();
            reasonCode = RUN_ID_REPLACED;
        }
        String auditId = SecurityAuditEntry.AUDIT_ID_PREFIX + paddedSequence();
        SecurityAuditEntry entry = new SecurityAuditEntry(auditId, effectiveTrace, effectiveRun,
                subject == null ? null : subject.tenantId(),
                subject == null ? null : subject.userId(),
                action, resourceType, resourceIdRef, decision, reasonCode, Instant.now(clock));
        entries.add(entry);
        totalAppended++;
        if (decision == SecurityAuditEntry.Decision.DENY) {
            liveDeny++;
        }
        while (entries.size() > capacity) {
            evictOne();
        }
        return entry;
    }

    /** 放行记录（{@code reasonCode} 必填语义——没有依据的「默认允许」不该进账）。 */
    public synchronized SecurityAuditEntry allow(String workflowRunId, String traceId,
                                                 SecurityAuditEntry.AuditAction action,
                                                 SecurityAuditEntry.ResourceType resourceType,
                                                 String resourceIdRef, String reasonCode, AuthContext subject) {
        return append(workflowRunId, traceId, action, resourceType, resourceIdRef,
                SecurityAuditEntry.Decision.ALLOW, reasonCode, subject);
    }

    /** 拒绝记录（任务单 P0-04 第 3 条：拒绝操作必须留下 DENY 记录）。 */
    public synchronized SecurityAuditEntry deny(String workflowRunId, String traceId,
                                                SecurityAuditEntry.AuditAction action,
                                                SecurityAuditEntry.ResourceType resourceType,
                                                String resourceIdRef, String reasonCode, AuthContext subject) {
        return append(workflowRunId, traceId, action, resourceType, resourceIdRef,
                SecurityAuditEntry.Decision.DENY, reasonCode, subject);
    }

    /** 按执行标识取条目。 */
    public synchronized List<SecurityAuditEntry> byRun(String workflowRunId) {
        List<SecurityAuditEntry> out = new ArrayList<>();
        for (SecurityAuditEntry e : entries) {
            if (e.workflowRunId().equals(workflowRunId)) {
                out.add(e);
            }
        }
        return List.copyOf(out);
    }

    /** 按主体取条目（越权判定的比对源）。 */
    public synchronized List<SecurityAuditEntry> byActor(String actorId) {
        List<SecurityAuditEntry> out = new ArrayList<>();
        for (SecurityAuditEntry e : entries) {
            if (actorId != null && actorId.equals(e.actorId())) {
                out.add(e);
            }
        }
        return List.copyOf(out);
    }

    /** 全账快照。 */
    public synchronized List<SecurityAuditEntry> entries() {
        return List.copyOf(entries);
    }

    /** 表头 ＋ 逐行导出。 */
    public synchronized String tableExport() {
        StringBuilder sb = new StringBuilder(2_048);
        sb.append(SecurityAuditEntry.header()).append('\n');
        for (SecurityAuditEntry e : entries) {
            sb.append(e.tableRow()).append('\n');
        }
        return sb.toString();
    }

    /** JSONL 导出。 */
    public synchronized String jsonExport() {
        StringBuilder sb = new StringBuilder(2_048);
        for (SecurityAuditEntry e : entries) {
            sb.append(e.jsonLine()).append('\n');
        }
        return sb.toString();
    }

    /** 落盘两件（账本 ＋ JSONL）；失败只计数不抛（观测件不得成为业务故障源）。 */
    public synchronized Path exportInto(Path dir) {
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("d74-audit-ledger.md"), tableExport(), StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("d74-audit-ledger.jsonl"), jsonExport(), StandardCharsets.UTF_8);
            return dir;
        } catch (IOException | RuntimeException e) {
            exportFailures++;
            lastExportFailure = e.getClass().getSimpleName();
            return null;
        }
    }

    public synchronized int size() {
        return entries.size();
    }

    public int capacity() {
        return capacity;
    }

    public synchronized int totalAppended() {
        return totalAppended;
    }

    /** 在册拒绝条数（不是历史累计，累计看 {@link #totalAppended()} 与淘汰计数）。 */
    public synchronized int denyCount() {
        return liveDeny;
    }

    public synchronized int evictedAllow() {
        return evictedAllow;
    }

    /** 被挤掉的 DENY 条数（非零即说明容量需要上调，这是运维信号而非 bug 掩盖）。 */
    public synchronized int evictedDeny() {
        return evictedDeny;
    }

    public synchronized int exportFailures() {
        return exportFailures;
    }

    public synchronized String lastExportFailure() {
        return lastExportFailure;
    }

    /** 一行摘要（进应用日志；不含主体与资源原值）。 */
    public synchronized String summaryLine() {
        return "audit:entries=" + entries.size() + "/capacity=" + capacity
                + ",appended=" + totalAppended + ",deny=" + liveDeny
                + ",evictedAllow=" + evictedAllow + ",evictedDeny=" + evictedDeny
                + ",exportFailures=" + exportFailures;
    }

    private String paddedSequence() {
        return String.format("%0" + SEQUENCE_WIDTH + "d", ++sequence);
    }

    /**
     * 先淘汰最旧 ALLOW；整账全是 DENY 时才淘汰最旧条目并计数。
     *
     * <p>刻意不做「按 decision 建两个索引」：淘汰规则要求「跳过 DENY 取第一个 ALLOW」，
     * 双索引在并发下会分叉，而分叉的后果是<b>拒绝记录先被挤掉</b>——正是本件最不能犯的错。
     * 千条量级的线性扫描远比一个错位索引便宜。</p>
     */
    private void evictOne() {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).decision() == SecurityAuditEntry.Decision.ALLOW) {
                entries.remove(i);
                evictedAllow++;
                return;
            }
        }
        if (entries.isEmpty()) {
            return;
        }
        entries.remove(0);
        liveDeny--;
        evictedDeny++;
    }
}
