package com.zl.d73.wfentry;

import com.zl.d73.access.AuthContext;
import com.zl.d73.access.AuthContextHolder;
import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.common.Result;
import com.zl.d73.wftrace.FlowTraceRecord;
import com.zl.d73.wftrace.lifecycle.WorkflowRunIds;
import com.zl.d73.wftrace.lifecycle.WorkflowRunSummary;
import com.zl.d73.workflow.AgentProposal;
import com.zl.d73.workflow.WorkflowRequest;
import com.zl.d73.workflow.WorkflowRun;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;

/**
 * 工作流生产 HTTP 入口（任务单 P0-01 要求「真实请求进入 Workflow」的落点）。
 *
 * <p><b>本类与观测的关系是一行都没有</b>：控制器只调门面 {@link DeviceIssueWorkflowRunner}，
 * begin／bind／finish／清键全在门面与生命周期件里发生。这条分工是刻意的——
 * 只要「起链」和「开轨迹」分处两层，就必然出现某个入口忘记开轨迹的缺陷，
 * 而这类缺陷在功能面上完全看不出来（链照常跑通，只是没有证据）。</p>
 *
 * <p><b>身份口径</b>：请求体 DTO <b>没有</b> userId／tenantId／role 位，
 * 主体一律取服务端 {@link AuthContextHolder}（唯一合法通道）。
 * 调用方即使在 JSON 里自报身份，也只会被 Jackson 作为未知字段丢弃——
 * 本代不引入「读调用方自报身份」的代码路径，因此不存在被伪造的通道（验收项 V-9）。
 * 未认证（开发 profile 下认证过滤器未装载）时 {@code subject} 为 null：
 * 审计记 UNKNOWN，链在鉴权节点自然终止，端点仍返回受控结论而非 500。</p>
 *
 * <p><b>响应投影不含</b>：症状原文、回答草稿、身份原值、异常堆栈——
 * 只给状态、标识与观测计数（P0-04 的脱敏纪律）。</p>
 */
@RestController
@RequestMapping("/api/v1/workflow")
public class WorkflowEntryController {

    /** 设备号可接受形状（沿用既有链路口径：字母数字与短横线）。 */
    private static final String DEVICE_SERIAL_SHAPE = "[A-Za-z0-9-]{1,64}";

    private final DeviceIssueWorkflowRunner runner;
    private final WorkflowTraceQueryService queryService;

    public WorkflowEntryController(DeviceIssueWorkflowRunner runner,
                                   WorkflowTraceQueryService queryService) {
        this.runner = Objects.requireNonNull(runner, "runner");
        this.queryService = Objects.requireNonNull(queryService, "queryService");
    }

    /**
     * 起一条设备问题链。
     *
     * @param request 业务入参（无身份位）
     * @return 执行标识 ＋ 链态 ＋ 观测计数
     */
    @PostMapping("/device-issue")
    public Result<IssueView> issue(@Valid @RequestBody IssueRequest request) {
        AuthContext subject = AuthContextHolder.currentOrNull();
        WorkflowRequest chain = new WorkflowRequest(request.workflowRunId(), request.deviceSerial(),
                request.deviceModel(), request.rawFaultCode(), request.symptomText(),
                request.requestKey(), 0L);
        AgentProposal proposal = request.hasProposal()
                ? new AgentProposal(request.suggestedCategory(), request.suggestedQuery(), null)
                : AgentProposal.empty();
        return Result.success(IssueView.of(runner.start(chain, proposal, subject)));
    }

    /**
     * 提交人工裁决。
     *
     * <p>裁决入参的 {@code actor} 仍由服务端上下文给出：本端点<b>不接受</b>调用方指定裁决人，
     * 否则「谁能批准」就退化成一个 JSON 字段。</p>
     */
    @PostMapping("/approval")
    public Result<IssueView> approval(@Valid @RequestBody ApprovalRequest request) {
        AuthContext subject = AuthContextHolder.currentOrNull();
        return Result.success(IssueView.of(runner.submitApproval(request.engineInstanceId(),
                request.draftId(), request.approvalAction(), subject, null)));
    }

    /**
     * 按执行标识读取轨迹（读轨迹这件事本身要过归属判定并留审计痕）。
     *
     * @param workflowRunId 执行标识
     */
    @GetMapping("/trace/{workflowRunId}")
    public Result<TraceView> trace(@PathVariable("workflowRunId")
                                   @Pattern(regexp = "^" + WorkflowRunIds.PREFIX + "[A-Za-z0-9_-]{1,60}$",
                                           message = "执行标识形状非法")
                                   @Size(max = 64) String workflowRunId) {
        AuthContext subject = AuthContextHolder.currentOrNull();
        return Result.success(TraceView.of(queryService.query(workflowRunId, subject)));
    }

