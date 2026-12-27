package com.zl.d74.wftrace.assembly;

import com.zl.d74.wftrace.FlowTraceRecorder;
import com.zl.d74.wftrace.TracedStep;
import com.zl.d74.wftrace.TracingWorkflowPorts;
import com.zl.d74.wftrace.WfTraceBudget;
import com.zl.d74.wftrace.assembly.WfTraceAssemblyProperties;
import com.zl.d74.workflow.WorkflowPorts;

import java.nio.file.Path;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * 观测层接线的构造单点（配置键唯一声明位 ＋ 观测建件唯一入口）。
 *
 * <p><b>本件不是 Spring 配置件</b>：它是一组纯静态工厂，不带注解、不读容器，只做三件事——
 * 把配置键集中声明一处、把微秒时钟集中一处、把观测件的构造集中一处。</p>
 *
 * <p><b>R3 的构造权交还（决策 D-R3-3）</b>：R2 由本件负责
 * {@code new ServiceBackedWorkflowPorts(...)}，即<b>业务端口</b>的构造权在观测装配层手里。
 * 后果是关掉观测开关会连业务工作流端口一起没有，「观测关闭时业务必须与接入前一致」
 * 当场不成立。R3 把该构造位迁到业务侧的 {@code com.zl.d74.wfentry.WorkflowEntrySupport}，
 * 本件只保留「包壳」职责；唯一构造点这件事仍由守卫尺锁定（AS-04 改钉新位置，唯一性不降）。</p>
 *
 * <p><b>时钟位</b>：{@link #microClock()} 仍是 {@code wftrace} 树内唯一的
 * {@code System.nanoTime} 读取点（守卫 AS-03 递归扫描锁定）。这不是权宜——链层禁读时钟是链的纪律，
 * 而观测层必须给出耗时来源；把这一处显式化并钉成唯一，好过让时钟散进五个端口方法。
 * 业务侧的时间源在 {@code WorkflowEntrySupport#clock()}，两者用途不同，不合并。</p>
 */
public final class WfTraceAssemblySupport {

    /** 配置键前缀（本包唯一声明位；配置件与测试一律引用此处，禁散落字符串）。 */
    public static final String CONFIG_PREFIX = "app.workflow-trace";

    /** 总开关键：{@code false}（缺省）＝整包不装配，容器内容与未接观测时逐位一致。 */
    public static final String ENABLED_KEY = CONFIG_PREFIX + ".enabled";

    /** 单实例轨迹行数上限键。 */
    public static final String MAX_RECORDS_KEY = CONFIG_PREFIX + ".max-records";

    /** 慢步阈值键（微秒）。 */
    public static final String SLOW_STEP_MICROS_KEY = CONFIG_PREFIX + ".slow-step-micros";

    /** 容器内同时保活的轨迹实例数上限键（超出即淘汰最旧已封存项并计数，绝不静默丢）。 */
    public static final String CAPACITY_KEY = CONFIG_PREFIX + ".capacity";

    /** 是否自动导出键（缺省 false：装配不等于往盘上写）。 */
    public static final String EXPORT_ENABLED_KEY = CONFIG_PREFIX + ".export-enabled";

    /** 导出目录键。 */
    public static final String EXPORT_DIR_KEY = CONFIG_PREFIX + ".export-dir";

    /** 导出目录缺省值（与 {@code .gitignore} 内的日志目录同处，不落构建产物目录）。 */
    public static final String DEFAULT_EXPORT_DIR = "./logs/d74-trace";

    /**
     * 生产端口的 Bean 名约定（业务侧 {@code WorkflowEntryConfiguration} 以该名注册，
     * 观测层按名取用）。字面量一致性由守卫 AS-09 双向钉住——
     * 按类型注入会撞上「本体 ＋ 观测壳」两个候选，拿到哪个取决于扫描顺序。
     */
    public static final String PRODUCTION_PORTS_BEAN = "workflowProductionPorts";

    /** 入口端口缺席时的启动期提示码（不静默降级成假端口）。 */
    public static final String ENTRY_PORTS_ABSENT = "ENTRY_PORTS_ABSENT";

    private WfTraceAssemblySupport() {
    }

    /** 属性 → 预算（越界由属性件自身在校验期抛错，本件不加第二份默认值、不做静默回落）。 */
    public static WfTraceBudget budgetFrom(WfTraceAssemblyProperties properties) {
        return new WfTraceBudget(properties.getMaxRecords(), properties.getSlowStepMicros());
    }

    /**
     * 工作流微秒时钟。耗时只取差值，不读挂钟，因此不受系统时间回拨影响。
     *
     * <p>本方法是 {@code wftrace} 树内唯一的系统时钟读取位（守卫 AS-03 锁定）。</p>
     */
    public static LongSupplier microClock() {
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

    /** 被观测面包住的生产端口视图（单例位；按执行标识分派，无执行上下文即透传）。 */
    public static WorkflowPorts traced(WorkflowPorts production, WfTraceRegistry registry) {
        return new WfTraceScopedPorts(production, registry, microClock());
    }

    /** 入口端口缺席时的显式失败信息（指名两个键，不留给运维猜）。 */
    public static IllegalStateException missingProductionPorts() {
        return new IllegalStateException("观测层已启用（" + ENABLED_KEY + "=true）但容器里没有名为 "
                + PRODUCTION_PORTS_BEAN + " 的业务端口 Bean（" + ENTRY_PORTS_ABSENT + "）："
                + "请保持业务入口层 " + "app.workflow-entry" + ".enabled=true，或同时关闭观测层");
    }

    /** 自证件取值集合（容器里一眼看出接线是否真的生效）。 */
    public static WfTraceAssemblyStatus statusOf(WfTraceAssemblyProperties properties,
                                                 WorkflowPorts tracedPorts,
                                                 WfTraceRegistry registry) {
        boolean production = tracedPorts instanceof WfTraceScopedPorts scopedPorts
                && scopedPorts.isProductionBacked();
        return new WfTraceAssemblyStatus(properties.getMaxRecords(), properties.getSlowStepMicros(),
                properties.getCapacity(), properties.isExportEnabled(), properties.getExportDir(),
                production, registry);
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
                TracingWorkflowPorts.RAW_UNSHAPED);
    }
}
