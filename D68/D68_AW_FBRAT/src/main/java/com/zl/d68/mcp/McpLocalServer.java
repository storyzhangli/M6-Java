package com.zl.d68.mcp;

import com.zl.d68.mcp.DeviceStatusMcpTool;
import com.zl.d68.mcp.EquipmentPromptProvider;
import com.zl.d68.mcp.FaultManualResourceProvider;
import com.zl.d68.mcp.McpLocalProperties;
import com.zl.d68.mcp.McpPrincipalBinding;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;

/**
 * MCP Server 装配（路线 Y：SDK 直连 + Stdio 传输，零网络端口）。
 *
 * <p><b>代际修订（「暴露设备查询 MCP Tool」）</b>：冻结的"单工具"在 变为
 * "一主一委"——{@code one_line_runtime_status}（自造只读）恒在，{@code get_device_status}
 * 按 {@code app.mcp.device-tool.enabled}（默认 false）条件装配。默认关闭态下 tools 恰 1 件、
 * 逐帧行为与 D56 恒等（KP106）；装配点仍唯一（本类），运行时判据仍取 {@code listTools()}。</p>
 *
 * <p><b>三种构造形态与本代取舍</b>：SDK 的 {@code McpServer.sync(...)} 有三个重载，分别吃
 * {@code McpServerTransportProvider}（本代唯一使用）、{@code McpStreamableServerTransportProvider}、
 * {@code McpStatelessServerTransport}。后两者属 HTTP 系传输，本代不碰——
 * 官方安全原文指出 HTTP 系传输默认会公开未认证端点，而 Stdio 不存在该议题，
 * 故"安全边界"不在本代需求内（§3 路线判定）。</p>
 *
 * <p><b>Stdio 的两个构造器都留着，用途不同</b>：</p>
 * <ul>
 *   <li>{@code StdioServerTransportProvider(mapper)}——真实进程形态，绑 {@code System.in}/{@code System.out}，
 *       供 {@link McpLocalServerMain} 与 L2 集成测试起子进程用；</li>
 *   <li>{@code StdioServerTransportProvider(mapper, in, out)}——注入流形态，
 *       供 L1 单元测试在<b>同一 JVM 内</b>造内存管道跑协议往返，不必起子进程，异常细节可控可断。</li>
 * </ul>
 * <p>两层都必须有：只做 L1 证不了"真实进程间链路"（违 DoD-1），只做 L2 断不稳且慢（§9.1）。</p>
 *
 * <p><b>{@code closeGracefully()} 的返回类型是实测纠偏点</b>：Server 侧
 * {@link McpSyncServer#closeGracefully()} 返回 {@code void}，<b>只有 Client 侧</b>
 * {@code McpSyncClient.closeGracefully()} 返回 {@code boolean}。T-E 要断"优雅关闭返回真值"，
 * 只能断 Client 侧；若照直觉断 Server 侧返回值，编译即不过。</p>
 *
 * <p><b>代际归属</b>：M5-Java / 「本地 MCP Server 最小实现收」（2026-12）。
 * 判据来源：任务书 §8.2/§8.3；KP86/KP87/KP88。</p>
 */
public final class McpLocalServer implements AutoCloseable {

    private final McpSyncServer server;

    private McpLocalServer(McpSyncServer server) {
        this.server = server;
    }

    /**
     * 装配并启动 Stdio 形态的同步 MCP Server（D56 既有签名，行为恒等——device-tool 默认关）。
     *
     * <p><b>接线纪律（§8.1：装配点唯一）</b>：本方法与五参重载共用同一段装配主体——
     * "注册了几只工具"必须始终只由一处装配代码回答，开两个平行装配体会让运行时判据
     * （{@code listTools()}）与代码判据分家。本入口没有治理面实例（纯 main 子进程/演示链路），
     * 若此时 device-tool 开关已打开必须 fail-fast——静默只注册 1 件就是
     * "配置显示已开启、实际未暴露"的假象（§7.2 约束①的镜像面）。</p>
     *
     * @param in  协议入站流；传 {@code null} 表示用 {@code System.in}（真实进程形态）
     * @param out 协议出站流；传 {@code null} 表示用 {@code System.out}
     */
    public static McpLocalServer start(McpLocalProperties props, InputStream in, OutputStream out) {
        if (props.getDeviceTool().isEnabled()) {
            throw new IllegalStateException(
                    "app.mcp.device-tool.enabled=true 但本入口无委派件实例；"
                            + "设备工具需宿主经四参 start 显式装配（任务书 §8.1）");
        }
        return start(props, in, out, (DeviceStatusMcpTool) null);
    }

