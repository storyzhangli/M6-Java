package com.zl.d73.wftrace.assembly;

import com.zl.d73.access.AuthContext;
import com.zl.d73.access.PermissionScope;
import com.zl.d73.wftrace.FlowTraceRecorder;
import com.zl.d73.wftrace.TracingWorkflowPorts;
import com.zl.d73.workflow.ServiceBackedWorkflowPorts;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowRequest;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * 容器形态的可观测端口：单例 Bean，按<b>执行标识</b>分派到各自的采集器。
 *
 * <p><b>要解决的真问题</b>：{@code ServiceBackedWorkflowPorts} 在容器里是单例，而轨迹必须
 * 每执行一件。若在端口方法里「每次调用现建采集器」，五个端口调用就成了五条互不相干的轨迹；
 * 若把采集器做成实例字段，两个并发请求会互相覆写。</p>
 *
 * <p><b>R3 的并发缺陷修复（任务单 P0-02）</b>：R2 的 {@code bound} 是
 * {@code LinkedHashMap}，且热路径 {@code view()} <b>没有</b>与 {@code release()} 等
 * 方法共用监视器——并发的 {@code get/put/iterator.remove} 会破坏 LinkedHashMap 的双向链表，
 * 表现为丢条目、size 失真，最坏时迭代不终止。本件的边界重新划定为：</p>
 * <ol>
 *   <li>容器改 {@link ConcurrentHashMap}，读路径无锁；</li>
 *   <li>登记处的同步临界区只用于取回采集器引用，<b>取回后即释放</b>，
 *       因此不存在「持本件锁再取登记处锁」的交叉持锁，也就没有死锁序；</li>
 *   <li>缓存项记录「装饰器 ↔ 采集器」的<b>身份对</b>，采集器换了对象即视为失效——
 *       否则淘汰后同 runId 重新建实例时，旧装饰器指向已封存采集器，
 *       会把整条新轨迹静默丢成「丢弃计数」；</li>
 *   <li>腾位只清<b>已封存</b>项，绝不淘汰进行中的请求；</li>
 *   <li>槽位不足时不排队、不拒绝业务：为该次调用建一个不入缓存的临时装饰器并计数
 *       （宁丢一位完整性，不丢整条轨迹）。</li>
 * </ol>
 *
 * <p><b>装饰器为何必须缓存复用</b>：{@link TracingWorkflowPorts} 持有「最近一次身份结论」，
 * 用于把后续步骤的身份位填成真实值。每调用新建会让 {@code SCOPE}／{@code EVIDENCE}／
 * {@code DRAFT}／{@code APPROVAL} 四行的主体位退化为空——这不是性能取舍，是功能必需。</p>
 *
 * <p><b>未绑定执行上下文的调用</b>：直接透传生产端口，一行不记、一次不炸。</p>
 */
public final class WfTraceScopedPorts implements WorkflowPorts {

    private final WorkflowPorts production;
    private final WfTraceRegistry registry;
    private final LongSupplier microClock;

    /** workflowRunId → 「采集器身份 ＋ 装饰器」对（并发安全容器，读路径无锁）。 */
    private final Map<String, Bound> bound = new ConcurrentHashMap<>();

    private final AtomicInteger bypassed = new AtomicInteger();

    /** 因同 runId 换过采集器而丢弃旧装饰器的次数（淘汰后重入的可观测证据）。 */
    private final AtomicInteger staleReplacements = new AtomicInteger();

    public WfTraceScopedPorts(WorkflowPorts production, WfTraceRegistry registry, LongSupplier microClock) {
        this.production = Objects.requireNonNull(production, "production");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.microClock = Objects.requireNonNull(microClock, "microClock");
    }

    /** 被包住的真实端口（自证与排障用）。 */
    public WorkflowPorts delegate() {
        return production;
    }

    /** 是否包的是生产端口（false 表示协作者缺席、当前是 fail-closed 形态）。 */
    public boolean isProductionBacked() {
        return production instanceof ServiceBackedWorkflowPorts;
    }

