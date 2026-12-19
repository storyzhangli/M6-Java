package com.zl.d66.mcp;

import com.zl.d66.mcp.McpLocalServerMain;
import com.zl.d66.mcp.McpLocalSpec;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code app.mcp.*} 配置载体（§7 键位分界的唯一自研命名空间）。
 *
 * <p><b>为什么不用 {@code spring.ai.mcp.*}</b>：该命名空间归 Spring AI MCP <b>starter</b> 自动装配专用。
 * 本代走 SDK 直连（路线 Y），未引入 starter，写进去既不会生效，又制造"看起来已配 MCP"的假象
 * —— 这正是 §13 反例第 5 条。yml 内 {@code spring.ai.mcp.} 命中数必须为 0（KP85 断言集）。</p>
 *
 * <p><b>双装载路径（本类最重要的设计点）</b>：本代 MCP Server 有两个装载入口，配置来源不同：</p>
 * <ol>
 *   <li><b>Spring 入口</b>——随主应用装载，由 {@code @ConfigurationPropertiesScan}（主类已开）
 *       绑定 yml 的 {@code app.mcp.*}，含 {@code ${ENV:默认}} 占位符解析；</li>
 *   <li><b>子进程入口</b>——{@link McpLocalServerMain} 是被 Client 用 {@code java -cp} 拉起的
 *       <b>独立 JVM</b>，没有 Spring 容器、不读 yml。若强行让它去解析 application.yml，
 *       等于把"最小实现"做成"自带一套 YAML 装载器"，违最小必要原则。</li>
 * </ol>
 * <p>因此子进程侧走 {@link #fromSystemProperties()}：<b>系统属性 → 环境变量 → 代码默认</b>三级回落，
 * 由父进程（演示/测试）用 {@code -Dd66.mcp.*} 显式注入。三级顺序与 Spring 占位符
 * {@code ${ENV:默认}} 的"外部值优先、默认兜底"语义一致，不会出现两条路径判出不同结果。</p>
 *
 * 判据来源：任务书 §7 键位分界表；KP85。</p>
 */
@ConfigurationProperties(prefix = "app.mcp")
public class McpLocalProperties {

    /** 系统属性前缀（子进程装载路径用），与 Spring 的 app.mcp.* 一一对应。 */
    public static final String SYS_PROP_PREFIX = "d66.mcp.";

    /** 三重阻塞开关之一：默认关。打开后本进程才具备"可被拉起为 MCP Server"的装配能力。 */
    private boolean enabled = false;

    /** 本代仅允许 stdio；其它取值一律 fail-fast（§7）。 */
    private String transport = McpLocalSpec.TRANSPORT_STDIO;

    private final Server server = new Server();

    private final Client client = new Client();

    /** {@code app.mcp.device-tool.*}—— 新增（代际归属：任务书 §7.2，默认关闭=最小暴露）。 */
    private final DeviceTool deviceTool = new DeviceTool();

    /** {@code app.mcp.resource.*}—— 新增（任务书 §6.2；默认关闭，开启需已装配委派件）。 */
    private final Resource resource = new Resource();

    /** {@code app.mcp.prompt.*}—— 新增（任务书 §6.2；默认关闭，形态同 resource）。 */
    private final Prompt prompt = new Prompt();

    /**
     * app.mcp.native-tools.* ——  新增（需求 R1「将 MCP 接入主业务工具集」）。
     * 默认关闭＝MCP 注册面与 D61 终态逐帧恒等（DoD-2 的锚）；开启须经装配方传入门面集合。
     */
    private final NativeTools nativeTools = new NativeTools();

    /** {@code app.mcp.server.*}。 */
    public static class Server {
        private String name = McpLocalSpec.SERVER_NAME;
        private String version = McpLocalSpec.SERVER_VERSION;
        private String instructions = "";
        private long requestTimeoutMs = McpLocalSpec.DEFAULT_REQUEST_TIMEOUT_MS;
        /** D150：实测开/关对本代五场景行为无差异，故默认 false 且不参与任何行为断言。 */
        private boolean strictToolNameValidation = false;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getVersion() {
            return version;
        }

        public void setVersion(String version) {
            this.version = version;
        }

        public String getInstructions() {
            return instructions;
        }

        public void setInstructions(String instructions) {
            this.instructions = instructions;
        }

        public long getRequestTimeoutMs() {
            return requestTimeoutMs;
        }

        public void setRequestTimeoutMs(long requestTimeoutMs) {
            this.requestTimeoutMs = requestTimeoutMs;
        }

        public boolean isStrictToolNameValidation() {
            return strictToolNameValidation;
        }

        public void setStrictToolNameValidation(boolean strictToolNameValidation) {
            this.strictToolNameValidation = strictToolNameValidation;
        }
    }

    /** {@code app.mcp.client.*}——本代禁自动拉起（launch 默认 manual），仅演示/测试显式起子进程。 */
    public static class Client {
        private String launch = "manual";
        /** 空 = 回落 {@link ProcessHandle#current()} 所在 JVM。 */
        private String javaExecutable = "";
        /** 空 = 用 javaExecutable + 本模块 classpath 起 {@link McpLocalServerMain}。 */
        private String command = "";
        private String args = "";

        public String getLaunch() {
            return launch;
        }

        public void setLaunch(String launch) {
            this.launch = launch;
        }

        public String getJavaExecutable() {
            return javaExecutable;
        }

        public void setJavaExecutable(String javaExecutable) {
            this.javaExecutable = javaExecutable;
        }

        public String getCommand() {
            return command;
        }

        public void setCommand(String command) {
            this.command = command;
        }

        public String getArgs() {
            return args;
        }

        public void setArgs(String args) {
            this.args = args;
        }

        // ===== 新增 5 键（任务书 §7.1；全默认值等价现状行为，缺省不新增任何监听/回环面） =====

        /** 单请求超时毫秒（C3 客户端层）。值域 {@code [1000, server.requestTimeoutMs)}，越界 validate() 拒。 */
        private long requestTimeoutMs = McpLocalSpec.CLIENT_DEFAULT_TIMEOUT_MS;
        /** 握手超时毫秒（C3 initializationTimeout）。值域 {@code [1000, requestTimeoutMs]}。 */
        private long initializationTimeoutMs = McpLocalSpec.CLIENT_DEFAULT_TIMEOUT_MS;
        /** 子进程就绪（首帧可读）等待上限毫秒（C5 快速暴露）。值域 {@code [500, 30000]}。 */
        private long spawnWaitMs = McpLocalSpec.CLIENT_SPAWN_WAIT_MS;
        /** true 才注册 toolsChangeConsumer（C6/G-c1）；默认关=零新增监听面（A-76 推荐形态）。 */
        private boolean toolsListChangedEnabled = false;
        /** true 才允许对话侧经 MCP 回环（§6.2 桥接件）；须 device-tool.enabled=true 同开，否则 validate 拒。 */
        private boolean dialogBridgeEnabled = false;

        public long getRequestTimeoutMs() {
            return requestTimeoutMs;
        }

        public void setRequestTimeoutMs(long requestTimeoutMs) {
            this.requestTimeoutMs = requestTimeoutMs;
        }

        public long getInitializationTimeoutMs() {
            return initializationTimeoutMs;
        }

        public void setInitializationTimeoutMs(long initializationTimeoutMs) {
            this.initializationTimeoutMs = initializationTimeoutMs;
        }

        public long getSpawnWaitMs() {
            return spawnWaitMs;
        }

        public void setSpawnWaitMs(long spawnWaitMs) {
            this.spawnWaitMs = spawnWaitMs;
        }

        public boolean isToolsListChangedEnabled() {
            return toolsListChangedEnabled;
        }

        public void setToolsListChangedEnabled(boolean toolsListChangedEnabled) {
            this.toolsListChangedEnabled = toolsListChangedEnabled;
        }

        public boolean isDialogBridgeEnabled() {
            return dialogBridgeEnabled;
        }

        public void setDialogBridgeEnabled(boolean dialogBridgeEnabled) {
            this.dialogBridgeEnabled = dialogBridgeEnabled;
        }
    }

    /**
     * {@code app.mcp.device-tool.*}（ 本代键位，任务书 §7.2 四条设计约束）：
     * ①{@code enabled} 默认 false → 默认态 tools 仍 1 件（KP106 行为恒等）；
     * ②{@code bind-*} 三键属通道②<b>演示用</b>带外绑定（§3.3），留空即不生效，
     *   生产形态走装配时绑定（通道①，{@code McpPrincipalBinding.of}）；
     * 三键不进入委派件构造，仅作演示通道的身份解析入参（键-码一致性由守卫互证）。
     */
    public static class DeviceTool {
        /** 设备工具注册开关：默认关。开启需要装配方提供治理面实例（McpLocalServer#startWithDeviceTool）。 */
        private boolean enabled = false;
        private String bindUserId = "";
        private String bindTenantId = "";
        private String bindSessionId = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBindUserId() {
            return bindUserId;
        }

        public void setBindUserId(String bindUserId) {
            this.bindUserId = bindUserId;
        }

        public String getBindTenantId() {
            return bindTenantId;
        }

        public void setBindTenantId(String bindTenantId) {
            this.bindTenantId = bindTenantId;
        }

        public String getBindSessionId() {
            return bindSessionId;
        }

        public void setBindSessionId(String bindSessionId) {
            this.bindSessionId = bindSessionId;
        }
    }

    /**
     * {@code app.mcp.resource.*}（任务书 §6.2）：只读故障手册资源暴露开关与正文预算。
     * ①{@code enabled} 默认 false → 默认态不注册任何资源（§5.5 与 D57 逐帧恒等的前提）；
     * ②{@code maxChars} 与 {@code FaultManualSearchTool.RESULT_BYTES_CAP} 同值同源（6000），
     *   非越界预算值不静默截断配置而是启动即炸——见 {@link #validate()}；
     * ③开启态需要装配方经六参 start 提供 {@code FaultManualResourceProvider}（D183 同形态）。
     */
    public static class Resource {
        /** 资源值域下限（任务书 §6.2-4）：小于 1 KB 装不下任一真实文档正文，视为配置错误。 */
        public static final int MIN_MAX_CHARS = 1024;
        /** 资源值域上限：与 RESULT_BYTES_CAP 同族预算，且拒绝把整份语料塞进单帧。 */
        public static final int MAX_MAX_CHARS = 65536;

        private boolean enabled = false;
        private int maxChars = 6000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxChars() {
            return maxChars;
        }

        public void setMaxChars(int maxChars) {
            this.maxChars = maxChars;
        }
    }

    /**
     * {@code app.mcp.prompt.*}（任务书 §6.2）：设备诊断模板 Prompt 暴露开关。
     * 默认 false；开启需要装配方经六参 start 提供 {@code EquipmentPromptProvider}。
     */
    public static class Prompt {
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /**
     * 启动期校验（fail-fast）。transport 白名单是唯一硬门禁，其它键取到非法值不炸启动。
     *
     * <p>刻意<b>不校验</b> {@code client.command} 是否存在：manual 模式下该值仅在演示时用到，
     * 把它升级成启动门禁会让"只是没配演示命令"变成"应用起不来"，属建议级规范被误升为强制项。</p>
     */
    /**
     * app.mcp.native-tools.*（ 需求 R1 ＋ 裁决 C）。
     *
     * <p>三键语义：enabled＝总闸（默认 false，关闭态注册面与 D61 恒等）；
     * exposeDisabled＝是否把三态开关已关的工具（T3/T4/T5/T6）也写进 tools/list
     * （裁决 C 定为默认 false＝不注册，理由：跨进程协议下暴露一支必然回断的工具属假能力）；
     * allowlist＝在册名白名单，空＝按总闸暴露全部在册。</p>
     *
     * <p><b>本类不持有工具名清单</b>——合法名集合唯一来自
     * {@code com.zl.d66.tool.meta.ToolDescriptor}（H16 单一真值源），本内类只做值域校验；
     * 在 mcp 包另抄一份六元素名单本身就是「第二套逻辑」的一种。</p>
     */
    public static class NativeTools {
        private boolean enabled = false;

        private boolean exposeDisabled = false;

        private java.util.List<String> allowlist = java.util.List.of();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isExposeDisabled() {
            return exposeDisabled;
        }

        public void setExposeDisabled(boolean exposeDisabled) {
            this.exposeDisabled = exposeDisabled;
        }

        public java.util.List<String> getAllowlist() {
            return allowlist;
        }

        public void setAllowlist(java.util.List<String> allowlist) {
            this.allowlist = allowlist == null ? java.util.List.of() : allowlist;
        }

        /** 白名单是否放行该工具名（空表＝全放行，非空＝精确匹配，禁前缀与通配）。 */
        public boolean isAllowed(String toolName) {
            if (allowlist == null || allowlist.isEmpty()) {
                return true;
            }
            return allowlist.contains(toolName);
        }

        /** 白名单是否为空表形态（装配诊断需区分「全放行」与「显式列举」）。 */
        public boolean isAllowlistEmpty() {
            return allowlist == null || allowlist.isEmpty();
        }
    }
    public void validate() {
        if (transport == null || !McpLocalSpec.TRANSPORT_STDIO.equalsIgnoreCase(transport.trim())) {
            throw new IllegalStateException("app.mcp.transport 本代仅支持 '" + McpLocalSpec.TRANSPORT_STDIO
                    + "'（Stdio 零端口），实际取值: " + transport
                    + "。HTTP 系传输需先解 D154 servlet-api 落差，不在本代范围。");
        }
        // ===== native-tools 尺（G-18 前置：白名单拼错名禁静默失效）=====
        // 在册集合唯一来源是 ToolDescriptor 登记表；此处用全限定名引用，避免 mcp 包出现第二份名单。
        if (nativeTools.isEnabled() && !nativeTools.isAllowlistEmpty()) {
            for (String n : nativeTools.getAllowlist()) {
                if (com.zl.d66.tool.meta.ToolDescriptor.of(n) == null) {
                    throw new IllegalStateException("app.mcp.native-tools.allowlist 含未在册工具名: " + n
                            + "（合法名集合唯一来源=ToolDescriptor.names()，拼错名一律拒启，禁静默忽略）");
                }
            }
        }
        if (server.getRequestTimeoutMs() <= 0) {
            throw new IllegalStateException(
                    "app.mcp.server.request-timeout-ms 必须为正数毫秒，实际: " + server.getRequestTimeoutMs());
        }
        // （任务书 §6.2-4）：max-chars 值域校验不看 enabled——"配置写错"与"功能没开"是两件事
        // （与本类 transport 纪律同构，见 validate javadoc）。两条装载路径（Spring/子进程）共用本方法，
        // 故值域在此统一兜底；Validator 侧负责启动诊断打点（任务书原文指向 Validator，落点差异登记 D201）。
        if (resource.getMaxChars() < Resource.MIN_MAX_CHARS || resource.getMaxChars() > Resource.MAX_MAX_CHARS) {
            throw new IllegalStateException("app.mcp.resource.max-chars 必须在 ["
                    + Resource.MIN_MAX_CHARS + ", " + Resource.MAX_MAX_CHARS + "] 区间（下限=单文档正文预算，"
                    + "上限=与 RESULT_BYTES_CAP 同族的单帧预算），实际: " + resource.getMaxChars());
        }
        // ===== 客户端三尺（任务书 §6.4/§7.1；值域落点同 D201 定式：本方法统一兜底，Validator 只打点） =====
        // 尺1：客户端单请求超时 ∈ [1000, server 超时)。C3 硬尺 client < server——否则"服务端还在处理"
        // 会被客户端先掐断，P2 侧产生悬挂进程（§6.3-3）；下限 1000 防误配 0/负值使一切请求即炸。
        if (client.getRequestTimeoutMs() < 1000 || client.getRequestTimeoutMs() >= server.getRequestTimeoutMs()) {
            throw new IllegalStateException("app.mcp.client.request-timeout-ms 必须在 [1000, "
                    + server.getRequestTimeoutMs() + ")（server.request-timeout-ms）区间，实际: "
                    + client.getRequestTimeoutMs() + "（C3 硬尺：客户端超时必须短于服务端，防 P2 悬挂）");
        }
        // 尺2：握手超时 ∈ [1000, request-timeout-ms]。initialize 慢于单请求上限属配置错误（§7.1）。
        if (client.getInitializationTimeoutMs() < 1000
                || client.getInitializationTimeoutMs() > client.getRequestTimeoutMs()) {
            throw new IllegalStateException("app.mcp.client.initialization-timeout-ms 必须在 [1000, "
                    + client.getRequestTimeoutMs() + "]（request-timeout-ms）区间，实际: "
                    + client.getInitializationTimeoutMs());
        }
        // 尺3/尺4：就绪等待 ∈ [500, 30000]；桥接开关依赖 device-tool 开关（C1/§7.1——
        // 桥到未注册工具是"假通"，必须 validate 拒，§9.3 负向 3）。
        if (client.getSpawnWaitMs() < 500 || client.getSpawnWaitMs() > 30000) {
            throw new IllegalStateException("app.mcp.client.spawn-wait-ms 必须在 [500, 30000] 区间，实际: "
                    + client.getSpawnWaitMs());
        }
        if (client.isDialogBridgeEnabled() && !deviceTool.isEnabled()) {
            throw new IllegalStateException("app.mcp.client.dialog-bridge-enabled=true 但 "
                    + "app.mcp.device-tool.enabled=false——桥接目标工具未注册，属假通配置，拒启（§7.1/§9.3-3）");
        }
    }

    /**
     * 子进程装载路径：系统属性 → 环境变量 → 代码默认，三级回落。
     *
     * @param serverNameKey 例如 {@code d66.mcp.server.name} / {@code D66_MCP_SERVER_NAME}
     */
    public static McpLocalProperties fromSystemProperties() {
        McpLocalProperties p = new McpLocalProperties();
        p.setEnabled(Boolean.parseBoolean(resolve("d66.mcp.enabled", "D66_MCP_ENABLED", "false")));
        p.setTransport(resolve("d66.mcp.transport", "D66_MCP_TRANSPORT", McpLocalSpec.TRANSPORT_STDIO));
        p.getServer().setName(resolve("d66.mcp.server.name", "D66_MCP_SERVER_NAME", McpLocalSpec.SERVER_NAME));
        p.getServer().setVersion(
                resolve("d66.mcp.server.version", "D66_MCP_SERVER_VERSION", McpLocalSpec.SERVER_VERSION));
        p.getServer().setInstructions(resolve("d66.mcp.server.instructions", "D66_MCP_INSTRUCTIONS", ""));
        p.getServer().setRequestTimeoutMs(
                Long.parseLong(resolve("d66.mcp.server.request-timeout-ms", "D66_MCP_TIMEOUT_MS",
                        String.valueOf(McpLocalSpec.DEFAULT_REQUEST_TIMEOUT_MS))));
        p.getServer().setStrictToolNameValidation(Boolean.parseBoolean(
                resolve("d66.mcp.server.strict-tool-name-validation", "D66_MCP_STRICT", "false")));
        p.getClient().setLaunch(
                resolve("d66.mcp.client.launch", "D66_MCP_CLIENT_LAUNCH", "manual"));
        p.getClient().setJavaExecutable(
                resolve("d66.mcp.client.java-executable", "D66_MCP_JAVA", ""));
        p.getClient().setCommand(
                resolve("d66.mcp.client.command", "D66_MCP_SERVER_COMMAND", ""));
        p.getClient().setArgs(
                resolve("d66.mcp.client.args", "D66_MCP_SERVER_ARGS", ""));
        // 客户端 5 键（§7.1；沿用既有 resolve 三级回落与"sysprop 长键/env 短键"定式，禁新写解析器）：
        p.getClient().setRequestTimeoutMs(Long.parseLong(
                resolve("d66.mcp.client.request-timeout-ms", "D66_MCP_CLIENT_TIMEOUT_MS",
                        String.valueOf(McpLocalSpec.CLIENT_DEFAULT_TIMEOUT_MS))));
        p.getClient().setInitializationTimeoutMs(Long.parseLong(
                resolve("d66.mcp.client.initialization-timeout-ms", "D66_MCP_CLIENT_INIT_TIMEOUT_MS",
                        String.valueOf(McpLocalSpec.CLIENT_DEFAULT_TIMEOUT_MS))));
        p.getClient().setSpawnWaitMs(Long.parseLong(
                resolve("d66.mcp.client.spawn-wait-ms", "D66_MCP_CLIENT_SPAWN_WAIT_MS",
                        String.valueOf(McpLocalSpec.CLIENT_SPAWN_WAIT_MS))));
        p.getClient().setToolsListChangedEnabled(Boolean.parseBoolean(
                resolve("d66.mcp.client.tools-list-changed-enabled",
                        "D66_MCP_CLIENT_TOOLS_CHANGED_ENABLED", "false")));
        p.getClient().setDialogBridgeEnabled(Boolean.parseBoolean(
                resolve("d66.mcp.client.dialog-bridge-enabled", "D66_MCP_CLIENT_BRIDGE_ENABLED", "false")));
        // §7.2 四键：沿用既有 resolve 三元回落，禁新写解析器（键-码一致性守卫纳入）。
        p.getDeviceTool().setEnabled(Boolean.parseBoolean(
                resolve("d66.mcp.device-tool.enabled", "D66_MCP_DEVICE_ENABLED", "false")));
        p.getDeviceTool().setBindUserId(
                resolve("d66.mcp.device-tool.bind-user-id", "D66_MCP_BIND_USER_ID", ""));
        p.getDeviceTool().setBindTenantId(
                resolve("d66.mcp.device-tool.bind-tenant-id", "D66_MCP_BIND_TENANT_ID", ""));
        p.getDeviceTool().setBindSessionId(
                resolve("d66.mcp.device-tool.bind-session-id", "D66_MCP_BIND_SESSION_ID", ""));
        // 三键（任务书 §6.2；G-5 键-码互证）：yml 长/短双 env 形态由 Spring 占位符承担，
        // 本三级回落沿用 device-tool 先例取短键 env 名（D57 run5 教训：长短两形态都要有测试臂）。
        p.getResource().setEnabled(Boolean.parseBoolean(
                resolve("d66.mcp.resource.enabled", "D66_MCP_RES_ENABLED", "false")));
        p.getResource().setMaxChars(Integer.parseInt(
                resolve("d66.mcp.resource.max-chars", "D66_MCP_RES_MAX_CHARS", "6000")));
        p.getPrompt().setEnabled(Boolean.parseBoolean(
                resolve("d66.mcp.prompt.enabled", "D66_MCP_PRMT_ENABLED", "false")));
        // native-tools 三键（同 resolve 三元回落，禁新写解析器）。env 名与 application.yml
        // 外层占位符<b>逐字相同</b>——本类 javadoc 要求"两条装载路径读同一批外部值"，若此处取
        // D66_ 前缀而 yml 取 MCP_ 前缀，就会出现「yml 开了、子进程没开」的假暴露（本轮自查发现）。
        p.getNativeTools().setEnabled(Boolean.parseBoolean(
                resolve("d66.mcp.native-tools.enabled", "MCP_NATIVE_TOOLS_ENABLED", "false")));
        p.getNativeTools().setExposeDisabled(Boolean.parseBoolean(
                resolve("d66.mcp.native-tools.expose-disabled", "MCP_NATIVE_TOOLS_EXPOSE_DISABLED", "false")));
        java.util.List<String> nativeAllowlist = new java.util.ArrayList<>();
        for (String seg : resolve("d66.mcp.native-tools.allowlist", "MCP_NATIVE_TOOLS_ALLOWLIST", "")
                .split(",")) {
            if (!seg.isBlank()) {
                nativeAllowlist.add(seg.trim());
            }
        }
        p.getNativeTools().setAllowlist(nativeAllowlist);
        p.validate();
        return p;
    }

    /**
     * 单键三级回落。环境变量名由 Spring 占位符同名键推导（{@code d66.mcp.server.name} →
     * {@code D66_MCP_SERVER_NAME}），保证两条装载路径读的是同一批外部值。
     */
    private static String resolve(String sysProp, String envName, String defaultValue) {
        String v = System.getProperty(sysProp);
        if (isUsable(v)) {
            return v.trim();
        }
        v = System.getenv(envName);
        if (isUsable(v)) {
            return v.trim();
        }
        return defaultValue;
    }

    /**
     * 空串是否算"未设置"，必须按键性质分治——这是本代容易写错的一处：
     * {@code instructions} 允许显式留空（无使用说明是合法状态），
     * 而 {@code transport}/{@code server.name} 取到空串属配置损坏，必须回落到默认值而不是接受空值。
     * 故此处只把 null/全空白视为"未提供"，交由各键的 defaultValue 兜底；
     * 需要"显式空"语义的键（instructions）在调用侧把默认值写成空串，效果即为允许空。
     */
    private static boolean isUsable(String v) {
        return v != null && !v.isBlank();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTransport() {
        return transport;
    }

    public void setTransport(String transport) {
        this.transport = transport;
    }

    public Server getServer() {
        return server;
    }

    public Client getClient() {
        return client;
    }

    public DeviceTool getDeviceTool() {
        return deviceTool;
    }

    public Resource getResource() {
        return resource;
    }

    public Prompt getPrompt() {
        return prompt;
    }

    /** 新增：app.mcp.native-tools.* 视图。 */
    public NativeTools getNativeTools() {
        return nativeTools;
    }
}
