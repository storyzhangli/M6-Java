package com.zl.d69.mainchain.route;

import com.zl.d69.device.ClarificationService;
import com.zl.d69.device.model.DeviceInformation;
import com.zl.d69.mainchain.ChainRequest;
import com.zl.d69.mainchain.ChainRun;
import com.zl.d69.mainchain.DeterministicMainChain;
import com.zl.d69.mainchain.route.BranchExecutors;
import com.zl.d69.mainchain.route.RouteCall;
import com.zl.d69.mainchain.route.RouteOutcome;
import com.zl.d69.mainchain.route.RouteTarget;
import com.zl.d69.tool.DeviceStatusTool;
import com.zl.d69.tool.MaintenanceTicketTool;
import com.zl.d69.tool.SparePartTool;
import com.zl.d69.tool.SpareStockTool;
import com.zl.d69.tool.ToolContextKeys;
import com.zl.d69.tool.meta.ToolDescriptor;
import com.zl.d69.tool.meta.ToolRiskMetadata;
import com.zl.d69.workflow.AgentProposal;
import com.zl.d69.workflow.DeviceIssueWorkflow;
import com.zl.d69.workflow.WorkflowNode;
import com.zl.d69.workflow.WorkflowRequest;
import com.zl.d69.workflow.WorkflowRun;
import org.springframework.ai.chat.model.ToolContext;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 分支执行面的生产适配。
 *
 * <p><b>本类刻意零判定逻辑</b>：分支、权限、把握度、澄清全部在上游内核完成，
 * 这里只做三件事——① 把 {@link RouteCall} 组装成各执行体要求的入参形状；
 * ② 把各执行体五花八门的返回形状归一成 {@link RouteExecutionReport}；
 * ③ 如实回读「写没写」。<b>禁止</b>在此新增任何 if 权限、if 置信度的分支，
 * 否则路由判定就会出现第二个规则源（D60 R2 的 P0-2 教训）。</p>
 *
 * <p>工具面装配沿 D45 冻结契约：{@code ToolContext} 只用受控键常量，身份与权限域由服务端透传
 * （H2 唯一身份源），逐工具 deadline 取 {@link ToolRiskMetadata} 的<b>冻结值</b>而非自定秒数，
 * 会话位与当轮消息按 EXT-2 两键下传（T1 的对话投影重建需要）。
 * 模型可控的字段（备件词、故障码）只进工具入参，不进权限判定。</p>
 *
 * <p>工单草稿分支走 {@link DeviceIssueWorkflow}（D64 六节点）而<b>不是</b>直调 T6 工具：
 * 本线唯一写面的写动作必须落在工作流的 {@code RESOLVE} 节点上，
 * 由该节点的幂等键与人工裁决闸口持有；路由层直调 {@code create_ticket_draft}
 * 等于绕过审批面，属结构性越权，因此本类<b>不持有</b> {@code TicketDraftTool}。</p>
 */
public final class ServiceBackedBranchExecutors implements BranchExecutors {

    private final DeterministicMainChain chain;
    private final DeviceStatusTool deviceStatusTool;
    private final MaintenanceTicketTool ticketTool;
    private final SparePartTool sparePartTool;
    private final SpareStockTool spareStockTool;
    private final DeviceIssueWorkflow workflow;
    private final ClarificationService clarification;
    private final LongSupplier ticker;
    private final LongSupplier epochSecondSupplier;

    /** 生产装配面：七件必需，缺任一即装配失败（fail-closed，不容「少接一件也能起」）。 */
    public static ServiceBackedBranchExecutors production(DeterministicMainChain chain,
                                                           DeviceStatusTool deviceStatusTool,
                                                           MaintenanceTicketTool ticketTool,
                                                           SparePartTool sparePartTool,
                                                           SpareStockTool spareStockTool,
                                                           DeviceIssueWorkflow workflow,
                                                           ClarificationService clarification) {
        return new ServiceBackedBranchExecutors(chain, deviceStatusTool, ticketTool, sparePartTool,
                spareStockTool, workflow, clarification, System::nanoTime,
                () -> System.currentTimeMillis() / 1000L);
    }

    /** 全参构造（时钟为注入位，便于时序定标；{@code null} 时钟即抛）。 */
    public ServiceBackedBranchExecutors(DeterministicMainChain chain,
                                        DeviceStatusTool deviceStatusTool,
                                        MaintenanceTicketTool ticketTool,
                                        SparePartTool sparePartTool,
                                        SpareStockTool spareStockTool,
                                        DeviceIssueWorkflow workflow,
                                        ClarificationService clarification,
                                        LongSupplier ticker,
                                        LongSupplier epochSecondSupplier) {
        this.chain = Objects.requireNonNull(chain, "chain");
        this.deviceStatusTool = Objects.requireNonNull(deviceStatusTool, "deviceStatusTool");
        this.ticketTool = Objects.requireNonNull(ticketTool, "ticketTool");
        this.sparePartTool = Objects.requireNonNull(sparePartTool, "sparePartTool");
        this.spareStockTool = Objects.requireNonNull(spareStockTool, "spareStockTool");
        this.workflow = Objects.requireNonNull(workflow, "workflow");
        this.clarification = Objects.requireNonNull(clarification, "clarification");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.epochSecondSupplier = Objects.requireNonNull(epochSecondSupplier, "epochSecondSupplier");
    }

