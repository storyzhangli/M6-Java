package com.zl.d72.execution;

import com.zl.d72.execution.WorkflowExecutionSettings;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 执行记录持久层配置（前缀 {@code app.workflow-execution}，本代 新增）。
 *
 * <p>由主类 {@code @ConfigurationPropertiesScan} 注册，<b>无需</b> {@code @Component}
 * （沿用前代既有 29 件的同款装配方式；这里再加注解会造成双份注册）。</p>
 *
 * <p><b>键名纪律</b>：四个键名一律<b>不带代际号</b>；新增段挂在 {@code app:} 之下自成一层
 * {@code workflow-execution:}，禁改动既有父键行本体（前代发生过「新增段时把父键行改名」
 * 导致命名空间整体消失、启动即崩的事故）。</p>
 *
 * <p><b>数字唯一落点在 {@code application.yml}</b>：本类不为四个上限保留第二份字面量副本
 * （源码与注释内均不写具体数字）。缺键时数值字段取零值，经 {@link #toSettings()} 的正数校验
 * 直接拒绝，禁静默回落到某个隐性默认值——一个可能与 yml 漂移的隐性默认，比一次启动期报错更难查。</p>
 *
 * <p><b>本代刻意只做「声明＋取值」，不建 {@code DurableStateMachineStore} 的 {@code @Bean}</b>：
 * 本轮交付的是持久层与恢复层本身（可用两个适配器独立验证），把它接进主链属下一轮改动，
 * 涉及既有装配面与 {@code ApprovalFlowLedger} 的现场语义，需另行授权（见任务书 Q3/Q5）。
 * 因此本配置件在容器里是「已注册但暂无消费者」的状态——这是有意为之的半成品边界，
 * 不是漏接线；对应证据见 {@code ExecutionWiringBoundaryTest}。</p>
 */
@Data
@ConfigurationProperties(prefix = "app.workflow-execution")
public class WorkflowExecutionProperties {

    /** 单条记录最多保留的事件行数（含登记行）。 */
    private long maxEventRows;

    /** {@code history()} 单次最多重建的快照数。 */
    private int historyReadLimit;

    /** 恢复扫描一次最多取多少条未完成记录。 */
    private int unfinishedScanLimit;

    /** 未完成记录的新鲜度边界（秒），超界只报告不自动重放。 */
    private long staleAfterSeconds;

    /**
     * 取值并校验（配置面到逻辑面的唯一转换点）。
     *
     * <p>失败方向是「抛」而不是「返回一个安全值」：本方法可能在容器启动期被调用一次，
     * 把配置错误变成启动失败，比让持久层带着 0 上限跑半年更可接受。</p>
     */
    public WorkflowExecutionSettings toSettings() {
        return new WorkflowExecutionSettings(maxEventRows, historyReadLimit, unfinishedScanLimit,
                staleAfterSeconds);
    }
}