    /** 缓存中的实例数（守卫与自证用）。 */
    public int boundCount() {
        return bound.size();
    }

    /** 因槽位不足而未入缓存的调用次数。 */
    public int bypassed() {
        return bypassed.get();
    }

    /** 因采集器换实例而替换旧装饰器的次数。 */
    public int staleReplacements() {
        return staleReplacements.get();
    }

    /**
     * 释放某执行标识的缓存槽（{@code finish} 之后由生命周期调用，防止长期驻留）。
     *
     * <p>只删缓存，<b>不动采集器本身</b>——已封存轨迹要留在登记处供审计查询，
     * 直到容量淘汰为止。</p>
     */
    public void release(String workflowRunId) {
        if (workflowRunId != null) {
            bound.remove(workflowRunId);
        }
    }

    /** 在册执行标识快照（并发下为弱一致视图，只用于观测不用于判定）。 */
    public List<String> boundRunIds() {
        return new ArrayList<>(bound.keySet());
    }

    /**
     * 取当前执行的装饰器。
     *
     * @return {@code null} 表示本次调用不参与观测（无执行上下文或未 begin）——调用方据此透传
     */
    private TracingWorkflowPorts view() {
        FlowTraceRecorder recorder = registry.current();
        if (recorder == null) {
            return null;
        }
        String runId = recorder.instanceRef();
        if (runId == null) {
            // 不经登记处创建的采集器没有执行标识，宁可透传也不猜键。
            return null;
        }
        Bound cached = bound.get(runId);
        if (cached != null) {
            if (cached.recorder == recorder) {
                return cached.ports;
            }
            staleReplacements.incrementAndGet();
            bound.remove(runId, cached);
        }
        if (bound.size() >= registry.capacity()) {
            if (!evictSealed()) {
                bypassed.incrementAndGet();
                return new TracingWorkflowPorts(production, recorder, microClock);
            }
        }
        Bound fresh = new Bound(recorder, new TracingWorkflowPorts(production, recorder, microClock));
        Bound raced = bound.putIfAbsent(runId, fresh);
        // 并发下两个线程同时 miss 同一 runId 时，落选方复用胜出方的装饰器，
        // 否则同一执行会出现两个装饰器、身份位各记一半。
        return raced == null ? fresh.ports : raced.ports;
    }

    /** 腾出一个已封存实例的缓存槽（未封存项一律保留，见 P0-02 第 5 条）。 */
    private boolean evictSealed() {
        for (Iterator<Map.Entry<String, Bound>> it = bound.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Bound> entry = it.next();
            FlowTraceRecorder recorder = entry.getValue().recorder;
            if (recorder.isSealed() || recorder != registry.find(entry.getKey())) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    @Override
    public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
        TracingWorkflowPorts ports = view();
        return ports == null ? production.resolvePrincipal(request) : ports.resolvePrincipal(request);
    }

    @Override
    public PermissionScope scopeOf(AuthContext context) {
        TracingWorkflowPorts ports = view();
        return ports == null ? production.scopeOf(context) : ports.scopeOf(context);
    }

    @Override
    public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
        TracingWorkflowPorts ports = view();
        return ports == null ? production.retrieveEvidence(query, context) : ports.retrieveEvidence(query, context);
    }

    @Override
    public DraftResult writeDraft(DraftCommand command, AuthContext context) {
        TracingWorkflowPorts ports = view();
        return ports == null ? production.writeDraft(command, context) : ports.writeDraft(command, context);
    }

    @Override
    public ApprovalResult decideApproval(ApprovalCommand command) {
        TracingWorkflowPorts ports = view();
        return ports == null ? production.decideApproval(command) : ports.decideApproval(command);
    }

    /** 缓存项：装饰器 ＋ 建它时对应的采集器身份（见类注释第 3 条）。 */
    private static final class Bound {

        private final FlowTraceRecorder recorder;
        private final TracingWorkflowPorts ports;

        private Bound(FlowTraceRecorder recorder, TracingWorkflowPorts ports) {
            this.recorder = recorder;
            this.ports = ports;
        }
    }
}
