package com.zl.d73.wftrace.assembly;

import com.zl.d73.access.AccessPolicyService;
import com.zl.d73.access.AuthContext;
import com.zl.d73.access.AuthRole;
import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.rag.retrieval.RagRetrievalService;
import com.zl.d73.tool.draft.TicketDraftService;
import com.zl.d73.workflow.ServiceBackedWorkflowPorts;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 观测层接线的容器面验收（用例编号 AS-C，C = container）。
 *
 * <p><b>本件要回答的问题</b>：R1 交出的是一套判定与导出面，但它从未在容器里存在过——
 * 端口在 main 侧零装配点（{@code ServiceBackedWorkflowPorts} 类注释把这件事登记为待裁 D-1）。
 * 因此这里不重复证明「装饰器记录得对不对」（那是 {@code wftrace} 包 49 项的职责），
 * 只验接线的四件事：缺省不装、开起来确实装、装的是生产端口而不是桩件、协作者缺席时不假装能跑。</p>
 *
 * <p><b>上下文形制沿用前代</b>：{@link AnnotationConfigApplicationContext} 轻量上下文 ＋
 * {@link MapPropertySource}，不用 {@code @SpringBootTest}——起全量 Boot 上下文会把 Redis、
 * 模型客户端与数据源的启动副作用一起拽进来，失败时分不清是谁的锅。</p>
 */
@DisplayName("观测层接线装配（容器面）")
class WfTraceAssemblyConfigurationTest {

