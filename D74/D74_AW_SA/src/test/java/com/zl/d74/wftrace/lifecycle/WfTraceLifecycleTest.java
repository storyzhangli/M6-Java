package com.zl.d74.wftrace.lifecycle;

import com.zl.d74.access.AuthContext;
import com.zl.d74.access.AuthRole;
import com.zl.d74.wfentry.WorkflowEntrySupport;
import com.zl.d74.wftrace.FlowTraceRecord;
import com.zl.d74.wftrace.FlowTraceRecorder;
import com.zl.d74.wftrace.TraceIds;
import com.zl.d74.wftrace.TracedStep;
import com.zl.d74.wftrace.WfTraceBudget;
import com.zl.d74.wftrace.assembly.WfTraceRegistry;
import com.zl.d74.wftrace.assembly.WfTraceScopedPorts;
import com.zl.d74.wftrace.audit.SecurityAuditEntry;
import com.zl.d74.wftrace.audit.SecurityAuditLedger;
import com.zl.d74.workflow.DeviceIssueWorkflow;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowRequest;
import com.zl.d74.workflow.WorkflowRun;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 观测生命周期编排件（用例编号 LC-01～LC-14，对应任务单 P0-01 与 P0-04）。
 *
 * <p><b>本件存在的理由</b>：R2 的 begin／finish 只有测试在调，生产代码里一个调用点都没有
 * （扫描结论见 {@code D74-R3-整改任务书核对.md} 表 2），于是「有观测层」与「请求有轨迹」是两件事。
 * 本件把这件事收成一个作用域：打开即 bind＋begin，关闭即封存＋释放＋清上下文，
 * 调用方只用 try-with-resources，<b>不存在「忘记关闭」这种写法</b>。</p>
 *
 * <p><b>刻意立的两条纪律，本件都要证</b>：</p>
 * <ol>
 *   <li>观测面的失败<b>不得改变业务结论</b>，但必须留下计数与末次原因（LC-09／LC-10）——
 *       「静默吞掉观测异常」比没有观测更糟，因为运维以为有；</li>
 *   <li>状态位由门面上报，<b>不由引擎上报</b>（LC-04／LC-12）——引擎侧受守卫 G-01／G-10 约束
 *       （件数冻结、禁读时钟），把上报点放在门面层是唯一的合规位置。</li>
 * </ol>
 *
 * <p><b>故障注入方式</b>：观测件全部是 {@code final} 类，不便用匿名子类造假；
 * 这里改用一个<b>会抛的 {@link Clock}</b>——审计条目取时间戳必经时钟，
 * 于是能在不修改被测代码的前提下让审计路径真实失败。用桩类假装失败会造出
 * 「测试通过但没测到东西」的假绿，这正是本线禁止的写法。</p>
 */
@DisplayName("观测生命周期编排（P0-01／P0-04）")
class WfTraceLifecycleTest {

    private static final AuthContext ADMIN =
            new AuthContext("u-lc-0001", "t-lc", "d-lc", Set.of("SN-LC-0001"), AuthRole.ADMIN);

    @AfterEach
    void cleanUp() {
        WfRunContext.clear();
        org.slf4j.MDC.remove(TraceIds.MDC_KEY);
    }

    private static WfTraceRegistry registry(int capacity) {
        return new WfTraceRegistry(capacity, WfTraceBudget.defaults());
    }

    /** 缺席端口：五个方法给确定值，便于「行数＝调用次数」的闭合核对。 */
    private static WfTraceScopedPorts ports(WfTraceRegistry registry) {
        return new WfTraceScopedPorts(WorkflowEntrySupport.unavailablePorts("LC-STUB"), registry, () -> 0L);
    }

    /** 固定时钟（审计时间戳可预测）。 */
    private static Clock fixedClock() {
        return Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
    }

    private static WorkflowRequest request(String runId) {
        return new WorkflowRequest(runId, "SN-LC-0001", "X9", "E-42", "设备冒烟有焦味", runId,
                1_760_000_000L);
    }

