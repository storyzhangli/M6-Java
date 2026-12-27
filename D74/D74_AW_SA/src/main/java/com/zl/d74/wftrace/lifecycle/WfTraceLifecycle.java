package com.zl.d74.wftrace.lifecycle;

import com.zl.d74.access.AuthContext;
import com.zl.d74.wftrace.FlowTraceRecorder;
import com.zl.d74.wftrace.TraceIds;
import com.zl.d74.wftrace.assembly.WfTraceRegistry;
import com.zl.d74.wftrace.assembly.WfTraceScopedPorts;
import com.zl.d74.wftrace.audit.SecurityAuditEntry;
import com.zl.d74.wftrace.audit.SecurityAuditLedger;
import com.zl.d74.wftrace.lifecycle.WfRunContext;
import com.zl.d74.wftrace.lifecycle.WorkflowRunIds;
import com.zl.d74.wftrace.lifecycle.WorkflowRunSummary;
import com.zl.d74.workflow.WorkflowRun;
import com.zl.d74.workflow.WorkflowStatus;

import java.nio.file.Path;

/**
 * 工作流执行的观测生命周期（任务单 P0-01 的编排件）。
 *
 * <p><b>它承担的是「一次执行的观测开闭」这一件事</b>：绑定执行标识 → 建轨迹实例 →
 * 期间允许上报链态 → 结束时封存（并按配置导出）→ 释放装饰器缓存槽 → 清 MDC。
 * 之所以做成独立件而不是塞进端口：端口只在<b>被调用时</b>存在，而链的异常路径、
 * 提前返回、以及「引擎抛了但链态已推进」这些情形都必须由<b>调用方</b>的
 * try/finally 负责——写在端口里就永远漏掉最外面那一层。</p>
 *
 * <p><b>三条不变量，逐条有用例</b>：</p>
 * <ol>
 *   <li><b>观测缺席不影响业务</b>：{@code registry} 允许为 null（观测开关关闭），
 *       此时本件全部动作退化为直通，业务返回值与未接入时逐位一致（V-3）；</li>
 *   <li><b>观测自身失败不改变业务结果，但必须可观测</b>：内部每个观测动作都在
 *       try/catch 内，异常计入 {@link #observationFailures()} 与
 *       {@link #lastObservationFailure()}，绝不冒泡（V-2／V-8）；</li>
 *   <li><b>任何路径都会清理</b>：{@link Scope#close()} 在 finally 语义下被调用，
 *       异常、提前返回、业务失败三类出口都封存并清键（V-2）。</li>
 * </ol>
 *
 * <p><b>链态上报为何放在这里（对应 R2 遗留 Q-R2-2）</b>：引擎推进状态时不调用观测层，
 * 本代仍不改 {@code workflow} 包（G-01 钉 15 件、G-10 钉引擎禁读时钟）。
 * 因此由门面在链返回后 {@code recorder.status(run.status())} 补一次上报，
 * 并在 {@link Scope#publish(WorkflowRun)} 里生成运行摘要——
 * 摘要的 {@code statusSnapshot} 与 {@code currentStatus} 分列，
 * 让「快照落后」这件事在导出件里可见，而不是被抹平。</p>
 */
public final class WfTraceLifecycle {

    /** 登记处；null＝观测关闭。 */
    private final WfTraceRegistry registry;

    /** 被观测面包住的端口（用于结束时释放缓存槽）；null＝无观测面。 */
    private final WfTraceScopedPorts scopedPorts;

    /** 审计账本；null＝不记审计（观测关闭或独立关闭）。 */
    private final SecurityAuditLedger auditLedger;

    /** 封存时是否落盘导出。 */
    private final boolean export;

    /** 导出目录。 */
    private final Path exportDir;

    private int observationFailures;
    private String lastObservationFailure = "NONE";

    public WfTraceLifecycle(WfTraceRegistry registry,
                            WfTraceScopedPorts scopedPorts,
                            SecurityAuditLedger auditLedger,
                            boolean export,
                            Path exportDir) {
        this.registry = registry;
        this.scopedPorts = scopedPorts;
        this.auditLedger = auditLedger;
        this.export = export;
        this.exportDir = exportDir;
    }

