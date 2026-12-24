package com.zl.d71.config;

import com.zl.d71.tool.ToolExecutionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * H17/H18 配置装配桥（ 新增）。
 *
 * <p>存在理由：{@link ToolExecutionService} 的构造器族是多代测试夹具在用的公共契约，
 * 直接追加参数会破坏 {@code H21} 等价基线（迁移测试须绿）。故配置注入走<b>独立装配器</b>——
 * 构造器注入保证容器先建 {@code ToolExecutionService} 再写闸参，时序确定。</p>
 *
 * <p><b>DEF-B 整改（R01 缺陷扫描）</b>：本类原写
 * {@code @Value("${...max-inflight:4}")} 与 {@code @Value("${...max-wall-ms:29000}")}，
 * 而类注释又宣称"只读取、不定义业务数字"——两处注解内默认值 {@code 4}/{@code 29000}
 * 恰是藏在注解串里的<b>独立副本</b>（既非 yml 亦非 Java 常量），三处任一改动其余两处不跟随。
 * 现处置分两种，且都是"消副本"而非"换副本"：</p>
 * <ol>
 *   <li><b>max-inflight</b>：默认段改为内嵌编译期常量
 *       {@link ToolExecutionService#MAX_TOOL_CALLS_PER_TURN}（{@code static final int}
 *       在注解值中合法），注解缺省与代码真值<b>同一来源</b>，不再各写一个 4。</li>
 *   <li><b>max-wall-ms</b>：<b>去掉注解内默认值</b>，键值唯一由 {@code application.yml} 供给。
 *       该常量在 DEF-A 后已改为 deadline 求和（非编译期常量），无法内嵌注解；
 *       缺键即启动失败属<b>期望行为</b>（fail-fast），优于静默取一个可能与预算推导脱节的数字。
 *
 * </ol>
 *
 * <p>纪律回述：本类此后<b>不出现任何业务数字字面量</b>——与类注释首次一致。</p>
 */
@Component
public class ToolGuardConfigurer {

    public ToolGuardConfigurer(ToolExecutionService executionService,
                               @Value("${app.tool.concurrency.max-inflight:"
                                       + ToolExecutionService.MAX_TOOL_CALLS_PER_TURN + "}")
                               Integer maxInFlight,
                               @Value("${app.tool.chain.max-wall-ms}")
                               Long chainMaxWallMs) {
        executionService.applyGuardConfig(maxInFlight, chainMaxWallMs);
    }
}
