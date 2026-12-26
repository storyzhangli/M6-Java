package com.zl.d73.wftrace.assembly;

import com.zl.d73.access.AccessPolicyService;
import com.zl.d73.access.AuthContext;
import com.zl.d73.access.AuthRole;
import com.zl.d73.access.PermissionScope;
import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.common.ResultCode;
import com.zl.d73.rag.model.RetrievalStatus;
import com.zl.d73.rag.retrieval.RagRetrievalQuery;
import com.zl.d73.rag.retrieval.RagRetrievalResult;
import com.zl.d73.rag.retrieval.RagRetrievalService;
import com.zl.d73.tool.draft.TicketDraftRecord;
import com.zl.d73.tool.draft.TicketDraftService;
import com.zl.d73.tool.draft.TicketDraftStatus;
import com.zl.d73.wfentry.WorkflowEntryConfiguration;
import com.zl.d73.wftrace.FlowTraceRecord;
import com.zl.d73.wftrace.FlowTraceRecorder;
import com.zl.d73.wftrace.TraceIds;
import com.zl.d73.wftrace.TracedStep;
import com.zl.d73.wftrace.lifecycle.WfRunContext;
import com.zl.d73.workflow.AgentProposal;
import com.zl.d73.workflow.DeviceIssueWorkflow;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowRequest;
import com.zl.d73.workflow.WorkflowRun;
import com.zl.d73.workflow.WorkflowStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;


import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 接线后的真链端到端（用例编号 AS-E）。
 *
 * <p><b>这一件是 R2 的实质验收项</b>。R1 的 49 项证明的是「给定一个采集器，观测面记录得对」；
 * 本件证明的是另一件事：<b>容器里真实装配出来的端口，跑一条真实的设备故障流程，
 * 能自动产出可关联、可审计、可导出的轨迹</b>。两者不能互相替代——前者全绿而后者不存在，
 * 就说明这套观测面只是测试用的玩具。</p>
 *
 * <p><b>协作者用 Mockito 桩件而非真库</b>：本件要验的是「接线通不通」，不是「库里的草稿对不对」
 * （后者由 D69～D72 的真库面用例负责）。桩件按既有契约的合法取值构造，
 * 因此端口本体（{@code ServiceBackedWorkflowPorts}）的映射逻辑是真实执行的——
 * 只有最外层的取数被替换。</p>
 *
 * <p><b>哨兵串约定</b>：本用例的身份、症状、草稿键全部带 {@code D73R2SENTINEL} 前缀，
 * 断言导出件里<b>不出现</b>这些原值。用可判定的哨兵而不是「看起来像脱敏」，
 * 是为了让「原始标识泄漏」变成一个会失败的条件，而不是一句注释。</p>
 */
@DisplayName("观测层接线真链端到端")
class WfTraceWiredFlowTest {

    private static final String SENTINEL = "D73R2SENTINEL";
    private static final String USER_ID = SENTINEL + "-user-0001";
    private static final String TENANT_ID = SENTINEL + "-tenant";
    private static final String DEVICE_MODEL = SENTINEL + "-model-X9";
    private static final String SYMPTOM = SENTINEL + "-症状原文：设备冒烟并伴随焦味";
    private static final String DRAFT_ID = SENTINEL + "-draft-0001";
    private static final String REQUEST_KEY = SENTINEL + "-req-0001";

    private AnnotationConfigApplicationContext ctx;
    private WfTraceRegistry registry;
    private WfTraceScopedPorts ports;
    private AuthContext admin;

