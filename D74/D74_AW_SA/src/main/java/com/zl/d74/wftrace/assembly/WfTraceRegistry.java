package com.zl.d74.wftrace.assembly;

import com.zl.d74.wftrace.FlowTraceRecord;
import com.zl.d74.wftrace.FlowTraceRecorder;
import com.zl.d74.wftrace.TraceIds;
import com.zl.d74.wftrace.WfTraceBudget;
import com.zl.d74.wftrace.lifecycle.WfRunContext;
import com.zl.d74.wftrace.lifecycle.WorkflowRunIds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 流程轨迹登记处：把「一次执行一个采集器」这件运行期事实接进单例容器。
 *
 * <p><b>R3 的主键变更（任务单 P0-03）</b>：R2 以 {@code traceId} 为主键，于是
 * 「同一个请求标识的两次执行」会命中同一个采集器——重放、网关透传、客户端复用 requestId
 * 三种常见情形都会把两次执行压成一张表（第二次的行计入丢弃，事后看不出这是两次执行）。
 * 本件改为以 <b>{@link WorkflowRunIds WorkflowRunId}</b> 为主键，{@code traceId} 降级为
 * 「关联索引」：一个 traceId 可以指向多个 runId（{@link #runIdsOfTrace}），
 * 关联能力保留，独立执行不再被合并。</p>
 *
 * <p><b>为什么 {@code instanceRef} 位承载 runId</b>：轨迹行的列契约（15 位／17 列）是 R1 交付的
 * 冻结面，改名会连带导出件、守卫尺与已归档样例一起重做。本件的构造点保证
 * 「凡经登记处创建的采集器，其 {@code instanceRef} 恒等于 WorkflowRunId」，
 * 且值域带 {@value WorkflowRunIds#PREFIX} 前缀，导出件里肉眼即可与 TraceId 区分
 * （决策 D-R3-4／D-R3-5，两份交付文档同步写明）。</p>
 *
 * <p><b>线程安全边界</b>：本件所有可变操作在同一监视器内完成，{@code live} 与
 * {@link #runsByTrace} 永远同增同减——分叉一次就会出现「按 traceId 查得到、按 runId 查不到」
 * 这种无法解释的索引。容量满时只淘汰<b>已封存</b>实例（任务单 P0-02 第 5 条：
 * 淘汰进行中的采集器等于把正在跑的请求的轨迹半路扔掉）；全是未封存实例时拒绝保活
 * 但仍返回可用采集器——观测件不得因「装不下」让业务请求失败，丢了多少由计数说话。</p>
 */
public final class WfTraceRegistry {

    /** 保活上限（封存实例的可容纳数量）。 */
    private final int capacity;

    /** 建件预算（每个新实例共用，取值只在装配期定一次）。 */
    private final WfTraceBudget budget;

    /** workflowRunId → 采集器（保留插入序，淘汰按封存先后）。 */
    private final Map<String, FlowTraceRecorder> live = new LinkedHashMap<>();

    /** traceId → 该请求下的全部 runId（关联索引，不用于主键判定）。 */
    private final Map<String, List<String>> runsByTrace = new LinkedHashMap<>();

    /** 已封存实例的先进先出队列（淘汰顺序依据，只装封存过的）。 */
    private final Deque<String> sealedOrder = new ArrayDeque<>();

    private int beginCount;
    private int reusedBegin;
    private int replacedRunIds;
    private int evicted;
    private int refusedKeepAlive;
    private int exportFailures;
    private int finished;
    private String lastExportFailure = "NONE";

    public WfTraceRegistry(int capacity, WfTraceBudget budget) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity 须为正：" + capacity);
        }
        this.capacity = capacity;
        this.budget = Objects.requireNonNull(budget, "budget");
    }

    /**
     * 一次执行的轨迹起点。
     *
     * <p>同一 {@code workflowRunId} 重复调用返回<b>同一采集器</b>（含已封存的），
     * 这是幂等的落点：重复触发不该把一次执行拆成两张表。非法 runId（缺前缀／超长／空）
     * 一律由本件另发新号并计入 {@link #replacedRunIds()}——<b>不抛</b>，
     * 观测面不能因为调用方给了个怪 id 就把业务打断，但也不静默接受。</p>
     *
     * @param workflowRunId 本次执行的唯一标识（由 {@link WorkflowRunIds#newRunId()} 或业务侧带前缀值给出）
     */
    public synchronized BeginResult begin(String workflowRunId) {
        beginCount++;
        String traceId = TraceIds.currentOrNew();
        String runId = WorkflowRunIds.normalize(workflowRunId);
        if (runId == null) {
            runId = WorkflowRunIds.newRunId();
            replacedRunIds++;
        }
        FlowTraceRecorder existing = live.get(runId);
        if (existing != null) {
            reusedBegin++;
            return new BeginResult(runId, traceId, existing, true);
        }
        if (live.size() >= capacity) {
            evictOldestSealed();
        }
        if (live.size() >= capacity) {
            refusedKeepAlive++;
            return new BeginResult(runId, traceId, newRecorder(traceId, runId), false);
        }
        FlowTraceRecorder recorder = newRecorder(traceId, runId);
        live.put(runId, recorder);
        indexTrace(traceId, runId);
        return new BeginResult(runId, traceId, recorder, false);
    }

    /**
     * 当前线程上下文对应的采集器。
     *
     * @return 未绑定执行标识或未 {@code begin} 时返回 {@code null}（端口据此透传，不记不炸）
     */
    public synchronized FlowTraceRecorder current() {
        String runId = WfRunContext.current();
        return runId == null ? null : live.get(runId);
    }

    /** 按执行标识取实例（排障与审计查询入口，不依赖线程）。 */
    public synchronized FlowTraceRecorder find(String workflowRunId) {
        return workflowRunId == null ? null : live.get(workflowRunId);
    }

    /** 某请求标识下的全部执行标识（P0-03 的「允许关联但不合并」的直接体现）。 */
    public synchronized List<String> runIdsOfTrace(String traceId) {
        List<String> runs = traceId == null ? null : runsByTrace.get(traceId);
        return runs == null ? List.of() : List.copyOf(runs);
    }

    /** 封存并登记为可淘汰；{@code export=true} 时顺手导出该实例三件。 */
    public synchronized void finish(String workflowRunId, boolean export, Path dir) {
        FlowTraceRecorder recorder = workflowRunId == null ? null : live.get(workflowRunId);
        if (recorder == null || recorder.isSealed()) {
            return;
        }
        recorder.seal();
        sealedOrder.addLast(workflowRunId);
        finished++;
        if (export) {
            try {
                recorder.exportInto(dir);
            } catch (IOException | RuntimeException e) {
                // 导出失败不得改写链结论，也不得静默：留计数与末次原因，由自证件/日志读出。
                exportFailures++;
                lastExportFailure = e.getClass().getSimpleName();
            }
        }
    }

    /** 淘汰一个已封存实例（未封存实例永不淘汰，交由拒绝保活逻辑处理）。 */
    private void evictOldestSealed() {
        String oldest = sealedOrder.pollFirst();
        if (oldest == null) {
            return;
        }
        FlowTraceRecorder removed = live.remove(oldest);
        evicted++;
        if (removed != null) {
            unindexTrace(removed.traceId(), oldest);
        }
    }

    private void indexTrace(String traceId, String runId) {
        runsByTrace.computeIfAbsent(traceId, k -> new ArrayList<>(2)).add(runId);
    }

    private void unindexTrace(String traceId, String runId) {
        List<String> runs = runsByTrace.get(traceId);
        if (runs == null) {
            return;
        }
        for (Iterator<String> it = runs.iterator(); it.hasNext(); ) {
            if (it.next().equals(runId)) {
                it.remove();
                break;
            }
        }
        if (runs.isEmpty()) {
            runsByTrace.remove(traceId);
        }
    }

    private FlowTraceRecorder newRecorder(String traceId, String runId) {
        return new FlowTraceRecorder(traceId, runId, budget);
    }

    /** 汇总导出：一个表 ＋ 一个 JSONL（跨实例，按登记顺序）。 */
    public synchronized String aggregateTable() {
        StringBuilder sb = new StringBuilder(4_096);
        sb.append(FlowTraceRecord.header()).append('\n');
        for (FlowTraceRecorder r : live.values()) {
            for (FlowTraceRecord row : r.rows()) {
                sb.append(row.tableRow()).append('\n');
            }
        }
        return sb.toString();
    }

    /** 汇总导出（JSONL）。 */
    public synchronized String aggregateJsonl() {
        StringBuilder sb = new StringBuilder(4_096);
        for (FlowTraceRecorder r : live.values()) {
            sb.append(r.jsonExport());
        }
        return sb.toString();
    }

    /** 落盘汇总两件，返回目录本身（便于日志给出可点路径）。 */
    public synchronized Path exportAggregate(Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("d74-flow-aggregate.md"), aggregateTable(), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("d74-flow-aggregate.jsonl"), aggregateJsonl(), StandardCharsets.UTF_8);
        return dir;
    }

    /** 在册实例的执行标识快照（登记顺序）。 */
    public synchronized List<String> runIds() {
        return new ArrayList<>(live.keySet());
    }

    /** 在册实例的关联号快照（与 {@link #runIds()} 同序，用于「一个请求多个执行」核对）。 */
    public synchronized List<String> traceIds() {
        List<String> out = new ArrayList<>(live.size());
        for (FlowTraceRecorder r : live.values()) {
            out.add(r.traceId());
        }
        return out;
    }

    /** 全部在册摘要行。 */
    public synchronized List<String> summaries() {
        List<String> out = new ArrayList<>(live.size());
        for (FlowTraceRecorder r : live.values()) {
            out.add(r.summaryLine());
        }
        return out;
    }

    /** 在册且<b>未封存</b>的实例数（并发用例据此证明淘汰没有碰进行中的请求）。 */
    public synchronized int runningCount() {
        int n = 0;
        for (FlowTraceRecorder r : live.values()) {
            if (!r.isSealed()) {
                n++;
            }
        }
        return n;
    }

    public synchronized int size() {
        return live.size();
    }

    public int capacity() {
        return capacity;
    }

    public WfTraceBudget budget() {
        return budget;
    }

    public synchronized int beginCount() {
        return beginCount;
    }

    /** 因 runId 已在册而复用的次数（重复触发的直接计数）。 */
    public synchronized int reusedBegin() {
        return reusedBegin;
    }

    /** 因入站 runId 形状非法而被本件另发新号的次数（越界可见，不静默）。 */
    public synchronized int replacedRunIds() {
        return replacedRunIds;
    }

    public synchronized int evicted() {
        return evicted;
    }

    public synchronized int refusedKeepAlive() {
        return refusedKeepAlive;
    }

    public synchronized int finished() {
        return finished;
    }

    public synchronized int exportFailures() {
        return exportFailures;
    }

    public synchronized String lastExportFailure() {
        return lastExportFailure;
    }

    /**
     * {@code begin} 的返回值。
     *
     * @param workflowRunId 本次执行标识（恒合法，非法入参已被本件另发新号替换）
     * @param traceId       本次请求关联标识（采集器持有一份，两者可以不同）
     * @param recorder      本次执行的采集器
     * @param reused        是否复用已在册实例
     */
    public record BeginResult(String workflowRunId, String traceId, FlowTraceRecorder recorder, boolean reused) {
        public BeginResult {
            Objects.requireNonNull(workflowRunId, "workflowRunId");
            Objects.requireNonNull(traceId, "traceId");
            Objects.requireNonNull(recorder, "recorder");
        }

        /** 兼容 R2 调用位的读取名（列语义即执行标识，见 D-R3-4）。 */
        public String instanceRef() {
            return workflowRunId;
        }
    }
}