    /** 观测是否启用（登记处与端口壳同时在场才算启用）。 */
    public boolean observationEnabled() {
        return registry != null && scopedPorts != null;
    }

    /** 审计是否启用。 */
    public boolean auditEnabled() {
        return auditLedger != null;
    }

    /**
     * 开启一次执行的作用域。
     *
     * <p>即使观测关闭也返回可用对象——调用方无需写两套分支，
     * 「没有观测」是它不该关心的事。</p>
     */
    public Scope open(String workflowRunId, AuthContext subject) {
        String runId = WorkflowRunIds.normalize(workflowRunId);
        if (runId == null) {
            runId = WorkflowRunIds.newRunId();
        }
        WfRunContext.Scope context = WfRunContext.bind(runId);
        FlowTraceRecorder recorder = null;
        String traceId = TraceIds.currentOrNew();
        if (registry != null) {
            try {
                recorder = registry.begin(runId).recorder();
            } catch (RuntimeException e) {
                failSafely(e);
            }
        }
        Scope scope = new Scope(runId, traceId, recorder, context, subject);
        if (auditLedger != null) {
            try {
                // 资源位直接用执行标识本身（不摘要）：审计与轨迹必须能按同一个锚并表。
                // 摘要化留给设备号、草稿键一类业务原值——它们既不能入审计，又需要「同一资源可辨认」。
                auditLedger.allow(runId, traceId, SecurityAuditEntry.AuditAction.WORKFLOW_START,
                        SecurityAuditEntry.ResourceType.WORKFLOW_RUN,
                        runId, "TRACE_OPENED", subject);
            } catch (RuntimeException e) {
                failSafely(e);
            }
        }
        return scope;
    }

    public int observationFailures() {
        return observationFailures;
    }

    public String lastObservationFailure() {
        return lastObservationFailure;
    }

    /** 一次执行的观测作用域（必须在 finally／try-with-resources 里关闭）。 */
    public final class Scope implements AutoCloseable {

        private final String workflowRunId;
        private final String traceId;
        private final FlowTraceRecorder recorder;
        private final WfRunContext.Scope context;
        private final AuthContext subject;

        private WorkflowRunSummary summary;
        private boolean closed;
        private String finishReason = "NOT_FINISHED";
        private SecurityAuditEntry.Decision finishDecision = SecurityAuditEntry.Decision.ALLOW;

        private Scope(String workflowRunId, String traceId, FlowTraceRecorder recorder,
                      WfRunContext.Scope context, AuthContext subject) {
            this.workflowRunId = workflowRunId;
            this.traceId = traceId;
            this.recorder = recorder;
            this.context = context;
            this.subject = subject;
        }

        /** 本次是否真的有轨迹在场（观测关闭或建件失败时为 false）。 */
        public boolean observed() {
            return recorder != null;
        }

        /** 供端口/门面读取的关联号。 */
        public String traceId() {
            return traceId;
        }

        /** 执行标识。 */
        public String workflowRunId() {
            return workflowRunId;
        }

        /** 上报链态（唯一的状态写入口，null 忽略）。 */
        public void reportStatus(WorkflowStatus status) {
            if (recorder == null || status == null) {
                return;
            }
            try {
                recorder.status(status);
            } catch (RuntimeException e) {
                failSafely(e);
            }
        }

        /** 由链返回值生成运行摘要（同时把链态补报给采集器）。 */
        public WorkflowRunSummary publish(WorkflowRun run) {
            if (recorder == null) {
                return null;
            }
            try {
                if (run != null) {
                    recorder.status(run.status());
                }
                summary = WorkflowRunSummary.of(run, recorder);
                return summary;
            } catch (RuntimeException e) {
                failSafely(e);
                return null;
            }
        }

        /** 标记本次执行以失败/拒绝收口（影响审计的 decision，不改业务返回值）。 */
        public void markDenied(String reasonCode) {
            this.finishDecision = SecurityAuditEntry.Decision.DENY;
            this.finishReason = reasonCode == null ? "DENIED" : reasonCode;
        }

        /** 收口原因码（放行路径也需给出依据，禁「无原因完成」）。 */
        public void markFinished(String reasonCode) {
            this.finishReason = reasonCode == null ? "COMPLETED" : reasonCode;
        }

