package com.zl.d73.adapter.deepseek;

import com.zl.d73.adapter.ChatModelPort;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.deepseek.DeepSeekAssistantMessage;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * DeepSeek 的 {@link ChatModelPort} 实现。
 *
 * <p>本类是 DeepSeek 专有类型（{@link DeepSeekChatOptions}、{@link DeepSeekAssistantMessage}）
 * 的受控边界：供应商类型只在本适配包内出现，业务服务层只依赖中立的 {@link ChatModelPort}。
 * 仅在 {@code app.ai.mode=deepseek} 时装配。</p>
 */
@Component
@ConditionalOnProperty(prefix = "app.ai", name = "mode", havingValue = "deepseek")
public class DeepSeekChatAdapter implements ChatModelPort {

    /**
     * 构造 DeepSeek 专有的每次请求选项，并以可移植 {@link ChatOptions} 类型返回。
     */
    @Override
    public ChatOptions requestOptions(String model) {
        return DeepSeekChatOptions.builder().model(model).build();
    }

    /**
     * 带工具声明的请求选项（javap 实证 builder 的
     * {@code toolCallbacks/toolContext/internalToolExecutionEnabled} 均 public）。
     *
     * <p><b>{@code internalToolExecutionEnabled(false)} 为不可让渡项</b>（D45 R-G3/H2 技术支点）：
     * 框架只把 tool_calls 交回应用端，工具执行/权限裁决/审计全部归 {@code ToolExecutionService}。
     * toolCallbacks/toolContext 原样透传，本适配层不做任何执行。</p>
     */
    @Override
    public ChatOptions requestToolOptions(String model,
                                          List<ToolCallback> toolCallbacks,
                                          Map<String, Object> toolContext) {
        return DeepSeekChatOptions.builder()
                .model(model)
                .toolCallbacks(toolCallbacks)
                .toolContext(toolContext)
                .internalToolExecutionEnabled(false)
                .build();
    }

    /**
     * 仅当运行时消息为 DeepSeek 专有子类型时读取 reasoning_content，否则返回 null。
     */
    @Override
    public String reasoningContent(AssistantMessage message) {
        if (message instanceof DeepSeekAssistantMessage deepSeekMessage) {
            return deepSeekMessage.getReasoningContent();
        }
        return null;
    }
}
