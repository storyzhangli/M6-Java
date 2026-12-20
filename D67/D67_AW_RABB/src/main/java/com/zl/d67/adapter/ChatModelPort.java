package com.zl.d67.adapter;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;
import java.util.Map;

/**
 * 供应商中立的模型端口（Chat Model Port）。
 *
 * <p>把两类原本会泄漏供应商专有类型的操作收敛到适配边界：</p>
 * <ul>
 *     <li>{@link #requestOptions(String)}：按本次请求构造可移植 {@link ChatOptions}，
 *     隐藏供应商专有的 Options 类型；</li>
 *     <li>{@link #reasoningContent(AssistantMessage)}：从助手消息中提取推理内容，
 *     隐藏供应商专有的 AssistantMessage 子类型。</li>
 * </ul>
 *
 * <p>本接口只引用 Spring AI 的可移植抽象，不引用任何供应商专有类型；
 * 具体供应商实现放在 {@code adapter.<vendor>} 子包。</p>
 */
public interface ChatModelPort {

    /**
     * 按本次请求构造可移植的 ChatOptions。
     *
     * @param model 本次生效的模型名
     * @return 仅携带模型名等必要参数的可移植选项
     */
    ChatOptions requestOptions(String model);

    /**
     * 向后兼容扩展（default 方法，既有实现类与测试零改造）：
     * 构造<b>带工具声明</b>的可移植 ChatOptions。
     *
     * <p>实现类覆写时必须设置 {@code internalToolExecutionEnabled=false}
     * （D45 R-G3 冻结语义：框架不得自动执行工具，执行权归应用端
     * {@code ToolExecutionService}——这是应用侧安全决策边界的技术支点）。</p>
     *
     * <p>默认实现退化为无工具选项（不支持工具面的端口保持旧行为，工具被声明但端口不消费
     * 时由应用循环如实降级）。</p>
     *
     * @param model         本次生效的模型名
     * @param toolCallbacks 装配完成的工具回调列表（D45 冻结 Schema 手工装配产物）
     * @param toolContext   受控上下文（常量键+受控值，禁业务集合裸入）
     * @return 可移植选项；不支持工具的端口返回不含工具的选项（调用方须如实声明）
     */
    default ChatOptions requestToolOptions(String model,
                                           List<ToolCallback> toolCallbacks,
                                           Map<String, Object> toolContext) {
        return requestOptions(model);
    }

    /**
     * 从助手消息提取推理内容（reasoning content）。
     *
     * @param message Spring AI 助手消息（运行时可能是供应商专有子类型）
     * @return 推理文本；非推理模型或无推理内容时返回 {@code null}
     */
    String reasoningContent(AssistantMessage message);
}
