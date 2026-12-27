package com.zl.d74.wftrace;

import com.zl.d74.access.AuthContext;
import com.zl.d74.access.PermissionScope;
import com.zl.d74.wftrace.FlowTraceRecord;
import com.zl.d74.wftrace.FlowTraceRecorder;
import com.zl.d74.wftrace.StepVerdict;
import com.zl.d74.wftrace.TracedStep;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowRequest;

import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 端口装饰器：把 {@link WorkflowPorts} 的五个方法变成<b>可观测且有轮数闸门</b>的调用。
 *
 * <p><b>为什么用装饰器而不是改引擎</b>：链层已有尺子钉住引擎件（件数、无系统时钟、端口唯一入口），
 * 其中「链上无系统时钟」那条明令 {@code DeviceIssueWorkflow} 与适配器不得取
 * {@code System.currentTimeMillis/nanoTime}——而耗时统计天然要取时钟。
 * 把计时写进链里，要么破那把尺，要么为它开豁免，两者都比本方案贵。
 * 装饰器在<b>链外</b>包住端口：链一行不改、观测全拿到，时钟注入点集中在此
 * （生产传 {@code () -> System.nanoTime() / 1000L}，测试传固定序列）。</p>
 *
 * <p><b>本层承担的两条安全职责</b>：</p>
 * <ol>
 *   <li><b>脱敏发生在采集点，不在导出点</b>。异常原文（常含 SQL、连接串、主体标识）
 *       一律不落轨迹，只记 {@link #PORT_THROWN} 这一封闭码，然后原样重抛。
 *       「先记下来再脱敏」要求脱敏器认得所有敏感形态，漏一种泄一次；
 *       本层压根没有能放原文的字段（见 {@link FlowTraceRecord} 的封闭形状闸门）。
 *       上游 {@code note}／{@code keySource} 一类字段虽然是业务给的「短码」，
 *       但契约没规定它必须是字面码，故一律过 {@link #closedOr} 折算：不合格就退到固定码，
 *       绝不因为「来自内部件」就假定它安全。</li>
 *   <li><b>轮数闸门取节点契约的 {@code maxAttempts}</b>（在册值：AUTHZ／RESOLVE／APPROVAL 为 1，
 *       EVIDENCE 为 2）。超限后<b>不再调用被装饰端口</b>，直接返回拒绝形态——
 *       这是 D68「达上限即终止、禁无限循环」在观测层的落点：没有它，
 *       重试一旦成环，观测面只会看到一条无限长的轨迹。</li>
 * </ol>
 *
 * <p>拒绝形态取<b>已有的封闭取值</b>，不新增枚举位：身份步落 {@code INVALID}、检索步落
 * {@code DENIED}、建单步落 {@code REJECTED}、裁决步落 {@code DENIED}——
 * 都是端口契约里本来就有的结论，链层失败分支照常走，不需要为本代改判定表。</p>
 *
 * <p><b>{@code scopeOf} 不设闸门</b>：它无外部副作用、被引擎单次调用，
 * 一旦在这里返回 {@code null} 会把「拒绝」变成下游空指针，失去 fail-closed 的可判定性。
 * 该步只记不拦，注记写在方法上。</p>
 */
public final class TracingWorkflowPorts implements WorkflowPorts {

    /** 轮数越界的封闭原因码。 */
    public static final String ROUND_BUDGET_EXCEEDED = "ROUND_BUDGET_EXCEEDED";

    /** 端口抛异常的封闭原因码（原文禁入轨迹）。 */
    public static final String PORT_THROWN = "PORT_THROWN";

    /** 端口返回空对象的封闭原因码。 */
    public static final String NO_RESOLUTION = "NO_RESOLUTION";

    /** 可见域不可用的封闭原因码。 */
    public static final String SCOPE_UNAVAILABLE = "SCOPE_UNAVAILABLE";

    /** 上游文本位不合格时的折算码（保证 reason 列永远是封闭字面）。 */
    public static final String RAW_UNSHAPED = "RAW_UNSHAPED";

    private final WorkflowPorts delegate;
    private final FlowTraceRecorder recorder;
    private final LongSupplier microClock;

    /** 最近一次身份结论名（可为 null，表示本实例尚未解析身份）。 */
    private String principalKind;

    /**
     * @param delegate   被装饰的真实端口
     * @param recorder   本实例的轨迹采集器
     * @param microClock 微秒时钟
     */
    public TracingWorkflowPorts(WorkflowPorts delegate, FlowTraceRecorder recorder, LongSupplier microClock) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.recorder = Objects.requireNonNull(recorder, "recorder");
        this.microClock = Objects.requireNonNull(microClock, "microClock");
    }

    /** 采集器（导出与断言入口）。 */
    public FlowTraceRecorder recorder() {
        return recorder;
    }

    // ───────────────────────────── 身份解析 ─────────────────────────────

    @Override
    public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
        if (recorder.roundBudgetReached(TracedStep.PRINCIPAL)) {
            recordRefused(TracedStep.PRINCIPAL, StepVerdict.DENIED, ROUND_BUDGET_EXCEEDED);
            return PrincipalResolution.invalid(ROUND_BUDGET_EXCEEDED);
        }
        long start = microClock.getAsLong();
        PrincipalResolution result;
        try {
            result = delegate.resolvePrincipal(request);
        } catch (RuntimeException thrown) {
            // 异常原文里常有连接串、主体标识与 SQL 片段：只记封闭码，随后原样重抛。
            recordRefused(TracedStep.PRINCIPAL, StepVerdict.FAILURE, PORT_THROWN);
            throw thrown;
        }
        long cost = elapsed(start);
        if (result == null) {
            recordRefused(TracedStep.PRINCIPAL, StepVerdict.FAILURE, NO_RESOLUTION);
            return PrincipalResolution.backendFail(NO_RESOLUTION);
        }
        StepVerdict verdict = switch (result.status()) {
            case RESOLVED -> StepVerdict.PROCEED;
            case ANONYMOUS, INVALID -> StepVerdict.DENIED;
            case BACKEND_FAIL -> StepVerdict.FAILURE;
        };
        // 身份步的可见域恒为 0：此刻还没取域，记任何数都是替下游编造事实。
        // rawDiscarded=true 的含义是「主体对象（userId／tenantId／deptId）在此被丢弃，只留结论名」，
        // 这正是「身份不随轨迹外泄」的可断言形式。
        this.principalKind = result.status().name();
        recorder.record(TracedStep.PRINCIPAL, verdict, result.status().name(), cost,
                result.status().name(), 0, false, 0, true,
                verdict == StepVerdict.PROCEED ? null : closedOr(result.reasonCode(), RAW_UNSHAPED));
        return result;
    }

    // ───────────────────────────── 可见域取源 ─────────────────────────────

    /**
     * 只记不拦（见类注记）。轨迹里只留<b>设备条数与管理域标志</b>，
     * 租户／部门／设备标识原值一律不落——可见域本身就是权限边界，写进日志等于把边界交给日志读者。
     */
    @Override
    public PermissionScope scopeOf(AuthContext context) {
        long start = microClock.getAsLong();
        PermissionScope scope;
        try {
            scope = delegate.scopeOf(context);
        } catch (RuntimeException thrown) {
            recordRefused(TracedStep.SCOPE, StepVerdict.FAILURE, PORT_THROWN);
            throw thrown;
        }
        long cost = elapsed(start);
        if (scope == null) {
            recordRefused(TracedStep.SCOPE, StepVerdict.FAILURE, SCOPE_UNAVAILABLE);
            return null;
        }
        recorder.record(TracedStep.SCOPE, StepVerdict.PROCEED, "SCOPED", cost,
                principalKind, scope.deviceScopes().size(), scope.admin(),
                scope.deviceScopes().size(), true, null);
        return scope;
    }

    // ───────────────────────────── 证据检索 ─────────────────────────────

    @Override
    public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
        if (recorder.roundBudgetReached(TracedStep.EVIDENCE)) {
            recordRefused(TracedStep.EVIDENCE, StepVerdict.DENIED, ROUND_BUDGET_EXCEEDED);
            return new EvidenceResolution(EvidenceStatus.DENIED, 0, List.of(), ROUND_BUDGET_EXCEEDED);
        }
        long start = microClock.getAsLong();
        EvidenceResolution result;
        try {
            result = delegate.retrieveEvidence(query, context);
        } catch (RuntimeException thrown) {
            recordRefused(TracedStep.EVIDENCE, StepVerdict.FAILURE, PORT_THROWN);
            throw thrown;
        }
        long cost = elapsed(start);
        if (result == null) {
            recordRefused(TracedStep.EVIDENCE, StepVerdict.FAILURE, NO_RESOLUTION);
            return EvidenceResolution.backendFail(NO_RESOLUTION);
        }
        StepVerdict verdict = switch (result.status()) {
            case HIT -> StepVerdict.PROCEED;
            case EMPTY -> StepVerdict.EMPTY;
            case DENIED -> StepVerdict.DENIED;
            case BACKEND_FAIL -> StepVerdict.FAILURE;
        };
        // 命中时同样声明 rawDiscarded：证据引用清单（refs）禁入轨迹——它能反查文档标识与库面坐标。
        // scopeCardinality 此位恒 0：本步产出的是命中数，把它填到可见域列会让两列语义互相污染。
        recorder.record(TracedStep.EVIDENCE, verdict, result.status().name(), cost,
                principalKind, 0, false, verdict == StepVerdict.PROCEED ? result.hitCount() : 0,
                true, verdict == StepVerdict.PROCEED ? null : closedOr(result.note(), RAW_UNSHAPED));
        return result;
    }

    // ───────────────────────────── 草稿落键 ─────────────────────────────

    @Override
    public DraftResult writeDraft(DraftCommand command, AuthContext context) {
        if (recorder.roundBudgetReached(TracedStep.DRAFT)) {
            recordRefused(TracedStep.DRAFT, StepVerdict.DENIED, ROUND_BUDGET_EXCEEDED);
            return new DraftResult(WriteVerdict.REJECTED, null, null, false, null);
        }
        long start = microClock.getAsLong();
        DraftResult result;
        try {
            result = delegate.writeDraft(command, context);
        } catch (RuntimeException thrown) {
            recordRefused(TracedStep.DRAFT, StepVerdict.FAILURE, PORT_THROWN);
            throw thrown;
        }
        long cost = elapsed(start);
        if (result == null) {
            recordRefused(TracedStep.DRAFT, StepVerdict.FAILURE, NO_RESOLUTION);
            return new DraftResult(WriteVerdict.BACKEND_FAIL, null, null, false, null);
        }
        StepVerdict verdict = switch (result.verdict()) {
            case CREATED -> StepVerdict.PROCEED;
            case DUPLICATE_HIT -> StepVerdict.CONFLICT;
            case REJECTED -> StepVerdict.DENIED;
            case BACKEND_FAIL -> StepVerdict.FAILURE;
        };
        // draftId／draftStateName／keySource 三个原值全不落轨迹：草稿标识可反查主体，
        // 键来源暴露锚算法。keySource 只在「非成功」分支作为原因线索折算后入 reason 列。
        recorder.record(TracedStep.DRAFT, verdict, result.verdict().name(), cost,
                principalKind, 0, false, verdict == StepVerdict.PROCEED ? 1 : 0, true,
                verdict == StepVerdict.PROCEED ? null : closedOr(result.keySource(), RAW_UNSHAPED));
        return result;
    }

    // ───────────────────────────── 人工裁决 ─────────────────────────────

    @Override
    public ApprovalResult decideApproval(ApprovalCommand command) {
        if (recorder.roundBudgetReached(TracedStep.APPROVAL)) {
            recordRefused(TracedStep.APPROVAL, StepVerdict.DENIED, ROUND_BUDGET_EXCEEDED);
            return new ApprovalResult(ApprovalVerdict.DENIED, null, null);
        }
        long start = microClock.getAsLong();
        ApprovalResult result;
        try {
            result = delegate.decideApproval(command);
        } catch (RuntimeException thrown) {
            recordRefused(TracedStep.APPROVAL, StepVerdict.FAILURE, PORT_THROWN);
            throw thrown;
        }
        long cost = elapsed(start);
        if (result == null) {
            recordRefused(TracedStep.APPROVAL, StepVerdict.FAILURE, NO_RESOLUTION);
            return new ApprovalResult(ApprovalVerdict.BACKEND_FAIL, null, null);
        }
        StepVerdict verdict = switch (result.verdict()) {
            case ALLOWED -> StepVerdict.PROCEED;
            case DENIED -> StepVerdict.DENIED;
            case CONFLICT -> StepVerdict.CONFLICT;
            case BACKEND_FAIL -> StepVerdict.FAILURE;
        };
        // auditId 禁入轨迹：审计标识可反查审批人，属身份面；resultCodeName 是既有码的字面名，可留。
        recorder.record(TracedStep.APPROVAL, verdict, result.verdict().name(), cost,
                principalKind, 0, false, verdict == StepVerdict.PROCEED ? 1 : 0, true,
                closedOr(result.resultCodeName(), RAW_UNSHAPED));
        return result;
    }

    // ───────────────────────────── 支撑 ─────────────────────────────

    /** 拒绝／故障行的统一登记：可见域与产出恒 0，原文声明已丢弃。 */
    private void recordRefused(TracedStep step, StepVerdict verdict, String reason) {
        recorder.record(step, verdict, null, 0L, principalKind, 0, false, 0, true, closedOr(reason, RAW_UNSHAPED));
    }

    private long elapsed(long start) {
        long delta = microClock.getAsLong() - start;
        // 时钟回拨或固定序列取尽时不得造出负耗时（构造期也会拒，这里先归零以便定位）。
        return delta < 0L ? 0L : delta;
    }

    /** 上游文本位的封闭化：形状不合就退到固定码，绝不因「来自内部件」而假定安全。 */
    private static String closedOr(String raw, String fallback) {
        return raw != null && FlowTraceRecord.CODE_SHAPE.matcher(raw).matches() ? raw : fallback;
    }
}
