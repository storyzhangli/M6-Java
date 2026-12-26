package com.zl.d73.wftrace.audit;

import com.zl.d73.access.AuthContext;
import com.zl.d73.access.AuthRole;
import com.zl.d73.wftrace.TraceIds;
import com.zl.d73.wftrace.lifecycle.WorkflowRunIds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 安全审计账本（用例编号 AU-01～AU-11，对应任务单 P0-04 的安全审计字段）。
 *
 * <p><b>本件要证的不是「能记一笔」，而是三条会被人偷懒破坏的纪律</b>：</p>
 * <ol>
 *   <li><b>拒绝必留痕，且淘汰时先丢放行</b>——出事时最需要看的是「谁被拒了」，
 *       若 FIFO 淘汰把 DENY 先冲掉，事故复盘正好缺最关键的几行（AU-05／AU-06）；</li>
 *   <li><b>审计面不得出现业务原文</b>——设备号、症状这类字段一律摘要化（AU-07／AU-08）；</li>
 *   <li><b>标识形状闸门</b>——把 TraceId 传成 workflowRunId 时必须当场拒，
 *       而不是记下一条永远并不上轨迹的孤儿记录（AU-03）。</li>
 * </ol>
 *
 * <p><b>为什么不建表</b>：现库 {@code one_workflow_execution} 无审计列，写审计需要 DDL；
 * 本代刻意把审计做成<b>进程内有界账＋按需导出</b>（决策 D-R3-7），
 * 落库属需另行授权的动作。因此本件所有断言都在内存与盘上导出件两侧闭合，不碰数据库。</p>
 */
@DisplayName("安全审计账本（P0-04）")
class SecurityAuditLedgerTest {

    private static final AuthContext ACTOR =
            new AuthContext("u-au-0001", "t-au", "d-au", Set.of("SN-AU-0001"), AuthRole.ADMIN);

    private static Clock clock() {
        return Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
    }

    private static String runId() {
        return WorkflowRunIds.newRunId();
    }

    @Test
    @DisplayName("AU-01 词表封闭：动作、资源类型、结论三个枚举不得被偷偷扩容")
    void vocabulariesAreClosed() {
        assertEquals(6, SecurityAuditEntry.AuditAction.values().length,
                "审计动作枚举扩容需同步导出面与守卫：WORKFLOW_START/FINISH/APPROVAL_SUBMIT/TRACE_QUERY/TRACE_EXPORT/RUN_ID_REPLACED");
        assertEquals(5, SecurityAuditEntry.ResourceType.values().length);
        assertEquals(2, SecurityAuditEntry.Decision.values().length);
        assertEquals(6, SecurityAuditEntry.AuditAction.vocabularySize());
        assertEquals(5, SecurityAuditEntry.ResourceType.vocabularySize());
        assertEquals(SecurityAuditEntry.AuditAction.values().length,
                SecurityAuditEntry.AuditAction.vocabularySize());
        assertEquals(SecurityAuditEntry.ResourceType.values().length,
                SecurityAuditEntry.ResourceType.vocabularySize());
        assertEquals(11, SecurityAuditEntry.FIELD_COUNT);
        assertEquals(11, SecurityAuditEntry.EXPORT_COLUMNS);
        assertEquals(SecurityAuditEntry.header().split("\\|", -1).length,
                SecurityAuditEntry.EXPORT_COLUMNS, "表头列数与列常量必须同源");
        assertEquals("AU-", SecurityAuditEntry.AUDIT_ID_PREFIX);
        assertEquals(64, SecurityAuditEntry.RESOURCE_REF_MAX_LENGTH);
    }