    @Test
    @DisplayName("LC-01 打开即登记并绑上下文，关闭即封存、释放并只清本层的键")
    void openBindsAndCloseReleases() {
        WfTraceRegistry registry = registry(16);
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, fixedClock());
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), ledger, false, null);
        String trace = TraceIds.newTraceId();
        String runId;
        try (TraceIds.Scope t = TraceIds.bind(trace)) {
            try (WfTraceLifecycle.Scope scope = lifecycle.open(null, ADMIN)) {
                runId = scope.workflowRunId();
                assertTrue(scope.observed());
                assertEquals(trace, scope.traceId(), "关联号应取自当轮请求层标识");
                assertTrue(WorkflowRunIds.isValid(runId), "未给标识时门面必须发一个合法的");
                assertEquals(runId, WfRunContext.current(), "打开作用域后线程上必须可见执行标识");
                assertNotNull(registry.find(runId));
            }
            assertNull(WfRunContext.current(), "关闭后本层键必须清掉，否则下一轮串号");
            assertEquals(trace, TraceIds.current(), "请求层标识归请求层清，门面不得动它");
        }
        FlowTraceRecorder recorder = registry.find(runId);
        assertNotNull(recorder);
        assertTrue(recorder.isSealed(), "关闭未封存，轨迹永远不会定稿");
        List<SecurityAuditEntry> entries = ledger.byRun(runId);
        assertEquals(2, entries.size(), "应留下一开一合两条审计");
        assertEquals(SecurityAuditEntry.AuditAction.WORKFLOW_START, entries.get(0).action());
        assertEquals(SecurityAuditEntry.Decision.ALLOW, entries.get(0).decision());
        assertEquals(SecurityAuditEntry.ResourceType.WORKFLOW_RUN, entries.get(0).resourceType());
        assertEquals(SecurityAuditEntry.AuditAction.WORKFLOW_FINISH, entries.get(1).action());
        // 调用方没有显式声明收口原因时，审计留 NOT_FINISHED 而不是猜一个 CREATED 映射值：
        // 「为什么结束」缺失必须可见，否则漏调 markFinished 这类缺陷永远查不出来。
        assertEquals("NOT_FINISHED", entries.get(1).reasonCode(), "未声明收口原因时必须留标记");
        assertEquals(trace, entries.get(0).traceId(), "审计必须能并回同一次请求");
    }

    @Test
    @DisplayName("LC-02 四类退出路径全部封存：正常返回、业务拒绝、抛异常、方法中途 return")
    void everyExitPathSeals() {
        WfTraceRegistry registry = registry(16);
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), null, false, null);
        List<String> opened = new ArrayList<>();

        // 路径 A：正常走完。
        try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId());
             WfTraceLifecycle.Scope a = lifecycle.open(null, ADMIN)) {
            opened.add(a.workflowRunId());
        }
        // 路径 B：业务判定为拒绝（markDenied 后正常返回，不抛）。
        try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId());
             WfTraceLifecycle.Scope b = lifecycle.open(null, ADMIN)) {
            b.markDenied("SCOPE_DENIED");
            opened.add(b.workflowRunId());
        }
        // 路径 C：业务抛异常（作用域必须在异常穿透时仍完成封存）。
        try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId())) {
            WfTraceLifecycle.Scope c = lifecycle.open(null, ADMIN);
            opened.add(c.workflowRunId());
            try {
                throw new IllegalStateException("后端炸了");
            } catch (IllegalStateException expected) {
                c.close();
            }
        }
        // 路径 D：方法中途 return（线上最常见的漏关闭形状）。
        opened.add(earlyReturn(lifecycle));

        assertEquals(4, opened.size());
        assertEquals(4, opened.stream().distinct().count(), "四条路径必须各是一个执行");
        for (String runId : opened) {
            FlowTraceRecorder recorder = registry.find(runId);
            assertNotNull(recorder, "该执行不在册：" + runId);
            assertTrue(recorder.isSealed(), "退出路径未封存：" + runId);
        }
        assertEquals(4, registry.finished());
        assertEquals(4, registry.size());
        assertNull(WfRunContext.current(), "四条路径全部关闭后线程必须干净");
    }

    /** 路径 D：中途 return，靠 try-with-resources 收口。 */
    private static String earlyReturn(WfTraceLifecycle lifecycle) {
        try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId());
             WfTraceLifecycle.Scope scope = lifecycle.open(null, ADMIN)) {
            return scope.workflowRunId();
        }
    }

    @Test
    @DisplayName("LC-03 观测件全部缺席时作用域仍可用，且一次失败都不记")
    void lifecycleWorksWithoutObservation() {
        WfTraceLifecycle off = new WfTraceLifecycle(null, null, null, false, null);
        assertFalse(off.observationEnabled());
        assertFalse(off.auditEnabled());
        String runId;
        try (WfTraceLifecycle.Scope scope = off.open(WorkflowRunIds.newRunId(), null)) {
            runId = scope.workflowRunId();
            assertFalse(scope.observed(), "无登记处时不得谎称有轨迹");
            scope.reportStatus(WorkflowStatus.ANSWERED);
            assertNull(scope.publish(null), "无采集器时摘要必须为 null");
            scope.markFinished("COMPLETED");
            assertTrue(WorkflowRunIds.isValid(runId));
        }
        assertNull(WfRunContext.current());
        assertEquals(0, off.observationFailures(), "无观测面时不存在观测失败");
        assertEquals("NONE", off.lastObservationFailure());
    }

    @Test
    @DisplayName("LC-04 状态上报只影响后续行：同一执行内的行状态按时序推进且各归其主")
    void reportedStatusLandsOnSubsequentRows() {
        WfTraceRegistry registry = registry(16);
        WfTraceScopedPorts ports = ports(registry);
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports, null, false, null);
        String runId = WorkflowRunIds.newRunId();
        String trace = TraceIds.newTraceId();
        try (TraceIds.Scope t = TraceIds.bind(trace);
             WfRunContext.Scope r = WfRunContext.bind(runId);
             WfTraceLifecycle.Scope scope = lifecycle.open(runId, ADMIN)) {
            FlowTraceRecorder recorder = registry.find(runId);
            assertNotNull(recorder);
            ports.resolvePrincipal(request(runId));
            scope.reportStatus(WorkflowStatus.IN_PROGRESS);
            ports.resolvePrincipal(request(runId));
            scope.reportStatus(WorkflowStatus.AWAITING_APPROVAL);
            ports.scopeOf(ADMIN);
            scope.reportStatus(null);   // null 上报必须被忽略而不是把状态打回空
            ports.retrieveEvidence(new WorkflowPorts.EvidenceQuery("E-42", "SAFETY", "q", 5), ADMIN);

            assertEquals(4, recorder.rows().size(), "行数应与端口调用次数一致");
            assertEquals(List.of(WorkflowStatus.CREATED, WorkflowStatus.IN_PROGRESS,
                            WorkflowStatus.AWAITING_APPROVAL, WorkflowStatus.AWAITING_APPROVAL),
                    recorder.rows().stream().map(FlowTraceRecord::status).toList(),
                    "状态位应是「记录时刻快照」：第一行早于任何上报");
            assertEquals(WorkflowStatus.AWAITING_APPROVAL, recorder.status());
            assertTrue(recorder.rows().stream().allMatch(row -> runId.equals(row.instanceRef())
                    && trace.equals(row.traceId())));
            assertEquals(List.of(TracedStep.PRINCIPAL, TracedStep.PRINCIPAL, TracedStep.SCOPE,
                    TracedStep.EVIDENCE), recorder.rows().stream().map(FlowTraceRecord::step).toList());
            assertEquals(List.of(1, 2, 3, 4),
                    recorder.rows().stream().map(FlowTraceRecord::sequence).toList());
        }
    }

    @Test
    @DisplayName("LC-05 链态到审计原因码的映射唯一且封闭，九值全覆盖且产出合形")
    void statusToReasonMappingIsClosed() {
        assertEquals("COMPLETED", WfTraceLifecycle.reasonOf(WorkflowStatus.ANSWERED));
        assertEquals("COMPLETED", WfTraceLifecycle.reasonOf(WorkflowStatus.APPROVED));
        assertEquals("NEEDS_HUMAN", WfTraceLifecycle.reasonOf(WorkflowStatus.AWAITING_APPROVAL));
        assertEquals("APPROVER_REJECTED", WfTraceLifecycle.reasonOf(WorkflowStatus.REJECTED_BY_APPROVER));
        assertEquals("ACCESS_DENIED", WfTraceLifecycle.reasonOf(WorkflowStatus.ACCESS_DENIED));
        assertEquals("INPUT_REJECTED", WfTraceLifecycle.reasonOf(WorkflowStatus.ABORTED_INPUT));
        assertEquals("BACKEND_FAIL", WfTraceLifecycle.reasonOf(WorkflowStatus.ABORTED_BACKEND));
        assertEquals("IN_PROGRESS", WfTraceLifecycle.reasonOf(WorkflowStatus.IN_PROGRESS));
        assertEquals("NOT_STARTED", WfTraceLifecycle.reasonOf(WorkflowStatus.CREATED));
        assertEquals("NO_RUN", WfTraceLifecycle.reasonOf(null));
        // 九值必须枚举完：WorkflowStatus 新增值时上面那组断言不会自动覆盖，故这里补一条计数尺。
        assertEquals(9, WorkflowStatus.values().length, "链态枚举变了，映射必须重新定义");
        assertTrue(WfTraceLifecycle.deniedStatus(WorkflowStatus.ACCESS_DENIED));
        assertTrue(WfTraceLifecycle.deniedStatus(WorkflowStatus.ABORTED_INPUT));
        assertTrue(WfTraceLifecycle.deniedStatus(WorkflowStatus.ABORTED_INPUT));
        // ABORTED_BACKEND 刻意不进 DENY（那是可用性问题，不是授权决定）；
        // REJECTED_BY_APPROVER 是<b>人</b>的裁决，同样不进 DENY——否则「平台拒绝率」里
        // 会掺进业务通过率，安全侧看这条线就没有意义。两者的证据价值全在 reasonCode 上。
        assertFalse(WfTraceLifecycle.deniedStatus(WorkflowStatus.ABORTED_BACKEND));
        assertFalse(WfTraceLifecycle.deniedStatus(WorkflowStatus.REJECTED_BY_APPROVER));
        assertFalse(WfTraceLifecycle.deniedStatus(WorkflowStatus.APPROVED));
        assertFalse(WfTraceLifecycle.deniedStatus(WorkflowStatus.ANSWERED));
        assertFalse(WfTraceLifecycle.deniedStatus(WorkflowStatus.AWAITING_APPROVAL));
        assertFalse(WfTraceLifecycle.deniedStatus(null));
        for (WorkflowStatus status : WorkflowStatus.values()) {
            // 每个映射值都必须是封闭原因码形状，否则导出件里会出现不可解析的字面。
            assertTrue(FlowTraceRecord.CODE_SHAPE.matcher(WfTraceLifecycle.reasonOf(status)).matches(),
                    "映射产出不符合原因码形状：" + status);
        }
    }

    @Test
    @DisplayName("LC-06 摘要字段与链实际推进逐位对齐（节点数、重试次数、终态位、明细行数）")
    void summaryMirrorsRunAndNodes() {
        WfTraceRegistry registry = registry(16);
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), null, false, null);
        String runId = WorkflowRunIds.newRunId();
        WorkflowRun run = new WorkflowRun("D74W-lc-summary", "req-lc", WorkflowNode.AUTHZ);
        run.record(WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, "PRINCIPAL_TRUSTED");
        run.record(WorkflowNode.CLASSIFY, NodeOutcome.ACCEPTED, "category=SAFETY");
        run.record(WorkflowNode.CLASSIFY, NodeOutcome.DEGRADED, "category=UNKNOWN");
        run.record(WorkflowNode.EVIDENCE, NodeOutcome.EMPTY, "hits=0");
        run.transition(WorkflowStatus.IN_PROGRESS);
        run.record(WorkflowNode.RESOLVE, NodeOutcome.REJECTED_BY_POLICY, "SCOPE_DENIED");

        WorkflowRunSummary summary;
        try (WfTraceLifecycle.Scope scope = lifecycle.open(runId, ADMIN)) {
            summary = scope.publish(run);
            scope.markFinished(WfTraceLifecycle.reasonOf(run.status()));
        }
        assertNotNull(summary);
        assertEquals(runId, summary.workflowRunId());
        assertEquals(run.status(), summary.currentStatus());
        assertEquals(run.status(), summary.statusSnapshot());
        assertEquals(run.instanceId(), summary.engineInstance(), "摘要必须能回指引擎实例（幂等锚）");
        assertFalse(summary.terminal(), "IN_PROGRESS 不是终态");
        assertEquals(4, summary.nodeCount(), "四个不同节点");
        assertEquals(2, summary.maxAttempts(), "分类节点重试两次");
        assertEquals(2, summary.attemptsOf(WorkflowNode.CLASSIFY.name()));
        assertEquals(1, summary.attemptsOf(WorkflowNode.RESOLVE.name()));
        assertEquals(0, summary.attemptsOf("NOT_A_NODE"));
        assertEquals(summary.nodeCount(), summary.nodeTableRows().size(), "明细行数应等于节点数");
        assertEquals(WorkflowRunSummary.EXPORT_COLUMNS, summary.tableRow().split("\\|", -1).length);
        assertEquals(17, FlowTraceRecord.EXPORT_COLUMNS, "轨迹列数仍是冻结契约，摘要另立一面");
        // 错误位只在终态出现：非终态链不得凭空造错误码。
        assertTrue(FlowTraceRecord.CODE_SHAPE.matcher(summary.errorCode()).matches()
                || WorkflowRunSummary.NONE.equals(summary.errorCode()),
                "错误位不合封闭形状：" + summary.errorCode());
        // 节点明细的列数与节点表头一致。
        assertEquals(summary.nodeHeader().split("\\|", -1).length,
                summary.nodeTableRows().get(0).split("\\|", -1).length);
    }

    @Test
    @DisplayName("LC-07 终态链摘要 terminal，且拒绝类链态以 DENY 收口")
    void terminalRunAndDenyDecision() {
        WfTraceRegistry registry = registry(16);
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, fixedClock());
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), ledger, false, null);
        String runId = WorkflowRunIds.newRunId();
        WorkflowRun run = new WorkflowRun("D74W-lc-denied", "req-denied", WorkflowNode.AUTHZ);
        run.record(WorkflowNode.AUTHZ, NodeOutcome.REJECTED_BY_POLICY, "SCOPE_NOT_DERIVED");
        run.transition(WorkflowStatus.ACCESS_DENIED);
        try (WfTraceLifecycle.Scope scope = lifecycle.open(runId, ADMIN)) {
            WorkflowRunSummary summary = scope.publish(run);
            assertTrue(summary.terminal());
            assertEquals(WorkflowStatus.ACCESS_DENIED, summary.currentStatus());
            scope.markDenied(WfTraceLifecycle.reasonOf(run.status()));
        }
        List<SecurityAuditEntry> entries = ledger.byRun(runId);
        assertEquals(2, entries.size());
        assertEquals(SecurityAuditEntry.Decision.DENY, entries.get(1).decision(),
                "链以平台拒绝收口时审计必须是 DENY，否则拒绝率永远为 0");
        assertEquals("ACCESS_DENIED", entries.get(1).reasonCode());
        assertEquals(SecurityAuditEntry.Decision.ALLOW, entries.get(0).decision(),
                "起链本身不是拒绝，两向不能混");
        assertEquals(1, ledger.denyCount());
        assertEquals(1, ledger.entries().stream().filter(SecurityAuditEntry::isDeny).count());
    }

    @Test
    @DisplayName("LC-08 未认证主体：审计留 UNKNOWN 位而不是留空或猜身份")
    void anonymousSubjectStillAudited() {
        WfTraceRegistry registry = registry(16);
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, fixedClock());
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), ledger, false, null);
        String runId;
        try (WfTraceLifecycle.Scope scope = lifecycle.open(null, null)) {
            runId = scope.workflowRunId();
        }
        List<SecurityAuditEntry> entries = ledger.byRun(runId);
        assertEquals(2, entries.size());
        assertEquals(SecurityAuditEntry.UNKNOWN, entries.get(0).actorId());
        assertEquals(SecurityAuditEntry.UNKNOWN, entries.get(0).tenantId());
        assertFalse(entries.get(0).jsonLine().contains("u-lc-0001"));
        // 资源位不是原值：runId 本身合法可留，但设备号一类走摘要。
        assertEquals(runId, entries.get(0).resourceId(), "执行标识是审计的引用锚，不得摘要化");
        assertNotRaw(entries.get(0).jsonLine());
    }

    /** 断言导出行里没有中文原文（症状类字段绝不该出现在审计面）。 */
    private static void assertNotRaw(String line) {
        assertFalse(line.contains("设备冒烟"), "审计行出现了业务原文：" + line);
    }

    @Test
    @DisplayName("LC-09 审计路径抛错时只计数并留原因，轨迹仍完整封存")
    void auditFailureIsCountedNotThrown() {
        WfTraceRegistry registry = registry(16);
        Clock exploding = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                throw new IllegalStateException("时钟不可用（故障注入）");
            }
        };
        SecurityAuditLedger ledger = new SecurityAuditLedger(8, exploding);
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), ledger, false, null);
        String runId;
        try (WfTraceLifecycle.Scope scope = lifecycle.open(null, ADMIN)) {
            runId = scope.workflowRunId();
            assertTrue(scope.observed(), "审计坏了不能连轨迹一起没有");
        }
        assertTrue(lifecycle.observationFailures() >= 2,
                "开合两次审计失败必须各计一次，实际 " + lifecycle.observationFailures());
        assertTrue(String.valueOf(lifecycle.lastObservationFailure()).contains("时钟不可用"),
                "末次原因必须可定位，实际 " + lifecycle.lastObservationFailure());
        assertEquals(0, ledger.size(), "时钟失败时不应写入半条记录");
        assertNotNull(registry.find(runId));
        assertTrue(registry.find(runId).isSealed(), "审计失败不得影响封存");
    }

    @Test
    @DisplayName("LC-10 导出目录不可写时业务不抛，登记处留下可定位的失败原因")
    void exportFailureIsObservedNotThrown(@TempDir Path tmp) throws IOException {
        // 用一个已存在的普通文件当目录：写盘必失败，且失败原因是确定的。
        Path blocker = tmp.resolve("not-a-dir");
        Files.writeString(blocker, "x");
        WfTraceRegistry registry = registry(16);
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), null, true, blocker);
        String runId;
        try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId());
             WfRunContext.Scope r = WfRunContext.bind(WorkflowRunIds.newRunId());
             WfTraceLifecycle.Scope scope = lifecycle.open(null, ADMIN)) {
            runId = scope.workflowRunId();
            ports(registry).resolvePrincipal(request(runId));
        }
        assertTrue(registry.find(runId).isSealed(), "落盘失败不得让轨迹停在未封存态");
        assertEquals(1, registry.find(runId).size(), "业务链照常留痕");
        assertTrue(registry.exportFailures() >= 1, "写盘失败必须计数");
        assertFalse("NONE".equals(registry.lastExportFailure()), "末次失败原因必须可查");
    }

    @Test
    @DisplayName("LC-11 重复关闭无副作用（业务在 catch 与 finally 两处关闭的形状）")
    void doubleCloseIsIdempotent() {
        WfTraceRegistry registry = registry(16);
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), null, false, null);
        WfTraceLifecycle.Scope scope = lifecycle.open(null, ADMIN);
        String runId = scope.workflowRunId();
        assertFalse(scope.isClosed());
        scope.close();
        assertTrue(scope.isClosed());
        scope.close();
        scope.close();
        assertEquals(1, registry.finished(), "重复关闭把完成数放大，begin/finish 闭合关系就不再成立");
        assertEquals(0, registry.exportFailures());
        assertNull(WfRunContext.current());
        // 关闭后重新打开同一执行：命中在册已封存实例，不复用旧采集器写行。
        try (WfTraceLifecycle.Scope again = lifecycle.open(runId, ADMIN)) {
            assertTrue(again.observed());
        }
        assertEquals(2, registry.beginCount());
    }

    @Test
    @DisplayName("LC-12 真引擎跑一遍（缺席端口）：链在鉴权节点终止且状态、摘要、审计三者同源")
    void realChainThroughLifecycle() {
        WfTraceRegistry registry = registry(16);
        WfTraceScopedPorts ports = ports(registry);
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, fixedClock());
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports, ledger, false, null);
        DeviceIssueWorkflow workflow = new DeviceIssueWorkflow(ports, 3_600L, 5);
        String runId = WorkflowRunIds.newRunId();
        WorkflowRunSummary summary;
        try (TraceIds.Scope t = TraceIds.bind(TraceIds.newTraceId());
             WfRunContext.Scope r = WfRunContext.bind(runId);
             WfTraceLifecycle.Scope scope = lifecycle.open(runId, ADMIN)) {
            WorkflowRun run = workflow.start(request(runId), null);
            summary = scope.publish(run);
            scope.markFinished(WfTraceLifecycle.reasonOf(run.status()));
        }
        FlowTraceRecorder recorder = registry.find(runId);
        assertNotNull(recorder);
        // 端口为缺席形态：身份解析即 BACKEND_FAIL，链在鉴权节点终止。
        assertEquals(List.of(TracedStep.PRINCIPAL), recorder.rows().stream().map(FlowTraceRecord::step).toList());
        assertEquals(WorkflowStatus.ABORTED_BACKEND, summary.currentStatus());
        assertTrue(summary.terminal());
        // 节点数＝6 而不是 1：引擎 haltAfter 会给每个未达节点补一条 NOT_REACHED 留痕（任务单 P0-04
        // 要的「每个流程实例能看出走到哪」正是这一位）。真正该锁的是「只有一个节点真被判过」。
        assertEquals(6, summary.nodeCount(), "六个节点全部留痕（一个真判、五个未达）");
        assertEquals(1, summary.nodeRows().stream()
                .filter(row -> !NodeOutcome.NOT_REACHED.name().equals(row.outcome())).count());
        assertEquals(NodeOutcome.BACKEND_UNAVAILABLE.name(), summary.nodeRows().get(0).outcome());
        assertTrue(summary.nodeRows().stream().skip(1)
                .allMatch(row -> NodeOutcome.NOT_REACHED.name().equals(row.outcome())));
        assertEquals(runId, summary.workflowRunId());
        assertEquals(summary.currentStatus(), recorder.status(), "摘要与采集器在册链态必须同源");
        assertEquals("BACKEND_FAIL", ledger.byRun(runId).get(1).reasonCode());
        assertEquals(SecurityAuditEntry.Decision.ALLOW, ledger.byRun(runId).get(1).decision(),
                "后端故障不是授权拒绝：进 DENY 会把可用性事故算成安全事件");
    }

    /**
     * LC-13（P0-03 的换发位）。
     *
     * <p>把外部 TraceId 误当执行标识传进门面：门面在<b>入界处</b>就换发，
     * 因此登记处的 {@code replacedRunIds} 保持 0——分层正确时这两层不会同时报警。
     * 登记处自己的换发计数由 {@code WfTraceAssemblyGuardTest} AS-08 单独钉住
     * （那条用例绕过门面直调 {@code begin}）。两处分列，事故现场才分得清是谁拦的。</p>
     */
    @Test
    @DisplayName("LC-13 外部 TraceId 误传为执行标识：门面入界即换发，主键不落外部值")
    void illegalRunIdIsReplacedAtBoundary() {
        WfTraceRegistry registry = registry(16);
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, fixedClock());
        WfTraceLifecycle lifecycle = new WfTraceLifecycle(registry, ports(registry), ledger, false, null);
        String trace = TraceIds.newTraceId();
        String runId;
        try (TraceIds.Scope t = TraceIds.bind(trace)) {
            try (WfTraceLifecycle.Scope scope = lifecycle.open(trace, ADMIN)) {
                runId = scope.workflowRunId();
                assertFalse(trace.equals(runId), "外部 TraceId 不得成为本地主键");
                assertTrue(WorkflowRunIds.isValid(runId));
            }
        }
        assertEquals(0, registry.replacedRunIds(), "门面已拦下非法值，登记处不应重复换发");
        assertEquals(List.of(runId), registry.runIdsOfTrace(trace), "按 TraceId 必须反查到这次执行");
        // 审计两条都挂在新主键上，且仍带着原 TraceId——换发不能把关联链剪断。
        List<SecurityAuditEntry> entries = ledger.byRun(runId);
        assertEquals(2, entries.size());
        assertEquals(trace, entries.get(0).traceId());
        assertEquals(runId, entries.get(0).resourceId());
        // 反查不到以 TraceId 为键的审计（那个键根本不存在）。
        assertEquals(List.of(), ledger.byRun(trace));
    }

    @Test
    @DisplayName("LC-14 摘要的明细位不合形时丢弃原值并留标记（导出件不得携带业务原文）")
    void oversizedOrRawDetailIsDiscarded() {
        String runId = WorkflowRunIds.newRunId();
        WorkflowRun run = new WorkflowRun("D74W-lc-detail", "req-detail", WorkflowNode.AUTHZ);
        run.record(WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, "中文原文，含逗号与空格");
        run.record(WorkflowNode.EVIDENCE, NodeOutcome.BACKEND_UNAVAILABLE, "x".repeat(200));
        run.transition(WorkflowStatus.ABORTED_BACKEND);
        WorkflowRunSummary summary = WorkflowRunSummary.of(run,
                new FlowTraceRecorder(TraceIds.newTraceId(), runId, WfTraceBudget.defaults()));
        List<String> details = summary.nodeRows().stream()
                .map(WorkflowRunSummary.NodeView::detail).toList();
        assertTrue(details.contains(WorkflowRunSummary.DISCARDED),
                "不合形明细必须整位丢弃并留标记，实际 " + details);
        assertTrue(summary.nodeRows().stream()
                .noneMatch(row -> "x".repeat(200).equals(row.detail())), "超宽明细原值被带出");
        assertFalse(summary.jsonLine().contains("中文原文"), "摘要 JSON 泄漏了业务原文");
        assertTrue(summary.nodeTableRows().stream().noneMatch(row -> row.contains("中文原文")));
        assertEquals(2, summary.nodeCount());
        assertFalse(WorkflowRunSummary.DETAIL_SHAPE.matcher("含中文").matches());
        assertTrue(WorkflowRunSummary.DETAIL_SHAPE.matcher("category=SAFETY,faultCode=E42").matches());
    }
}
