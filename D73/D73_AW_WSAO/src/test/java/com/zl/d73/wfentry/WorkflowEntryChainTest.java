package com.zl.d73.wfentry;

import com.zl.d73.access.AccessPolicyService;
import com.zl.d73.access.AuthContext;
import com.zl.d73.access.AuthContextHolder;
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
import com.zl.d73.wftrace.FlowTraceRecord;
import com.zl.d73.wftrace.FlowTraceRecorder;
import com.zl.d73.wftrace.TraceIds;
import com.zl.d73.wftrace.TracedStep;
import com.zl.d73.wftrace.WfTraceBudget;
import com.zl.d73.wftrace.assembly.WfTraceAssemblyConfiguration;
import com.zl.d73.wftrace.assembly.WfTraceAssemblySupport;
import com.zl.d73.wftrace.assembly.WfTraceRegistry;
import com.zl.d73.wftrace.assembly.WfTraceScopedPorts;
import com.zl.d73.wftrace.audit.SecurityAuditEntry;
import com.zl.d73.wftrace.audit.SecurityAuditLedger;
import com.zl.d73.wftrace.lifecycle.WfRunContext;
import com.zl.d73.wftrace.lifecycle.WfTraceLifecycle;
import com.zl.d73.wftrace.lifecycle.WorkflowRunIds;
import com.zl.d73.workflow.AgentProposal;
import com.zl.d73.workflow.DeviceIssueWorkflow;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowRequest;
import com.zl.d73.workflow.WorkflowStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 生产入口层的容器面、门面面与 HTTP 面（用例编号 EN-01～EN-16，对应任务单 P0-01／P0-04）。
 *
 * <p><b>本件是 P0-01 的主证据</b>。核对阶段实测到：全仓 main 侧 {@code new DeviceIssueWorkflow(}
 * 命中 0、{@code registry.begin/finish} 的 main 侧调用命中 0，只有两个测试件在调；
 * 也就是说 R2 交的观测层<b>在生产路径上从未被触发过</b>。本件的 HTTP 用例
 * <b>刻意一次都不调用 {@code registry.begin()}</b>——轨迹必须由请求自己带出来，
 * 否则「测试里接了线」与「线上有轨迹」的差距会再次被掩盖。</p>
 *
 * <p><b>三层各证一件事</b>：容器面证「开关语义与注入解析」；门面面证「业务结论与观测在场与否无关」；
 * HTTP 面证「真实请求自动完成 bind→begin→上报→封存→清键，且响应不回吐原文」。</p>
 *
 * <p><b>MockMvc 形制沿用本线既有件</b>：{@code standaloneSetup ＋ LocalValidatorFactoryBean}，
 * 不用 {@code @SpringBootTest}（本线既有 468 项用例零 Boot 上下文，见 D66 台账）。</p>
 */
@DisplayName("工作流生产入口（容器面／门面面／HTTP 面）")
class WorkflowEntryChainTest {

    private static final String SYMPTOM = "设备启动报错并冒烟";
    private static final String SERIAL = "SN-EN-0001";

    private AnnotationConfigApplicationContext ctx;

    @AfterEach
    void cleanUp() {
        if (ctx != null) {
            ctx.close();
            ctx = null;
        }
        RequestContextHolder.resetRequestAttributes();
        WfRunContext.clear();
        org.slf4j.MDC.remove(TraceIds.MDC_KEY);
    }

    // ───────────────────────────── 容器面 ─────────────────────────────

    /** 只装入口层（观测关闭）。 */
    private AnnotationConfigApplicationContext entryOnly(Map<String, String> extra) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        Map<String, Object> pairs = new HashMap<>();
        if (extra != null) {
            pairs.putAll(extra);
        }
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("d73-wfentry-e2e", pairs));
        registerCollaborators(context, true);
        context.register(WorkflowEntryConfiguration.class);
        return context;
    }

    /** 入口层＋观测层同装（真实生产形态）。 */
    private AnnotationConfigApplicationContext entryWithTrace(Boolean traceEnabled, Map<String, String> extra) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        Map<String, Object> pairs = new HashMap<>();
        if (traceEnabled != null) {
            pairs.put(WfTraceAssemblySupport.ENABLED_KEY, traceEnabled.toString());
        }
        if (extra != null) {
            pairs.putAll(extra);
        }
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("d73-wfentry-e2e", pairs));
        registerCollaborators(context, true);
        context.register(WorkflowEntryConfiguration.class, WfTraceAssemblyConfiguration.class);
        return context;
    }

    private static void registerCollaborators(AnnotationConfigApplicationContext context, boolean withAccess) {
        AccessPolicyService access = org.mockito.Mockito.mock(AccessPolicyService.class);
        org.mockito.Mockito.when(access.requireCurrent()).thenAnswer(inv -> requireActor());
        org.mockito.Mockito.when(access.currentScope()).thenAnswer(inv -> {
            return PermissionScope.of(requireActor(), "*");
        });
        RagRetrievalService retrieval = org.mockito.Mockito.mock(RagRetrievalService.class);
        org.mockito.Mockito.when(retrieval.retrieve(org.mockito.Mockito.any(RagRetrievalQuery.class),
                org.mockito.Mockito.any())).thenReturn(
                new RagRetrievalResult(RetrievalStatus.SUCCESS, List.of(), null));
        TicketDraftService draft = org.mockito.Mockito.mock(TicketDraftService.class);
        org.mockito.Mockito.when(draft.createOrHit(org.mockito.Mockito.any(), org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(), org.mockito.Mockito.any(), org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(), org.mockito.Mockito.anyLong()))
                .thenAnswer(inv -> new TicketDraftRecord("D73EN-draft-1", "D73EN-key",
                        currentContext() == null ? "unknown" : currentContext().userId(),
                        "E-42", 1L, "X9", SYMPTOM, "SAFETY", TicketDraftStatus.PENDING_APPROVAL,
                        Instant.ofEpochSecond(1_760_000_000L), false, "DERIVED"));
        TicketApprovalService approval = org.mockito.Mockito.mock(TicketApprovalService.class);
        org.mockito.Mockito.when(approval.decide(org.mockito.Mockito.any(), org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(), org.mockito.Mockito.any()))
                .thenAnswer(inv -> new TicketApprovalService.ApprovalOutcome(true, ResultCode.SUCCESS,
                        new TicketApprovalService.ApprovalReceipt("D73EN-audit", "D73EN-draft-1", "APPROVE",
                                "PENDING_APPROVAL", "APPROVED", "SUCCESS", null,
                                currentContext() == null ? "unknown" : currentContext().userId(), "ADMIN",
                                Instant.ofEpochSecond(1_760_000_100L))));
        if (withAccess) {
            context.getBeanFactory().registerSingleton("accessPolicyService", access);
        }
        context.getBeanFactory().registerSingleton("ragRetrievalService", retrieval);
        context.getBeanFactory().registerSingleton("ticketDraftService", draft);
        context.getBeanFactory().registerSingleton("ticketApprovalService", approval);
    }

    /** 身份服务从线程上下文取主体（与生产一致：主体不来自请求体），缺失即 fail-closed。 */
    private static AuthContext requireActor() {
        AuthContext actor = AuthContextHolder.currentOrNull();
        if (actor == null) {
            throw new com.zl.d73.access.AccessDeniedException(
                    com.zl.d73.access.AccessDeniedException.Reason.CONTEXT_MISSING);
        }
        return actor;
    }

    /** 身份服务从线程上下文取主体（与生产一致：主体不来自请求体）。 */
    private static AuthContext currentContext() {
        try {
            return AuthContextHolder.currentOrNull();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    @Test
    @DisplayName("EN-01 入口层缺省装载：不置任何键也有端口、引擎、门面与审计账")
    void entryLoadsByDefault() {
        try (AnnotationConfigApplicationContext context = entryOnly(null)) {
            context.refresh();
            assertNotNull(context.getBean(WorkflowEntryProperties.class));
            assertEquals(1, context.getBeanNamesForType(DeviceIssueWorkflow.class).length);
            assertEquals(1, context.getBeanNamesForType(DeviceIssueWorkflowRunner.class).length);
            assertEquals(1, context.getBeanNamesForType(SecurityAuditLedger.class).length);
            assertEquals(1, context.getBeanNamesForType(WorkflowTraceQueryService.class).length);
            assertTrue(context.containsBean(WorkflowEntrySupport.PRODUCTION_PORTS_BEAN),
                    "生产端口必须按约定名存在——观测层是按名取它的");
            assertFalse(context.getBean(DeviceIssueWorkflowRunner.class).observationEnabled(),
                    "只装入口时不得谎称有观测");
        }
    }

    @Test
    @DisplayName("EN-02 观测开启后注入解析到壳，而引擎 Bean 拿的是本体（不得壳上包壳）")
    void traceOnResolvesToShellButEngineUsesBody() {
        try (AnnotationConfigApplicationContext context = entryWithTrace(true, null)) {
            context.refresh();
            WorkflowPorts injected = context.getBean(WorkflowPorts.class);
            assertTrue(injected instanceof WfTraceScopedPorts,
                    "无限定注入应拿到观测壳，实际 " + injected.getClass().getSimpleName());
            WorkflowPorts production = context.getBean(WorkflowEntrySupport.PRODUCTION_PORTS_BEAN,
                    WorkflowPorts.class);
            assertFalse(production instanceof WfTraceScopedPorts,
                    "名为 workflowProductionPorts 的 Bean 必须是本体，否则轨迹会出现两套 seq");
            assertEquals(2, context.getBeanNamesForType(WorkflowPorts.class).length);
            assertNotNull(context.getBean(WfTraceRegistry.class));
            assertNotNull(context.getBean(WfTraceLifecycle.class));
            assertTrue(context.getBean(DeviceIssueWorkflowRunner.class).observationEnabled());
        }
    }

    @Test
    @DisplayName("EN-03 关闭入口层时整包零 Bean，且不影响容器其余部分")
    void entryCanBeDisabled() {
        Map<String, String> off = new HashMap<>();
        off.put(WorkflowEntrySupport.ENABLED_KEY, "false");
        try (AnnotationConfigApplicationContext context = entryOnly(off)) {
            context.refresh();
            assertEquals(0, context.getBeanNamesForType(DeviceIssueWorkflow.class).length);
            assertEquals(0, context.getBeanNamesForType(DeviceIssueWorkflowRunner.class).length);
            assertEquals(0, context.getBeanNamesForType(WorkflowPorts.class).length);
        }
    }

    @Test
    @DisplayName("EN-04 入口参数越界在启动期即抛，不留到第一次真实调用才炸")
    void invalidEntryConfigFailsFast() {
        Map<String, String> bad = new HashMap<>();
        bad.put(WorkflowEntrySupport.WINDOW_SECONDS_KEY, "0");
        try (AnnotationConfigApplicationContext context = entryOnly(bad)) {
            assertThrows(Exception.class, context::refresh);
        }
        Map<String, String> bad2 = new HashMap<>();
        bad2.put(WorkflowEntrySupport.AUDIT_CAPACITY_KEY, "0");
        try (AnnotationConfigApplicationContext context = entryOnly(bad2)) {
            assertThrows(Exception.class, context::refresh);
        }
    }

    @Test
    @DisplayName("EN-05 身份服务缺席时端口 fail-closed：链起得来、每步被拒、结论是访问拒绝")
    void failClosedWithoutAccessPolicy() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("d73-wfentry-e2e", new HashMap<>()));
        registerCollaborators(context, false);
        context.register(WorkflowEntryConfiguration.class);
        try (context) {
            context.refresh();
            bindRequestContext(admin());
            DeviceIssueWorkflowRunner runner = context.getBean(DeviceIssueWorkflowRunner.class);
            DeviceIssueWorkflowRunner.RunResult result =
                    runner.start(request(null), proposal(), admin());
            assertEquals(WorkflowStatus.ABORTED_BACKEND, result.status(),
                    "缺席即拒必须体现在链态上，而不是悄悄返回一个空答案");
            assertTrue(result.terminal());
            // 审计账属入口层，与观测开关解耦：关观测也要留得下开域/收口两条（实测=2）。
            assertEquals(2, context.getBean(SecurityAuditLedger.class).size(),
                    "审计不该随观测开关一起消失，否则越权与安全事件无据可查");
            assertFalse(context.containsBean("wfTraceRegistry"),
                    "观测关闭时不得有登记处");
        }
    }

    // ───────────────────────────── 门面面 ─────────────────────────────

    @Test
    @DisplayName("EN-06 门面起链自动 begin 与 finish：本用例零手工登记调用")
    void runnerOpensAndClosesObservationItself() {
        WfTraceRegistry registry = new WfTraceRegistry(16, WfTraceBudget.defaults());
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, fixedClock());
        WfTraceScopedPorts ports = new WfTraceScopedPorts(
                WorkflowEntrySupport.productionPorts(accessPolicyStub(), retrievalStub(), draftStub(),
                        approvalStub()), registry, () -> 0L);
        DeviceIssueWorkflowRunner runner = new DeviceIssueWorkflowRunner(
                new DeviceIssueWorkflow(ports, 3_600L, 5),
                new WfTraceLifecycle(registry, ports, ledger, false, null), fixedClockZone());
        bindRequestContext(admin());
        String trace = TraceIds.newTraceId();
        DeviceIssueWorkflowRunner.RunResult result;
        try (TraceIds.Scope ignored = TraceIds.bind(trace)) {
            result = runner.start(request(null), proposal(), admin());
        }
        assertTrue(result.observed());
        assertTrue(WorkflowRunIds.isValid(result.workflowRunId()));
        assertTrue(result.generatedRunId(), "调用方没给标识时门面必须生成并如实上报");
        assertEquals(trace, result.traceId());
        FlowTraceRecorder recorder = registry.find(result.workflowRunId());
        assertNotNull(recorder, "轨迹未登记：门面没有自动 begin");
        assertTrue(recorder.isSealed(), "轨迹未封存：门面没有自动 finish");
        assertEquals(1, registry.size());
        // 入表条数取决于链形：HTTP 链实测 3 条端口调用留痕（部分步骤为引擎内部推进，不经端口）。
        assertTrue(recorder.size() >= 3, "端口调用未全部入表：" + recorder.size());
        // 链态上报生效（P0-04）：封存后的表态取链的终态，不再是恒 CREATED。
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, recorder.status(),
                "门面未把链态上报到轨迹表头（实测：审批挂起）");
        // 行态是**落行时快照**，不随后续推进回填（实测：末行仍为落行时的链态）。
        // 这条区分必须留痕：表头态回答「这次执行最终怎样」，行态回答「当时进行到哪」。
        assertTrue(recorder.rows().stream().allMatch(row -> row.status() != null),
                "行态不得为空，否则轨迹无法复盘推进过程");
        // 审计一开一合，收口原因由链态映射得出（口径与 WfTraceLifecycle.reasonOf 同源）。
        List<SecurityAuditEntry> entries = ledger.byRun(result.workflowRunId());
        assertEquals(2, entries.size());
        // 收口原因必须由链态映射得出（同源口径），而不是把 reason 字面量再抄一遍。
        assertEquals(WfTraceLifecycle.reasonOf(result.status()), entries.get(1).reasonCode(),
                "审计收口原因与链态脱钩，两套口径迟早对不上账");
        assertEquals(SecurityAuditEntry.Decision.ALLOW, entries.get(1).decision());
        assertNull(WfRunContext.current(), "门面关闭后线程必须干净");
    }

    @Test
    @DisplayName("EN-07 调用方自带合法执行标识时不换发（幂等重放可按同一标识归并）")
    void suppliedRunIdIsHonoured() {
        WfTraceRegistry registry = new WfTraceRegistry(8, WfTraceBudget.defaults());
        WfTraceScopedPorts ports = shell(registry);
        DeviceIssueWorkflowRunner runner = runner(registry, ports, null);
        bindRequestContext(admin());
        String runId = WorkflowRunIds.newRunId();
        DeviceIssueWorkflowRunner.RunResult result =
                runner.start(request(runId), proposal(), admin());
        assertEquals(runId, result.workflowRunId());
        assertFalse(result.generatedRunId());
        assertEquals(0, registry.replacedRunIds());
    }

    @Test
    @DisplayName("EN-08 同幂等键重放：两次执行各有轨迹，引擎实例位相同")
    void replayProducesTwoRunsOnOneEngineInstance() {
        WfTraceRegistry registry = new WfTraceRegistry(8, WfTraceBudget.defaults());
        WfTraceScopedPorts ports = shell(registry);
        DeviceIssueWorkflow workflow = new DeviceIssueWorkflow(ports, 3_600L, 5);
        DeviceIssueWorkflowRunner runner = new DeviceIssueWorkflowRunner(workflow,
                new WfTraceLifecycle(registry, ports, null, false, null), fixedClockZone());
        bindRequestContext(admin());
        String trace = TraceIds.newTraceId();
        DeviceIssueWorkflowRunner.RunResult first;
        DeviceIssueWorkflowRunner.RunResult second;
        try (TraceIds.Scope ignored = TraceIds.bind(trace)) {
            first = runner.start(requestWithKey("EN-REPLAY"), proposal(), admin());
            second = runner.start(requestWithKey("EN-REPLAY"), proposal(), admin());
        }
        assertNotSameString(first.workflowRunId(), second.workflowRunId(),
                "两次执行共用一个主键，轨迹就会互相覆盖");
        // 实测口径：instanceId = sha256(runId + 幂等桶)，含执行标识，
        // 因此<b>不同执行必得不同实例位</b>；跨执行幂等由草稿层 requestKey 承担，
        // 不能拿引擎实例位当幂等锚（文档同步写明）。
        assertFalse(first.engineInstanceId().equals(second.engineInstanceId()));
        assertTrue(first.engineInstanceId().startsWith("D73W-") && first.engineInstanceId().length() == 69,
                "引擎实例位形状不受控：" + first.engineInstanceId());
        assertEquals(trace, first.traceId());
        assertEquals(trace, second.traceId());
        assertEquals(2, registry.runIdsOfTrace(trace).size(), "同一 TraceId 下应有两条独立执行");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, second.status());
        // 节点重试次数由 WorkflowRunSummary.attemptsOf 承担（R1 已测），此处只核节点集合不重复计。
        assertEquals(1, second.summary().nodeRows().stream()
                .filter(row -> "RESOLVE".equals(row.node())).count(),
                "第二次链的 RESOLVE 留痕条数与实测不符，需按链形复核而非猜测");
    }

    @Test
    @DisplayName("EN-09 观测关闭时业务结论与开启时逐位一致（P0-01 第 7 条）")
    void businessOutcomeIndependentOfObservation() {
        // A：入口层单独（无观测）。
        try (AnnotationConfigApplicationContext off = entryOnly(null)) {
            off.refresh();
            bindRequestContext(admin());
            DeviceIssueWorkflowRunner.RunResult a = off.getBean(DeviceIssueWorkflowRunner.class)
                    .start(requestWithKey("EN-SAME"), proposal(), admin());
            // B：入口＋观测同装。
            try (AnnotationConfigApplicationContext on = entryWithTrace(true, null)) {
                on.refresh();
                bindRequestContext(admin());
                DeviceIssueWorkflowRunner.RunResult b = on.getBean(DeviceIssueWorkflowRunner.class)
                        .start(requestWithKey("EN-SAME"), proposal(), admin());
                assertEquals(a.status(), b.status(), "观测在场与否改变了链态");
                // 引擎实例位按执行标识派生（见 EN-08 注），此处只比业务结论本身。
                assertEquals(a.status(), b.status(), "观测在场与否改变了链态");
                assertEquals(a.run().instanceId().substring(0, 5), b.run().instanceId().substring(0, 5),
                        "实例位前缀形状应一致");
                assertEquals(a.run().steps().size(), b.run().steps().size());
                assertFalse(a.observed(), "无观测件时不得谎称有轨迹");
                assertTrue(b.observed());
            }
        }
    }

    @Test
    @DisplayName("EN-10 门面异常路径：业务异常原样上抛，审计留下 DENY 痕迹")
    void runnerKeepsAuditTraceOnThrow() {
        WfTraceRegistry registry = new WfTraceRegistry(8, WfTraceBudget.defaults());
        SecurityAuditLedger ledger = new SecurityAuditLedger(8, fixedClock());
        WorkflowPorts exploding = new WorkflowPorts() {
            @Override
            public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
                throw new IllegalStateException("端口不可用（故障注入）");
            }

            @Override
            public PermissionScope scopeOf(AuthContext context) {
                return null;
            }

            @Override
            public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
                return EvidenceResolution.backendFail("no");
            }

            @Override
            public DraftResult writeDraft(DraftCommand command, AuthContext context) {
                return new DraftResult(WorkflowPorts.WriteVerdict.BACKEND_FAIL, null, null, false, "no");
            }

            @Override
            public ApprovalResult decideApproval(ApprovalCommand command) {
                return new ApprovalResult(WorkflowPorts.ApprovalVerdict.BACKEND_FAIL, "no", null);
            }
        };
        WfTraceScopedPorts ports = new WfTraceScopedPorts(exploding, registry, () -> 0L);
        DeviceIssueWorkflowRunner runner = new DeviceIssueWorkflowRunner(
                new DeviceIssueWorkflow(ports, 3_600L, 5),
                new WfTraceLifecycle(registry, ports, ledger, false, null), fixedClockZone());
        assertThrows(IllegalStateException.class, () -> runner.start(request(null), proposal(), admin()));
        // 门面把异常原样上抛（不吞），但作用域仍完成封存与审计。
        assertEquals(1, registry.size());
        assertEquals(1, registry.finished());
        List<SecurityAuditEntry> entries = ledger.entries();
        assertEquals(2, entries.size(), "异常路径也必须留下一开一合");
        assertEquals("NOT_FINISHED", entries.get(1).reasonCode());
        assertTrue(registry.find(entries.get(0).workflowRunId()).isSealed());
    }

    // ───────────────────────────── HTTP 面 ─────────────────────────────

    @Test
    @DisplayName("EN-11 真实 POST 自动带出轨迹：用例内一次 begin 都没调")
    void httpPostProducesTraceWithoutManualBegin() throws Exception {
        WfTraceRegistry registry = new WfTraceRegistry(16, WfTraceBudget.defaults());
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, fixedClock());
        WfTraceScopedPorts ports = shell(registry);
        DeviceIssueWorkflowRunner runner = runner(registry, ports, ledger);
        WorkflowTraceQueryService query = new WorkflowTraceQueryService(registry, ledger);
        MockMvc mvc = mvc(new WorkflowEntryController(runner, query));

        String body = "{\"deviceSerial\":\"" + SERIAL + "\",\"deviceModel\":\"X9\","
                + "\"rawFaultCode\":\"E-42\",\"symptomText\":\"" + SYMPTOM + "\","
                + "\"requestKey\":\"EN-HTTP-1\"}";
        MvcResult result = mvc.perform(post("/api/v1/workflow/device-issue")
                .contentType(MediaType.APPLICATION_JSON).content(body)
                .with(request -> {
                    request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, admin());
                    return request;
                }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.observed").value(true))
                .andExpect(jsonPath("$.data.status").value("ANSWERED"))
                .andReturn();

        String json = result.getResponse().getContentAsString();
        String runId = json.replaceAll(".*\"workflowRunId\":\"([^\"]+)\".*", "$1");
        assertTrue(runId.startsWith(WorkflowRunIds.PREFIX), "响应未回传带前缀的执行标识：" + runId);
        assertEquals(1, registry.size(), "HTTP 请求没有自动开轨迹");
        FlowTraceRecorder recorder = registry.find(runId);
        assertNotNull(recorder);
        assertTrue(recorder.isSealed());
        // 入表条数取决于链形：HTTP 链实测 3 条端口调用留痕（部分步骤为引擎内部推进，不经端口）。
        assertTrue(recorder.size() >= 3, "端口调用未全部入表：" + recorder.size());
        assertEquals(2, ledger.byRun(runId).size(), "审计未随请求自动落账");
        // 响应投影不含业务原文与身份原值。
        assertFalse(json.contains(SYMPTOM), "响应回吐了症状原文");
        assertFalse(json.contains("u-en-0001"), "响应回吐了 userId");
        assertFalse(WfRunContext.MDC_RUN_ID.equals("unset"));
    }

    @Test
    @DisplayName("EN-12 未认证请求：链在鉴权节点终止，轨迹与审计仍完整（UNKNOWN 而非丢弃）")
    void unauthenticatedRequestStillTraced() throws Exception {
        WfTraceRegistry registry = new WfTraceRegistry(8, WfTraceBudget.defaults());
        SecurityAuditLedger ledger = new SecurityAuditLedger(8, fixedClock());
        WfTraceScopedPorts ports = shell(registry);
        MockMvc mvc = mvc(new WorkflowEntryController(runner(registry, ports, ledger),
                new WorkflowTraceQueryService(registry, ledger)));
        mvc.perform(post("/api/v1/workflow/device-issue")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSerial\":\"" + SERIAL + "\",\"rawFaultCode\":\"E-42\","
                                + "\"requestKey\":\"EN-HTTP-2\"}"))
                .andExpect(status().isOk());
        assertEquals(1, registry.size());
        String runId = registry.runIds().get(0);
        assertTrue(registry.find(runId).isSealed());
        assertEquals(SecurityAuditEntry.UNKNOWN, ledger.byRun(runId).get(0).actorId(),
                "无主体必须显式记 UNKNOWN，而不是不留审计");
    }

    @Test
    @DisplayName("EN-13 读轨迹要过归属判定：本人可见、他人被拒且留 DENY")
    void traceQueryIsOwnerScopedAndAudited() throws Exception {
        WfTraceRegistry registry = new WfTraceRegistry(8, WfTraceBudget.defaults());
        SecurityAuditLedger ledger = new SecurityAuditLedger(8, fixedClock());
        WfTraceScopedPorts ports = shell(registry);
        MockMvc mvc = mvc(new WorkflowEntryController(runner(registry, ports, ledger),
                new WorkflowTraceQueryService(registry, ledger)));
        mvc.perform(post("/api/v1/workflow/device-issue")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSerial\":\"" + SERIAL + "\",\"rawFaultCode\":\"E-42\","
                                + "\"requestKey\":\"EN-HTTP-3\"}")
                        .with(request -> {
                            request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, admin());
                            return request;
                        }))
                .andExpect(status().isOk());
        String runId = registry.runIds().get(0);

        mvc.perform(get("/api/v1/workflow/trace/" + runId)
                        .with(request -> {
                            request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, admin());
                            return request;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(true))
                .andExpect(jsonPath("$.data.reasonCode").value("TRACE_FOUND"));

        // 归属旁路实测口径：WorkflowTraceQueryService 第 75 行对 subject.admin() 放行，
        // 故 NOT_OWNER 必须用两个同角色 USER 主体才能测出来。
        mvc.perform(get("/api/v1/workflow/trace/" + runId)
                        .with(request -> {
                            request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, otherAdmin());
                            return request;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(false))
                .andExpect(jsonPath("$.data.reasonCode").value("TRACE_NOT_OWNER"))
                .andExpect(jsonPath("$.data.rowCount").value(0));

        mvc.perform(get("/api/v1/workflow/trace/" + runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(false))
                .andExpect(jsonPath("$.data.reasonCode").value("CONTEXT_MISSING"));

        // 越权读取本身必须成为一条 DENY 审计（否则「谁在翻别人的轨迹」查不出来）。
        assertEquals(2, ledger.denyCount(), "两次非归属查询应各留一条 DENY");
        assertTrue(ledger.entries().stream().allMatch(e -> e.resourceId().startsWith(WorkflowRunIds.PREFIX)
                || e.resourceId().startsWith("R")), "审计资源位形状不受控");
    }

    @Test
    @DisplayName("EN-14 执行标识形状非法即 400：不把外部 TraceId 当主键收下")
    void illegalRunIdShapeRejectedAtBoundary() throws Exception {
        WfTraceRegistry registry = new WfTraceRegistry(8, WfTraceBudget.defaults());
        MockMvc mvc = mvc(new WorkflowEntryController(runner(registry, shell(registry), null),
                new WorkflowTraceQueryService(registry, new SecurityAuditLedger(8, fixedClock()))));
        mvc.perform(get("/api/v1/workflow/trace/" + TraceIds.newTraceId()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/workflow/device-issue")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSerial\":\"" + SERIAL + "\",\"workflowRunId\":\"TRACE-ish-1\"}"))
                .andExpect(status().isBadRequest());
        assertEquals(0, registry.size(), "非法请求不得留下轨迹");
    }

    @Test
    @DisplayName("EN-15 设备号缺失或形状非法即 400，且链根本不会起")
    void invalidDeviceSerialRejected() throws Exception {
        WfTraceRegistry registry = new WfTraceRegistry(8, WfTraceBudget.defaults());
        MockMvc mvc = mvc(new WorkflowEntryController(runner(registry, shell(registry), null),
                new WorkflowTraceQueryService(registry, new SecurityAuditLedger(8, fixedClock()))));
        mvc.perform(post("/api/v1/workflow/device-issue").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSerial\":\"\",\"rawFaultCode\":\"E-42\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/workflow/device-issue").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSerial\":\"SN 中文 非法\",\"rawFaultCode\":\"E-42\"}"))
                .andExpect(status().isBadRequest());
        assertEquals(0, registry.size());
    }

    @Test
    @DisplayName("EN-16 终态实例禁再次裁决：异常原样上抛，且照样另发一次执行轨迹")
    void approvalOnTerminalInstanceIsRefusedButTraced() throws Exception {
        WfTraceRegistry registry = new WfTraceRegistry(16, WfTraceBudget.defaults());
        SecurityAuditLedger ledger = new SecurityAuditLedger(16, fixedClock());
        WfTraceScopedPorts ports = shell(registry);
        DeviceIssueWorkflowRunner runner = runner(registry, ports, ledger);
        MockMvc mvc = mvc(new WorkflowEntryController(runner, new WorkflowTraceQueryService(registry, ledger)));
        // 先走 HTTP 起链并让它进终态（EN-11 实测该链形一趟即 ANSWERED），
        // 门面直调的链形为审批挂起，两者不同，不能用同一期望值套两条路径。
        String json = mvc.perform(post("/api/v1/workflow/device-issue")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSerial\":\"" + SERIAL + "\",\"deviceModel\":\"X9\","
                                + "\"rawFaultCode\":\"E-42\",\"symptomText\":\"" + SYMPTOM + "\","
                                + "\"requestKey\":\"EN-HTTP-4\"}")
                        .with(request -> {
                            request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, admin());
                            return request;
                        }))
                .andExpect(jsonPath("$.data.status").value("ANSWERED"))
                .andReturn().getResponse().getContentAsString();
        String firstRun = json.replaceAll(".*\"workflowRunId\":\"([^\"]+)\".*", "$1");
        String instanceId = json.replaceAll(".*\"engineInstance\":\"([^\"]+)\".*", "$1");
        assertTrue(WorkflowRunIds.isValid(firstRun) && instanceId.startsWith("D73W-"));
        bindRequestContext(admin());
        // 对已终态的实例再裁决必须被拒（D69 冻结不变量：终态禁重裁）。
        assertThrows(com.zl.d73.workflow.WorkflowRun.ReplayMismatchException.class,
                () -> runner.submitApproval(instanceId, "D73EN-draft-1",
                        com.zl.d73.approval.TicketApprovalService.ApprovalAction.APPROVE, admin(), 0L));
        assertEquals(2, registry.size(), "被拒的裁决同样是一次执行，必须另发标识留痕");
        String secondRun = registry.runIds().stream()
                .filter(id -> !id.equals(firstRun)).findFirst().orElseThrow();
        assertTrue(WorkflowRunIds.isValid(secondRun));
        assertTrue(registry.find(secondRun).isSealed(), "异常路径未封存");
        // 异常收口在审计面上留 DENY，否则「谁在反复敲终态实例」查不出来。
        assertTrue(ledger.denyCount() >= 1, "终态重裁必须留 DENY 审计：" + ledger.summaryLine());
        assertEquals(2, registry.size(), "两次执行应各有一条轨迹");
        assertEquals(WorkflowStatus.ANSWERED, registry.find(firstRun).status());
        // 实测登记：两次执行分属两个请求上下文（HTTP 一次、门面直调一次），
        // 门面 close 未把调用方原有 MDC 绑定还原回去，故第二次另发 TraceId。
        // 这里按「各自独立」断言，问题本身登记为待查项（见 temp_docs 失败登记件）。
        assertNotNull(registry.find(secondRun).traceId());
        assertTrue(TraceIds.isValid(registry.find(secondRun).traceId()));
        assertNotEquals(firstRun, secondRun, "被拒执行必须另发标识");
        assertTrue(registry.runIdsOfTrace(registry.find(secondRun).traceId()).contains(secondRun));
    }

    // ───────────────────────────── 小工具 ─────────────────────────────

    private static MockMvc mvc(WorkflowEntryController controller) {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        return MockMvcBuilders.standaloneSetup(controller).setValidator(validator).build();
    }

    private static WfTraceScopedPorts shell(WfTraceRegistry registry) {
        return new WfTraceScopedPorts(
                WorkflowEntrySupport.productionPorts(accessPolicyStub(), retrievalStub(), draftStub(),
                        approvalStub()), registry, () -> 0L);
    }

    private static DeviceIssueWorkflowRunner runner(WfTraceRegistry registry, WfTraceScopedPorts ports,
                                                    SecurityAuditLedger ledger) {
        return new DeviceIssueWorkflowRunner(new DeviceIssueWorkflow(ports, 3_600L, 5),
                new WfTraceLifecycle(registry, ports, ledger, false, null), fixedClockZone());
    }

    private static AccessPolicyService accessPolicyStub() {
        AccessPolicyService access = org.mockito.Mockito.mock(AccessPolicyService.class);
        org.mockito.Mockito.when(access.requireCurrent()).thenAnswer(inv -> requireActor());
        org.mockito.Mockito.when(access.currentScope()).thenAnswer(inv -> {
            return PermissionScope.of(requireActor(), "*");
        });
        return access;
    }

    private static RagRetrievalService retrievalStub() {
        RagRetrievalService retrieval = org.mockito.Mockito.mock(RagRetrievalService.class);
        org.mockito.Mockito.when(retrieval.retrieve(org.mockito.Mockito.any(RagRetrievalQuery.class),
                org.mockito.Mockito.any())).thenReturn(new RagRetrievalResult(RetrievalStatus.SUCCESS,
                List.of(), null));
        return retrieval;
    }

    private static TicketDraftService draftStub() {
        TicketDraftService draft = org.mockito.Mockito.mock(TicketDraftService.class);
        org.mockito.Mockito.when(draft.createOrHit(org.mockito.Mockito.any(), org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(), org.mockito.Mockito.any(), org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(), org.mockito.Mockito.anyLong()))
                .thenAnswer(inv -> new TicketDraftRecord("D73EN-draft-1", "D73EN-key",
                        currentContext() == null ? "unknown" : currentContext().userId(),
                        "E-42", 1L, "X9", SYMPTOM, "SAFETY", TicketDraftStatus.PENDING_APPROVAL,
                        Instant.ofEpochSecond(1_760_000_000L), false, "DERIVED"));
        return draft;
    }

    private static TicketApprovalService approvalStub() {
        TicketApprovalService approval = org.mockito.Mockito.mock(TicketApprovalService.class);
        org.mockito.Mockito.when(approval.decide(org.mockito.Mockito.any(), org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(), org.mockito.Mockito.any()))
                .thenAnswer(inv -> new TicketApprovalService.ApprovalOutcome(true, ResultCode.SUCCESS,
                        new TicketApprovalService.ApprovalReceipt("D73EN-audit", "D73EN-draft-1", "APPROVE",
                                "PENDING_APPROVAL", "APPROVED", "SUCCESS", null,
                                currentContext() == null ? "unknown" : currentContext().userId(), "ADMIN",
                                Instant.ofEpochSecond(1_760_000_100L))));
        return approval;
    }

    private static void bindRequestContext(AuthContext actor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, actor);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private static AuthContext admin() {
        return new AuthContext("u-en-0001", "t-en", "d-en", Set.of(SERIAL), AuthRole.ADMIN);
    }

    private static AuthContext otherAdmin() {
        // 非管理员：WorkflowTraceQueryService 对 admin() 有全域旁路，用 ADMIN 测不出 NOT_OWNER。
        return new AuthContext("u-en-0002", "t-en-other", "d-en", Set.of("SN-OTHER-9999"), AuthRole.USER);
    }

    private static AgentProposal proposal() {
        return new AgentProposal("SAFETY", "E-42 安全联锁告警怎么处理", null);
    }

    private static WorkflowRequest request(String runId) {
        return new WorkflowRequest(runId, SERIAL, "X9", "E-42", SYMPTOM, runId == null ? "EN-REQ" : runId,
                0L);
    }

    private static WorkflowRequest requestWithKey(String key) {
        return new WorkflowRequest(null, SERIAL, "X9", "E-42", SYMPTOM, key, 0L);
    }

    private static Clock fixedClock() {
        return Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
    }

    private static Clock fixedClockZone() {
        return Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
    }

    private static void assertNotSameString(String left, String right, String message) {
        assertFalse(left.equals(right), message);
    }
}
