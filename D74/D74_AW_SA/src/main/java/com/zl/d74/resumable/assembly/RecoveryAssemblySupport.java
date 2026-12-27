package com.zl.d74.resumable.assembly;

import com.zl.d74.execution.DurableStateMachineStore;
import com.zl.d74.execution.ExecutionRowGateway;
import com.zl.d74.execution.WorkflowExecutionProperties;
import com.zl.d74.execution.WorkflowExecutionRecovery;
import com.zl.d74.execution.WorkflowExecutionSettings;
import com.zl.d74.execution.db.MybatisExecutionRowGateway;
import com.zl.d74.execution.db.OneWorkflowExecutionEventMapper;
import com.zl.d74.execution.db.OneWorkflowExecutionMapper;
import com.zl.d74.execution.journal.FileExecutionRowGateway;
import com.zl.d74.resumable.RecoverySweepRunner;
import com.zl.d74.resumable.assembly.RecoveryAssemblyStatus;
import com.zl.d74.statemachine.WorkflowStateMachine;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 恢复层接线的构造单点（两条通道共用的建件逻辑只在此写一份）。
 *
 * <p><b>本件不是 Spring 配置件</b>：它是一组纯静态工厂，不带任何注解、不读配置键、不碰容器。
 * 之所以单独立件，是为了让「持久存储到底在哪里被构造出来」这个问题有唯一答案——
 * 全仓 main 侧 {@code new DurableStateMachineStore(} 的命中位只有本件一处，
 * 对应证据见 {@code ExecutionWiringBoundaryTest} 的 W-03 尺（本轮已把该尺的扫描面
 * 从 execution 三个目录扩到整个 main 源码树，见 R2 扫描留痕 §3.2）。</p>
 *
 * <p><b>为什么前代把这里留空</b>：D70 在 {@code WorkflowExecutionProperties} 的类注释里写明
 * 「本代刻意只做声明＋取值，不建 {@code DurableStateMachineStore} 的 {@code @Bean}，
 * 接进主链涉及既有装配面与 {@code ApprovalFlowLedger} 的现场语义，需另行授权」。
 * 本轮接线严格遵守该边界的两条硬约束：</p>
 * <ul>
 *   <li>不改 {@code ApprovalFlowLedger}，也不把持久存储塞进 D69 已验收的审批链——
 *       恢复层接的是「容器里可取用 ＋ 被扫描位消费」，不是「换掉审批链的内存台账」；</li>
 *   <li>不改 {@code mainchain} 包（G-01 钉死件数、G-15 禁主链声明写副作用与人工裁决阶段），
 *       D66 主链是只读问答链，本就不承载可恢复的写面。</li>
 * </ul>
 *
 * <p><b>开关形制</b>：通道选择由 {@code app.workflow-recovery-assembly.channel} 决定，
 * 缺省 {@code none}＝两件配置都不装配，主 profile 行为与 R1 完全一致。
 * 该形制沿用前代 {@code SyncRetrySchedulingConfiguration}（{@code @ConditionalOnProperty}
 * 不写 {@code matchIfMissing}）。</p>
 */
public final class RecoveryAssemblySupport {

    /** 配置键前缀（本包唯一声明位，配置件与测试一律引用此处，禁散落字符串）。 */
    public static final String CONFIG_PREFIX = "app.workflow-recovery-assembly";

    /** 通道开关键：{@code file}／{@code db}／其余值（含缺省 {@code none}）＝不装配。 */
    public static final String CHANNEL_KEY = CONFIG_PREFIX + ".channel";

    /** 文件通道的工作目录键（真库通道不用此键）。 */
    public static final String JOURNAL_DIR_KEY = CONFIG_PREFIX + ".journal-dir";

    /** 文件通道落盘的账本文件名（刻意不带代际号：账本属运行期产物，不是本代代码资产）。 */
    public static final String JOURNAL_FILE_NAME = "workflow-execution-journal.jsonl";

    /** 缺省值：主 profile 不装配，与 R1 行为逐位一致。 */
    public static final String CHANNEL_NONE = "none";

    private RecoveryAssemblySupport() {
    }

    /**
     * 由前代属性件出参数（本属性件在容器里的<b>首个</b>生产消费者）。
     *
     * <p>取值全部经 {@link WorkflowExecutionProperties#toSettings()} 的「校验即构造」入口，
     * 本件不加第二份默认值，也不做任何静默回落：参数越界就让装配期抛错，
     * 一个可能与 yml 漂移的隐性默认比一次启动失败更难查（沿 D70 属性件的原话）。</p>
     */
    public static WorkflowExecutionSettings settingsFrom(WorkflowExecutionProperties properties) {
        Objects.requireNonNull(properties, "properties 不可为空（参数位必须由属性件给出）");
        return properties.toSettings();
    }

    /** 文件通道网关（构造即落账本文件，故目录必须已存在或可建）。 */
    public static ExecutionRowGateway fileGateway(Path journalDir) {
        if (journalDir == null) {
            throw new IllegalArgumentException("journalDir 不可为空（须由配置键 " + JOURNAL_DIR_KEY + " 给出）");
        }
        return new FileExecutionRowGateway(journalDir.resolve(JOURNAL_FILE_NAME));
    }

    /** 真库通道网关（两个映射件必须同时在位，缺一即装配失败，禁半接）。 */
    public static ExecutionRowGateway dbGateway(OneWorkflowExecutionMapper rowMapper,
                                                OneWorkflowExecutionEventMapper eventMapper) {
        Objects.requireNonNull(rowMapper, "主表映射件缺席，真库通道不予装配");
        Objects.requireNonNull(eventMapper, "事件表映射件缺席，真库通道不予装配");
        return new MybatisExecutionRowGateway(rowMapper, eventMapper);
    }

    /** 持久存储（全仓 main 侧唯一构造点）。 */
    public static DurableStateMachineStore store(ExecutionRowGateway gateway, WorkflowExecutionSettings settings) {
        return new DurableStateMachineStore(Objects.requireNonNull(gateway, "gateway 不可为空"),
                Objects.requireNonNull(settings, "settings 不可为空"));
    }

    /**
     * 恢复门面。
     *
     * <p>时钟必须注入：{@code WorkflowExecutionRecovery} 的构造约束明写「禁在类内自取系统时间」。
     * 本件是容器侧的注入位，因此由这里给出秒级真实时钟；单测请自带定值时钟，
     * 否则「新鲜度边界」类用例的结论会随挂钟漂移。</p>
     */
    public static WorkflowExecutionRecovery recovery(ExecutionRowGateway gateway,
                                                     WorkflowExecutionSettings settings) {
        return new WorkflowExecutionRecovery(Objects.requireNonNull(gateway, "gateway 不可为空"),
                Objects.requireNonNull(settings, "settings 不可为空"),
                () -> System.currentTimeMillis() / 1000L);
    }

    /** 以持久存储驱动的状态机（接线真正的落点：引擎换 store，不换转移表）。 */
    public static WorkflowStateMachine machine(DurableStateMachineStore durableStore) {
        return new WorkflowStateMachine(Objects.requireNonNull(durableStore,
                "durableStore 不可为空（状态机必须由持久存储驱动才算接上）"));
    }

    /** 扫描器（现场位由 {@link AssemblyResumeContexts} 从处置面派生，不再恒冷启）。 */
    public static RecoverySweepRunner sweepRunner(WorkflowExecutionRecovery recovery) {
        return new RecoverySweepRunner(recovery, AssemblyResumeContexts::from);
    }

    /** 接线自证件。 */
    public static RecoveryAssemblyStatus status(ExecutionRowGateway gateway, WorkflowExecutionSettings settings,
                                                DurableStateMachineStore durableStore,
                                                RecoverySweepRunner runner) {
        return RecoveryAssemblyStatus.of(gateway, settings, durableStore != null, runner != null);
    }
}