    /**
     * 新增装配重载：同一条装配链上按 {@code app.mcp.device-tool.enabled} 决定第二只工具。
     *
     * <p>开关关闭（默认）时新形参允许为 null 且<b>不装配</b>设备工具——tools 仍恰 1 件，
     * 与 D56 行为恒等（KP106）；开关打开时 {@code deviceTool} 必给（null 即拒启），
     * 其内部绑定的 {@code binding} 可为 null（演示无绑定形态，由既有 fail-closed 自然产出
     * 拒绝，本代不在门面侧另写拒绝分支——DoD-1）。</p>
     *
     * <p><b>装配责任外移的定案（D183）</b>：本入口收<b>已装配的委派件实例</b>而非
     * {@code ToolExecutionService}——若在本类内 {@code new DeviceStatusTool(history, extractor, ...)}，
     * mcp 包代码区就会出现 ChatHistoryService/DeviceInformationExtractor 类型引用，
     * 与任务书 G-2 尺（10 件代码区 0 命中数据访问类型）直接冲突。数据访问类型的组装点
     * 因此移出 mcp 包（测试夹具 / 未来 Spring 装配位），委派决策仍零复制、判定仍在治理面。</p>
     *
     * <p><b>身份来源纪律</b>：身份唯一入口是委派件装配时绑定的 {@link McpPrincipalBinding}
     * （§3.3 通道①）；本包任何位置不得调用请求属性型上下文入口（F-17/G-3），
     * 不得采信 {@code arguments} 内的任何身份字段（剥离纪律在治理面 :391-397，零复制）。</p>
     */
    public static McpLocalServer start(McpLocalProperties props, InputStream in, OutputStream out,
                                       DeviceStatusMcpTool deviceTool) {
        return start(props, in, out, deviceTool, null, null);
    }

    /**
     * 六参装配重载（「MCP 资源/Prompt 与工具边界」§7.2；既有四参改为委托，签名与行为零变化）。
     *
     * <p>资源/Prompt 面沿用 D183 装配外移纪律：开关开启而委派件缺席即拒启（禁静默降级为
     * "声明能力但清单为空"的假暴露）；两开关任一为真而总开关 {@code app.mcp.enabled=false}
     * 同样拒启——禁"子开关开、总开关关"静默组合（§7.2 拒启规则 3，对齐 yml L65 三重阻塞语义）。
     * 关闭态<b>不调用</b> {@code resources(...)}/{@code prompts(...)} 注册臂且 capabilities
     * 不声明该面（"传空集合是否仍声明能力"属 SDK 未实测语义，用不调用规避——§7.2 定案）。</p>
     */
    public static McpLocalServer start(McpLocalProperties props, InputStream in, OutputStream out,
                                       DeviceStatusMcpTool deviceTool,
                                       FaultManualResourceProvider resourceProvider,
                                       EquipmentPromptProvider promptProvider) {
        return start(props, in, out, deviceTool, resourceProvider, promptProvider,
                java.util.List.of());
    }