    /**
     * 执行面可用性回读（R2 依裁决 W-6 补齐）。
     *
     * <p>三条事实决定了这里的形状，逐条对应 {@link ToolDescriptor#hasEnabledKey()}：</p>
     * <ol>
     *   <li><b>T3／T4／T5 有禁用位</b>（{@code app.tool.t3|t4|t5.enabled}），故必须逐件回读公开
     *       getter。R1 只有 T3 可读，T4／T5 走的是「默认支持、由执行体内部返 DISABLED」，
     *       那会让路由把「未接线」判成「可放行」，终态从 {@code BLOCKED_UNBOUND} 退化成一次空转的
     *       工具调用——两态语义就此混掉。现补 getter 后此路关闭。</li>
     *   <li><b>T1（设备状态）无禁用位</b>（{@code ENABLED_KEY_NONE}），恒可用不是猜测，是事实；
     *       若将来 T1 加开关，本 case 必须同时改成回读，否则 G-44 尺会红。</li>
     *   <li><b>T6（建单）位不在此读</b>：写面走 {@link DeviceIssueWorkflow}，路由层不直调 T6，
     *       所以 {@code TICKET_DRAFT} 的可用性等于「工作流可启动」，与工作流自身的装配状态同源；
     *       T6 的 {@code app.ticket.draft.enabled} 由工作流 RESOLVE 节点回读，读两处会造出第二个规则源。</li>
     * </ol>
     */
    @Override
    public boolean supports(BusinessBranch branch) {
        if (branch == null) {
            return false;
        }
        return switch (branch) {
            case TICKET_QUERY -> ticketTool.isToolEnabled();
            case SPARE_MANUAL -> sparePartTool.isToolEnabled();
            case SPARE_STOCK -> spareStockTool.isToolEnabled();
            case DEVICE_STATUS, KNOWLEDGE_QA, CLARIFY, OUT_OF_SCOPE_REJECT, TICKET_DRAFT -> true;
        };
    }

    @Override
    public RouteExecutionReport knowledgeQa(RouteCall call) {
        long start = ticker.getAsLong();
        RouteFacts facts = call.facts();
        ChainRun run = chain.run(new ChainRequest(chainIdOf(facts), sessionIdOf(facts),
                facts.question(), facts.deviceModel(), facts.rawFaultCode(), null));
        return executed(call, run.verdict().name(), false,
                "链结论=" + run.verdict().label() + "，阶段序=" + run.stageSequence().size(), start);
    }

    @Override
    public RouteExecutionReport deviceStatus(RouteCall call) {
        long start = ticker.getAsLong();
        RouteFacts facts = call.facts();
        DeviceStatusTool.ExecutionOutcome outcome = deviceStatusTool.query(
                new DeviceStatusTool.DeviceStatusArgs(facts.deviceSerial(), facts.deviceModel()),
                toolContext(call, ToolRiskMetadata.T1_DEVICE_STATUS));
        return executed(call, outcome.outcome().name(), false, summarize(outcome.payloadJson()), start);
    }

    @Override
    public RouteExecutionReport ticketQuery(RouteCall call) {
        long start = ticker.getAsLong();
        RouteFacts facts = call.facts();
        MaintenanceTicketTool.ExecutionOutcome outcome = ticketTool.query(
                new MaintenanceTicketTool.TicketArgs(facts.deviceSerial(), facts.rawFaultCode(), null, null),
                toolContext(call, ToolRiskMetadata.T3_MAINTENANCE_TICKET));
        return executed(call, outcome.outcome().name(), false, summarize(outcome.payloadJson()), start);
    }

    @Override
    public RouteExecutionReport spareManual(RouteCall call) {
        long start = ticker.getAsLong();
        RouteFacts facts = call.facts();
        SparePartTool.SearchOutcome outcome = sparePartTool.search(
                new SparePartTool.SparePartArgs(facts.partKeyword(), facts.deviceModel(), facts.rawFaultCode()),
                toolContext(call, ToolRiskMetadata.T4_SPARE_PART));
        return executed(call, outcome.outcome().name(), false, summarize(outcome.payloadJson()), start);
    }

