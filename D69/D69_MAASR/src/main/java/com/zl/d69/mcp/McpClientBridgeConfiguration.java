package com.zl.d69.mcp;

import com.zl.d69.mcp.McpClientSessionFactory;
import com.zl.d69.mcp.McpLocalClient;
import com.zl.d69.mcp.McpLocalProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 客户端装配位（新增，A-78 推荐落法：<b>装"能力"不装"连接"</b>）。
 *
 * <p><b>条件闸</b>：仅当 {@code app.mcp.client.dialog-bridge-enabled=true} 时装配——
 * 默认关闭态容器内<b>零本代 bean</b>，主应用启动行为与 D58 终态恒等（DoD-10/#11 的容器面）。</p>
 *
 * <p><b>为什么 bean 只有工厂没有桥</b>（A-79 铁律的装配面形态）：桥接实例必然绑一个
 * {@link McpLocalClient.Session}，而 Session 意味着一个已 spawn 的 P2 子进程——若在启动期
 * 就把它做成单例 bean，等于"应用一起来就派生进程+管道"，违反 {@code launch:manual} 铁律
 * （yml L65/L78 在册承诺）与 §2.3-4。故本装配位交付的是<b>能力可达性</b>（容器内可注入工厂、
 * 演示/业务服务经它按需开会话），连接生命周期仍由调用方显式管理（open→use→close）。</p>
 *
 * <p><b>实测义务</b>：A-78 推荐附"容器启动实测（禁只跑单测）"——执行以双臂启动冒烟完成
 * </p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.mcp.client", name = "dialog-bridge-enabled", havingValue = "true")
public class McpClientBridgeConfiguration {

    /** 键位驱动的会话工厂（无状态、无副作用；spawn 只发生在调用方 open() 之后）。 */
    @Bean
    public McpClientSessionFactory mcpClientSessionFactory(McpLocalProperties properties) {
        return new McpClientSessionFactory(properties);
    }
}
