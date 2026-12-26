package com.zl.d73.wftrace.assembly;

import com.zl.d73.access.AccessPolicyService;
import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.rag.retrieval.RagRetrievalService;
import com.zl.d73.tool.draft.TicketDraftService;
import com.zl.d73.workflow.WorkflowPorts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;

/**
 * 观测层接线（D73-R2 的主链接入点）。
 *
 * <p><b>开关</b>：{@code app.workflow-trace.enabled} 缺省<b>不装配</b>（刻意不写
 * {@code matchIfMissing}）。理由与前代恢复接线件一致：主 profile 一旦装配，
 * 每次真实运行都会持有每请求的轨迹实例并可能落盘；默认关使「本代交付的代码」与
 * 「默认运行的系统」解耦，验收时以显式置真开启。</p>
 *
 * <p><b>接线的三个后果</b>，都是本代要证的：</p>
 * <ol>
 *   <li>容器第一次出现 {@link WorkflowPorts} Bean，且其协作者指向真实 Service（非桩件）——
 *       这把 D69～D71 一直悬着的「端口只有测试在用」补成「生产形态可装配」；</li>
 *   <li>端口 Bean 被观测面包住，于是任何经容器端口的流程执行都会产出轨迹；</li>
 *   <li>协作者缺席时端口仍存在但每次显式拒绝，容器起得来、链路不越权。</li>
 * </ol>
 *
 * <p><b>不碰的东西</b>：workflow 包、状态机、执行记录层、恢复层一行不改（G-01/G-10/G-13 等尺面
 * 由 {@code WfTraceAssemblyGuardTest} 复核）；不建表、不发 SQL——本代轨迹只在内存与盘上导出件里，
 * 落库属需另行授权的 DDL 动作（见 R2 文档的落库评估）。</p>
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = WfTraceAssemblySupport.ENABLED_KEY, havingValue = "true")
public class WfTraceAssemblyConfiguration {

    /**
     * 参数件绑定。
     *
     * <p>这里用 {@link Binder} 显式绑定而非依赖属性件被扫描注册，原因有两个：
     * 轻量测试上下文里没有 {@code @ConfigurationPropertiesScan}，显式绑定让容器面用例可复现；
     * 且绑定完立刻 {@code validate()}，越界值在启动期就炸，不会带着一个错的阈值跑一天。</p>
     */
    @Bean
    public WfTraceAssemblyProperties wfTraceAssemblyProperties(Environment environment) {
        WfTraceAssemblyProperties properties = Binder.get(environment)
                .bind(WfTraceAssemblySupport.CONFIG_PREFIX, WfTraceAssemblyProperties.class)
                .orElseGet(WfTraceAssemblyProperties::new);
        properties.validate();
        log.info("[D73-R2] 观测层参数：{}", properties.describe());
        return properties;
    }

    @Bean
    public WfTraceRegistry wfTraceRegistry(WfTraceAssemblyProperties properties) {
        return WfTraceAssemblySupport.registry(properties);
    }

    /**
     * 生产端口（未包观测面的本体）。
     *
     * <p>四个协作者经 {@code ObjectProvider} 取：{@code AccessPolicyService} 带
     * {@code @ConditionalOnProperty(app.access.enabled)}，在开发 profile 下本就缺席，
     * 直接构造注入会让整个装配失败。缺席即 fail-closed 并留一行启动日志——
     * 「起得来但每次拒」与「起不来」的差别，正是本线一贯的运维取向。</p>
     */
    @Bean
    public WorkflowPorts wfTraceProductionPorts(ObjectProvider<AccessPolicyService> accessPolicy,
                                                ObjectProvider<RagRetrievalService> retrieval,
                                                ObjectProvider<TicketDraftService> draftService,
                                                ObjectProvider<TicketApprovalService> approvalService) {
        AccessPolicyService access = accessPolicy.getIfAvailable();
        RagRetrievalService rag = retrieval.getIfAvailable();
        TicketDraftService draft = draftService.getIfAvailable();
        TicketApprovalService approval = approvalService.getIfAvailable();
        if (access == null) {
            log.warn("[D73-R2] AccessPolicyService 缺席：生产端口转 fail-closed（原因码 {}），"
                    + "链路阶段 1 即终止", "ACCESS_POLICY_ABSENT");
        } else if (rag == null || draft == null || approval == null) {
            log.warn("[D73-R2] 协作者缺席（rag={},draft={},approval={}）：生产端口转 fail-closed",
                    rag != null, draft != null, approval != null);
        }
        return WfTraceAssemblySupport.productionPorts(access, rag, draft, approval);
    }

    /**
     * 对外暴露的工作流端口＝生产端口 + 观测面。标 {@code @Primary} 是因为容器里同时存在
     * 两个 {@link WorkflowPorts} Bean（本体与包壳），注入点必须拿到包壳那个，
     * 否则「接了线但没记录」会成为一个只能靠人眼发现的缺陷。
     */
    @Bean
    @Primary
    public WorkflowPorts wfTracedWorkflowPorts(
            @Qualifier("wfTraceProductionPorts") WorkflowPorts productionPorts,
            WfTraceRegistry registry) {
        WorkflowPorts traced = WfTraceAssemblySupport.traced(productionPorts, registry);
        log.info("[D73-R2] 工作流端口已接入观测面：{}", traced.getClass().getSimpleName());
        return traced;
    }

    /** 接线自证件（容器面用例据此断言「真的接上了、参数没错」）。 */
    @Bean
    public WfTraceAssemblyStatus wfTraceAssemblyStatus(
            WfTraceAssemblyProperties properties,
            @Qualifier("wfTracedWorkflowPorts") WorkflowPorts tracedPorts,
            WfTraceRegistry registry) {
        WfTraceAssemblyStatus status = WfTraceAssemblySupport.statusOf(properties, tracedPorts, registry);
        log.info("[D73-R2] {}", status.describe());
        return status;
    }
}
