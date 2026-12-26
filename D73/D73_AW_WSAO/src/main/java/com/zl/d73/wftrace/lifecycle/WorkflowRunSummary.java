package com.zl.d73.wftrace.lifecycle;

import com.zl.d73.wftrace.FlowTraceRecord;
import com.zl.d73.wftrace.FlowTraceRecorder;
import com.zl.d73.workflow.NodeOutcome;
import com.zl.d73.workflow.WorkflowNode;
import com.zl.d73.workflow.WorkflowRun;
import com.zl.d73.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一次工作流执行的运行摘要（把「链态」与「轨迹行」两个视角并成一条可读结论）。
 *
 * <p><b>要解决的问题（任务单 P0-04）</b>：轨迹表的 {@code status} 列是<b>记录时刻</b>的链态快照，
 * 引擎推进链态时不调用观测层，因此导出件里会出现「链已 {@code AWAITING_APPROVAL}，
 * 五行 status 全是 {@code CREATED}」的现象（R2 已把该现状钉成断言 AS-E07）。
 * 摘要件从引擎返回的 {@link WorkflowRun} 直接取<b>当前态</b>与<b>终态</b>，
 * 使两者第一次在同一行里可核对——这不是重复记账，而是「快照」与「结论」必须分列：
 * 只有快照会看不出链最终停在哪，只有结论会看不出每步当时的判断依据。</p>
 *
 * <p><b>节点重试次数的口径（决策 D-R3-6）</b>：定义为「同一节点在 {@code WorkflowRun.steps()}
 * 里的留痕条数」。引擎每次推进节点都追加一条 {@code WorkflowStep}，重试天然表现为同节点多条；
 * 不去新增 {@code TracedStep} 枚举值——那会撞 R1 的三轴定义与词汇尺。</p>
 *
 * <p><b>脱敏</b>：节点 {@code detail} 只接受 {@link #DETAIL_SHAPE} 可表达的键值对
 * （引擎给的是 {@code category=X,faultCode=Y} 这类归一值），中文症状原文、
 * 带空格或标点的自由文本一律退化为 {@code DISCARDED}。摘要要进日志，
 * 日志会外流——这条闸门必须在构造期而不是导出期生效。</p>
 *
 * @param workflowRunId  执行标识
 * @param traceId        请求关联标识（可与执行标识不同，且允许多执行共享一个关联）
 * @param engineInstance 引擎侧实例 id（{@code WorkflowRun.instanceId()}，用于与工单/执行记录对账）
 * @param statusSnapshot 轨迹记录的最近链态（采集器快照，可能落后于链）
 * @param currentStatus  链的当前状态（来自引擎返回值）
 * @param terminal       链是否已进入终态
 * @param nodeCount      引擎留痕的节点条数（含未达节点的 {@code NOT_REACHED}）
 * @param maxAttempts    单节点最大留痕条数（&gt;1 即发生过重试或重复推进）
 * @param totalMicros    观测到的端口调用累计耗时
 * @param slowSteps      慢步数
 * @param writeSteps     带写副作用的步数
 * @param attentionRows 需人工关注的轨迹行数
 * @param droppedBudget  因预算触顶丢弃的行数
 * @param droppedSeal    因已封存丢弃的行数
 * @param errorCode      失败结论码（无失败为 {@code NONE}）
 * @param reasonCode     末次拒绝或故障的原因码（无为 {@code NONE}）
 * @param nodeRows       逐节点视图
 */
public record WorkflowRunSummary(String workflowRunId,
                                 String traceId,
                                 String engineInstance,
                                 WorkflowStatus statusSnapshot,
                                 WorkflowStatus currentStatus,
                                 boolean terminal,
                                 int nodeCount,
                                 int maxAttempts,
                                 long totalMicros,
                                 int slowSteps,
                                 int writeSteps,
                                 int attentionRows,
                                 int droppedBudget,
                                 int droppedSeal,
                                 String errorCode,
                                 String reasonCode,
                                 List<NodeView> nodeRows) {

    /** 摘要导出列数（与 {@link #header()} 对应）。 */
    public static final int EXPORT_COLUMNS = 16;

    /** 节点明细可接受的形状（引擎给出的归一键值对）。 */
    public static final Pattern DETAIL_SHAPE = Pattern.compile("[A-Za-z0-9_=,./+-]{0,64}");

    /** 明细不合格时的退化值（可见，不是空串——空串会被误读成「引擎没给说明」）。 */
    public static final String DISCARDED = "DISCARDED";

    /** 无失败／无原因时的占位值。 */
    public static final String NONE = "NONE";

    /**
     * 逐节点视图。
     *
     * @param node     节点名
     * @param outcome  末次结论
     * @param attempts 该节点留痕条数（重试次数口径）
     * @param detail   脱敏后的节点说明
     */
    public record NodeView(String node, String outcome, int attempts, String detail) {
    }

    public WorkflowRunSummary {
        Objects.requireNonNull(nodeRows, "nodeRows");
        statusSnapshot = statusSnapshot == null ? WorkflowStatus.CREATED : statusSnapshot;
        currentStatus = currentStatus == null ? WorkflowStatus.CREATED : currentStatus;
        errorCode = errorCode == null ? NONE : errorCode;
        reasonCode = reasonCode == null ? NONE : reasonCode;
        nodeRows = List.copyOf(nodeRows);
    }

    /**
     * 由引擎返回值与采集器构造摘要。
     *
     * @param run      引擎返回的运行实例（可空——链在起点即抛时没有实例，摘要仍要能落）
     * @param recorder 本次执行的采集器
     */
    public static WorkflowRunSummary of(WorkflowRun run, FlowTraceRecorder recorder) {
        Objects.requireNonNull(recorder, "recorder");
        Map<WorkflowNode, int[]> attempts = new LinkedHashMap<>();
        Map<WorkflowNode, String> lastDetail = new LinkedHashMap<>();
        Map<WorkflowNode, NodeOutcome> lastOutcome = new LinkedHashMap<>();
        if (run != null) {
            for (var step : run.steps()) {
                int[] cell = attempts.computeIfAbsent(step.node(), k -> new int[1]);
                cell[0]++;
                lastOutcome.put(step.node(), step.outcome());
                lastDetail.put(step.node(), step.detail());
            }
        }
        List<NodeView> views = new ArrayList<>(attempts.size());
        int maxAttempts = 0;
        for (Map.Entry<WorkflowNode, int[]> e : attempts.entrySet()) {
            int count = e.getValue()[0];
            maxAttempts = Math.max(maxAttempts, count);
            views.add(new NodeView(e.getKey().name(),
                    lastOutcome.get(e.getKey()) == null ? NONE : lastOutcome.get(e.getKey()).name(),
                    count, shapedDetail(lastDetail.get(e.getKey()))));
        }
        String failureCode = NONE;
        String reason = NONE;
        for (FlowTraceRecord row : recorder.rows()) {
            if (row.attentionNeeded()) {
                failureCode = row.verdict().name();
                if (row.reasonCode() != null && !row.reasonCode().isBlank()) {
                    reason = row.reasonCode();
                }
            }
        }
        WorkflowStatus snapshot = recorder.status();
        WorkflowStatus current = run == null ? snapshot : run.status();
        return new WorkflowRunSummary(recorder.instanceRef(), recorder.traceId(),
                run == null ? NONE : run.instanceId(), snapshot, current, current.isTerminal(),
                views.size(), maxAttempts, recorder.totalElapsedMicros(), recorder.slowCount(),
                recorder.writeStepCount(), recorder.attentionCount(), recorder.droppedByBudget(),
                recorder.droppedAfterSeal(), failureCode, reason, views);
    }

    /** 表头。 */
    public static String header() {
        return "workflowRunId|traceId|engineInstance|statusSnapshot|currentStatus|terminal|nodes"
                + "|maxAttempts|totalMicros|slow|writes|attention|droppedBudget|droppedSeal|errorCode|reasonCode";
    }

    /** 节点明细表头（与 {@link NodeView} 对应）。 */
    public static String nodeHeader() {
        return "workflowRunId|node|outcome|attempts|detail";
    }

    /** 主表一行。 */
    public String tableRow() {
        return String.join("|", value(workflowRunId), value(traceId), value(engineInstance),
                statusSnapshot.name(), currentStatus.name(), String.valueOf(terminal),
                String.valueOf(nodeCount), String.valueOf(maxAttempts), String.valueOf(totalMicros),
                String.valueOf(slowSteps), String.valueOf(writeSteps), String.valueOf(attentionRows),
                String.valueOf(droppedBudget), String.valueOf(droppedSeal), errorCode, reasonCode);
    }

    /** 逐节点行。 */
    public List<String> nodeTableRows() {
        List<String> out = new ArrayList<>(nodeRows.size());
        for (NodeView v : nodeRows) {
            out.add(String.join("|", value(workflowRunId), v.node(), v.outcome(),
                    String.valueOf(v.attempts()), v.detail()));
        }
        return out;
    }

    /** 单行 JSON。 */
    public String jsonLine() {
        return "{\"workflowRunId\":\"" + workflowRunId + "\",\"traceId\":\"" + traceId
                + "\",\"engineInstance\":\"" + engineInstance + "\",\"statusSnapshot\":\""
                + statusSnapshot.name() + "\",\"currentStatus\":\"" + currentStatus.name()
                + "\",\"terminal\":" + terminal + ",\"nodes\":" + nodeCount + ",\"maxAttempts\":"
                + maxAttempts + ",\"totalMicros\":" + totalMicros + ",\"slow\":" + slowSteps
                + ",\"writes\":" + writeSteps + ",\"attention\":" + attentionRows + ",\"droppedBudget\":"
                + droppedBudget + ",\"droppedSeal\":" + droppedSeal + ",\"errorCode\":\"" + errorCode
                + "\",\"reasonCode\":\"" + reasonCode + "\"}";
    }

    /** 某节点的重试次数（无留痕返回 0）。 */
    public int attemptsOf(String nodeName) {
        for (NodeView v : nodeRows) {
            if (v.node().equals(nodeName)) {
                return v.attempts();
            }
        }
        return 0;
    }

    /** 是否发生过重试（同一节点被推进过两次以上）。 */
    boolean retried() {
        return maxAttempts > 1;
    }

    private static String shapedDetail(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        return DETAIL_SHAPE.matcher(raw).matches() ? raw : DISCARDED;
    }

    private static String value(String raw) {
        return raw == null ? NONE : raw;
    }
}
