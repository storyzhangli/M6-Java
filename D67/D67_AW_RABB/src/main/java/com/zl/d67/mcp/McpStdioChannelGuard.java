package com.zl.d67.mcp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import com.zl.d67.mcp.McpLocalServerMain;
import org.slf4j.ILoggerFactory;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Stdio 协议信道的纯净性保障（KP88 的<b>运行面</b>执行体）。
 *
 * <p><b>本类是本代实测抓出的一个真缺陷的修复，任务书 §8.5 未覆盖这一面</b>。
 * §8.5 只叮嘱"Server 侧 {@code System.out.println} 会污染 JSON-RPC 流，诊断一律走
 * {@code System.err}"——这条我们照做了（本包零 {@code System.out}）。
 * 但首轮真跑证明链路仍然不通，症状是 Client 侧 {@code initialize} 超时；
 * 抓子进程 stdout 才看到污染源不是我们的代码，而是 <b>logback 的默认 root appender</b>：
 * {@code McpLocalServerMain} 是不启动 Spring 容器的纯 main 进程，
 * 因此不会装载 {@code logback-spring.xml}，logback 直接回落内置默认配置，
 * 其 ConsoleAppender 的 target 是 {@code System.out}。于是 SDK 自己那行
 * {@code INFO io.modelcontextprotocol.server.McpAsyncServer -- Client initialize request ...}
 * 就混进了协议信道，Client 解析帧失败。</p>
 *
 * <p><b>为什么不改用配置文件解决</b>：本代先试
 * {@code -Dlogback.configurationFile=classpath:logback-mcp-stdio.xml}，实测<b>无效</b>
 * ——stdout 上的默认 appender 照旧（logback 对该 classpath 形态静默失败并回落默认配置）。
 * 与其留一个"写了但不起作用"的配置文件（那本身就是一种虚假指向），
 * 不如在进程入口显式重绑 appender：确定生效、可被守卫静态核对、也不新增资源文件。</p>
 *
 * <p><b>时机要求</b>：必须在任何 MCP 类真正打日志之前调用，故挂在
 * {@link McpLocalServerMain#main} 的第一条语句。本方法幂等，重复调用只会重建同名 appender。</p>
 *
 * <p><b>代际归属</b>：M5-Java / 「本地 MCP Server 最小实现收」（2026-12）。
 */
final class McpStdioChannelGuard {

    /** 本代重绑后的 appender 名，守卫按此名核对。 */
    static final String APPENDER_NAME = "d67-mcp-stderr";

    private McpStdioChannelGuard() {
    }

    /**
     * 把 root logger 的所有 appender 换成 stderr 形态，并把 root 级别收到 WARN。
     *
     * @return 实际摘掉的旧 appender 名清单（供 main 打印取证；为空说明本 JVM 此前无 appender）
     */
    static List<String> redirectRootLoggingToStderr() {
        ILoggerFactory factory = LoggerFactory.getILoggerFactory();
        if (!(factory instanceof LoggerContext context)) {
            // 非 logback 实现时不强行处理：本代运行面固定用 Boot 默认 logback-classic，
            // 真出现别的实现属环境异常，留 stderr 一句话比静默更安全。
            System.err.println("[d67-mcp] slf4j backend is not logback ("
                    + factory.getClass().getName() + "), channel guard skipped");
            return List.of();
        }
        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        List<String> detached = new ArrayList<>();
        for (var it = root.iteratorForAppenders(); it.hasNext(); ) {
            var appender = it.next();
            detached.add(appender.getName());
            root.detachAppender(appender);
        }
        for (String name : detached) {
            root.detachAppender(name);
        }

        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern("%d{HH:mm:ss.SSS} [%thread] %-5level %logger{36} - %msg%n");
        encoder.setCharset(java.nio.charset.StandardCharsets.UTF_8);
        encoder.start();

        ConsoleAppender<ILoggingEvent> appender = new ConsoleAppender<>();
        appender.setContext(context);
        appender.setName(APPENDER_NAME);
        // 关键一行：协议信道在 stdout，日志只能去 stderr。
        // 实测 logback 1.5.34 的入口是 setTarget(String)（取 "System.out" / "System.err"），
        // <b>不存在</b> ConsoleAppender.Target 嵌套枚举——那个 ConsoleTarget 枚举在
        // ch.qos.logback.core.joran.spi 包下，只服务 XML 解析，编程式写它编译不过（本代实测）。
        appender.setTarget("System.err");
        appender.setEncoder(encoder);
        appender.start();

        root.addAppender(appender);
        root.setLevel(Level.WARN);
        return detached;
    }
}