    /**
     * 建一个只装本轮接线件的轻量上下文。
     *
     * @param enabled   总开关值（传 null 表示完全不置位，验「缺省不装配」）
     * @param extra     额外键值（可为空）
     * @param withAll   四个协作者是否全部注册为单例（false＝只注册身份服务之外的三个，验缺席）
     */
    private static AnnotationConfigApplicationContext contextOf(Boolean enabled,
                                                                Map<String, String> extra,
                                                                boolean withAll) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        Map<String, Object> pairs = new HashMap<>();
        if (enabled != null) {
            pairs.put(WfTraceAssemblySupport.ENABLED_KEY, enabled.toString());
        }
        if (extra != null) {
            pairs.putAll(extra);
        }
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("d73-wftrace-assembly", pairs));
        if (withAll) {
            ctx.getBeanFactory().registerSingleton("accessPolicyService", mock(AccessPolicyService.class));
        }
        ctx.getBeanFactory().registerSingleton("ragRetrievalService", mock(RagRetrievalService.class));
        ctx.getBeanFactory().registerSingleton("ticketDraftService", mock(TicketDraftService.class));
        ctx.getBeanFactory().registerSingleton("ticketApprovalService", mock(TicketApprovalService.class));
        ctx.register(WfTraceAssemblyConfiguration.class);
        return ctx;
    }

    @Test
    @DisplayName("AS-C01 开关不置位时整包零装配，容器内容与 R1 逐位一致")
    void absentByDefault() {
        try (AnnotationConfigApplicationContext ctx = contextOf(null, null, true)) {
            ctx.refresh();
            assertEquals(0, ctx.getBeanNamesForType(WfTraceRegistry.class).length,
                    "开关缺省不得装出登记处");
            assertEquals(0, ctx.getBeanNamesForType(WfTraceAssemblyStatus.class).length,
                    "开关缺省不得装出自证件");
            // 端口一个都不装：容器里若凭空多出 WorkflowPorts Bean，等于给未授权的链路开了口子。
            assertEquals(0, ctx.getBeanNamesForType(WorkflowPorts.class).length,
                    "开关缺省不得装出任何工作流端口");
        }
    }

    @Test
    @DisplayName("AS-C02 开关置真后五类件齐备，且默认注入解析到被观测面包住的那个")
    void enabledWiresAllBeans() {
        try (AnnotationConfigApplicationContext ctx = contextOf(true, null, true)) {
            ctx.refresh();
            assertNotNull(ctx.getBean(WfTraceAssemblyProperties.class));
            assertNotNull(ctx.getBean(WfTraceRegistry.class));
            assertNotNull(ctx.getBean(WfTraceAssemblyStatus.class));
            // 容器里有生产端口与被包端口两个候选，无限定注入必须拿到被包的那个。
            WorkflowPorts ports = ctx.getBean(WorkflowPorts.class);
            assertTrue(ports instanceof WfTraceScopedPorts,
                    "默认注入应解析到观测面壳件，实际 " + ports.getClass().getSimpleName());
            assertTrue(ctx.getBean(WfTraceAssemblyStatus.class).isProductionBacked(),
                    "协作者齐备时必须是生产端口，不能是 fail-closed 形态");
            assertEquals(2, ctx.getBeanNamesForType(WorkflowPorts.class).length,
                    "端口 Bean 应为「本体 + 包壳」两个");
        }
    }

    @Test
    @DisplayName("AS-C03 身份服务缺席时端口仍在但每次显式拒绝，绝不放行")
    void failClosedWhenAccessPolicyAbsent() {
        try (AnnotationConfigApplicationContext ctx = contextOf(true, null, false)) {
            ctx.refresh();
            WorkflowPorts ports = ctx.getBean(WorkflowPorts.class);
            assertFalse(ctx.getBean(WfTraceAssemblyStatus.class).isProductionBacked(),
                    "缺席时自证件必须如实标出不是生产端口");
            WorkflowPorts.PrincipalResolution resolution = ports.resolvePrincipal(request("run-1"));
            assertEquals(WorkflowPorts.PrincipalStatus.BACKEND_FAIL, resolution.status(),
                    "缺席即拒：身份不得回落成 RESOLVED 或 ANONYMOUS 之外的乐观取值");
            assertEquals("ACCESS_POLICY_ABSENT", resolution.reasonCode(),
                    "拒绝原因要能指回缺席的那个协作者");
            org.junit.jupiter.api.Assertions.assertNull(ports.scopeOf(
                    new AuthContext("u-1", "t-1", "d-1", Set.of(), AuthRole.ADMIN)));
        }
    }

    @Test
    @DisplayName("AS-C04 配置越界在启动期即抛，不带着错阈值跑一天")
    void invalidConfigFailsFast() {
        Map<String, String> bad = new HashMap<>();
        bad.put(WfTraceAssemblySupport.CAPACITY_KEY, "0");
        try (AnnotationConfigApplicationContext ctx = contextOf(true, bad, true)) {
            Exception ex = assertThrows(Exception.class, ctx::refresh);
            assertTrue(containsIllegalState(ex), "越界应以参数校验异常收口，实际 " + ex);
        }
    }

    @Test
    @DisplayName("AS-C05 显式参数逐位生效（预算、容量、导出开关与目录）")
    void explicitParametersTakeEffect() {
        Map<String, String> custom = new HashMap<>();
        custom.put(WfTraceAssemblySupport.MAX_RECORDS_KEY, "3");
        custom.put(WfTraceAssemblySupport.SLOW_STEP_MICROS_KEY, "1000");
        custom.put(WfTraceAssemblySupport.CAPACITY_KEY, "7");
        custom.put(WfTraceAssemblySupport.EXPORT_ENABLED_KEY, "true");
        custom.put(WfTraceAssemblySupport.EXPORT_DIR_KEY, "./target/d73-wftrace-test");
        try (AnnotationConfigApplicationContext ctx = contextOf(true, custom, true)) {
            ctx.refresh();
            WfTraceAssemblyProperties properties = ctx.getBean(WfTraceAssemblyProperties.class);
            assertEquals(3, properties.getMaxRecords());
            assertEquals(1_000L, properties.getSlowStepMicros());
            assertEquals(7, properties.getCapacity());
            assertTrue(properties.isExportEnabled());
            assertEquals(3, ctx.getBean(WfTraceRegistry.class).budget().maxRecords(),
                    "预算必须由属性件贯通到登记处，不能两处各写一套");
            assertEquals(7, ctx.getBean(WfTraceRegistry.class).capacity());
            assertTrue(ctx.getBean(WfTraceAssemblyStatus.class).isExportEnabled());
        }
    }

    @Test
    @DisplayName("AS-C06 未 begin 的请求走透传：一行不记、一次不炸")
    void untracedRequestPassesThrough() {
        try (AnnotationConfigApplicationContext ctx = contextOf(true, null, true)) {
            ctx.refresh();
            WfTraceRegistry registry = ctx.getBean(WfTraceRegistry.class);
            WfTraceScopedPorts ports = (WfTraceScopedPorts) ctx.getBean(WorkflowPorts.class);
            // 无 MDC、无 begin：这条路径必须与未接线时同结果，观测面缺位不得改变业务结论。
            WorkflowPorts.PrincipalResolution resolution = ports.resolvePrincipal(request("run-2"));
            assertEquals(WorkflowPorts.PrincipalStatus.ANONYMOUS, resolution.status(),
                    "未认证线程上下文应给出既有 anonymous 结论");
            assertEquals(0, registry.size(), "未 begin 不得留下任何实例");
            assertEquals(0, registry.beginCount());
            assertEquals(0, ports.boundCount());
            assertTrue(ports.isProductionBacked());
            assertTrue(ports.delegate() instanceof ServiceBackedWorkflowPorts,
                    "包壳内必须是前代生产端口本体");
        }
    }

    private static WorkflowRequest request(String runId) {
        return new WorkflowRequest(runId, "SN-D73-0001", "X9", "E-42", "设备启动报错", runId, 1_760_000_000L);
    }

    /** 沿 cause 链找参数校验异常（容器会把 Bean 创建失败包一层 BeanCreationException）。 */
    private static boolean containsIllegalState(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof IllegalStateException && t.getMessage() != null
                    && t.getMessage().contains(WfTraceAssemblySupport.CAPACITY_KEY)) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }
}