    /**
     * 七参装配重载（需求 R1「将 MCP 接入主业务工具集」；既有六参改为委托，签名与行为零变化）。
     *
     * <p>{@code nativeTools} 是<b>已装配好的门面集合</b>，装配方（{@code McpServerProductionAssembly}
     * ／测试夹具）决定集合内容，本类只负责三件事：①总闸与集合的非空互斥校验（禁静默组合）；
     * ②白名单过滤；③<b>重复名拒启</b>。工具差异（名字／schema／描述／委派）全在
     * {@link NativeToolMcpFacade} 内部按 {@code ToolDescriptor} 取值，本类<b>不出现任何工具名字面量</b>
     * ——否则就是「MCP 侧另写一套清单」。</p>
     *
     * <p><b>恒等锚（DoD-2）</b>：{@code app.mcp.native-tools.enabled=false}（默认）且传入空集合时，
     * 本节整体不执行，注册面与 D61 终态逐帧恒等（tools 恰 1 或 2 件，取决于 device-tool 开关）。</p>
     */
    public static McpLocalServer start(McpLocalProperties props, InputStream in, OutputStream out,
                                       DeviceStatusMcpTool deviceTool,
                                       FaultManualResourceProvider resourceProvider,
                                       EquipmentPromptProvider promptProvider,
                                       java.util.List<NativeToolMcpFacade> nativeTools) {
        props.validate();
        if (props.getDeviceTool().isEnabled() && deviceTool == null) {
            throw new IllegalStateException(
                    "app.mcp.device-tool.enabled=true 需要已装配的 DeviceStatusMcpTool"
                            + "（委派既有治理面，禁降级直连）");
        }
        if (props.getResource().isEnabled() && resourceProvider == null) {
            throw new IllegalStateException(
                    "app.mcp.resource.enabled=true 需要已装配的 FaultManualResourceProvider"
                            + "（委派既有语料链，禁降级直读文件）");
        }
        if (props.getPrompt().isEnabled() && promptProvider == null) {
            throw new IllegalStateException(
                    "app.mcp.prompt.enabled=true 需要已装配的 EquipmentPromptProvider"
                            + "（委派既有模板服务，禁降级自造渲染）");
        }
        if ((props.getResource().isEnabled() || props.getPrompt().isEnabled()) && !props.isEnabled()) {
            throw new IllegalStateException(
                    "app.mcp.resource/prompt.enabled=true 但总开关 app.mcp.enabled=false"
                            + "（三重阻塞语义：子开关开而总开关关属静默组合，拒启，§7.2-3）");
        }
        // ===== R1 两闸（对齐 device-tool/resource 既有拒启形态，禁任何静默组合）=====
        if (props.getNativeTools().isEnabled() && (nativeTools == null || nativeTools.isEmpty())) {
            throw new IllegalStateException(
                    "app.mcp.native-tools.enabled=true 需要装配方传入非空门面集合（缺集合而照常启动"
                            + "即「配置显示已开启、实际未暴露」的假暴露，对齐 §7.2 约束①）");
        }
        if (!props.getNativeTools().isEnabled() && nativeTools != null && !nativeTools.isEmpty()) {
            throw new IllegalStateException(
                    "app.mcp.native-tools.enabled=false 但传入 " + nativeTools.size()
                            + " 个门面（子开关关而委派件已装配属静默组合，拒启，对齐 §7.2-3）");
        }

        // KP86：JSON 映射唯一入口。mcp-json-jackson2 内 json.jackson 与 json.jackson2 双轨包并存，
        // 而 META-INF/services 只注册 jackson2 —— 直接 new 旧包实现类属"能编译但走未注册路径"（D148）。
        McpJsonMapper mapper = McpJsonDefaults.getMapper();

        StdioServerTransportProvider transport = (in == null || out == null)
                ? new StdioServerTransportProvider(mapper)
                : new StdioServerTransportProvider(mapper, in, out);

        OneLineRuntimeStatusTool tool = new OneLineRuntimeStatusTool(mapper);
        // 注册表唯一装配点（§8.1）：所有工具一律进同一 specs 表，"注册了几只"只由本方法回答。
        java.util.List<McpServerFeatures.SyncToolSpecification> specs =
                new java.util.ArrayList<>();
        specs.add(new McpServerFeatures.SyncToolSpecification(tool.toolDefinition(),
                (exchange, arguments) -> tool.handle(arguments)));

        // 第二只工具：门面委派件（开关关=不装配，行为与 D56 逐帧恒等；§4.2 装配形态）。
        if (props.getDeviceTool().isEnabled()) {
            specs.add(new McpServerFeatures.SyncToolSpecification(deviceTool.toolDefinition(),
                    (exchange, arguments) -> deviceTool.handle(arguments)));
        }

        // R1：业务工具门面入表。总闸关闭态本节不执行（恒等锚）。
        java.util.List<String> nativeHidden = new java.util.ArrayList<>();
        if (props.getNativeTools().isEnabled()) {
            for (NativeToolMcpFacade facade : nativeTools) {
                if (!props.getNativeTools().isAllowed(facade.toolName())) {
                    // 白名单未放行＝刻意不暴露，必须留痕，禁与"装配方没传"混为一谈。
                    nativeHidden.add(facade.toolName() + "(allowlist)");
                    continue;
                }
                specs.add(new McpServerFeatures.SyncToolSpecification(facade.toolDefinition(),
                        (exchange, arguments) -> facade.handle(arguments)));
            }
        }

        // 重复名拒启：device-tool 与 native-tools 在 T1 上天然重叠（两者都指向 get_device_status）。
        // SDK 侧后注册者语义未实测，禁依赖覆盖行为——重叠一律装配期暴露。
        java.util.Set<String> registeredNames = new java.util.HashSet<>();
        for (McpServerFeatures.SyncToolSpecification s : specs) {
            if (!registeredNames.add(s.tool().name())) {
                throw new IllegalStateException("MCP 工具名重复注册: " + s.tool().name()
                        + "（device-tool 与 native-tools 覆盖面重叠时须由装配方去重，禁依赖 SDK 覆盖行为）");
            }
        }

        // C6 能力声明拼装：关闭态与 D57 终态逐帧恒等（§5.5 五项恒等的能力面对象）。
        McpSchema.ServerCapabilities.Builder cb = McpSchema.ServerCapabilities.builder().tools(true);
        if (props.getResource().isEnabled()) {
            cb = cb.resources(false, false);   // listChanged, subscribe——均 false（C6 冻结）
        }
        if (props.getPrompt().isEnabled()) {
            cb = cb.prompts(false);            // listChanged=false（C6 冻结）
        }

        var builder = McpServer.sync(transport)
                .serverInfo(props.getServer().getName(), props.getServer().getVersion())
                .capabilities(cb.build())
                .requestTimeout(Duration.ofMillis(props.getServer().getRequestTimeoutMs()))
                // D150：本开关对未知工具行为无差异，取配置值仅为贯通键位，不参与任何行为断言。
                .strictToolNameValidation(props.getServer().isStrictToolNameValidation())
                .jsonMapper(mapper)
                .tools(specs);
        // §7.2 定案：关闭态**不调用** resources/prompts 臂（"传空集合是否仍声明能力"属
        // SDK 未实测语义，禁入关闭态路径——§5.5 与 D57 逐帧恒等由此保证）。
        McpSyncServer built;
        if (props.getResource().isEnabled() && props.getPrompt().isEnabled()) {
            built = builder.resources(resourceSpecs(resourceProvider))
                    .prompts(promptSpecs(promptProvider)).build();
        } else if (props.getResource().isEnabled()) {
            built = builder.resources(resourceSpecs(resourceProvider)).build();
        } else if (props.getPrompt().isEnabled()) {
            built = builder.prompts(promptSpecs(promptProvider)).build();
        } else {
            built = builder.build();
        }

        // instructions 允许显式留空；非空才调用，避免把空串写进协议字段造成"有说明但为空"的歧义。
        String instructions = props.getServer().getInstructions();
        if (instructions != null && !instructions.isBlank()) {
            System.err.println("[d68-mcp] instructions configured, length=" + instructions.length());
        }
        // 诊断一律 stderr：stdout 此刻已被协议占用，println 一行就是一帧脏数据。
        System.err.println("[d68-mcp] server started transport=stdio tools="
                + built.listTools().size()
                + " resources=" + (props.getResource().isEnabled()
                        ? resourceProvider.resourceDefinitions().size() : McpLocalSpec.RESOURCE_COUNT_DEFAULT)
                + " prompts=" + (props.getPrompt().isEnabled()
                        ? promptProvider.promptDefinitions().size() : McpLocalSpec.PROMPT_COUNT_DEFAULT)
                + " nativeEnabled=" + props.getNativeTools().isEnabled()
                + " nativeHidden=" + nativeHidden
                + " pid=" + ProcessHandle.current().pid());
        return new McpLocalServer(built);
    }

