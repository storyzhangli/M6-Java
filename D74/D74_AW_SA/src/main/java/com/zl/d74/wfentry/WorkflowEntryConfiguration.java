package com.zl.d74.wfentry;

import com.zl.d74.access.AccessPolicyService;
import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.rag.retrieval.RagRetrievalService;
import com.zl.d74.tool.draft.TicketDraftService;
import com.zl.d74.wfentry.DeviceIssueWorkflowRunner;
import com.zl.d74.wfentry.WorkflowEntryProperties;
import com.zl.d74.wfentry.WorkflowEntrySupport;
import com.zl.d74.wftrace.assembly.WfTraceAssemblyProperties;
import com.zl.d74.wftrace.assembly.WfTraceAssemblySupport;
import com.zl.d74.wftrace.assembly.WfTraceRegistry;
import com.zl.d74.wftrace.assembly.WfTraceScopedPorts;
import com.zl.d74.wftrace.audit.SecurityAuditLedger;
import com.zl.d74.wftrace.lifecycle.WfTraceLifecycle;
import com.zl.d74.workflow.DeviceIssueWorkflow;
import com.zl.d74.workflow.WorkflowPorts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.time.Clock;

/**
 * 工作流生产入口的容器装配（任务单 P0-01 要求的「真实入口」落点）。
 *
 * <p><b>与观测装配层的分工</b>：本层给出<b>业务链路存在性</b>——生产端口、工作流引擎、
 * 执行门面、审计账本、查询口；观测层只给出<b>包壳</b>（{@code WfTraceScopedPorts} ＋ 登记处）。
 * 这个方向是从 R2 的缺陷倒推出来的：R2 把生产端口的构造放在观测开关下面，
 * 于是「关掉观测」连带把业务链路一起关掉，直接违背任务单 P0-01 第 7 条。</p>
 *
 * <p><b>开关语义</b>：{@code app.workflow-entry.enabled} 缺省<b>装载</b>
 * （{@code matchIfMissing = true}）。业务入口与其他 {@code @RestController} 一样默认可用；
 * 观测层相反，缺省不装载。两个开关不同值不是疏忽，写进交付文档的开关表。</p>
 *
 * <p><b>缺席处理</b>：协作者经 {@code ObjectProvider} 取；缺席即 fail-closed 端口
 * （起得来、每次拒、原因码可查）。观测件同样经 {@code ObjectProvider} 取，
 * 缺席即退化为「无观测的门面」——本层对观测层的存在性<b>没有任何硬依赖</b>。</p>
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = WorkflowEntrySupport.ENABLED_KEY, havingValue = "true", matchIfMissing = true)
public class WorkflowEntryConfiguration {

    /** 参数绑定（绑定完立即校验，越界值在启动期抛错）。 */
    @Bean
    public WorkflowEntryProperties workflowEntryProperties(Environment environment) {
        WorkflowEntryProperties properties = Binder.get(environment)
                .bind(WorkflowEntrySupport.CONFIG_PREFIX, WorkflowEntryProperties.class)
                .orElseGet(WorkflowEntryProperties::new);
        properties.validate();
        log.info("[D74-R3] 工作流入口参数：{}", properties.describe());
        return properties;
    }

    /** 注入时钟（唯一时间源；测试可替换，业务件内禁读系统时间）。 */
    @Bean
    public Clock workflowEntryClock() {
        return WorkflowEntrySupport.clock();
    }

    /**
     * 工作流生产端口（未包观测面的本体）。
     *
     * <p>Bean 名由 {@link WorkflowEntrySupport#PRODUCTION_PORTS_BEAN} 固定，
     * 观测层按名注入——按类型注入会撞上「本体 ＋ 观测壳」两个候选，
     * 拿到哪个取决于扫描顺序，那是个只在运行时才暴露的错。</p>
     */
    @Bean(name = WorkflowEntrySupport.PRODUCTION_PORTS_BEAN)
    public WorkflowPorts workflowProductionPorts(ObjectProvider<AccessPolicyService> accessPolicy,
                                                 ObjectProvider<RagRetrievalService> retrieval,
                                                 ObjectProvider<TicketDraftService> draftService,
                                                 ObjectProvider<TicketApprovalService> approvalService) {
        AccessPolicyService access = accessPolicy.getIfAvailable();
        RagRetrievalService rag = retrieval.getIfAvailable();
        TicketDraftService draft = draftService.getIfAvailable();
        TicketApprovalService approval = approvalService.getIfAvailable();
        if (access == null) {
            log.warn("[D74-R3] AccessPolicyService 缺席：生产端口转 fail-closed（{}），链在鉴权节点即终止",
                    WorkflowEntrySupport.ACCESS_POLICY_ABSENT);
        } else if (rag == null || draft == null || approval == null) {
            log.warn("[D74-R3] 协作者缺席（rag={},draft={},approval={}）：生产端口转 fail-closed",
                    rag != null, draft != null, approval != null);
        }
        return WorkflowEntrySupport.productionPorts(access, rag, draft, approval);
    }

    /**
     * 工作流引擎单例。
     *
     * <p>这里注入了 R2 遗留待裁项 Q-R2-3（是否注册引擎 Bean）：<b>注册</b>。
     * 理由是 P0-01 要求「真实 HTTP 请求进入 Workflow」，引擎不成 Bean 就只能由控制器自己 new，
     * 那会把「一次执行」变成控制器里的临时对象，实例表（引擎的幂等锚）也随之退化成每次新建。
     * 端口取 {@value WorkflowEntrySupport#PRODUCTION_PORTS_BEAN}：容器里若观测壳在场，
     * {@code @Primary} 会让注入点拿到壳——但本 Bean 刻意<b>按名</b>取本体，
     * 因为「包壳 ＋ 再包壳」会让轨迹出现两套 seq。</p>
     */
    @Bean
    public DeviceIssueWorkflow deviceIssueWorkflow(
            @Qualifier(WorkflowEntrySupport.PRODUCTION_PORTS_BEAN) WorkflowPorts productionPorts,
            WorkflowEntryProperties properties) {
        return new DeviceIssueWorkflow(productionPorts,
                properties.getWindowSeconds(), properties.getEvidenceTopK());
    }

    /** 安全审计账本（进程内、有界、拒绝必留痕）。 */
    @Bean
    public SecurityAuditLedger securityAuditLedger(WorkflowEntryProperties properties) {
        return new SecurityAuditLedger(properties.getAuditCapacity(), WorkflowEntrySupport.clock());
    }

    /**
     * 观测生命周期编排件。
     *
     * <p>三个观测依赖全部经 {@code ObjectProvider}：观测关闭时本 Bean 仍然存在，
     * 但 {@code observationEnabled()} 为 false，门面因此直通——
     * 「业务链路能否跑」与「有没有轨迹」解耦，这是 P0-01 第 7 条的实现方式。</p>
     */
    @Bean
    public WfTraceLifecycle wfTraceLifecycle(ObjectProvider<WfTraceRegistry> registry,
                                             @Qualifier("wfTracedWorkflowPorts")
                                             ObjectProvider<WorkflowPorts> tracedPorts,
                                             ObjectProvider<SecurityAuditLedger> auditLedger,
                                             ObjectProvider<WfTraceAssemblyProperties> traceProperties) {
        WfTraceRegistry reg = registry.getIfAvailable();
        // 按<b>限定名</b>取壳，不按类型：壳 Bean 的声明返回类型是 WorkflowPorts，
        // 用 ObjectProvider<WfTraceScopedPorts> 按类型取会静默拿到 null，
        // 于是「观测开关已开、生命周期却按无观测形态装载」——EN-02 实测抓到的正是这一条。
        WorkflowPorts wrapped = tracedPorts.getIfAvailable();
        WfTraceScopedPorts ports = wrapped instanceof WfTraceScopedPorts scoped ? scoped : null;
        WfTraceAssemblyProperties trace = traceProperties.getIfAvailable();
        boolean export = trace != null && trace.isExportEnabled();
        java.nio.file.Path dir = trace == null ? null
                : WfTraceAssemblySupport.exportDir(trace.getExportDir());
        log.info("[D74-R3] 观测生命周期：registry={},scopedPorts={},audit={},export={}",
                reg != null, ports != null, auditLedger.getIfAvailable() != null, export);
        return new WfTraceLifecycle(reg, ports, auditLedger.getIfAvailable(), export, dir);
    }

    /** 执行门面（唯一起链路径）。 */
    @Bean
    public DeviceIssueWorkflowRunner deviceIssueWorkflowRunner(DeviceIssueWorkflow workflow,
                                                               WfTraceLifecycle lifecycle,
                                                               Clock workflowEntryClock) {
        return new DeviceIssueWorkflowRunner(workflow, lifecycle, workflowEntryClock);
    }

    /** 轨迹查询口（读轨迹本身要鉴权并留痕）。 */
    @Bean
    public WorkflowTraceQueryService workflowTraceQueryService(ObjectProvider<WfTraceRegistry> registry,
                                                               SecurityAuditLedger auditLedger) {
        return new WorkflowTraceQueryService(registry.getIfAvailable(), auditLedger);
    }
}