    @BeforeEach
    void setUp() {
        admin = new AuthContext(USER_ID, TENANT_ID, SENTINEL + "-dept", Set.of("SN-D73-0001"), AuthRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, admin);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        AccessPolicyService accessPolicy = Mockito.mock(AccessPolicyService.class);
        Mockito.when(accessPolicy.requireCurrent()).thenReturn(admin);
        Mockito.when(accessPolicy.currentScope()).thenReturn(PermissionScope.of(admin, "*"));

        RagRetrievalService retrieval = Mockito.mock(RagRetrievalService.class);
        Mockito.when(retrieval.retrieve(Mockito.any(RagRetrievalQuery.class), Mockito.any()))
                .thenReturn(new RagRetrievalResult(RetrievalStatus.SUCCESS, List.of(), null));

        TicketDraftService draftService = Mockito.mock(TicketDraftService.class);
        Mockito.when(draftService.createOrHit(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.anyLong()))
                .thenReturn(new TicketDraftRecord(DRAFT_ID, SENTINEL + "-key", USER_ID, "E-42", 1L,
                        DEVICE_MODEL, SYMPTOM, "SAFETY", TicketDraftStatus.PENDING_APPROVAL,
                        Instant.ofEpochSecond(1_760_000_000L), false, "DERIVED"));

        TicketApprovalService approvalService = Mockito.mock(TicketApprovalService.class);
        Mockito.when(approvalService.decide(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new TicketApprovalService.ApprovalOutcome(true, ResultCode.SUCCESS,
                        new TicketApprovalService.ApprovalReceipt(SENTINEL + "-audit", DRAFT_ID, "APPROVE",
                                "PENDING_APPROVAL", "APPROVED", "SUCCESS", null, USER_ID, "ADMIN",
                                Instant.ofEpochSecond(1_760_000_100L))));

        Map<String, Object> pairs = new HashMap<>();
        pairs.put(WfTraceAssemblySupport.ENABLED_KEY, "true");
        pairs.put(WfTraceAssemblySupport.CAPACITY_KEY, "8");
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("d73-wftrace-e2e", pairs));
        context.getBeanFactory().registerSingleton("accessPolicyService", accessPolicy);
        context.getBeanFactory().registerSingleton("ragRetrievalService", retrieval);
        context.getBeanFactory().registerSingleton("ticketDraftService", draftService);
        context.getBeanFactory().registerSingleton("ticketApprovalService", approvalService);
        // R3：先装业务入口层（生产端口本体在这里注册），再装观测层（只负责包壳）。
        // 两件同装才是任务单 P0-01 说的「真实容器路径」，缺任一件本用例都会以启动失败收口。
        context.register(WorkflowEntryConfiguration.class, WfTraceAssemblyConfiguration.class);
        context.refresh();
        this.ctx = context;
        this.registry = context.getBean(WfTraceRegistry.class);
        this.ports = (WfTraceScopedPorts) context.getBean(WorkflowPorts.class);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        if (ctx != null) {
            ctx.close();
        }
    }

    /**
     * 一次请求＝一个 TraceId ＋ 一个 WorkflowRunId（P0-03 的两条轴）。
     *
     * <p>R2 这里传的是「实例名」并被当作登记主键；R3 主键换成执行标识，
     * {@code FlowTraceRecord.instanceRef()} 列承载该标识，业务工单号仍由引擎自己给。</p>
     */
    private FlowTraceRecorder runHighRiskChain(String traceId, String runId) {
        return runHighRiskChain(traceId, runId, REQUEST_KEY);
    }

    private FlowTraceRecorder runHighRiskChain(String traceId, String runId, String requestKey) {
        try (TraceIds.Scope tscope = TraceIds.bind(traceId);
             WfRunContext.Scope rscope = WfRunContext.bind(runId)) {
            WfTraceRegistry.BeginResult begun = registry.begin(runId);
            assertEquals(runId, begun.workflowRunId(), "合法执行标识不应被换发");
            DeviceIssueWorkflow workflow = new DeviceIssueWorkflow(ports, 3_600L, 5);
            WorkflowRun run = workflow.start(new WorkflowRequest(requestKey, "SN-D73-0001", DEVICE_MODEL,
                    "E-42", SYMPTOM, requestKey, 1_760_000_000L),
                    new AgentProposal("SAFETY", "E-42 安全联锁告警怎么处理", null));
            assertEquals(WorkflowStatus.AWAITING_APPROVAL, run.status(),
                    "安全类且无命中证据应转人工，链本身必须走到待审批");
            workflow.submitApproval(run.instanceId(), DRAFT_ID,
                    TicketApprovalService.ApprovalAction.APPROVE, admin, 1_760_000_100L);
            registry.finish(begun.workflowRunId(), false, null);
            ports.release(begun.workflowRunId());
            return begun.recorder();
        }
    }