    /** 资源臂注册表（开启态专用；逐支绑定 read handler——第二参是 request record，D187）。 */
    private static java.util.List<McpServerFeatures.SyncResourceSpecification> resourceSpecs(
            FaultManualResourceProvider provider) {
        return provider.resourceDefinitions().stream()
                .map(r -> new McpServerFeatures.SyncResourceSpecification(r,
                        (exchange, request) -> provider.read(request)))
                .toList();
    }

    /** Prompt 臂注册表（开启态专用；同 D187 纪律，第二参是 GetPromptRequest record）。 */
    private static java.util.List<McpServerFeatures.SyncPromptSpecification> promptSpecs(
            EquipmentPromptProvider provider) {
        return provider.promptDefinitions().stream()
                .map(p -> new McpServerFeatures.SyncPromptSpecification(p,
                        (exchange, request) -> provider.get(request)))
                .toList();
    }

    /**
     * 当前注册工具列表（KP87 运行时判据：数量与名称都要来自这里，不能只看装配代码）。
     *
     * <p>返回<b>裸 List</b> 而非 SDK 的 {@code ListToolsResult}：后者在本版 SDK 中只有
     * {@code (List,String)} 与 {@code (List,String,Map)} 两个构造器（javap 实测），
     * 无单参构造器——手写包装需为 cursor/meta 补 null，属无信息量的样板。
     * 分页语义不是本代需求，取裸列表最直接。</p>
     */
    public java.util.List<McpSchema.Tool> listTools() {
        return server.listTools();
    }

    public McpSchema.Implementation serverInfo() {
        return server.getServerInfo();
    }

    public McpSchema.ServerCapabilities capabilities() {
        return server.getServerCapabilities();
    }

    /** 底层句柄，仅供守卫型测试取用；业务侧不应绕过本类直接操作。 */
    public McpSyncServer delegate() {
        return server;
    }

    /**
     * 优雅关闭。SDK 侧返回 {@code void}（见类注释），故本方法不返回布尔——
     * "关闭是否成功"由调用方通过 Client 侧 {@code closeGracefully()} 与子进程存活状态判定。
     */
    public void shutdown() {
        server.closeGracefully();
        System.err.println("[d68-mcp] server closed gracefully");
    }

    @Override
    public void close() {
        shutdown();
    }
}
