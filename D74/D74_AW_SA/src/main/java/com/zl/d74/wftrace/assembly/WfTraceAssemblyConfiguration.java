package com.zl.d74.wftrace.assembly;

import com.zl.d74.wftrace.assembly.WfTraceAssemblyProperties;
import com.zl.d74.workflow.WorkflowPorts;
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
 * 观测层接线（R2 引入，R3 收敛为「只包壳、不建业务端口」）。
 *
 * <p><b>开关</b>：{@code app.workflow-trace.enabled} 缺省<b>不装配</b>（刻意不写
 * {@code matchIfMissing}）。理由与前代恢复接线件一致：主 profile 一旦装配，
 * 每次真实运行都会持有每请求的轨迹实例并可能落盘；默认关使「本代交付的代码」与
 * 「默认运行的系统」解耦，验收时以显式置真开启。</p>
 *
 * <p><b>本件只给三样东西</b>：参数件、登记处、被观测面包住的端口（{@code @Primary}）＋ 自证件。
 * 业务端口本体改由 {@code com.zl.d74.wfentry.WorkflowEntryConfiguration} 注册——
 * 观测层的存在与否不得决定业务链路能否起链（任务单 P0-01 第 7 条，验收项 V-3）。</p>
 *
 * <p><b>不碰的东西</b>：workflow 包、状态机、执行记录层、恢复层一行不改（G-01/G-10/G-13 等尺面
 * 由 {@code WfTraceAssemblyGuardTest} 复核）；不建表、不发 SQL——轨迹只在内存与盘上导出件里，
 * 落库属需另行授权的 DDL 动作（见 R2 落库评估与 R3 真库实查件）。</p>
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
        log.info("[D74-R2] 观测层参数：{}", properties.describe());
        return properties;
    }

    @Bean
    public WfTraceRegistry wfTraceRegistry(WfTraceAssemblyProperties properties) {
        return WfTraceAssemblySupport.registry(properties);
    }

    /**
     * 对外暴露的工作流端口＝业务端口 + 观测面。标 {@code @Primary} 是因为容器里同时存在
     * 两个 {@link WorkflowPorts} Bean（本体与包壳），注入点必须拿到包壳那个，
     * 否则「接了线但没记录」会成为一个只能靠人眼发现的缺陷。
     *
     * <p><b>被包的端口由业务入口层给出</b>（R3 决策 D-R3-3）：观测层不再自己构造
     * {@code ServiceBackedWorkflowPorts}——那会让「关掉观测」连带让业务链路起不来。
     * 端口按名取（{@link WfTraceAssemblySupport#PRODUCTION_PORTS_BEAN}），
     * 名字与业务侧的注册名由守卫 AS-09 双向钉住；取不到即<b>启动失败并指名两个键</b>，
     * 因为此时「开了观测」显然是一次配错，而不是一个可以靠假端口糊过去的运行态。</p>
     */
    @Bean
    @Primary
    public WorkflowPorts wfTracedWorkflowPorts(
            @Qualifier(WfTraceAssemblySupport.PRODUCTION_PORTS_BEAN) ObjectProvider<WorkflowPorts> productionPorts,
            WfTraceRegistry registry) {
        WorkflowPorts production = productionPorts.getIfAvailable();
        if (production == null) {
            throw WfTraceAssemblySupport.missingProductionPorts();
        }
        if (production instanceof WfTraceScopedPorts) {
            // 壳上再包壳会让同一端口调用产生两套 seq 与两次计时，轨迹当场不可信。
            throw new IllegalStateException("观测端口被重复包装：请检查是否把 @Primary 端口又接了一次观测面");
        }
        WorkflowPorts traced = WfTraceAssemblySupport.traced(production, registry);
        log.info("[D74-R3] 工作流端口已接入观测面：production={}, wrapper={}",
                production.getClass().getSimpleName(), traced.getClass().getSimpleName());
        return traced;
    }

    /** 接线自证件（容器面用例据此断言「真的接上了、参数没错」）。 */
    @Bean
    public WfTraceAssemblyStatus wfTraceAssemblyStatus(
            WfTraceAssemblyProperties properties,
            @Qualifier("wfTracedWorkflowPorts") WorkflowPorts tracedPorts,
            WfTraceRegistry registry) {
        WfTraceAssemblyStatus status = WfTraceAssemblySupport.statusOf(properties, tracedPorts, registry);
        log.info("[D74-R2] {}", status.describe());
        return status;
    }
}