    @Test
    @DisplayName("AS-E01 容器端口跑真链，五个端口调用自动全部入表")
    void fivePortCallsAllTraced() throws Exception {
        FlowTraceRecorder recorder = runHighRiskChain("DEMO-D73-R3-T1", "WR-DEMO-D73-R3-inst-1");
        List<FlowTraceRecord> rows = recorder.rows();
        assertEquals(5, rows.size(), "轨迹应覆盖五个端口调用，实际 " + stepsOf(rows));
        assertEquals(List.of(TracedStep.PRINCIPAL, TracedStep.SCOPE, TracedStep.EVIDENCE,
                        TracedStep.DRAFT, TracedStep.APPROVAL),
                rows.stream().map(FlowTraceRecord::step).toList());
        assertEquals(List.of(1, 2, 3, 4, 5),
                rows.stream().map(FlowTraceRecord::sequence).toList());
        // 五行的主体位全是「结论名」而不是 userId：这同时证明装饰器按关联号复用，
        // 身份结论被后续四步继承（每调用新建装饰器会让这里全为空）。
        assertEquals(List.of("RESOLVED", "RESOLVED", "RESOLVED", "RESOLVED", "RESOLVED"),
                rows.stream().map(FlowTraceRecord::principalKind).toList());
    }

    @Test
    @DisplayName("AS-E02 同一次请求的各行共享关联号与实例位，且容器只保活一件")
    void correlationStaysConsistent() throws Exception {
        FlowTraceRecorder recorder = runHighRiskChain("DEMO-D73-R3-T2", "WR-DEMO-D73-R3-inst-2");
        List<FlowTraceRecord> rows = recorder.rows();
        assertTrue(rows.stream().allMatch(r -> "DEMO-D73-R3-T2".equals(r.traceId())),
                "关联号分裂即跨请求关联失效");
        assertTrue(rows.stream().allMatch(r -> "WR-DEMO-D73-R3-inst-2".equals(r.instanceRef())),
                "实例位必须与业务实例同轴，否则轨迹找不到工单");
        assertTrue(rows.stream().allMatch(r -> r.elapsedMicros() >= 0L), "耗时非负");
        assertTrue(recorder.totalElapsedMicros() >= 0L);
        assertEquals(1, registry.size(), "一次请求只应留一件在册实例");
        assertTrue(recorder.isSealed(), "finish 后必须封存");
        assertEquals(2, recorder.writeStepCount(), "写侧只有建草稿与人工裁决两步");
        assertFalse(recorder.rows().isEmpty());
    }

    @Test
    @DisplayName("AS-E03 导出件不出现任何哨兵原值（身份、症状、草稿键一律不入表）")
    void exportCarriesNoRawIdentifiers() throws Exception {
        Path dir = Path.of("target/d73-wftrace-e2e-sentinel");
        FlowTraceRecorder recorder = runHighRiskChain("DEMO-D73-R3-T3", "WR-DEMO-D73-R3-inst-3");
        recorder.exportInto(dir);
        StringBuilder all = new StringBuilder();
        for (Path p : List.of(Path.of("d73-flow-trace.md"), Path.of("d73-flow-trace.jsonl"),
                Path.of("d73-flow-summary.txt"))) {
            assertTrue(Files.exists(dir.resolve(p)), "导出缺件：" + p);
            all.append(Files.readString(dir.resolve(p), StandardCharsets.UTF_8));
        }
        for (String raw : List.of(SENTINEL, USER_ID, TENANT_ID, DEVICE_MODEL, SYMPTOM, DRAFT_ID, REQUEST_KEY)) {
            assertFalse(all.toString().contains(raw), "哨兵原值泄漏进导出件：" + raw);
        }
        // 但结论位必须在：脱敏不等于把审计信息一起抹掉。
        assertTrue(all.toString().contains("DEMO-D73-R3-T3"), "关联号应保留");
        assertTrue(all.toString().contains("APPROVAL"), "步骤名应保留");
        assertTrue(all.toString().contains("WRITE"), "数据访问类型应保留");
        assertEquals(5, recorder.rows().stream().filter(FlowTraceRecord::redacted).count(),
                "五步全部声明原文已丢弃（身份、可见域、引用清单、草稿键、审计标识）");
    }

