package com.zl.d73.wftrace;

import com.zl.d73.workflow.WorkflowNode;
import com.zl.d73.workflow.WorkflowStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 单个流程实例的轨迹采集器（有界、可封存、对业务只丢行不抛错）。
 *
 * <p><b>一个实例一个采集器</b>：采集器持有该实例的 {@code traceId} 与实例锚，
 * 步骤行只追加，序号由采集器统一编号——把编号交给调用方就会得到
 * 「两个线程各自从 1 开始」的轨迹，事后无法判定谁先谁后。</p>
 *
 * <p><b>三条纪律</b>：</p>
 * <ol>
 *   <li><b>满了只丢行</b>。触顶后 {@link #isBudgetExhausted()} 为真并计数，
 *       后续 {@code record} 静默丢弃但<b>返回 null 而非抛异常</b>——
 *       观测件把自己塞进业务失败路径是本类最禁止的写法。</li>
 *   <li><b>封存后不追加</b>。实例进入终态后调用 {@link #seal()}，
 *       再来的记录同样丢弃并计入 {@link #droppedCount()}；
 *       这条纪律是「终态不可逆」在观测面的投影：轨迹不能事后被补成看起来没出过事。</li>
 *   <li><b>状态位由实例所有者写入</b>。{@link #status(WorkflowStatus)} 是采集器唯一的外部写入口，
 *       采集器自己不推断链态——推断就需要知道引擎内部，那会造出第二套状态判定。</li>
 * </ol>
 *
 * <p>线程安全：全部可变操作加锁，供并发用例复用同一实例；
 * 但这不是分布式意义上的安全，跨进程恢复请以 D70 的执行记录表为准，本类只做单次执行的观测面。</p>
 */
public final class FlowTraceRecorder {

    private final String traceId;
    private final String instanceRef;
    private final WfTraceBudget budget;
    private final List<FlowTraceRecord> rows = new ArrayList<>();

    private WorkflowStatus status = WorkflowStatus.CREATED;
    private boolean sealed;
    private int droppedByBudget;
    private int droppedAfterSeal;

    public FlowTraceRecorder(String traceId, String instanceRef, WfTraceBudget budget) {
        if (!TraceIds.isValid(traceId)) {
            throw new IllegalArgumentException("traceId 形状非法，采集器无法保证可关联");
        }
        if (instanceRef != null && !TraceIds.isValid(instanceRef)) {
            throw new IllegalArgumentException("instanceRef 形状非法");
        }
        this.traceId = traceId;
        this.instanceRef = instanceRef;
        this.budget = Objects.requireNonNull(budget, "budget");
    }

    /** 便捷构造：沿用请求上下文标识（无则新发）。 */
    public static FlowTraceRecorder forInstance(String instanceRef) {
        return new FlowTraceRecorder(TraceIds.currentOrNew(), instanceRef, WfTraceBudget.defaults());
    }

    public String traceId() {
        return traceId;
    }

    public String instanceRef() {
        return instanceRef;
    }

    public WfTraceBudget budget() {
        return budget;
    }

    /** 写入当前链态（唯一外部写入口）。 */
    public synchronized void status(WorkflowStatus next) {
        this.status = Objects.requireNonNull(next, "next");
    }

    public synchronized WorkflowStatus status() {
        return status;
    }

    /**
     * 记一条步骤观测。
     *
     * @param rawDiscarded 采集端是否丢弃了原文（异常消息、检索词、身份原值、证据引用清单）。
     *                     拒绝与故障结论必须为真，否则 {@link FlowTraceRecord} 构造期即拒。
     * @return 已入库的记录；预算耗尽或已封存时返回 {@code null}（调用方禁据此抛错）
     */
    public synchronized FlowTraceRecord record(TracedStep step,
                                               StepVerdict verdict,
                                               String outcomeCode,
                                               long elapsedMicros,
                                               String principalKind,
                                               int scopeCardinality,
                                               boolean scopeAdmin,
                                               int signalCount,
                                               boolean rawDiscarded,
                                               String reasonCode) {
        if (sealed) {
            droppedAfterSeal++;
            return null;
        }
        if (rows.size() >= budget.maxRecords()) {
            droppedByBudget++;
            return null;
        }
        FlowTraceRecord row = new FlowTraceRecord(rows.size() + 1, traceId, instanceRef, step, verdict,
                outcomeCode, status, elapsedMicros, step.dataAccess(), principalKind, scopeCardinality,
                scopeAdmin, signalCount, rawDiscarded, reasonCode);
        rows.add(row);
        return row;
    }

    /**
     * 某步骤已观测到的轮数。
     *
     * <p>计数单位是<b>步骤</b>而非节点：AUTHZ 节点上挂着 {@link TracedStep#PRINCIPAL} 与
     * {@link TracedStep#SCOPE} 两个端口步，若按节点计数，正常链路的第二步就会撞上该节点的
     * {@code maxAttempts}（通常为 1），把「链本来就这么跑」误判成越界。</p>
     */
    public synchronized int roundsOf(TracedStep step) {
        int n = 0;
        for (FlowTraceRecord r : rows) {
            if (r.step() == step) {
                n++;
            }
        }
        return n;
    }

    /** 该步骤是否已达轮数预算（达则装饰器不再放行调用，见 {@link TracingWorkflowPorts}）。 */
    public boolean roundBudgetReached(TracedStep step) {
        return roundsOf(step) >= step.maxRounds();
    }

    /** 封存轨迹（实例进终态后调用）。 */
    public synchronized void seal() {
        this.sealed = true;
    }

    public synchronized boolean isSealed() {
        return sealed;
    }

    public synchronized boolean isBudgetExhausted() {
        return rows.size() >= budget.maxRecords();
    }

    public synchronized int size() {
        return rows.size();
    }

    /** 因预算触顶被丢弃的行数。 */
    public synchronized int droppedByBudget() {
        return droppedByBudget;
    }

    /** 因已封存被丢弃的行数（审计上比预算丢弃更可疑）。 */
    public synchronized int droppedAfterSeal() {
        return droppedAfterSeal;
    }

    /** 轨迹快照（不可变副本，禁外部改写）。 */
    public synchronized List<FlowTraceRecord> rows() {
        return List.copyOf(rows);
    }

    /** 需人工关注的行数。 */
    public synchronized int attentionCount() {
        int n = 0;
        for (FlowTraceRecord r : rows) {
            if (r.attentionNeeded()) {
                n++;
            }
        }
        return n;
    }

    /** 慢步数（阈值为 0 时恒 0）。 */
    public synchronized int slowCount() {
        int n = 0;
        for (FlowTraceRecord r : rows) {
            if (r.isSlow(budget)) {
                n++;
            }
        }
        return n;
    }

    /** 最慢一步；无行返回 {@code null}。 */
    public synchronized FlowTraceRecord slowest() {
        FlowTraceRecord best = null;
        for (FlowTraceRecord r : rows) {
            if (best == null || r.elapsedMicros() > best.elapsedMicros()) {
                best = r;
            }
        }
        return best;
    }

    /** 累计耗时（各步之和，不含步间空闲）。 */
    public synchronized long totalElapsedMicros() {
        long sum = 0L;
        for (FlowTraceRecord r : rows) {
            sum += r.elapsedMicros();
        }
        return sum;
    }

    /** 写副作用步数（审计上「有几步碰过世界」的直接答案）。 */
    public synchronized int writeStepCount() {
        int n = 0;
        for (FlowTraceRecord r : rows) {
            if (r.writeEffect()) {
                n++;
            }
        }
        return n;
    }

    /** 表头 ＋ 逐行导出（交付物「事件/状态轨迹」）。 */
    public synchronized String tableExport() {
        StringBuilder sb = new StringBuilder(1_024);
        sb.append(FlowTraceRecord.header()).append('\n');
        for (FlowTraceRecord r : rows) {
            sb.append(r.tableRow()).append('\n');
        }
        return sb.toString();
    }

    /** 单行 JSON 逐行导出（交付物「可观测样例」，可直接喂日志采集器）。 */
    public synchronized String jsonExport() {
        StringBuilder sb = new StringBuilder(1_024);
        for (FlowTraceRecord r : rows) {
            sb.append(r.jsonLine()).append('\n');
        }
        return sb.toString();
    }

    /** 一行摘要（可直接进应用日志；不含任何标识原值以外的字段）。 */
    public synchronized String summaryLine() {
        return "trace=" + traceId + ",instance=" + (instanceRef == null ? "-" : instanceRef)
                + ",rows=" + rows.size() + ",attention=" + attentionCount()
                + ",slow=" + slowCount() + ",writes=" + writeStepCount()
                + ",totalMicros=" + totalElapsedMicros()
                + ",droppedBudget=" + droppedByBudget
                + ",droppedSeal=" + droppedAfterSeal
                + ",sealed=" + sealed + ",status=" + status.name();
    }

    /**
     * 导出到目录（表 ＋ JSONL ＋ 摘要三件）。
     *
     * <p>目录由调用方给出，本方法只建不删；生产上建议指向日志目录而非构建产物目录，
     * 后者会被 {@code mvn clean} 抹掉，等于把当天证据的存放绑到清理动作上。</p>
     */
    public synchronized void exportInto(Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("d73-flow-trace.md"), tableExport(), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("d73-flow-trace.jsonl"), jsonExport(), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("d73-flow-summary.txt"), summaryLine() + System.lineSeparator(),
                StandardCharsets.UTF_8);
    }
}
