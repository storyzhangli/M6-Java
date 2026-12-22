package com.zl.d69.mcp;

import com.zl.d69.mcp.McpClientSessionFactory;
import com.zl.d69.mcp.McpLocalProperties;
import com.zl.d69.mcp.McpLocalServerMain;
import com.zl.d69.mcp.McpLocalSpec;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * MCP Client 装配（Stdio 拉起侧）——本代 DoD-1 的另一半：<b>由本进程真的起一个 OS 子进程</b>。
 *
 * <p><b>DoD-1 的硬判据是"两个 OS 进程"</b>。在同一 JVM 里 new 一个 Server 再直接调它的方法
 * （所谓 direct 调用）确实能跑通业务逻辑，但那只是函数调用，没有 JSON-RPC 帧、没有管道、
 * 没有进程边界，任务书明令<b>直接判 FAIL</b>。本类的价值就是把这个边界做实：
 * 父进程持有 {@link McpSyncClient}，子进程是另一个 {@code java} 进程跑的
 * {@link McpLocalServerMain}，二者之间只有 stdin/stdout 管道。</p>
 *
 * <p><b>参数顺序有硬性要求</b>：{@code -D} 系统属性与 {@code -cp} 必须排在主类名<b>之前</b>，
 * 排在之后的部分会被当作程序参数传给 main，JVM 不会解析。这是本代最容易写错且症状最诡异的一处
 * （表现通常是"找不到主类"）。</p>
 *
 * <p><b>编码硬令（§8.5）</b>：子进程必须带 {@code -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8}，
 * 否则 {@link McpLocalSpec#TOOL_DESCRIPTION} 等中文字段在 transcript 里乱码——本代首轮实跑已踩过。</p>
 *
 * 判据来源：任务书 §8.5；DoD-1/KP88/KP90。</p>
 */
public final class McpLocalClient {

    /** 握手与单次请求超时：取 12s，短于 Server 侧 20s，使"子进程起不来"能快速暴露而不是拖满。 */
    public static final Duration CLIENT_TIMEOUT = Duration.ofSeconds(12);

    private McpLocalClient() {
    }

    /**
     * 当前 JVM 的可执行文件路径（不依赖 PATH，避免命中另一个 java）。
     *
     * <p><b>G-1 豁免注记（A-80 推荐落地，承 D205）</b>：本方法含 {@code java.io.File} 全限定用法
     * （{@code new java.io.File(exe).isFile()}），系子进程 java 定位的<b>必要用途</b>——
     * 仅做存在性判断，不构造业务路径、不读写文件内容，不触"路径穿越／文件读写"本意。
     * 守卫尺扩为 {@code new\s+(java\.io\.)?File\(} 后本行为唯一豁免点，其余新件一律禁用。</p>
     */
    public static String currentJavaExecutable() {
        String home = System.getProperty("java.home", "");
        String exe = System.getProperty("os.name", "").toLowerCase().contains("win")
                ? home + java.io.File.separator + "bin" + java.io.File.separator + "java.exe"
                : home + java.io.File.separator + "bin" + java.io.File.separator + "java";
        return new java.io.File(exe).isFile() ? exe : "java";
    }

    /**
     * 子进程 classpath：直接复用本进程的 {@code java.class.path}。
     *
     * <p>这条取值是自洽的：能让<b>当前</b> JVM 加载到 {@link McpLocalServerMain} 的那份
     * classpath，必然也能让子 JVM 加载到它——无需去猜 {@code target/classes} 的真实位置，
     * 也不必关心 surefire 是用完整列表还是 booter jar 形态（后者靠 MANIFEST Class-Path 同样可解析）。</p>
     */
    public static String currentClasspath() {
        return System.getProperty("java.class.path", "");
    }

    /**
     * 组装子进程启动参数（不启动），供守卫断言与实际拉起共用同一份构造逻辑。
     *
     * @param extraSystemProperties 追加注入的 {@code -D} 属性（如只读探测的库连接参数），可为空
     */
    public static ServerParameters serverParameters(String javaExe, String classpath,
                                                   List<String> extraSystemProperties) {
        return serverParameters(javaExe, classpath, extraSystemProperties, null);
    }

    /**
     * 主类注入重载（唯一装配体）：{@code mainClass} 为 null 时回落生产入口
     * {@link McpLocalServerMain}。测试面的"真子进程 + device-tool 开启态"臂
     * （{@code McpTestServerMain}，D58 NOT RUN 承接项）需要替换被拉起主类，
     * 而 argv 组装（-D 顺序、编码硬令、enabled 注入位）必须与生产<b>同一实现</b>——
     * 故扩展本方法而非在测试侧重写一份（DoD-2 判据的构造逻辑单源）。
     */
    public static ServerParameters serverParameters(String javaExe, String classpath,
                                                   List<String> extraSystemProperties, String mainClass) {
        List<String> argv = new ArrayList<>();
        argv.add("-cp");
        argv.add(classpath);
        argv.add("-Dfile.encoding=UTF-8");
        argv.add("-Dstdout.encoding=UTF-8");
        argv.add("-Dstderr.encoding=UTF-8");
        // KP88 信道纯净：本代不在此注入 logback 配置文件——实测 -Dlogback.configurationFile=classpath:...
        // 会被静默忽略并回落 logback 默认配置（其 ConsoleAppender 目标是 System.out，正是污染源）。
        // 真正的修复在子进程入口由 McpStdioChannelGuard 重绑 appender 到 System.err，
        // 那里才是确定生效的位置（详见该类的实测说明）。
        // 阻塞开关 1：子进程侧必须显式开 enabled，否则 McpLocalServerMain 会拒启（exit=2）。
        argv.add("-Dd69.mcp.enabled=true");
        argv.add("-Dd69.mcp.transport=" + McpLocalSpec.TRANSPORT_STDIO);
        if (extraSystemProperties != null) {
            for (String p : extraSystemProperties) {
                if (p != null && !p.isBlank()) {
                    argv.add(p);
                }
            }
        }
        // 主类名必须最后：其后的 token 一律视为程序参数。
        argv.add(mainClass == null || mainClass.isBlank()
                ? McpLocalServerMain.class.getName() : mainClass);
        return ServerParameters.builder(javaExe).args(argv).build();
    }

    /**
     * 起子进程并返回已完成装配的 Client。重载形态，供 KP88 取证收集子进程 stderr。
     *
     * <p>不做 {@code initialize()}：是否握手成功、协商到哪个协议版本，属于测试与演示需要
     * 分别断言的事实，藏在工厂方法里就没法取证（D151 的协商值靠返回值取）。
     * 调用方负责 {@code closeGracefully()}。</p>
     *
     * @param stdErrorHandler 子进程 stderr 行的回调；{@code null} 表示不收集。
     *                        Stdio 模式下 stdout 是协议信道，诊断只出现在 stderr，
     *                        故本回调是"确有诊断走对了信道"的直接取证入口。
     */
    public static McpSyncClient launch(List<String> extraSystemProperties,
                                       java.util.function.Consumer<String> stdErrorHandler) {
        return launch(extraSystemProperties, stdErrorHandler, null, null, null);
    }

    /**
     * 全参重载：超时与工具列表变化消费者由入参供给（G-c1/G-c3 缺口闭合的最小改动形态）。
     *
     * <p>与 2 参入口共用<b>唯一装配体</b>——参数为 null 时逐项回落既有默认
     * （{@link #CLIENT_TIMEOUT}／不注册 consumer），故既有行为恒等（DoD-1"4 入口签名零变化"
     * 由旧形改为委托保证）。{@code toolsChangeConsumer} 传非 null 即注册
     * {@code SyncSpec#toolsChangeConsumer}（§8.2 实测存在）；键位面默认关
     * （{@code client.tools-list-changed-enabled=false}），注册与否由调用方决策（A-76 定式：
     * 开关裁决在 {@link McpClientSessionFactory}，本类只提供能力面）。</p>
     *
     * <p>刻意<b>不</b>校验 {@code requestTimeout < server 超时}：跨进程取不到对端配置值，
     * 该硬尺在 {@link McpLocalProperties#validate()} 键位面兜底（C3/D201 定式——校验落点
     * 唯一在配置装载处，装配入口重复校验会造成两套裁决）。</p>
     */
    public static McpSyncClient launch(List<String> extraSystemProperties,
                                       java.util.function.Consumer<String> stdErrorHandler,
                                       Duration requestTimeout,
                                       Duration initializationTimeout,
                                       java.util.function.Consumer<List<McpSchema.Tool>> toolsChangeConsumer) {
        return newSession(extraSystemProperties, stdErrorHandler,
                requestTimeout, initializationTimeout, toolsChangeConsumer).client();
    }

    /** 便捷入口：无附加属性、不收集 stderr。 */
    public static McpSyncClient launch() {
        return launch(List.of(), null);
    }

    /**
     * 取子进程传输句柄，用于 {@code awaitForExit()}（T-E 需要"进程真的退了"的硬证据）。
     *
     * <p>SDK 的 {@code McpSyncClient} 不暴露底层 transport，故这里以工厂形态把 transport 一并返回，
     * 而不是让调用方反射去掏私有字段。</p>
     */
    public static Session newSession(List<String> extraSystemProperties,
                                     java.util.function.Consumer<String> stdErrorHandler) {
        return newSession(extraSystemProperties, stdErrorHandler, null, null, null);
    }

    /**
     * 全参形态（唯一装配体）：既有 2 参入口委托至此，null 逐项回落既有默认，行为恒等。
     *
     * <p>超时入参使 C5/C3 用例可在测试尺度（数百毫秒）复现超时与拒启，而不必挂满 12 s
     * （A-77 键位面由 {@code app.mcp.client.*} 承担，入参面在此承担——两层各司其职，
     * {@link McpClientSessionFactory} 负责把键位值翻译成这里的入参）。</p>
     */
    public static Session newSession(List<String> extraSystemProperties,
                                     java.util.function.Consumer<String> stdErrorHandler,
                                     Duration requestTimeout,
                                     Duration initializationTimeout,
                                     java.util.function.Consumer<List<McpSchema.Tool>> toolsChangeConsumer) {
        return newSession(extraSystemProperties, stdErrorHandler,
                requestTimeout, initializationTimeout, toolsChangeConsumer, null);
    }

    /**
     * 六参全能力形态（唯一装配体）：主类可注入（测试态 {@code McpTestServerMain} 臂），
     * null=生产入口。其余参数语义同五参 javadoc。
     */
    public static Session newSession(List<String> extraSystemProperties,
                                     java.util.function.Consumer<String> stdErrorHandler,
                                     Duration requestTimeout,
                                     Duration initializationTimeout,
                                     java.util.function.Consumer<List<McpSchema.Tool>> toolsChangeConsumer,
                                     String mainClass) {
        McpJsonMapper mapper = McpJsonDefaults.getMapper();
        ServerParameters params = serverParameters(currentJavaExecutable(), currentClasspath(),
                extraSystemProperties, mainClass);
        StdioClientTransport transport = new StdioClientTransport(params, mapper);
        if (stdErrorHandler != null) {
            transport.setStdErrorHandler(stdErrorHandler);
        }
        McpClient.SyncSpec spec = McpClient.sync(transport)
                .requestTimeout(requestTimeout != null ? requestTimeout : CLIENT_TIMEOUT)
                .initializationTimeout(initializationTimeout != null ? initializationTimeout : CLIENT_TIMEOUT)
                .clientInfo(new McpSchema.Implementation(McpLocalSpec.CLIENT_NAME, McpLocalSpec.CLIENT_VERSION))
                .capabilities(McpSchema.ClientCapabilities.builder().build());
        if (toolsChangeConsumer != null) {
            spec.toolsChangeConsumer(toolsChangeConsumer);
        }
        McpSyncClient client = spec.build();
        return new Session(client, transport);
    }

    /** Client 与其底层 Stdio 传输的成对句柄（传输侧提供 {@code awaitForExit()}）。 */
    public record Session(McpSyncClient client, StdioClientTransport transport) {
    }
}
