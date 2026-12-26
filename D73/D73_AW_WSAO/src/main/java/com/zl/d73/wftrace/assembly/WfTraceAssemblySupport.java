package com.zl.d73.wftrace.assembly;

import com.zl.d73.access.AccessPolicyService;
import com.zl.d73.access.AuthContext;
import com.zl.d73.access.PermissionScope;
import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.rag.retrieval.RagRetrievalService;
import com.zl.d73.tool.draft.TicketDraftService;
import com.zl.d73.wftrace.FlowTraceRecorder;
import com.zl.d73.wftrace.TracedStep;
import com.zl.d73.wftrace.TracingWorkflowPorts;
import com.zl.d73.wftrace.WfTraceBudget;
import com.zl.d73.workflow.ServiceBackedWorkflowPorts;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowRequest;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * 观测层接线的构造单点（配置键唯一声明位 ＋ 全部建件逻辑唯一入口）。
 *
 * <p><b>本件不是 Spring 配置件</b>：它是一组纯静态工厂，不带注解、不读容器，只做两件事——
 * 把配置键集中声明一处，把「生产端口在哪里被构造」集中到一处。形制沿用 D72 R2 的
 * {@code RecoveryAssemblySupport}：全仓 main 侧 {@code new ServiceBackedWorkflowPorts(} 的
 * 命中位只有本件，因此「工作流生产端口有几个构造点」这个问题有唯一答案，
 * 由 {@code WfTraceAssemblyGuardTest} 以源码扫描锁定。</p>
 *
 * <p><b>本代接线接的是什么</b>：{@code ServiceBackedWorkflowPorts} 的类注释在册声明
 * 「本类尚未挂 {@code @Component}/{@code @Configuration}，生产上下文里没有工作流 Bean，
 * 接线属待裁项 D-1」。本轮 D73-R2 即该待裁项的落地：把生产端口接成容器 Bean，
 * 并在其外包一层本代观测面，使真实请求也能产出轨迹。接线的同时<b>不改 workflow 包任何一行</b>
 * （G-01 钉死该包 15 件、G-10 钉死引擎禁读系统时钟），因此装饰只发生在装配层。</p>
 *
 * <p><b>时钟位</b>：{@link #microClock()} 是全仓 main 侧唯一允许出现 {@code System.nanoTime}
 * 的工作流时钟注入点（守卫 AS-03 扫描锁定）。这不是权宜——引擎侧禁读时钟是链层纪律，
 * 而装配层必须给出时钟源；把这一处显式化并钉成唯一，好过让时钟散进五个端口方法。</p>
 */
public final class WfTraceAssemblySupport {

    /** 配置键前缀（本包唯一声明位；配置件与测试一律引用此处，禁散落字符串）。 */
    public static final String CONFIG_PREFIX = "app.workflow-trace";

    /** 总开关键：{@code false}（缺省）＝整包不装配，容器内容与 R1 逐位一致。 */
    public static final String ENABLED_KEY = CONFIG_PREFIX + ".enabled";

    /** 单实例轨迹行数上限键。 */
    public static final String MAX_RECORDS_KEY = CONFIG_PREFIX + ".max-records";

    /** 慢步阈值键（微秒）。 */
    public static final String SLOW_STEP_MICROS_KEY = CONFIG_PREFIX + ".slow-step-micros";

    /** 容器内同时保活的轨迹实例数上限键（超出即淘汰最旧并计数，绝不静默丢）。 */
    public static final String CAPACITY_KEY = CONFIG_PREFIX + ".capacity";

    /** 是否自动导出键（缺省 false：装配不等于往盘上写）。 */
    public static final String EXPORT_ENABLED_KEY = CONFIG_PREFIX + ".export-enabled";

    /** 导出目录键。 */
    public static final String EXPORT_DIR_KEY = CONFIG_PREFIX + ".export-dir";

    /** 导出目录缺省值（与 {@code .gitignore} 内的日志目录同处，不落构建产物目录）。 */
    public static final String DEFAULT_EXPORT_DIR = "./logs/d73-trace";

    /** 协作者缺席时的封闭拒绝原因码（不是新枚举，走观测层既有封闭码形状）。 */
    public static final String ASSEMBLY_UNAVAILABLE = "TRACE_PORTS_UNAVAILABLE";

    private WfTraceAssemblySupport() {
    }

    /** 属性 → 预算（越界由属性件自身在校验期抛错，本件不加第二份默认值、不做静默回落）。 */
    public static WfTraceBudget budgetFrom(WfTraceAssemblyProperties properties) {
        return new WfTraceBudget(properties.getMaxRecords(), properties.getSlowStepMicros());
    }

    /**
     * 工作流微秒时钟。耗时只取差值，不读挂钟，因此不受系统时间回拨影响。
     *
     * <p>本方法是全仓 main 侧工作流观测面上唯一的系统时钟读取位（守卫 AS-03 锁定）。</p>
     */
    public static java.util.function.LongSupplier microClock() {
        return () -> System.nanoTime() / 1_000L;
    }

    /** 登记处建件（容量与预算在此集中取值）。 */
    public static WfTraceRegistry registry(WfTraceAssemblyProperties properties) {
        return new WfTraceRegistry(properties.getCapacity(), budgetFrom(properties));
    }

    /** 导出目录取值（键缺省时落 {@value #DEFAULT_EXPORT_DIR}）。 */
    public static Path exportDir(String configured) {
        return Path.of(configured == null || configured.isBlank() ? DEFAULT_EXPORT_DIR : configured.trim());
    }

    /**
     * 生产端口构造单点。四个协作者任一缺席即返回 {@link #unavailablePorts(String)}，
     * 绝不静默降级成「无权限过滤的链路」——「起得来但每次拒」优于「起不来」与「起得来且照查不误」。
     */
    public static WorkflowPorts productionPorts(AccessPolicyService accessPolicy,
                                                RagRetrievalService retrievalService,
                                                TicketDraftService ticketDraftService,
                                                TicketApprovalService ticketApprovalService) {
        if (accessPolicy == null) {
            return unavailablePorts("ACCESS_POLICY_ABSENT");
        }
        if (retrievalService == null || ticketDraftService == null || ticketApprovalService == null) {
            return unavailablePorts("COLLABORATOR_ABSENT");
        }
        return new ServiceBackedWorkflowPorts(accessPolicy, retrievalService,
                ticketDraftService, ticketApprovalService);
    }

    /** 被观测面包住的生产端口视图（单例位；按当前请求的采集器分派，无采集器即透传）。 */
    public static WorkflowPorts traced(WorkflowPorts production, WfTraceRegistry registry) {
        return new WfTraceScopedPorts(production, registry, microClock());
    }

    /**
     * 协作者缺席时的 fail-closed 端口：五个方法一律给出显式拒绝，不猜测、不放行。
     *
     * <p>它是本包唯一的私有实现件，刻意不做成公开类——缺席形态应当只由装配层产生，
     * 若谁能 {@code new} 一个「拒绝端口」，就等于给链路加了第二条身份判定路径。</p>
     */
    private static WorkflowPorts unavailablePorts(String reason) {
        return new AbstractUnavailablePorts(reason);
    }

    /** 自证件取值集合（供容器里一眼看出接线是否真的生效）。 */
    public static WfTraceAssemblyStatus statusOf(WfTraceAssemblyProperties properties,
                                                 WorkflowPorts tracedPorts,
                                                 WfTraceRegistry registry) {
        boolean production = tracedPorts instanceof WfTraceScopedPorts scopedPorts
                && scopedPorts.isProductionBacked();
        return new WfTraceAssemblyStatus(properties.getMaxRecords(), properties.getSlowStepMicros(),
                properties.getCapacity(), properties.isExportEnabled(), properties.getExportDir(),
                production, registry);
    }

    /**
     * 缺席端口的共用实现（五个方法全部显式拒绝）。
     *
     * <p>返回值一律走既有封闭形态，不新造枚举：身份给 {@code BACKEND_FAIL}、可见域给 {@code null}、
     * 检索给 {@code BACKEND_FAIL}、写与裁决给 {@code BACKEND_FAIL}，原因码统一带上缺席理由，
     * 于是链在阶段 1 就终止，且终止原因可从轨迹的 {@code reason} 位读出。</p>
     */
    private static final class AbstractUnavailablePorts implements WorkflowPorts {

        private final String reason;

        AbstractUnavailablePorts(String reason) {
            this.reason = Objects.requireNonNull(reason, "reason");
        }

        @Override
        public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
            return PrincipalResolution.backendFail(reason);
        }

        @Override
        public PermissionScope scopeOf(AuthContext context) {
            return null;
        }

        @Override
        public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
            return EvidenceResolution.backendFail(reason);
        }

        @Override
        public DraftResult writeDraft(DraftCommand command, AuthContext context) {
            return new DraftResult(WriteVerdict.BACKEND_FAIL, null, null, false, reason);
        }

        @Override
        public ApprovalResult decideApproval(ApprovalCommand command) {
            return new ApprovalResult(ApprovalVerdict.BACKEND_FAIL, reason, null);
        }
    }

    /** 便捷入口：为一次调用创建独立采集器（不经容器时使用，保持与容器路径同一建件口径）。 */
    public static FlowTraceRecorder newRecorder(String traceId, String instanceRef,
                                                WfTraceAssemblyProperties properties) {
        return new FlowTraceRecorder(traceId, instanceRef, budgetFrom(properties));
    }

    /** 观测面步骤名（自证件与日志用，避免装配层散落 {@code name()} 字面量）。 */
    public static List<String> stepNames() {
        return java.util.Arrays.stream(TracedStep.values()).map(Enum::name).toList();
    }

    /** 装饰器给出的封闭码集合（自证件核对用，禁在装配层另立一套码）。 */
    public static List<String> refusalCodes() {
        return List.of(TracingWorkflowPorts.ROUND_BUDGET_EXCEEDED, TracingWorkflowPorts.PORT_THROWN,
                TracingWorkflowPorts.NO_RESOLUTION, TracingWorkflowPorts.SCOPE_UNAVAILABLE,
                TracingWorkflowPorts.RAW_UNSHAPED, ASSEMBLY_UNAVAILABLE);
    }
}
