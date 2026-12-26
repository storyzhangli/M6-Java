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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 容器形态的可观测端口：单例 Bean，按请求上下文分派到各自的采集器。
 *
 * <p><b>要解决的真问题</b>：{@code ServiceBackedWorkflowPorts} 是单例，而轨迹必须每请求一件。
 * 若在端口方法里「每次调用现建采集器」，五个端口方法就成了五条独立轨迹，关联号形同虚设；
 * 若把采集器做成静态字段，两个并发请求会互相覆写。本件的做法是
 * <b>按当前请求上下文（MDC 关联号）取回本次的采集器，并复用同一装饰器实例</b>——
 * 复用是必要的：装饰器持有「最近一次身份结论」，用于把后续步骤的身份位填成真实值，
 * 每调用新建会让这个位在轨迹里全部退化为空。</p>
 *
 * <p><b>未 begin 的请求怎么办</b>：直接透传生产端口，一行不记、一次不炸。
 * 这条路径是刻意保留的——观测面缺位不应改变业务结果，也不能成为新的故障源。</p>
 *
 * <p><b>缓存退化路径</b>：保活槽位全部未封存（有请求迟迟不 finish）时，本件为超出部分
 * 建一个<b>不入缓存</b>的临时装饰器：轨迹仍然产出，只是该实例的跨调用身份位会退化为空。
 * 这是有意的降级排序——宁可丢一个审计位的完整性，也不丢整条轨迹，更不拒绝业务请求。</p>
 */
public final class WfTraceScopedPorts implements WorkflowPorts {

    private final WorkflowPorts production;
    private final WfTraceRegistry registry;
    private final LongSupplier microClock;

    /** traceId → 装饰器（保活上限沿用登记处容量，超出先腾已封存项）。 */
    private final Map<String, TracingWorkflowPorts> bound = new LinkedHashMap<>();

    private int bypassed;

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
    public synchronized int boundCount() {
        return bound.size();
    }

    /** 因槽位不足而未入缓存的调用次数。 */
    public synchronized int bypassed() {
        return bypassed;
    }

    /** 释放某关联号的缓存槽（{@code finish} 之后调用，防止长期驻留）。 */
    public synchronized void release(String traceId) {
        if (traceId != null) {
            bound.remove(traceId);
        }
    }

    /** 在册关联号快照。 */
    public synchronized List<String> boundTraceIds() {
        return new ArrayList<>(bound.keySet());
    }

    /**
     * 取当前请求的装饰器。
     *
     * <p>返回 null 表示本次调用不参与观测（无请求上下文或未 begin）——调用方据此透传。</p>
     */
    private TracingWorkflowPorts view() {
        FlowTraceRecorder recorder = registry.current();
        if (recorder == null) {
            return null;
        }
        String traceId = recorder.traceId();
        TracingWorkflowPorts cached = bound.get(traceId);
        if (cached != null) {
            return cached;
        }
        TracingWorkflowPorts fresh = new TracingWorkflowPorts(production, recorder, microClock);
        if (bound.size() >= registry.capacity()) {
            if (!evictSealed()) {
                bypassed++;
                // 不入缓存也不能不记：临时装饰器照样把这一步写进它自己的采集器。
                return fresh;
            }
        }
        bound.put(traceId, fresh);
        return fresh;
    }

    /** 淘汰一个已封存实例的缓存槽。 */
    private boolean evictSealed() {
        for (Iterator<Map.Entry<String, TracingWorkflowPorts>> it = bound.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, TracingWorkflowPorts> entry = it.next();
            FlowTraceRecorder recorder = registry.find(entry.getKey());
            if (recorder == null || recorder.isSealed()) {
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
}