    @Test
    @DisplayName("AS-E04 两次请求各行其轨，互不污染")
    void concurrentRequestsStaySeparated() throws Exception {
        FlowTraceRecorder first = runHighRiskChain("DEMO-D73-R3-T4A", "WR-DEMO-D73-R3-inst-4A");
        FlowTraceRecorder second = runHighRiskChain("DEMO-D73-R3-T4B", "WR-DEMO-D73-R3-inst-4B",
                REQUEST_KEY + "-B");
        assertNotEquals(first.traceId(), second.traceId());
        assertEquals(5, first.size());
        assertEquals(5, second.size());
        assertTrue(first.rows().stream().noneMatch(r -> r.traceId().equals(second.traceId())),
                "两次请求的行串到了一起");
        // 装饰器缓存随 release 释放：两条轨迹各自只剩一份，不随请求数无限增长。
        assertTrue(ports.boundCount() <= registry.capacity(),
                "缓存槽位不受容量约束，长期运行必成内存泄漏");
        assertEquals(2, registry.size());
        assertEquals(0, ports.bypassed());
    }

    @Test
    @DisplayName("AS-E05 封存之后再跑链：只丢不改，且不抛给业务")
    void sealedRecorderRefusesFurtherRowsWithoutBreakingFlow() throws Exception {
        FlowTraceRecorder recorder = runHighRiskChain("DEMO-D73-R3-T5", "WR-DEMO-D73-R3-inst-5");
        int before = recorder.size();
        // 复用同一执行标识再走一遍：begin 命中在册已封存实例，端口仍可用，但新增行被丢弃并计数。
        try (TraceIds.Scope scope = TraceIds.bind("DEMO-D73-R3-T5");
             WfRunContext.Scope run = WfRunContext.bind("WR-DEMO-D73-R3-inst-5")) {
            WfTraceRegistry.BeginResult again = registry.begin("WR-DEMO-D73-R3-inst-5");
            assertTrue(again.reused(), "同执行标识二次进入必须命中在册实例并标为复用");
            assertSame(recorder, again.recorder(), "复用命中却换发了新采集器，丢弃计数会挂在别的实例上");
            DeviceIssueWorkflow workflow = new DeviceIssueWorkflow(ports, 3_600L, 5);
            assertDoesNotThrow(() -> workflow.start(new WorkflowRequest(REQUEST_KEY + "-5R", "SN-D73-0001",
                    DEVICE_MODEL, "E-42", SYMPTOM, REQUEST_KEY + "-5R", 1_760_000_300L),
                    new AgentProposal("SAFETY", null, null)));
            registry.finish("WR-DEMO-D73-R3-inst-5", false, null);
        }
        assertEquals(before, recorder.size(), "封存后不得再入行");
        assertTrue(recorder.droppedAfterSeal() >= 1, "丢弃必须被计数，不能静默");
    }

    /**
     * AS-E08（R3 新增，对应 P0-03 的验收面）。
     *
     * <p><b>这条与 E04 的区别</b>：E04 换的是 TraceId——只要主键是 TraceId，天然就分得开；
     * 本条<b>固定 TraceId、只换执行标识</b>，直接压 R2 的真实缺陷：同一次请求里重放或另起一轮
     * （审批回写、恢复续跑、用户连点）在 R2 会共用一个采集器，两轮的 seq 与结论混在一张表里，
     * 事后无法分辨哪一行属于哪一轮。</p>
     */
    @Test
    @DisplayName("AS-E08 同一 TraceId 下两次执行各留一条轨迹，行不互串且可按标识分查")
    void sameTraceTwoRunsStaySeparated() {
        String trace = "DEMO-D73-R3-T8";
        FlowTraceRecorder first = runHighRiskChain(trace, "WR-DEMO-D73-R3-inst-8A");
        FlowTraceRecorder second = runHighRiskChain(trace, "WR-DEMO-D73-R3-inst-8B", REQUEST_KEY + "-8B");
        assertNotSame(first, second, "同一 TraceId 必须对应两个独立采集器");
        assertEquals(5, first.size());
        assertEquals(5, second.size());
        assertEquals(List.of("WR-DEMO-D73-R3-inst-8A", "WR-DEMO-D73-R3-inst-8A"),
                List.of(first.rows().get(0).instanceRef(), first.rows().get(4).instanceRef()));
        assertTrue(second.rows().stream().allMatch(r -> "WR-DEMO-D73-R3-inst-8B".equals(r.instanceRef())),
                "第二轮的行带上了第一轮的执行标识");
        assertTrue(first.rows().stream().allMatch(r -> trace.equals(r.traceId())),
                "两轮共享同一个关联号——这正是跨请求关联要的东西");
        // 两轮各自 seq 都从 1 起，不出现 1..10 的连续编号（那意味着共用采集器）。
        assertEquals(List.of(1, 2, 3, 4, 5), second.rows().stream().map(FlowTraceRecord::sequence).toList());
        // 反查面：按 TraceId 能拿到两条执行，按标识能各取各的。
        assertEquals(List.of("WR-DEMO-D73-R3-inst-8A", "WR-DEMO-D73-R3-inst-8B"),
                registry.runIdsOfTrace(trace));
        assertSame(first, registry.find("WR-DEMO-D73-R3-inst-8A"));
        assertSame(second, registry.find("WR-DEMO-D73-R3-inst-8B"));
        assertEquals(2, registry.size());
        assertEquals(0, ports.bypassed(), "绑定齐全时不得出现绕行计数");
    }