    @Override
    public RouteExecutionReport spareStock(RouteCall call) {
        long start = ticker.getAsLong();
        RouteFacts facts = call.facts();
        SpareStockTool.StockOutcome outcome = spareStockTool.search(
                new SpareStockTool.SpareStockArgs(facts.partKeyword(), facts.deviceModel()),
                toolContext(call, ToolRiskMetadata.T5_SPARE_STOCK));
        return executed(call, outcome.outcome().name(), false, summarize(outcome.payloadJson()), start);
    }

    @Override
    public RouteExecutionReport ticketDraft(RouteCall call) {
        long start = ticker.getAsLong();
        RouteFacts facts = call.facts();
        String runId = chainIdOf(facts);
        WorkflowRun run = workflow.start(new WorkflowRequest(runId, facts.deviceSerial(),
                        facts.deviceModel(), facts.rawFaultCode(), facts.question(), runId,
                        epochSecondSupplier.getAsLong()),
                AgentProposal.empty());
        // 写副作用只认工作流自己提交的效应位，禁以「启动过实例」冒充「落了草稿」。
        boolean written = run.hasEffectCommitted(WorkflowNode.RESOLVE);
        return executed(call, run.status().name(), written,
                "工作流实例=" + run.instanceId() + "，草稿效应提交=" + written, start);
    }

    @Override
    public RouteExecutionReport clarify(RouteCall call) {
        long start = ticker.getAsLong();
        RouteFacts facts = call.facts();
        DeviceInformation info = new DeviceInformation();
        info.setDeviceModel(facts.deviceModel());
        info.setDeviceSerial(facts.deviceSerial());
        info.setFaultCode(facts.rawFaultCode());
        String question = call.decision().clarifyQuestion();
        if (facts.question() != null) {
            info.addSymptom(facts.question());
        }
        ClarificationService.ClarificationResult result = clarification.evaluate(info);
        String delivered = question != null ? question : result.clarificationQuestion();
        return new RouteExecutionReport(call.decision().branch(), RouteTarget.CLARIFICATION,
                RouteOutcome.CLARIFY_REQUIRED, call.decision().toolName(), "ROUTE_CLARIFY_DELIVERED",
                true, false, delivered, millisSince(start));
    }

    // ───────────────────────────── 装配 helper ─────────────────────────────

    /** 组装 D45 受控 {@code ToolContext}：只用冻结键常量，禁自造字符串键。 */
    private ToolContext toolContext(RouteCall call, ToolRiskMetadata metadata) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, call.auth());
        values.put(ToolContextKeys.TOOL_CTX_PERMISSION_SCOPE, call.scope());
        values.put(ToolContextKeys.TOOL_CTX_TRACE_ID, traceIdOf(call));
        values.put(ToolContextKeys.TOOL_CTX_DEADLINE_MS, metadata.deadlineMs());
        values.put(ToolContextKeys.TOOL_CTX_SESSION_ID, sessionIdOf(call.facts()));
        values.put(ToolContextKeys.TOOL_CTX_CURRENT_MESSAGE, call.facts().question());
        return new ToolContext(values);
    }

    private RouteExecutionReport executed(RouteCall call, String terminalCode, boolean written,
                                          String summary, long start) {
        return RouteExecutionReport.executed(call.decision(), terminalCode, written, summary, millisSince(start));
    }

    private long millisSince(long start) {
        return Math.max(0L, (ticker.getAsLong() - start) / 1_000_000L);
    }

    /** 链标识：由会话与问题稳定派生（禁随机 UUID，否则同输入两次的报告不可比对）。 */
    private static String chainIdOf(RouteFacts facts) {
        return "rt" + stableSuffix(facts);
    }

    private static String sessionIdOf(RouteFacts facts) {
        return facts.sessionId() == null ? "rt-session" : sanitize(facts.sessionId());
    }

    private static String traceIdOf(RouteCall call) {
        return "d69-route-" + call.decision().branch().name() + stableSuffix(call.facts());
    }

    /** 稳定散位列（{@code [A-Za-z0-9_-]} 字符域，满足 {@code ChainRequest} 的标识形状校验）。 */
    private static String stableSuffix(RouteFacts facts) {
        String base = String.valueOf(facts.sessionId()) + '|' + facts.question() + '|' + facts.deviceSerial();
        return Integer.toHexString(base.hashCode());
    }

    private static String sanitize(String value) {
        String replaced = value.replaceAll("[^A-Za-z0-9_-]", "-");
        return replaced.isBlank() ? "d69-session" : replaced.substring(0, Math.min(replaced.length(), 64));
    }

    /** 摘要裁剪：只留可审计的短文本，禁把完整载荷与凭据抄进报告。 */
    private static String summarize(String payloadJson) {
        if (payloadJson == null) {
            return "无载荷";
        }
        int max = 160;
        return payloadJson.length() <= max ? payloadJson : payloadJson.substring(0, max) + "…";
    }
}