    /**
     * 链起单入参。
     *
     * <p>{@code symptomText} 允许中文（它是业务事实，进链后要参与分类），
     * 但它在观测面上<b>没有落点</b>：轨迹行只记 {@code rawDiscarded=true}，
     * 审计面的资源位是摘要值。字段长度仍设上界，避免一次请求把堆撑起来。</p>
     *
     * @param workflowRunId     调用方自持执行标识，可空（空或非法即由门面另发并计数）
     * @param deviceSerial      设备编号（可见域判定对象）
     * @param deviceModel       设备型号，可空
     * @param rawFaultCode      故障码原文，可空
     * @param symptomText       症状描述，可空
     * @param requestKey        调用方幂等键，可空
     * @param suggestedCategory 模型分类候选，可空
     * @param suggestedQuery    模型检索候选词，可空
     */
    public record IssueRequest(
            @Pattern(regexp = "^$|^" + WorkflowRunIds.PREFIX + "[A-Za-z0-9_-]{1,60}$",
                    message = "workflowRunId 必须以 " + WorkflowRunIds.PREFIX + " 开头")
            @Size(max = 64) String workflowRunId,
            @NotBlank @Pattern(regexp = DEVICE_SERIAL_SHAPE, message = "设备号形状非法") String deviceSerial,
            @Size(max = 64) String deviceModel,
            @Size(max = 64) String rawFaultCode,
            @Size(max = 512) String symptomText,
            @Size(max = 64) String requestKey,
            @Size(max = 32) String suggestedCategory,
            @Size(max = 128) String suggestedQuery) {

        /** 是否携带模型候选。 */
        public boolean hasProposal() {
            return (suggestedCategory != null && !suggestedCategory.isBlank())
                    || (suggestedQuery != null && !suggestedQuery.isBlank());
        }
    }

    /**
     * 裁决入参（四值封闭，无身份位）。
     *
     * @param engineInstanceId 引擎实例 id（由 {@code /device-issue} 响应给出）
     * @param draftId          草稿标识（来自链的 RESOLVE 留痕，禁由模型侧提供）
     * @param action           裁决动作原文（{@code APPROVE}／{@code REJECT}）
     */
    public record ApprovalRequest(
            @NotBlank @Size(max = 96) String engineInstanceId,
            @NotBlank @Size(max = 96) String draftId,
            @NotBlank @Pattern(regexp = "APPROVE|REJECT", message = "裁决动作只允许 APPROVE/REJECT")
            String action) {

        /** 动作原文 → 既有封闭枚举（本代不新增枚举值）。 */
        public TicketApprovalService.ApprovalAction approvalAction() {
            return TicketApprovalService.ApprovalAction.valueOf(action);
        }
    }

    /**
     * 执行投影。
     *
     * @param workflowRunId 执行标识
     * @param traceId       请求关联标识
     * @param engineInstance 引擎实例 id
     * @param status        链态名
     * @param terminal      是否终态
     * @param observed      是否产出轨迹
     * @param summary       运行摘要（观测关闭时为 null）
     * @param nodes         逐节点视图
     * @param auditId       本次收口审计条目 id，可为 null
     */
    public record IssueView(String workflowRunId,
                            String traceId,
                            String engineInstance,
                            String status,
                            boolean terminal,
                            boolean observed,
                            int nodes,
                            int maxAttempts,
                            int attentionRows,
                            int writeSteps,
                            long totalMicros,
                            List<WorkflowRunSummary.NodeView> nodeRows,
                            String summaryJson) {

        /** 门面结果 → 响应投影（唯一映射位）。 */
        public static IssueView of(DeviceIssueWorkflowRunner.RunResult result) {
            WorkflowRunSummary summary = result.summary();
            WorkflowRun run = result.run();
            return new IssueView(result.workflowRunId(), result.traceId(),
                    run == null ? null : run.instanceId(),
                    run == null ? "CREATED" : run.status().name(),
                    result.terminal(), result.observed(),
                    summary == null ? 0 : summary.nodeCount(),
                    summary == null ? 0 : summary.maxAttempts(),
                    summary == null ? 0 : summary.attentionRows(),
                    summary == null ? 0 : summary.writeSteps(),
                    summary == null ? 0L : summary.totalMicros(),
                    summary == null ? List.of() : summary.nodeRows(),
                    summary == null ? null : summary.jsonLine());
        }
    }

    /**
     * 轨迹投影（拒绝时 {@code rows} 为空表头，不给部分数据）。
     *
     * @param allowed    是否放行
     * @param reasonCode 结论原因码
     * @param rowCount   行数
     * @param table      17 列表格（含表头）
     * @param auditCount 该执行在审计账里的条数
     */
    public record TraceView(boolean allowed,
                            String reasonCode,
                            int rowCount,
                            String table,
                            int auditCount) {

        /** 查询结果 → 响应投影（唯一映射位）。 */
        public static TraceView of(WorkflowTraceQueryService.QueryResult result) {
            StringBuilder table = new StringBuilder(FlowTraceRecord.header()).append('\n');
            for (FlowTraceRecord row : result.rows()) {
                table.append(row.tableRow()).append('\n');
            }
            return new TraceView(result.allowed(), result.reasonCode(), result.rows().size(),
                    result.allowed() ? table.toString() : "", result.auditRows().size());
        }
    }
}
