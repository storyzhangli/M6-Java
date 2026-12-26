package com.zl.d73.wftrace.assembly;

import com.zl.d73.wftrace.FlowTraceRecord;
import com.zl.d73.wftrace.FlowTraceRecorder;
import com.zl.d73.wftrace.TraceIds;
import com.zl.d73.wftrace.WfTraceBudget;

import java.io.IOException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 流程轨迹登记处：把「一次请求一个采集器」这件运行期事实接进单例容器。
 *
 * <p><b>为什么需要本件</b>：{@code ServiceBackedWorkflowPorts} 在容器里是单例，而
 * {@link FlowTraceRecorder} 必须是每请求一件（否则两个并发请求的行会混进同一张表，
 * 关联号失去意义）。二者的对接不能靠「给端口加 ThreadLocal 字段」——那会把线程假设写进观测层；
 * 也不能靠「每次调用现建一个采集器」——那样五步就成了五条互不相干的轨迹。
 * 本件给出的答案是<b>显式生命周期</b>：调用方 {@code begin} 取得本次的采集器，
 * {@code finish} 封存并交还，中间的五个端口调用按请求上下文（MDC 里的关联号）定位同一件。</p>
 *
 * <p><b>保活上限与淘汰</b>：容量满时淘汰<b>最旧的已封存实例</b>；若全是未封存实例（说明有请求
 * 迟迟不 finish）则拒绝保活新实例但仍照常返回可用采集器——观测件不得因为「装不下」
 * 而让业务请求失败。淘汰数量由 {@link #evicted()} 暴露，可被日志与用例读到，
 * 于是「观测面丢了多少」本身是可观测的。</p>
 */
public final class WfTraceRegistry {

    /** 保活上限。 */
    private final int capacity;

    /** 建件预算（每个新实例都用同一份预算，取值只在装配期定一次）。 */
    private final WfTraceBudget budget;

    /** traceId → 采集器（保留插入序，淘汰先看已封存的）。 */
    private final Map<String, FlowTraceRecorder> live = new LinkedHashMap<>();

    /** 封存实例的先进先出队列（淘汰顺序的依据）。 */
    private final Deque<String> sealedOrder = new ArrayDeque<>();

    private int beginCount;
    private int evicted;
    private int refusedKeepAlive;
    private int exportFailures;
    private String lastExportFailure = "NONE";
    private int finished;

    public WfTraceRegistry(int capacity, WfTraceBudget budget) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity 须为正：" + capacity);
        }
        this.capacity = capacity;
        this.budget = Objects.requireNonNull(budget, "budget");
    }

    /**
     * 一次请求的轨迹起点。
     *
     * <p>同一关联号重复 {@code begin} 返回<b>同一采集器</b>，即使它已封存——
     * 这是幂等的前提：重试与二次进入不该把一条链拆成两张表共用一个关联号
     * （那会让跨请求关联彻底失去意义）。封存实例上的新增行由采集器自身丢弃并计数，
     * 于是「重复触发」在轨迹里表现为丢行计数，而不是表现为第二个实例。</p>
     */
    public synchronized BeginResult begin(String instanceRef) {
        String traceId = TraceIds.currentOrNew();
        beginCount++;
        FlowTraceRecorder existing = live.get(traceId);
        if (existing != null) {
            return new BeginResult(traceId, existing, true);
        }
        if (live.size() >= capacity) {
            evictOldestSealed();
        }
        if (live.size() >= capacity) {
            // 一个都没封存：拒绝保活（不占坑），但仍给调用方可用的采集器，绝不抛给业务。
            refusedKeepAlive++;
            return new BeginResult(traceId, new FlowTraceRecorder(traceId, instanceRef, budget), false);
        }
        FlowTraceRecorder recorder = new FlowTraceRecorder(traceId, instanceRef, budget);
        live.put(traceId, recorder);
        return new BeginResult(traceId, recorder, false);
    }

    /** 当前请求的采集器；无请求上下文或未 begin 时返回 null（于是端口走透传，不记不炸）。 */
    public synchronized FlowTraceRecorder current() {
        String traceId = TraceIds.current();
        return traceId == null ? null : live.get(traceId);
    }

    /** 按关联号取实例（排障入口，不依赖线程）。 */
    public synchronized FlowTraceRecorder find(String traceId) {
        return traceId == null ? null : live.get(traceId);
    }

    /** 封存并登记为可淘汰；{@code export=true} 时顺手导出该实例三件。 */
    public synchronized void finish(String traceId, boolean export, Path dir) {
        FlowTraceRecorder recorder = traceId == null ? null : live.get(traceId);
        if (recorder == null || recorder.isSealed()) {
            return;
        }
        recorder.seal();
        sealedOrder.addLast(traceId);
        finished++;
        if (export) {
            try {
                recorder.exportInto(dir);
            } catch (IOException | RuntimeException e) {
                // 导出失败不得改写链结论，也不得静默：留计数与末次原因码，由自证件/日志读出。
                exportFailures++;
                lastExportFailure = e.getClass().getSimpleName();
            }
        }
    }

    /** 淘汰一个已封存实例（无封存实例时什么也不做，交由拒绝逻辑处理）。 */
    private void evictOldestSealed() {
        String oldest = sealedOrder.pollFirst();
        if (oldest != null) {
            live.remove(oldest);
            evicted++;
        }
    }

    /** 汇总导出：一个表 ＋ 一个 JSONL（跨实例，按关联号分组顺序保持登记序）。 */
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
        Files.writeString(dir.resolve("d73-flow-aggregate.md"), aggregateTable(), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("d73-flow-aggregate.jsonl"), aggregateJsonl(), StandardCharsets.UTF_8);
        return dir;
    }

    /** 在册实例的关联号快照（保活顺序）。 */
    public synchronized List<String> traceIds() {
        return new ArrayList<>(live.keySet());
    }

    /** 全部在册摘要行（一眼看出有多少实例、各自行数与告警数）。 */
    public synchronized List<String> summaries() {
        List<String> out = new ArrayList<>(live.size());
        for (FlowTraceRecorder r : live.values()) {
            out.add(r.summaryLine());
        }
        return out;
    }

    public synchronized int size() {
        return live.size();
    }

    public int capacity() {
        return capacity;
    }

    /** 建件预算（每个新实例共用，取值只在装配期定一次）。 */
    public WfTraceBudget budget() {
        return budget;
    }

    public synchronized int beginCount() {
        return beginCount;
    }

    public synchronized int finished() {
        return finished;
    }

    public synchronized int evicted() {
        return evicted;
    }

    public synchronized int refusedKeepAlive() {
        return refusedKeepAlive;
    }

    /** 落盘失败次数（失败原因见 {@link #lastExportFailure()}）。 */
    public synchronized int exportFailures() {
        return exportFailures;
    }

    /** 末次落盘失败的异常类型名（无失败时为 {@code NONE}）。 */
    public synchronized String lastExportFailure() {
        return lastExportFailure;
    }

    /** {@code begin} 的返回值：关联号、采集器与是否重入。 */
    public record BeginResult(String traceId, FlowTraceRecorder recorder, boolean reused) {
        public BeginResult {
            Objects.requireNonNull(traceId, "traceId");
            Objects.requireNonNull(recorder, "recorder");
        }
    }
}
