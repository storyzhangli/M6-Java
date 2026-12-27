package com.zl.d74.resumable.assembly;

import com.zl.d74.execution.DurableStateMachineStore;
import com.zl.d74.execution.ExecutionRowGateway;
import com.zl.d74.execution.WorkflowExecutionProperties;
import com.zl.d74.execution.WorkflowExecutionRecovery;
import com.zl.d74.execution.WorkflowExecutionSettings;
import com.zl.d74.execution.db.MybatisExecutionRowGateway;
import com.zl.d74.execution.db.OneWorkflowExecutionEventMapper;
import com.zl.d74.execution.db.OneWorkflowExecutionMapper;
import com.zl.d74.resumable.RecoverySweepRunner;
import com.zl.d74.resumable.assembly.RecoveryAssemblyStatus;
import com.zl.d74.statemachine.WorkflowStateMachine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 恢复层的真库通道装配（{@code app.workflow-recovery-assembly.channel=db} 时生效）。
 *
 * <p><b>这是生产通道</b>：网关走 {@link MybatisExecutionRowGateway}，行面与事件面落在
 * {@code ai_db} 的 {@code one_workflow_execution} ＋ {@code one_workflow_execution_event} 两表
 * （表由 D70 授权轮建好，本代零 DDL）。CAS 三位条件（{@code record_id + version + row_digest}）
 * 与事件唯一键都由库层兜住，这才是「重启可恢复」在生产语义上成立的前提。</p>
 *
 * <p><b>为什么用参数注入而不是 {@code @ConditionalOnBean}</b>：R2 真库演示首跑实测——
 * 在类上加 {@code @ConditionalOnBean(映射件)} 会让整条通道<b>静默不装配</b>，
 * 探针拿到的是「容器里没有 {@code ExecutionRowGateway}」而不是任何错误。
 * 根因是 MyBatis 的 mapper 由 Boot 自动配置阶段注册，而普通 {@code @Configuration} 上的
 * {@code @ConditionalOnBean} 只在解析本类时看「此刻已登记的 bean 定义」，判定顺序天然吃亏。
 * 因此本类改为把两个映射件声明为 {@code @Bean} 形参：开关置 {@code db} 而映射件不齐时
 * <b>装配期直接失败</b>。静默跳过比失败更坏——运维会看到「没有自证件」却以为已经接线。</p>
 *
 * <p><b>本代零改动的部分</b>：不建表、不改列、不新增数据源键、不引入 MQ；
 * 数据库口令一律由既有 {@code application.yml} 的 {@code ${ENV:default}} 形态给出，本类不触碰。</p>
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = RecoveryAssemblySupport.CONFIG_PREFIX, name = "channel",
        havingValue = RecoveryAssemblyStatus.CHANNEL_DB)
public class RecoveryDbChannelConfiguration {

    /** 参数位（与文件通道同源，两份配置共用同一属性件与同一工厂）。 */
    @Bean
    public WorkflowExecutionSettings recoveryExecutionSettings(WorkflowExecutionProperties properties) {
        return RecoveryAssemblySupport.settingsFrom(properties);
    }

    /** 真库通道网关（两映射件必传，缺一即不建网关）。 */
    @Bean
    public ExecutionRowGateway recoveryExecutionRowGateway(OneWorkflowExecutionMapper rowMapper,
                                                          OneWorkflowExecutionEventMapper eventMapper) {
        log.info("恢复层接线采用真库通道，layer={}（表由 D70 授权轮建立，本代零 DDL）",
                MybatisExecutionRowGateway.LAYER);
        return RecoveryAssemblySupport.dbGateway(rowMapper, eventMapper);
    }

    /** 持久存储（经单点工厂，与文件通道同一实现）。 */
    @Bean
    public DurableStateMachineStore recoveryDurableStateMachineStore(ExecutionRowGateway gateway,
                                                                   WorkflowExecutionSettings settings) {
        return RecoveryAssemblySupport.store(gateway, settings);
    }

    /** 以持久存储驱动的状态机。 */
    @Bean
    @ConditionalOnMissingBean
    public WorkflowStateMachine recoveryWorkflowStateMachine(DurableStateMachineStore durableStore) {
        return RecoveryAssemblySupport.machine(durableStore);
    }

    /** 恢复门面。 */
    @Bean
    public WorkflowExecutionRecovery recoveryExecutionFacade(ExecutionRowGateway gateway,
                                                            WorkflowExecutionSettings settings) {
        return RecoveryAssemblySupport.recovery(gateway, settings);
    }

    /** 扫描器本体。 */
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