    @Test
    @DisplayName("AS-E06 汇总导出可跨实例使用，表头与列数逐位对齐")
    void aggregateExportIsParseable() throws Exception {
        runHighRiskChain("DEMO-D73-R3-T6A", "WR-DEMO-D73-R3-inst-6A");
        runHighRiskChain("DEMO-D73-R3-T6B", "WR-DEMO-D73-R3-inst-6B", REQUEST_KEY + "-6B");
        String table = registry.aggregateTable();
        String[] lines = table.split("\n");
        assertEquals(FlowTraceRecord.header(), lines[0], "表头必须与既有列定义同源");
        assertEquals(FlowTraceRecord.EXPORT_COLUMNS, lines[0].split("\\|", -1).length);
        assertEquals(11, lines.length, "两条轨迹共 10 行＋表头，实际 " + lines.length + " 行");
        assertTrue(rowsAllShape(table));
        assertTrue(registry.aggregateJsonl().contains("\"traceId\""));
        assertEquals(2, registry.traceIds().size());
        Path dir = Path.of("target/d73-wftrace-e2e-aggregate");
        registry.exportAggregate(dir);
        assertTrue(Files.exists(dir.resolve("d73-flow-aggregate.md")));
        assertTrue(Files.exists(dir.resolve("d73-flow-aggregate.jsonl")));
        assertEquals(0, registry.exportFailures(), "落盘失败必须可观测，此处应为零");
        assertEquals(2, registry.summaries().size());
        assertEquals("NONE", registry.lastExportFailure());
    }

    @Test
    @DisplayName("AS-E07 状态轴口径核实：不经生命周期门面直调登记处时，状态位停在记录时刻快照")
    void statusAxisStaysAtRecordTime() throws Exception {
        FlowTraceRecorder recorder = runHighRiskChain("DEMO-D73-R3-T7", "WR-DEMO-D73-R3-inst-7");
        // 引擎在 start 内部把链推进到 AWAITING_APPROVAL，但它不调用 recorder.status()：
        // 观测面的状态位是「记录时刻的快照」，不是「链的终态」。本代不改 workflow 包（G-01 钉死件数、
        // G-10 禁引擎读时钟），因此推进状态的责任落在 WfTraceLifecycle（R3 新增，见 LC-* 用例）。
        // 本件刻意绕开门面直调登记处，用来证明「门面缺席时状态轴不误报」——
        // 若这里也变成 AWAITING_APPROVAL，说明有人在引擎里偷偷加了上报，那会破坏 G-01 与门面的单点性。
        assertEquals(WorkflowStatus.CREATED, recorder.status(), "采集器在册链态应停在最后一次上报值");
        assertTrue(recorder.rows().stream()
                .allMatch(r -> r.status() == WorkflowStatus.CREATED),
                "五行状态位应一致，出现混值说明有人在链路中途改了状态却没登记");
        // 结论位仍完整：状态轴弱不等于其它轴失真。
        assertEquals("ALLOWED", recorder.rows().get(4).outcomeCode());
        assertEquals(0, recorder.attentionCount(), "全通过链不应触发告警");
    }
    private static List<TracedStep> stepsOf(List<FlowTraceRecord> rows) {
        return rows.stream().map(FlowTraceRecord::step).toList();
    }

    /** 每行列数与表头一致（导出件是要被脚本读的，列错位比缺行更难发现）。 */
    private static boolean rowsAllShape(String table) {
        String[] lines = table.split("\n");
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].split("\\|", -1).length != FlowTraceRecord.EXPORT_COLUMNS) {
                return false;
            }
        }
        return true;
    }
}
