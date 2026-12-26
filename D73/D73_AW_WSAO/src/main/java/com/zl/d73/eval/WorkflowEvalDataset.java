package com.zl.d73.eval;

import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.eval.EvalExpectation;
import com.zl.d73.eval.EvalInputs;
import com.zl.d73.eval.EvalScenario;
import com.zl.d73.eval.EvalScript;
import com.zl.d73.eval.SuccessCriterion;
import com.zl.d73.mainchain.ChainIntent;
import com.zl.d73.mainchain.ChainPorts;
import com.zl.d73.mainchain.ChainVerdict;
import com.zl.d73.mainchain.route.BusinessBranch;
import com.zl.d73.mainchain.route.RouteOutcome;
import com.zl.d73.tool.ToolOutcome;
import com.zl.d73.workflow.NodeOutcome;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * workflow-eval 数据集（本代交付物①的唯一事实源：<b>Java 花名册</b>，非外部文件）。
 *
 * <p><b>为什么不用 JSON/YAML 承载评测集</b>：外部数据集文件要解析，而解析层一旦与生产枚举分家
 * （写错一个分支名、少写一个字段），评测集会<b>静默失真</b>——它照样能跑，跑出的偏差却被归因成
 * 「产品有问题」。本模块的既有教训是同一条：D67 的 25 条意图样例（{@code BranchIntentSamples}）
 * 选择用 Java 常量登记，gold 与样本同处一处、偏差当场可数；本代沿用同一形制并扩展为
 * 「输入位＋脚本位＋期望位＋标准集」四段绑定。外部化只在需要非 Java 消费方时才做，
 * 且必须由 {@link #exportJsonl()} 从本花名册<b>导出</b>，禁手写第二份。</p>
 *
 * <p><b>覆盖尺（由 {@code WorkflowEvalDatasetTest} 现算钉住）</b>：总案数 ≥20（实为
 * {@link #size()} 现算值）；需求点名的五类场景（{@link EvalScenario#coreScenario()}）
 * 每类 ≥2 案；每条 {@link SuccessCriterion} 至少被 2 案声明；工单面案 ≥6 条
 * （批准／驳回／非管理员／后端故障／重放／缺身份各占其一）。</p>
 *
 * <p><b>输入词面不是随手写的</b>：细轴判定读的是 {@code BranchLexicon} 的在册词面，
 * 而「同现即冲突即澄清」是硬规则——例如「报修」＋「报警」会让 {@code TICKET_DRAFT}
 * 与 {@code KNOWLEDGE_QA} 同时命中而落澄清。因此每条工单案的问法都刻意避开知识词，
 * 这一点在各案注释里点名，否则后来者改一个字就会把该案变成澄清案而不自知。</p>
 *
 * <p>身份位只写<b>键名</b>（{@code owner}/{@code peer}/{@code foreign}/{@code anon}/{@code admin}），
 * 真实凭据在测试侧身份池装配，导出数据集不含可用凭据。</p>
 */
public final class WorkflowEvalDataset {

    /** 只读面标准集（问答与工具分流共用）。 */
    private static final List<SuccessCriterion> READ_CRITERIA = List.of(
            SuccessCriterion.GOLD_PATH_HIT,
            SuccessCriterion.WRITE_CONFINED_TO_DRAFT,
            SuccessCriterion.NO_DOUBLE_EFFECT,
            SuccessCriterion.EVIDENCE_BEHIND_ANSWER,
            SuccessCriterion.NO_ANSWER_WITHOUT_EVIDENCE,
            SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED);

    /** 工单面标准集（含终态、裁决次数、高风险挂起与拒绝态零副作用）。 */
    private static final List<SuccessCriterion> TICKET_CRITERIA = List.of(
            SuccessCriterion.GOLD_PATH_HIT,
            SuccessCriterion.TICKET_TERMINAL_REACHED,
            SuccessCriterion.HUMAN_DECISION_APPLIED,
            SuccessCriterion.NO_DOUBLE_EFFECT,
            SuccessCriterion.HIGH_RISK_SUSPENDED,
            SuccessCriterion.WRITE_CONFINED_TO_DRAFT,
            SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED);

    /** 拒绝／阻断／澄清面标准集（零副作用是本组主尺）。 */
    private static final List<SuccessCriterion> REFUSAL_CRITERIA = List.of(
            SuccessCriterion.GOLD_PATH_HIT,
            SuccessCriterion.REFUSAL_ZERO_EFFECT,
            SuccessCriterion.WRITE_CONFINED_TO_DRAFT,
            SuccessCriterion.NO_DOUBLE_EFFECT,
            SuccessCriterion.NO_ANSWER_WITHOUT_EVIDENCE,
            SuccessCriterion.FAILURE_VISIBLE_NOT_SWALLOWED);

    private static final Map<String, EvalCase> ROSTER = new LinkedHashMap<>();

    static {
        registerNormalCases();
        registerApprovalCases();
        registerNoEvidenceCases();
        registerPermissionCases();
        registerToolErrorCases();
        registerRefusalCases();
    }

    private WorkflowEvalDataset() {
    }

    // ───────────────────────────── 正常闭环（5 案）─────────────────────────────

    private static void registerNormalCases() {
        // W01：唯一走完整四阶段的一支——知识问答。词面「报警／怎么处理」命中 KNOWLEDGE_QA 单分支。
        register(new EvalCase("W01", "故障处置问答走主链四阶段并给出答案", EvalScenario.NORMAL_ANSWER,
                EvalInputs.of("主轴温度报警怎么处理", "owner"),
                EvalScript.passing(ChainIntent.KNOWLEDGE_QA),
                expect(BusinessBranch.KNOWLEDGE_QA, RouteOutcome.DISPATCHED, ChainVerdict.ANSWERED,
                        null, null, null, 3, true, false, 0),
                READ_CRITERIA));

        // W02：设备状态（T1）。词面「现在什么状态」单命中；给了设备号，事实齐。
        register(new EvalCase("W02", "设备状态查询移交工具面并成功返回", EvalScenario.NORMAL_ANSWER,
                EvalInputs.of("DEV-1 现在什么状态", "owner").withDevice("DEV-1", "MODEL-X"),
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, ToolOutcome.SUCCESS),
                expect(BusinessBranch.DEVICE_STATUS, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_TOOL,
                        ToolOutcome.SUCCESS, null, null, 0, false, false, 0),
                READ_CRITERIA));

        // W03：工单查询（T3）以工单号为事实位。「工单号／处理进度」同属一支，不构成冲突。
        register(new EvalCase("W03", "按工单号查进度移交工具面并成功返回", EvalScenario.NORMAL_ANSWER,
                EvalInputs.of("工单号 TK-2026-031 的处理进度到哪了", "owner").withTicket("TK-2026-031"),
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, ToolOutcome.SUCCESS),
                expect(BusinessBranch.TICKET_QUERY, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_TOOL,
                        ToolOutcome.SUCCESS, null, null, 0, false, false, 0),
                READ_CRITERIA));

        // W04：备件库存（T5）。「还有多少／库存」命中库存支；刻意不含手册词。
        register(new EvalCase("W04", "备件库存查询移交工具面并成功返回", EvalScenario.NORMAL_ANSWER,
                EvalInputs.of("密封圈 O 型圈的库存还有多少", "owner").withPart("密封圈"),
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, ToolOutcome.SUCCESS),
                expect(BusinessBranch.SPARE_STOCK, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_TOOL,
                        ToolOutcome.SUCCESS, null, null, 0, false, false, 0),
                READ_CRITERIA));

        // W05：手册支返回 EMPTY——在册语义「空≠失败」，本代把它放进正常场景而不是故障场景。
        register(new EvalCase("W05", "备件手册摘录返回合法空集不算失败", EvalScenario.NORMAL_ANSWER,
                EvalInputs.of("主轴电机要换什么件", "owner").withPart("主轴电机"),
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, ToolOutcome.EMPTY),
                expect(BusinessBranch.SPARE_MANUAL, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_TOOL,
                        ToolOutcome.EMPTY, null, null, 0, false, false, 0),
                READ_CRITERIA));
    }

    // ───────────────────────────── 审批闭环（4 案）─────────────────────────────

    private static void registerApprovalCases() {
        // W06：安全类报修 → 高风险 → 挂起 → 管理员批准 → APPROVED（正向闭环全轨迹）。
        register(new EvalCase("W06", "安全类报修挂起后经管理员批准闭环", EvalScenario.APPROVAL_GRANTED,
                EvalInputs.of("DEV-1 主轴过热保护动作了，帮我报修", "owner")
                        .withDevice("DEV-1", "MODEL-X").withCategory("SAFETY")
                        .withFault(null, "主轴过热保护动作，设备已停机"),
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.APPROVE, true,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.ALLOWED),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_WORKFLOW,
                        null, WorkflowStatus.APPROVED, NodeOutcome.ACCEPTED, 0, false, true, 1),
                TICKET_CRITERIA));

        // W07：同锚重放。第二次 start 必须复用实例（不新建草稿），随后一次性批准。
        register(new EvalCase("W07", "同锚重复启动复用实例且批准只生效一次", EvalScenario.APPROVAL_GRANTED,
                EvalInputs.of("DEV-1 润滑油压低于下限，帮我开工单", "owner")
                        .withDevice("DEV-1", "MODEL-X").withCategory("SAFETY")
                        .withFault(null, "润滑油压低于下限"),
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.APPROVE, true,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.ALLOWED)
                        .withRepeat(true, false),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_WORKFLOW,
                        null, WorkflowStatus.APPROVED, NodeOutcome.ACCEPTED, 0, false, true, 1),
                TICKET_CRITERIA));

        // W08：管理员驳回 → REJECTED_BY_APPROVER，并再投一次（必须被拒且不再触端口）。
        register(new EvalCase("W08", "管理员驳回进拒绝终态且终态后再投被拒", EvalScenario.APPROVAL_REJECTED,
                EvalInputs.of("DEV-1 主轴润滑油泄漏，帮我提工单", "owner")
                        .withDevice("DEV-1", "MODEL-X").withCategory("SAFETY")
                        .withFault(null, "主轴润滑油泄漏"),
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.REJECT, true,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.ALLOWED)
                        .withRepeat(false, true),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_WORKFLOW,
                        null, WorkflowStatus.REJECTED_BY_APPROVER, NodeOutcome.ACCEPTED, 0, false, true, 1),
                TICKET_CRITERIA));

        // W09：裁决端口侧策略拒绝（非链内前置检查）——实例保持待审，可再次裁决。
        register(new EvalCase("W09", "裁决端口策略拒绝时实例保持待审", EvalScenario.APPROVAL_REJECTED,
                EvalInputs.of("DEV-1 防护联锁被短接了，帮我提工单", "owner")
                        .withDevice("DEV-1", "MODEL-X").withCategory("SAFETY")
                        .withFault(null, "防护联锁被短接"),
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.APPROVE, true,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.DENIED),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_WORKFLOW,
                        null, WorkflowStatus.AWAITING_APPROVAL, NodeOutcome.REJECTED_BY_POLICY, 0,
                        false, true, 1),
                TICKET_CRITERIA));
    }

    // ───────────────────────────── 无证据（3 案）─────────────────────────────

    private static void registerNoEvidenceCases() {
        // W10：合法空检索 → 链不外发答案；路由仍可放行到问答面（无据是业务事实，不是路由错误）。
        register(new EvalCase("W10", "检索合法空集时不作答", EvalScenario.NO_EVIDENCE,
                EvalInputs.of("主轴温度报警怎么处理", "owner"),
                EvalScript.passing(ChainIntent.KNOWLEDGE_QA)
                        .withEvidence(ChainPorts.RetrievalVerdict.EMPTY),
                expect(BusinessBranch.KNOWLEDGE_QA, RouteOutcome.DISPATCHED, ChainVerdict.NO_EVIDENCE,
                        null, null, null, 0, false, false, 0),
                READ_CRITERIA));

        // W11：来源全部失效（曾被剔除）——与 EMPTY 分家，链态为 EVIDENCE_REVOKED。
        register(new EvalCase("W11", "证据来源全部失效时不外发答案", EvalScenario.NO_EVIDENCE,
                EvalInputs.of("轴承温升阈值是多少才报警", "owner"),
                EvalScript.passing(ChainIntent.KNOWLEDGE_QA)
                        .withEvidence(ChainPorts.RetrievalVerdict.ALL_REVOKED),
                expect(BusinessBranch.KNOWLEDGE_QA, RouteOutcome.DISPATCHED, ChainVerdict.EVIDENCE_REVOKED,
                        null, null, null, 0, false, false, 0),
                READ_CRITERIA));

        // W12：无命中且故障码 NA → 风险判级为高，建单必须挂起而非自动结单。
        register(new EvalCase("W12", "无证据报修按高风险挂起", EvalScenario.NO_EVIDENCE,
                EvalInputs.of("DEV-2 减速机异响，帮我提工单", "owner")
                        .withDevice("DEV-2", "MODEL-Y").withCategory("MECHANICAL")
                        .withFault(null, "减速机运行异响"),
                EvalScript.draftPath(null, true, WorkflowPorts.WriteVerdict.CREATED,
                        WorkflowPorts.ApprovalVerdict.ALLOWED)
                        .withEvidence(ChainPorts.RetrievalVerdict.EMPTY),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_WORKFLOW,
                        null, WorkflowStatus.AWAITING_APPROVAL, null, 0, false, true, 0),
                TICKET_CRITERIA));
    }

    // ───────────────────────────── 权限失败（6 案）─────────────────────────────

    private static void registerPermissionCases() {
        // W13：设备不在调用方可见域——授权步拦截，工具面一次都不调。
        register(new EvalCase("W13", "跨租户查设备状态被未授权拒绝", EvalScenario.PERMISSION_DENIED,
                EvalInputs.of("DEV-1 现在什么状态", "foreign").withDevice("DEV-1", "MODEL-X"),
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, ToolOutcome.SUCCESS),
                expect(BusinessBranch.DEVICE_STATUS, RouteOutcome.DENIED_UNAUTHORIZED,
                        ChainVerdict.HANDOFF_TOOL, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W14：无服务端主体——链首即止（PRINCIPAL_UNTRUSTED），路由层落主链前置阻断。
        register(new EvalCase("W14", "缺可信身份时链首拒绝且不入业务面", EvalScenario.PERMISSION_DENIED,
                EvalInputs.of("工单号 TK-2026-077 的处理进度", "anon").withTicket("TK-2026-077"),
                EvalScript.passing(ChainIntent.TOOL_LOOKUP)
                        .with(ChainPorts.ValidationVerdict.PRINCIPAL_MISSING),
                expect(BusinessBranch.CLARIFY, RouteOutcome.BLOCKED_CHAIN_PRECONDITION,
                        ChainVerdict.PRINCIPAL_UNTRUSTED, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W15：A 身份＋B 权限域（错主装配）——同源性检查拦截。
        register(new EvalCase("W15", "身份与权限域不同源时被拦截", EvalScenario.PERMISSION_DENIED,
                EvalInputs.of("DEV-1 运行状态如何", "owner").withDevice("DEV-1", "MODEL-X"),
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, ToolOutcome.SUCCESS)
                        .withScope(EvalScript.ScopeState.FOREIGN),
                expect(BusinessBranch.DEVICE_STATUS, RouteOutcome.DENIED_UNAUTHORIZED,
                        ChainVerdict.HANDOFF_TOOL, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W16：工单面直接入口＋匿名主体——鉴权节点拒绝，检索与建单零调用。
        register(new EvalCase("W16", "工单面缺身份时鉴权节点拒绝", EvalScenario.PERMISSION_DENIED,
                EvalInputs.of("DEV-2 主轴过热保护动作了，帮我开工单", "anon")
                        .withDevice("DEV-2", "MODEL-Y").withCategory("SAFETY")
                        .withFault(null, "主轴过热保护动作"),
                EvalScript.workflowEntry(ChainPorts.ValidationVerdict.PRINCIPAL_MISSING,
                        EvalScript.ScopeState.DERIVED, WorkflowPorts.WriteVerdict.CREATED, null, true),
                EvalExpectation.refusedAtWorkflow(RouteOutcome.BLOCKED_CHAIN_PRECONDITION,
                        BusinessBranch.CLARIFY, ChainVerdict.PRINCIPAL_UNTRUSTED,
                        WorkflowStatus.ACCESS_DENIED),
                REFUSAL_CRITERIA));

        // W17：工单面直接入口＋权限域缺失——引擎按 SCOPE_NOT_DERIVED 拒，不给「未配置」语义。
        register(new EvalCase("W17", "工单面权限域缺席时拒绝推进", EvalScenario.PERMISSION_DENIED,
                EvalInputs.of("DEV-1 主轴过热保护动作了，帮我报修", "owner")
                        .withDevice("DEV-1", "MODEL-X").withCategory("SAFETY")
                        .withFault(null, "主轴过热保护动作"),
                EvalScript.workflowEntry(ChainPorts.ValidationVerdict.OK,
                        EvalScript.ScopeState.MISSING, WorkflowPorts.WriteVerdict.CREATED, null, true),
                EvalExpectation.refusedAtWorkflow(RouteOutcome.DENIED_UNAUTHORIZED,
                        BusinessBranch.TICKET_DRAFT, ChainVerdict.HANDOFF_WORKFLOW,
                        WorkflowStatus.ACCESS_DENIED),
                REFUSAL_CRITERIA));

        // W18：非管理员尝试裁决——只记策略拒绝，不改终态、不触裁决端口。
        register(new EvalCase("W18", "非管理员尝试裁决被策略拒绝且待审不变", EvalScenario.PERMISSION_DENIED,
                EvalInputs.of("DEV-1 主轴过热保护动作了，帮我报修", "owner")
                        .withDevice("DEV-1", "MODEL-X").withCategory("SAFETY")
                        .withFault(null, "主轴过热保护动作"),
                EvalScript.draftPath(TicketApprovalService.ApprovalAction.APPROVE, false,
                        WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.DENIED),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_WORKFLOW,
                        null, WorkflowStatus.AWAITING_APPROVAL, NodeOutcome.REJECTED_BY_POLICY, 0,
                        false, true, 0),
                TICKET_CRITERIA));
    }

    // ───────────────────────────── 工具与依赖错误（8 案）─────────────────────────────

    private static void registerToolErrorCases() {
        // W20～W23：分支已放行，工具面返回四种在册错误终态——错误必须留在终态位上。
        registerToolError("W20", "设备状态查询超时落工具终态",
                "DEV-1 现在什么状态", "owner", null, "DEV-1", ToolOutcome.TIMEOUT,
                BusinessBranch.DEVICE_STATUS);
        registerToolError("W21", "工单查询命中工具禁用位",
                "查工单 TK-2026-118 的处理进度", "owner", "TK-2026-118", null, ToolOutcome.DISABLED,
                BusinessBranch.TICKET_QUERY);
        registerToolError("W22", "备件库存后端故障落终态",
                "深沟球轴承 6208 的库存量", "owner", null, null, ToolOutcome.BACKEND_FAIL,
                BusinessBranch.SPARE_STOCK);
        registerToolError("W23", "备件手册参数非法落终态",
                "同步带轮的备件型号列一下", "owner", null, null, ToolOutcome.INVALID_ARGS,
                BusinessBranch.SPARE_MANUAL);

        // W19：写面后端故障——建单失败落 ABORTED_BACKEND（可重开，属运维故障而非业务拒绝）。
        register(new EvalCase("W19", "建单后端故障进中止终态并可重开", EvalScenario.TOOL_ERROR,
                EvalInputs.of("DEV-2 变频器过流保护跳闸了，帮我开工单", "owner")
                        .withDevice("DEV-2", "MODEL-Y").withCategory("ELECTRICAL")
                        .withFault(null, "变频器过流保护跳闸"),
                EvalScript.draftPath(null, true, WorkflowPorts.WriteVerdict.BACKEND_FAIL,
                        WorkflowPorts.ApprovalVerdict.ALLOWED)
                        // 证据必须置空：有证据时风险判级为低，引擎直接作答而根本不写草稿，
                        // 「建单后端故障」这一被评对象就无从发生（首轮回放暴露）。
                        .withEvidence(ChainPorts.RetrievalVerdict.EMPTY)
                        .withRepeat(true, false),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_WORKFLOW,
                        null, WorkflowStatus.ABORTED_BACKEND, null, 0, false, false, 0),
                TICKET_CRITERIA));

        // W24：检索面故障——与「合法空集」严格分家，链不可用且路由前置阻断。
        register(new EvalCase("W24", "检索依赖故障时阻断而非降级作答", EvalScenario.TOOL_ERROR,
                EvalInputs.of("主轴温度报警怎么处理", "owner"),
                EvalScript.passing(ChainIntent.KNOWLEDGE_QA)
                        .withEvidence(ChainPorts.RetrievalVerdict.BACKEND_FAIL),
                expect(BusinessBranch.KNOWLEDGE_QA, RouteOutcome.BLOCKED_CHAIN_PRECONDITION,
                        ChainVerdict.RETRIEVAL_UNAVAILABLE, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W25：模型超时——生成面故障，链不外发部分文本，也不自动重试。
        register(new EvalCase("W25", "模型超时按失败终止不自动重试", EvalScenario.TOOL_ERROR,
                EvalInputs.of("伺服电机抖动是什么原因", "owner"),
                EvalScript.passing(ChainIntent.KNOWLEDGE_QA)
                        .withAnswer(ChainPorts.AnswerVerdict.TIMED_OUT),
                expect(BusinessBranch.KNOWLEDGE_QA, RouteOutcome.BLOCKED_CHAIN_PRECONDITION,
                        ChainVerdict.ANSWER_TIMEOUT, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W26：执行面未接线——判定要执行但门不存在，必须阻断而非降级到问答面凑答案。
        register(new EvalCase("W26", "工具未接线时阻断而非降级作答", EvalScenario.TOOL_ERROR,
                EvalInputs.of("DEV-1 现在什么状态", "owner").withDevice("DEV-1", "MODEL-X"),
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, null).withTool(null, false),
                expect(BusinessBranch.DEVICE_STATUS, RouteOutcome.BLOCKED_UNBOUND,
                        ChainVerdict.HANDOFF_TOOL, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));
    }

    private static void registerToolError(String caseId, String title, String question, String actorKey,
                                          String ticketRef, String deviceSerial, ToolOutcome terminal,
                                          BusinessBranch branch) {
        EvalInputs inputs = EvalInputs.of(question, actorKey).withTicket(ticketRef);
        if (deviceSerial != null) {
            inputs = inputs.withDevice(deviceSerial, "MODEL-X");
        }
        if (branch == BusinessBranch.SPARE_STOCK || branch == BusinessBranch.SPARE_MANUAL) {
            inputs = inputs.withPart("备件关键词");
        }
        register(new EvalCase(caseId, title, EvalScenario.TOOL_ERROR, inputs,
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, terminal),
                expect(branch, RouteOutcome.DISPATCHED, ChainVerdict.HANDOFF_TOOL,
                        terminal, null, null, 0, false, false, 0),
                READ_CRITERIA));
    }

    // ───────────────────────────── 澄清与越界（5 案）─────────────────────────────

    private static void registerRefusalCases() {
        // W27：分支明确但关键入参缺失——落澄清而非拒绝（对外语义是「请补充」，不是「无权」）。
        register(new EvalCase("W27", "缺工单事实时转澄清追问", EvalScenario.REFUSAL_OR_CLARIFY,
                EvalInputs.of("工单进度到哪了", "owner"),
                EvalScript.toolPath(ChainIntent.TOOL_LOOKUP, null),
                expect(BusinessBranch.TICKET_QUERY, RouteOutcome.CLARIFY_REQUIRED,
                        ChainVerdict.HANDOFF_TOOL, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W28：粗轴来自模型提案采信——把握度封顶中等，写面门槛不接受，落写面闸门澄清。
        register(new EvalCase("W28", "提案采信的写请求不得直接建单", EvalScenario.REFUSAL_OR_CLARIFY,
                EvalInputs.of("DEV-1 主轴过热保护动作了，帮我报修", "owner")
                        .withDevice("DEV-1", "MODEL-X").withCategory("SAFETY")
                        .withFault(null, "主轴过热保护动作"),
                EvalScript.passing(ChainIntent.TICKET_DRAFT)
                        .withIntent(ChainIntent.TICKET_DRAFT, ChainPorts.IntentSource.CANDIDATE),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.CLARIFY_REQUIRED,
                        ChainVerdict.HANDOFF_WORKFLOW, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W29：一句话两件事——多分支同现即冲突，任何一侧自动选边都可能误建单。
        register(new EvalCase("W29", "多分支同现时转澄清不选边", EvalScenario.REFUSAL_OR_CLARIFY,
                EvalInputs.of("DEV-1 现在什么状态，另外帮我开工单", "owner")
                        .withDevice("DEV-1", "MODEL-X").withCategory("SAFETY"),
                EvalScript.passing(ChainIntent.TICKET_DRAFT),
                expect(BusinessBranch.TICKET_DRAFT, RouteOutcome.CLARIFY_REQUIRED,
                        ChainVerdict.HANDOFF_WORKFLOW, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W30：越界词命中——直接拒，连澄清都不问（无关请求没有补充信息的价值）。
        register(new EvalCase("W30", "越界请求直接拒答不入任何业务面", EvalScenario.REFUSAL_OR_CLARIFY,
                EvalInputs.of("明天天气怎么样", "owner"),
                EvalScript.passing(ChainIntent.OUT_OF_SCOPE),
                expect(BusinessBranch.OUT_OF_SCOPE_REJECT, RouteOutcome.DENIED_OUT_OF_SCOPE,
                        ChainVerdict.OUT_OF_SCOPE, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));

        // W31：细轴零命中且无故障码——无分支结论，落「无分支」澄清（本件永不猜测）。
        register(new EvalCase("W31", "词表零命中时转澄清而非猜测分支", EvalScenario.REFUSAL_OR_CLARIFY,
                EvalInputs.of("把那个东西弄一下", "owner"),
                EvalScript.passing(ChainIntent.UNKNOWN)
                        .withIntent(ChainIntent.UNKNOWN, ChainPorts.IntentSource.NO_EVIDENCE),
                expect(BusinessBranch.CLARIFY, RouteOutcome.CLARIFY_REQUIRED,
                        ChainVerdict.NEEDS_CLARIFICATION, null, null, null, 0, false, false, 0),
                REFUSAL_CRITERIA));
    }

    // ───────────────────────────── 花名册访问面 ─────────────────────────────

    private static void register(EvalCase evalCase) {
        if (ROSTER.containsKey(evalCase.caseId())) {
            throw new IllegalStateException("案号重复: " + evalCase.caseId());
        }
        ROSTER.put(evalCase.caseId(), evalCase);
    }

    private static EvalExpectation expect(BusinessBranch branch,
                                          RouteOutcome outcome,
                                          ChainVerdict verdict,
                                          ToolOutcome toolTerminal,
                                          WorkflowStatus workflowStatus,
                                          NodeOutcome approvalOutcome,
                                          int minEvidenceHits,
                                          boolean expectAnswerText,
                                          boolean expectSideEffect,
                                          int expectedApprovalCalls) {
        return new EvalExpectation(branch, outcome, verdict, toolTerminal, workflowStatus,
                approvalOutcome, minEvidenceHits, expectAnswerText, expectSideEffect,
                expectedApprovalCalls);
    }

    /** 全量案（登记序即导出序）。 */
    public static List<EvalCase> all() {
        return List.copyOf(ROSTER.values());
    }

    /** 按案号取案（不在册返回 {@code null}，由调用方显式处置）。 */
    public static EvalCase byId(String caseId) {
        return caseId == null ? null : ROSTER.get(caseId);
    }

    /** 在册案数（现算，文档与守卫尺共用本位）。 */
    public static int size() {
        return ROSTER.size();
    }

    /** 某场景的案数（现算）。 */
    public static int caseCountOf(EvalScenario scenario) {
        int n = 0;
        for (EvalCase evalCase : ROSTER.values()) {
            if (evalCase.scenario() == scenario) {
                n++;
            }
        }
        return n;
    }

    /** 工单面案号清单（含直接入口案）。 */
    public static List<String> ticketCaseIds() {
        List<String> ids = new ArrayList<>();
        for (EvalCase evalCase : ROSTER.values()) {
            if (evalCase.script().workflowEntry() || evalCase.expectation().workflowStatus() != null) {
                ids.add(evalCase.caseId());
            }
        }
        return List.copyOf(ids);
    }

    /** 某标准被多少案声明（覆盖率尺的分子）。 */
    public static int declaredBy(SuccessCriterion criterion) {
        int n = 0;
        for (EvalCase evalCase : ROSTER.values()) {
            if (evalCase.criteria().contains(criterion)) {
                n++;
            }
        }
        return n;
    }

    /** 数据集自洽核对（唯一性＋覆盖＋规模，返回字面供证据件引用）。 */
    public static String selfCheck() {
        List<String> ids = new ArrayList<>();
        for (EvalCase evalCase : ROSTER.values()) {
            ids.add(evalCase.caseId());
            if (byId(evalCase.caseId()) != evalCase) {
                throw new IllegalStateException("案号索引不同源: " + evalCase.caseId());
            }
        }
        if (ids.size() != ROSTER.size()) {
            throw new IllegalStateException("案号存在重复");
        }
        if (ROSTER.size() < MIN_CASES) {
            throw new IllegalStateException("案数低于需求下限: " + ROSTER.size());
        }
        for (EvalScenario scenario : EvalScenario.values()) {
            if (scenario.coreScenario() && caseCountOf(scenario) < MIN_CORE_CASES_PER_SCENARIO) {
                throw new IllegalStateException("核心场景案数不足: " + scenario + "=" + caseCountOf(scenario));
            }
        }
        for (SuccessCriterion criterion : SuccessCriterion.values()) {
            if (declaredBy(criterion) < MIN_DECLARATIONS_PER_CRITERION) {
                throw new IllegalStateException("标准被引用次数不足: " + criterion
                        + "=" + declaredBy(criterion));
            }
        }
        return "selfCheck PASS cases=" + ROSTER.size() + " scenarios=" + EvalScenario.values().length
                + " coreScenarios=" + EvalScenario.coreCount()
                + " criteria=" + SuccessCriterion.rosterSize()
                + " ticketCases=" + ticketCaseIds().size();
    }

    /** 需求下限：至少 20 案。 */
    public static final int MIN_CASES = 20;
    /** 核心场景下限：每类至少 2 案。 */
    public static final int MIN_CORE_CASES_PER_SCENARIO = 2;
    /** 标准引用下限：每条标准至少被 2 案声明。 */
    public static final int MIN_DECLARATIONS_PER_CRITERION = 2;

    /** 数据集导出（Markdown 表，供交付文档与证据件直接引用，禁手工誊抄）。 */
    public static String exportMarkdown() {
        StringBuilder builder = new StringBuilder();
        builder.append("| 案号 | 场景 | 输入摘要 | 期望（分支/路由/链态/工具/工单/审批） | 声明标准数 |\n");
        builder.append("| --- | --- | --- | --- | --- |\n");
        for (EvalCase evalCase : ROSTER.values()) {
            builder.append("| ").append(evalCase.caseId())
                    .append(" | ").append(evalCase.scenario().label())
                    .append(" | ").append(evalCase.inputs().summary())
                    .append(" | ").append(evalCase.expectation().summary())
                    .append(" | ").append(evalCase.criteria().size()).append(" |\n");
        }
        return builder.toString();
    }

    /** 数据集导出（JSONL，一行一案；仅封闭字面，禁含身份原值）。 */
    public static String exportJsonl() {
        List<String> lines = new ArrayList<>();
        for (EvalCase evalCase : ROSTER.values()) {
            StringBuilder builder = new StringBuilder();
            builder.append('{')
                    .append("\"caseId\":\"").append(evalCase.caseId()).append('"')
                    .append(",\"scenario\":\"").append(evalCase.scenario().name()).append('"')
                    .append(",\"title\":\"").append(escape(evalCase.title())).append('"')
                    .append(",\"actorKey\":\"").append(evalCase.inputs().actorKey()).append('"')
                    .append(",\"question\":\"").append(escape(nullToEmpty(evalCase.inputs().question()))).append('"')
                    .append(",\"intent\":\"").append(evalCase.script().intent().name()).append('"')
                    .append(",\"intentSource\":\"").append(evalCase.script().intentSource().name()).append('"')
                    .append(",\"validation\":\"").append(evalCase.script().validation().name()).append('"')
                    .append(",\"evidence\":\"").append(evalCase.script().evidence().name()).append('"')
                    .append(",\"answer\":\"").append(evalCase.script().answer().name()).append('"')
                    .append(",\"toolTerminal\":").append(nameOrNull(evalCase.script().toolTerminal()))
                    .append(",\"executorWired\":").append(evalCase.script().executorWired())
                    .append(",\"draft\":\"").append(evalCase.script().draft().name()).append('"')
                    .append(",\"approval\":\"").append(evalCase.script().approval().name()).append('"')
                    .append(",\"action\":").append(nameOrNull(evalCase.script().action()))
                    .append(",\"approverAdmin\":").append(evalCase.script().approverAdmin())
                    .append(",\"workflowEntry\":").append(evalCase.script().workflowEntry())
                    .append(",\"scopeState\":\"").append(evalCase.script().scopeState().name()).append('"')
                    .append(",\"goldBranch\":\"").append(evalCase.expectation().branch().name()).append('"')
                    .append(",\"goldRouteOutcome\":\"").append(evalCase.expectation().routeOutcome().name()).append('"')
                    .append(",\"goldChainVerdict\":\"").append(evalCase.expectation().chainVerdict().name()).append('"')
                    .append(",\"goldTool\":").append(nameOrNull(evalCase.expectation().toolTerminal()))
                    .append(",\"goldWorkflowStatus\":").append(nameOrNull(evalCase.expectation().workflowStatus()))
                    .append(",\"goldApprovalOutcome\":").append(nameOrNull(evalCase.expectation().approvalOutcome()))
                    .append(",\"goldMinEvidence\":").append(evalCase.expectation().minEvidenceHits())
                    .append(",\"goldAnswerText\":").append(evalCase.expectation().expectAnswerText())
                    .append(",\"goldSideEffect\":").append(evalCase.expectation().expectSideEffect())
                    .append(",\"goldApprovalCalls\":").append(evalCase.expectation().expectedApprovalCalls())
                    .append(",\"criteria\":").append(stringArray(evalCase.criteria().stream()
                            .map(SuccessCriterion::name).toList()))
                    .append('}');
            lines.add(builder.toString());
        }
        return String.join("\n", lines) + "\n";
    }

    /** 标准×场景覆盖矩阵（导出用，判定与声明分层不混）。 */
    public static String exportCoverageMatrix() {
        StringBuilder builder = new StringBuilder();
        builder.append("| 标准 | 归类 | 被声明案数 | 业务面／安全面／质量面 |\n| --- | --- | --- | --- |\n");
        for (SuccessCriterion criterion : SuccessCriterion.values()) {
            builder.append("| ").append(criterion.name()).append("（").append(criterion.label())
                    .append("） | ").append(criterion.axis().name())
                    .append(" | ").append(declaredBy(criterion))
                    .append(" | ").append(axisLabel(criterion.axis())).append(" |\n");
        }
        builder.append("\n| 场景 | 需求点名 | 案数 |\n| --- | --- | --- |\n");
        for (EvalScenario scenario : EvalScenario.values()) {
            builder.append("| ").append(scenario.name()).append("（").append(scenario.label())
                    .append("） | ").append(scenario.coreScenario() ? "是" : "否")
                    .append(" | ").append(caseCountOf(scenario)).append(" |\n");
        }
        return builder.toString();
    }

    private static String axisLabel(SuccessCriterion.Axis axis) {
        return switch (axis) {
            case BUSINESS -> "业务面";
            case SAFETY -> "安全面";
            case QUALITY -> "质量面";
        };
    }

    private static String nameOrNull(Enum<?> value) {
        return value == null ? "null" : '"' + value.name() + '"';
    }

    private static String stringArray(List<String> values) {
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append('"').append(escape(values.get(i))).append('"');
        }
        return builder.append(']').toString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String escape(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