    @Test
    @DisplayName("AU-02 一次放行两条对称入表，逐位取自入参且不猜默认值")
    void appendCarriesEveryField() {
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, clock());
        String run = runId();
        String trace = TraceIds.newTraceId();
        SecurityAuditEntry entry = ledger.allow(run, trace, SecurityAuditEntry.AuditAction.TRACE_QUERY,
                SecurityAuditEntry.ResourceType.TRACE_RECORDS, run, "TRACE_FOUND", ACTOR);
        assertNotNull(entry);
        assertEquals(run, entry.workflowRunId());
        assertEquals(trace, entry.traceId());
        assertEquals(SecurityAuditEntry.AuditAction.TRACE_QUERY, entry.action());
        assertEquals(SecurityAuditEntry.ResourceType.TRACE_RECORDS, entry.resourceType());
        assertEquals(SecurityAuditEntry.Decision.ALLOW, entry.decision());
        assertEquals("TRACE_FOUND", entry.reasonCode());
        assertEquals("u-au-0001", entry.actorId(), "身份位取自 AuthContext 原值（审计是内部件，可留主体标识）");
        assertEquals("t-au", entry.tenantId());
        assertEquals(Instant.ofEpochSecond(1_760_000_000L), entry.occurredAt());
        assertTrue(entry.auditId().startsWith(SecurityAuditEntry.AUDIT_ID_PREFIX));
        assertFalse(entry.isDeny());
        assertEquals(1, ledger.size());
        assertEquals(1, ledger.totalAppended());
        assertEquals(0, ledger.denyCount());
        assertEquals(List.of(entry), ledger.byRun(run));
    }

    /**
     * AU-03（标识闸门的<b>审计侧</b>口径）。
     *
     * <p>与轨迹侧不同：轨迹主键非法时直接换发（{@code WfTraceRegistry}），因为那条轨迹本就属于
     * 「另一次执行」；而审计是<b>证据面</b>——把整条事件丢掉，等于「有人做过这件事」这个事实消失。
     * 因此审计账的取舍是：<b>一律留痕，但把不合形的位显式改掉并留标记</b>
     * （runId 缺前缀→换发＋原因码改 {@code RUN_ID_REPLACED}；traceId 不合形→{@code UNKNOWN}）。
     * 事后查账的人能看出这条记录的锚点是重建的，而不会读到一条伪装完好的关联。</p>
     */
    @Test
    @DisplayName("AU-03 标识不合形时留痕并显式标记：既不丢事件，也不伪造关联")
    void identityGateMarksInsteadOfLying() {
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, clock());
        String trace = TraceIds.newTraceId();
        SecurityAuditEntry entry = ledger.allow(trace, trace, SecurityAuditEntry.AuditAction.WORKFLOW_START,
                SecurityAuditEntry.ResourceType.WORKFLOW_RUN, trace, "TRACE_OPENED", ACTOR);
        assertEquals(1, ledger.size(), "审计面不得因锚点非法而丢掉整条事件");
        assertFalse(trace.equals(entry.workflowRunId()));
        assertTrue(WorkflowRunIds.isValid(entry.workflowRunId()));
        assertEquals(SecurityAuditLedger.RUN_ID_REPLACED, entry.reasonCode(),
                "换发必须写进原因码，否则这条记录看起来完全正常");
        // traceId 不合形：记 UNKNOWN，绝不借用当前上下文里别人的关联号。
        try (TraceIds.Scope ignored = TraceIds.bind(TraceIds.newTraceId())) {
            SecurityAuditEntry orphan = ledger.deny(runId(), "非法的 关联号",
                    SecurityAuditEntry.AuditAction.TRACE_QUERY,
                    SecurityAuditEntry.ResourceType.TRACE_RECORDS, "r", "NOT_OWNER", ACTOR);
            assertEquals(SecurityAuditEntry.UNKNOWN, orphan.traceId(),
                    "借用在册 TraceId 会把一次越权查询挂到无辜请求上");
        }
        assertEquals(2, ledger.size());
    }

    @Test
    @DisplayName("AU-04 无主体时落 UNKNOWN 而不是空串（空位在导出件里无法与缺列混淆）")
    void anonymousSubjectBecomesUnknown() {
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, clock());
        String run = runId();
        SecurityAuditEntry entry = ledger.deny(run, TraceIds.newTraceId(),
                SecurityAuditEntry.AuditAction.TRACE_QUERY, SecurityAuditEntry.ResourceType.TRACE_RECORDS,
                run, "CONTEXT_MISSING", null);
        assertEquals(SecurityAuditEntry.UNKNOWN, entry.actorId());
        assertEquals(SecurityAuditEntry.UNKNOWN, entry.tenantId());
        assertTrue(entry.isDeny());
        assertEquals(1, ledger.denyCount());
        // byActor 允许按 UNKNOWN 反查：统计「无主体访问」是安全侧要看的量，不是假名册。
        assertEquals(1, ledger.byActor(SecurityAuditEntry.UNKNOWN).size());
        assertEquals(List.of(), ledger.byActor("u-au-0001"));
    }

    @Test
    @DisplayName("AU-05 容量满时先淘汰最旧 ALLOW，DENY 后置并计数")
    void evictionPrefersAllow() {
        SecurityAuditLedger ledger = new SecurityAuditLedger(4, clock());
        String trace = TraceIds.newTraceId();
        List<String> runs = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String run = runId();
            runs.add(run);
            ledger.allow(run, trace, SecurityAuditEntry.AuditAction.WORKFLOW_START,
                    SecurityAuditEntry.ResourceType.WORKFLOW_RUN, run, "TRACE_OPENED", ACTOR);
        }
        String deniedRun = runId();
        ledger.deny(deniedRun, trace, SecurityAuditEntry.AuditAction.TRACE_QUERY,
                SecurityAuditEntry.ResourceType.TRACE_RECORDS, deniedRun, "NOT_OWNER", ACTOR);
        assertEquals(4, ledger.size());
        // 再来两条放行：必须先挤掉最旧的 ALLOW，DENY 保持。
        ledger.allow(runId(), trace, SecurityAuditEntry.AuditAction.WORKFLOW_START,
                SecurityAuditEntry.ResourceType.WORKFLOW_RUN, "r", "TRACE_OPENED", ACTOR);
        ledger.allow(runId(), trace, SecurityAuditEntry.AuditAction.WORKFLOW_START,
                SecurityAuditEntry.ResourceType.WORKFLOW_RUN, "r", "TRACE_OPENED", ACTOR);
        assertEquals(4, ledger.size(), "在册数越界：容量成了建议值");
        assertEquals(2, ledger.evictedAllow(), "两条放行被淘汰");
        assertEquals(0, ledger.evictedDeny(), "拒绝记录一条都不能被挤掉");
        assertEquals(1, ledger.denyCount());
        assertFalse(ledger.byRun(deniedRun).isEmpty(), "拒绝记录必须仍在册");
        assertEquals(List.of(), ledger.byRun(runs.get(0)), "最旧的 ALLOW 应已被淘汰");
        assertEquals(6, ledger.totalAppended(), "总追加数不因淘汰而回退（复盘要用它核对写入量）");
        assertEquals(4, ledger.entries().size());
    }

    @Test
    @DisplayName("AU-06 全是 DENY 且超容时，仍按最旧先淘汰并如实计数")
    void evictionFallsBackWhenNoAllow() {
        SecurityAuditLedger ledger = new SecurityAuditLedger(3, clock());
        String trace = TraceIds.newTraceId();
        for (int i = 0; i < 5; i++) {
            ledger.deny(runId(), trace, SecurityAuditEntry.AuditAction.TRACE_QUERY,
                    SecurityAuditEntry.ResourceType.TRACE_RECORDS, "r", "NOT_OWNER", ACTOR);
        }
        assertEquals(3, ledger.size());
        assertEquals(0, ledger.evictedAllow());
        assertEquals(2, ledger.evictedDeny(), "无 ALLOW 可淘汰时必须淘汰最旧 DENY，且留下计数");
        assertEquals(5, ledger.totalAppended());
        assertTrue(ledger.summaryLine().contains("evict"),
                "自证行必须暴露淘汰量，否则账本缺口无从解释：" + ledger.summaryLine());
    }

    @Test
    @DisplayName("AU-07 资源位不合形即摘要：同一资源可辨认，原值不入表")
    void rawBusinessValuesAreSummarised() {
        String run = runId();
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, clock());
        String device = "SN-中文-设备号-0001 含空格";
        SecurityAuditEntry e1 = ledger.allow(run, TraceIds.newTraceId(),
                SecurityAuditEntry.AuditAction.WORKFLOW_START, SecurityAuditEntry.ResourceType.DEVICE,
                device, "TRACE_OPENED", ACTOR);
        SecurityAuditEntry e2 = ledger.allow(run, TraceIds.newTraceId(),
                SecurityAuditEntry.AuditAction.WORKFLOW_START, SecurityAuditEntry.ResourceType.DEVICE,
                device, "TRACE_OPENED", ACTOR);
        assertFalse(e1.resourceId().contains("中文"));
        assertTrue(e1.resourceId().startsWith("R") && e1.resourceId().length() == 17,
                "摘要位应为 R＋16 位十六进制，实际 " + e1.resourceId());
        assertEquals(e1.resourceId(), e2.resourceId(), "同一资源两次审计必须能对上");
        assertEquals(SecurityAuditEntry.resourceRef(device), e1.resourceId());
        // 合法形状的资源引用原样保留（否则执行标识一类锚点也会被摘要，审计并不回轨迹）。
        SecurityAuditEntry keep = ledger.allow(run, TraceIds.newTraceId(),
                SecurityAuditEntry.AuditAction.TRACE_EXPORT, SecurityAuditEntry.ResourceType.AUDIT_LEDGER,
                run, "EXPORTED", ACTOR);
        assertEquals(run, keep.resourceId());
    }

    @Test
    @DisplayName("AU-08 原因码不合封闭形状时降级为 REASON_UNSHAPED（不抛、不原样落）")
    void unshapedReasonCodeDegrades() {
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, clock());
        SecurityAuditEntry entry = ledger.deny(runId(), TraceIds.newTraceId(),
                SecurityAuditEntry.AuditAction.APPROVAL_SUBMIT, SecurityAuditEntry.ResourceType.TICKET_DRAFT,
                "d-1", "含中文的原因 码", ACTOR);
        assertEquals(SecurityAuditEntry.UNSPEAKABLE_REASON, entry.reasonCode());
        assertTrue(entry.isDeny());
        assertEquals(1, ledger.denyCount());
    }

    @Test
    @DisplayName("AU-09 导出三件齐备、列数逐位对齐且不含业务原文")
    void exportIsParseableAndRedacted(@TempDir Path tmp) throws IOException {
        SecurityAuditLedger ledger = new SecurityAuditLedger(32, clock());
        String run = runId();
        String trace = TraceIds.newTraceId();
        ledger.allow(run, trace, SecurityAuditEntry.AuditAction.WORKFLOW_START,
                SecurityAuditEntry.ResourceType.WORKFLOW_RUN, run, "TRACE_OPENED", ACTOR);
        ledger.deny(run, trace, SecurityAuditEntry.AuditAction.TRACE_QUERY,
                SecurityAuditEntry.ResourceType.DEVICE, "SN-原文设备号-含空格", "NOT_OWNER",
                new AuthContext("u-其他", "t-其他", "d-1", Set.of(), AuthRole.USER));
        ledger.exportInto(tmp);
        Path md = tmp.resolve("d73-audit-ledger.md");
        Path jsonl = tmp.resolve("d73-audit-ledger.jsonl");
        assertTrue(Files.exists(md) && Files.exists(jsonl), "导出缺件");
        String mdText = Files.readString(md, StandardCharsets.UTF_8);
        String[] lines = mdText.split("\n");
        assertEquals(SecurityAuditEntry.header(), lines[0], "表头必须与列定义同源");
        for (int i = 1; i <= 2; i++) {
            assertEquals(SecurityAuditEntry.EXPORT_COLUMNS, lines[i].split("\\|", -1).length,
                    "第 " + i + " 行列数错位：列错位比缺行更难发现");
        }
        String json = Files.readString(jsonl, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"workflowRunId\"") && json.contains("\"decision\""));
        assertFalse(mdText.contains("原文设备号"), "设备号原值泄漏进审计件");
        assertFalse(json.contains("原文设备号"), "设备号原值泄漏进审计 JSONL");
        // 口径写死：审计面<b>保留</b>服务端可信的主体标识（否则无法追责），
        // 只把业务原值（设备号、草稿键、症状）摘要化。这两类不能一起脱敏。
        assertTrue(mdText.contains("u-其他"), "审计件必须能指认是谁在做");
        assertEquals(0, ledger.exportFailures());
        assertEquals("NONE", ledger.lastExportFailure());
        assertTrue(ledger.summaryLine().contains("deny"), "自证行必须暴露拒绝计数：" + ledger.summaryLine());
    }

    @Test
    @DisplayName("AU-10 写盘失败不抛给调用方，但计数与末次原因可查")
    void exportFailureIsCounted(@TempDir Path tmp) throws IOException {
        Path blocker = tmp.resolve("blocker");
        Files.writeString(blocker, "x");
        SecurityAuditLedger ledger = new SecurityAuditLedger(8, clock());
        ledger.allow(runId(), TraceIds.newTraceId(), SecurityAuditEntry.AuditAction.WORKFLOW_START,
                SecurityAuditEntry.ResourceType.WORKFLOW_RUN, "r", "TRACE_OPENED", ACTOR);
        // 写盘失败：返回 null（无路径可给），但绝不把异常抛给业务，且必须计数。
        assertNull(ledger.exportInto(blocker.resolve("nested")));
        assertEquals(1, ledger.exportFailures(), "写盘失败必须计数，否则导出面静默失联");
        assertFalse("NONE".equals(ledger.lastExportFailure()));
    }

    @Test
    @DisplayName("AU-11 并发写入总量闭合：在册不越界、计数不错位（20 线程×20 条）")
    void concurrentAppendsKeepAccounting() throws Exception {
        int threads = 20;
        int perThread = 20;
        SecurityAuditLedger ledger = new SecurityAuditLedger(64, clock());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    await(go);
                    String trace = TraceIds.newTraceId();
                    for (int k = 0; k < perThread; k++) {
                        String run = runId();
                        // 一半放行一半拒绝，检查淘汰选择与计数在并发下仍然自洽。
                        if ((index + k) % 2 == 0) {
                            ledger.allow(run, trace, SecurityAuditEntry.AuditAction.WORKFLOW_START,
                                    SecurityAuditEntry.ResourceType.WORKFLOW_RUN, run, "TRACE_OPENED", ACTOR);
                        } else {
                            ledger.deny(run, trace, SecurityAuditEntry.AuditAction.TRACE_QUERY,
                                    SecurityAuditEntry.ResourceType.TRACE_RECORDS, run, "NOT_OWNER", ACTOR);
                        }
                    }
                    return null;
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            for (var f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(threads * perThread, ledger.totalAppended(), "总追加数丢失即说明写入未串行化");
        assertTrue(ledger.size() <= ledger.capacity(), "在册数越界");
        assertEquals(ledger.totalAppended(), ledger.size() + ledger.evictedAllow() + ledger.evictedDeny(),
                "在册＋淘汰必须闭合到总写入量，否则无法解释缺口");
        assertEquals(64, ledger.capacity());
        assertNotNull(ledger.entries());
        assertEquals(ledger.entries().size(), ledger.size());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