        /** 已生成的摘要（未生成时为 null）。 */
        public WorkflowRunSummary summary() {
            return summary;
        }

        /** 是否已关闭（重复关闭无副作用，供幂等用例断言）。 */
        public boolean isClosed() {
            return closed;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (summary == null) {
                publish(null);
            }
            if (recorder != null) {
                try {
                    // 封存前先补一次链态：close() 常在 catch 里被调用，此时链可能已进终态。
                    registry.finish(workflowRunId, export, exportDir);
                } catch (RuntimeException e) {
                    failSafely(e);
                }
            }
            if (scopedPorts != null) {
                try {
                    scopedPorts.release(workflowRunId);
                } catch (RuntimeException e) {
                    failSafely(e);
                }
            }
            if (auditLedger != null) {
                try {
                    auditLedger.append(workflowRunId, traceId,
                            SecurityAuditEntry.AuditAction.WORKFLOW_FINISH,
                            SecurityAuditEntry.ResourceType.WORKFLOW_RUN,
                            // 与开链一致：执行标识本身即锚值，摘要化会让审计与轨迹无法按同一键并表。
                            workflowRunId,
                            finishDecision, finishReason, subject);
                } catch (RuntimeException e) {
                    failSafely(e);
                }
            }
            context.close();
        }
    }

    /**
     * 收口原因码（链态 → 审计原因码的唯一映射位）。
     *
     * <p>刻意放在生命周期件而不是审计件：只有这里同时知道「链态」与「本次是否有轨迹」，
     * 复制到审计层就会长出第二套判定。</p>
     */
    public static String reasonOf(WorkflowStatus status) {
        if (status == null) {
            return "NO_RUN";
        }
        return switch (status) {
            case ANSWERED, APPROVED -> "COMPLETED";
            case AWAITING_APPROVAL -> "NEEDS_HUMAN";
            case REJECTED_BY_APPROVER -> "APPROVER_REJECTED";
            case ACCESS_DENIED -> "ACCESS_DENIED";
            case ABORTED_INPUT -> "INPUT_REJECTED";
            case ABORTED_BACKEND -> "BACKEND_FAIL";
            case IN_PROGRESS -> "IN_PROGRESS";
            case CREATED -> "NOT_STARTED";
        };
    }

    /**
     * 链态是否属于「平台拒绝」（决定审计 decision=DENY）。
     *
     * <p><b>口径刻意收窄</b>：只有<b>安全与入参闸门</b>造成的终止才算 DENY——
     * {@code ACCESS_DENIED}（鉴权或可见域拒）与 {@code ABORTED_INPUT}（入参闸门拒）。
     * 两类链态刻意排除在外：</p>
     * <ul>
     *   <li>{@code REJECTED_BY_APPROVER}——那是<b>人</b>的裁决，不是平台的授权判定。
     *       混进 DENY 会让「平台拒绝率」里掺进业务通过率的分母，安全侧看这条线就没意义了；</li>
     *   <li>{@code ABORTED_BACKEND}——那是可用性问题，不是授权决定。
     *       它的证据价值全在 {@code reasonCode}（{@code BACKEND_FAIL}）与轨迹行上。</li>
     * </ul>
     * <p>两者的 reasonCode 仍然独立可辨（见 {@link #reasonOf}），收窄只影响 decision 一位。</p>
     */
    public static boolean deniedStatus(WorkflowStatus status) {
        return status == WorkflowStatus.ACCESS_DENIED || status == WorkflowStatus.ABORTED_INPUT;
    }

    /**
     * 观测面失败的唯一收口位：<b>计数＋可定位原因，绝不向业务抛</b>。
     *
     * <p>原因串刻意带上异常消息——只留类型名（{@code IllegalStateException}）在事故现场等于没留：
     * 全仓几十处会抛这个类型，运维无法据此定位是时钟、盘还是别的。
     * 这里仍然<b>不记堆栈</b>：观测件的失败若把栈打进日志，一次故障就能把日志本身刷爆。</p>
     */
    private void failSafely(RuntimeException e) {
        observationFailures++;
        String message = e.getMessage();
        lastObservationFailure = message == null || message.isBlank()
                ? e.getClass().getSimpleName()
                : e.getClass().getSimpleName() + ": " + message;
    }
}
