package com.zl.d73.resumable;

import com.zl.d73.resumable.RecoverySweepRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 恢复扫描的可选调度位（默认关闭，未接线时只登记不行动）。
 *
 * <p><b>开关形制沿用前代</b>：{@code @ConditionalOnProperty} 不写 {@code matchIfMissing}，
 * 因此主 profile 不装配、不启动调度——与 {@code SyncRetrySchedulingConfiguration}（H2）同型，
 * 两个调度面各自独立开关、正交共存。</p>
 *
 * <p><b>本类刻意不建扫描器 bean</b>。R1 版在此留了一个带 {@code @ConditionalOnMissingBean}
 * 的兜底扫描器，接线轮把它去掉，理由有两条：</p>
 * <ol>
 *   <li>方法名同为 {@code recoverySweepRunner} 的两个 {@code @Bean} 会撞 bean 名；
 *       Spring Boot 默认禁止 bean 覆盖，撞名即启动失败。</li>
 *   <li>更根本的是判定顺序不可靠——{@code @ConditionalOnMissingBean} 只在自动配置阶段
 *       才有「晚于全部用户配置」的确定语义，写在普通 {@code @Configuration} 里，
 *       装配点与兜底位谁先注册取决于扫描顺序。把「谁拥有这个 bean」写成取决于顺序，
 *       本身就是不可验收的接线。</li>
 * </ol>
 * <p>去掉之后职责变干净：<b>扫描器只由接线点产出</b>
 * （{@code assembly.RecoveryFileChannelConfiguration}／{@code assembly.RecoveryDbChannelConfiguration}），
 * 本类只负责「按时叫它一次」。</p>
 *
 * <p><b>用 {@code ObjectProvider} 而不是直接注入</b>：接线开关 {@code channel} 缺省为 {@code none}
 * 时容器里根本没有扫描器，直接注入会让本配置变成「必须有人建 bean 才能启动」的隐式要求，
 * 等于绕过 D70 留下的 W-02／W-03 边界去推主链接线。用 provider 后未接线时本位存在但每次只记一条
 * warn，接线当刻无需改动本类即开始真扫。</p>
 *
 * <p><b>不引入 MQ、不新增依赖</b>：调度只用 spring-context 自带的 {@code @Scheduled}。</p>
 */
@Slf4j
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "app.workflow-recovery-sweep", name = "enabled", havingValue = "true")
public class RecoverySweepConfiguration {

    /** 扫描器提供器（延迟取用，缺席不阻断启动）。 */
    private final ObjectProvider<RecoverySweepRunner> runnerProvider;

    public RecoverySweepConfiguration(ObjectProvider<RecoverySweepRunner> runnerProvider) {
        this.runnerProvider = runnerProvider;
    }

    /**
     * 周期扫描一次（fixedDelay 与初始延迟均由配置给值，代码内不写第二份数字；
     * 方法保持无参——Spring 的 {@code @Scheduled} 不支持参数注入）。
     *
     * <p>扫描器缺席时只记 warn 并跳过，<b>不</b>伪造一份「扫到 0 条」的报告：
     * 空账与未接线是两件事，混为一谈会让运维把「没接上」读成「没有待恢复记录」。</p>
     */
    @Scheduled(fixedDelayString = "${app.workflow-recovery-sweep.scan-interval-ms:300000}",
            initialDelayString = "${app.workflow-recovery-sweep.initial-delay-ms:60000}")
    public void scheduledSweep() {
        RecoverySweepRunner runner = runnerProvider.getIfAvailable();
        if (runner == null) {
            log.warn("恢复扫描调度已开启，但容器内无 RecoverySweepRunner（接线开关 "
                    + "app.workflow-recovery-assembly.channel 未置 file|db），本次跳过");
            return;
        }
        RecoverySweepRunner.SweepReport report = runner.sweepOnce();
        if (report.scanned() > 0 || report.aborted()) {
            log.info("工作流恢复扫描 {}", report.summary());
        }
    }
}
