package com.zl.d74.resumable.assembly;

import com.zl.d74.execution.DurableStateMachineStore;
import com.zl.d74.execution.ExecutionRowGateway;
import com.zl.d74.execution.WorkflowExecutionProperties;
import com.zl.d74.execution.WorkflowExecutionRecovery;
import com.zl.d74.execution.WorkflowExecutionSettings;
import com.zl.d74.resumable.RecoverySweepRunner;
import com.zl.d74.resumable.assembly.RecoveryAssemblyStatus;
import com.zl.d74.resumable.assembly.RecoveryAssemblySupport;
import com.zl.d74.statemachine.WorkflowStateMachine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 恢复层的文件通道装配（{@code app.workflow-recovery-assembly.channel=file} 时生效）。
 *
 * <p><b>为什么默认不装配</b>：本类的开关不写 {@code matchIfMissing}，缺省即整类跳过，
 * 因此主 profile 的容器内容与 R1 逐位一致——接线轮次只增加「可开启」，不改变「默认态」。
 * 文件通道把账本落在 {@code ./logs/d74-recovery} 下（该目录已在 {@code .gitignore} 内），
 * 用途是本地演练与环境缺失时的兜底，<b>不是生产通道</b>：单文件账本没有并发写保护之外的
 * 持久性保证，重启可恢复的前提是账本不被误删。</p>
 *
 * <p><b>bean 之间的依赖关系</b>：网关 → 参数 → 持久存储 → 状态机／恢复门面 → 扫描器 → 自证件。
 * 每个 bean 都只经 {@link RecoveryAssemblySupport} 的静态工厂取件，本类内不出现任何构造式，
 * 以保证「持久存储的唯一构造点」在源码面上只有一处可查。</p>
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = RecoveryAssemblySupport.CONFIG_PREFIX, name = "channel",
        havingValue = RecoveryAssemblyStatus.CHANNEL_FILE)
public class RecoveryFileChannelConfiguration {

    /** 参数位（唯一取值入口是前代属性件，本类不写第二份默认数）。 */
    @Bean
    public WorkflowExecutionSettings recoveryExecutionSettings(WorkflowExecutionProperties properties) {
        return RecoveryAssemblySupport.settingsFrom(properties);
    }

    /** 文件通道网关。目录由配置键给出，缺省落 {@code ./logs/d74-recovery}。 */
    @Bean
    public ExecutionRowGateway recoveryExecutionRowGateway(Environment environment) {
        String dir = environment.getProperty(RecoveryAssemblySupport.JOURNAL_DIR_KEY, "./logs/d74-recovery");
        log.info("恢复层接线采用文件通道，账本目录={}（该通道仅用于本地演练，非生产通道）", dir);
        return RecoveryAssemblySupport.fileGateway(java.nio.file.Path.of(dir));
    }

    /** 持久存储（经单点工厂）。 */
    @Bean
    public DurableStateMachineStore recoveryDurableStateMachineStore(ExecutionRowGateway gateway,
                                                                   WorkflowExecutionSettings settings) {
        return RecoveryAssemblySupport.store(gateway, settings);
    }

    /** 以持久存储驱动的状态机：引擎不变，只把 store 换成可恢复实现。 */
    @Bean
    @ConditionalOnMissingBean
    public WorkflowStateMachine recoveryWorkflowStateMachine(DurableStateMachineStore durableStore) {
        return RecoveryAssemblySupport.machine(durableStore);
    }

    /** 恢复门面（含未完成扫描与处置判定）。 */
    @Bean
    public WorkflowExecutionRecovery recoveryExecutionFacade(ExecutionRowGateway gateway,
                                                            WorkflowExecutionSettings settings) {
        return RecoveryAssemblySupport.recovery(gateway, settings);
    }

    /** 扫描器本体（供 {@code RecoverySweepConfiguration} 的调度位取用）。 */
    @Bean
    public RecoverySweepRunner recoverySweepRunner(WorkflowExecutionRecovery recovery) {
        return RecoveryAssemblySupport.sweepRunner(recovery);
    }

    /** 接线自证件。 */
    @Bean
    public RecoveryAssemblyStatus recoveryAssemblyStatus(ExecutionRowGateway gateway,
                                                        WorkflowExecutionSettings settings,
                                                        DurableStateMachineStore durableStore,
                                                        RecoverySweepRunner runner) {
        RecoveryAssemblyStatus status = RecoveryAssemblySupport.status(gateway, settings, durableStore, runner);
        log.info("恢复层接线完成 {}", status.line());
        return status;
    }
}
