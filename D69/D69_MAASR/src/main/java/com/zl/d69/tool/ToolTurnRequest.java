package com.zl.d69.tool;

import com.zl.d69.tool.ToolExecutionService;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;
import java.util.Map;

/**
 * 一次带工具对话回合的装配入参（受控组合：回调列表 + ToolContext 受控键值 Map）。
 *
 * <p>contextValues 必须经 {@link ToolExecutionService#controlledContext} 构造（常量键+受控类型，
 * §3.2 值约束），禁业务集合裸入。</p>
 */
public record ToolTurnRequest(List<ToolCallback> callbacks, Map<String, Object> contextValues) {

    public ToolTurnRequest {
        callbacks = List.copyOf(callbacks);
        contextValues = Map.copyOf(contextValues);
    }
}
