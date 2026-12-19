package com.zl.d66.mcp;

import com.zl.d66.mcp.McpLocalProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/**
 * {@code app.mcp.*} 的启动期 fail-fast 校验器（§7 键位分界的运行面落点）。
 *
 * <p><b>为什么需要这么一个小类</b>：{@link McpLocalProperties} 由
 * {@code @ConfigurationPropertiesScan} 绑定，但绑定本身不校验取值——
 * 把 {@code transport} 写成 {@code sse} 也能成功装配，然后一路带到运行期才以奇怪形态失败。
 * §7 要求"非 stdio 取值启动即 fail-fast"，这条语义必须有个明确的执行体，
 * 不能只写在注释里当心愿。</p>
 *
 * <p><b>与 {@code enabled} 的关系是刻意的</b>：本校验<b>不看</b> {@code enabled}。
 * 理由是"配置写错"与"功能没开"是两件事——功能没开是正常状态（默认就是关），
 * 但取值拼错无论开关状态都该在启动时炸出来。若只在 {@code enabled=true} 时校验，
 * 配置错误会一路潜伏到第一次真正启用，那时排障成本最高。</p>
 *
 * <p><b>父键纪律（KP84）</b>：本代往 yml 只增 {@code app.mcp.*} 子键，
 * 不新增顶级 {@code app:}、不改任何既有父键行。既有事故（L293-301 注释成文）是
 * 新增段时改写父键导致 {@code app.pgvector.*} 命名空间整体消失、启动即崩——
 * 本类的存在也是该风险的机器化提醒：yml 里 {@code app:} 顶级键必须仍为 1 处。</p>
 *
 * 判据来源：任务书 §7；KP84/KP85/KP93。</p>
 */
@Component
public class McpLocalConfigurationValidator {

    private final McpLocalProperties properties;

    public McpLocalConfigurationValidator(McpLocalProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void validateAtStartup() {
        properties.validate();
        // 诊断走 stderr：本代 Server 侧信道纪律对 Spring 侧同样适用（同一进程可能兼任 Server）。
        // 三键入诊断行（§6.2-4 值域校验落点在 properties.validate() 共用兜底，本类负责打点；
        // 与 access.enabled 的组合仅显式呈现、不额外裁决——A-72 已裁"不加严"）。
        System.err.println("[d66-mcp] app.mcp validated: enabled=" + properties.isEnabled()
                + " transport=" + properties.getTransport()
                + " server=" + properties.getServer().getName() + ":" + properties.getServer().getVersion()
                + " client.launch=" + properties.getClient().getLaunch()
                + " resource=" + properties.getResource().isEnabled()
                + "/maxChars=" + properties.getResource().getMaxChars()
                + " prompt=" + properties.getPrompt().isEnabled()
                // client 段 5 键入诊断（§6.4 改动面：仅打点，值域裁决在 validate()——D201 定式）：
                + " client.timeout=" + properties.getClient().getRequestTimeoutMs()
                + "/" + properties.getClient().getInitializationTimeoutMs()
                + " spawnWait=" + properties.getClient().getSpawnWaitMs()
                + " toolsChanged=" + properties.getClient().isToolsListChangedEnabled()
                + " bridge=" + properties.getClient().isDialogBridgeEnabled());
    }
}
