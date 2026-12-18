/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D65_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R01] 支撑件（非迁入复制）：装配定式承 D58 同名件语义，身份族/文本/常量全部本代现采重写。
package com.zl.d65.mcp;

import com.zl.d65.access.AccessProperties;
import com.zl.d65.access.AuthContext;
import com.zl.d65.access.AuthRole;
import com.zl.d65.device.DeviceInformationExtractor;
import com.zl.d65.history.ChatHistoryService;
import com.zl.d65.history.model.HistoryMessage;
import com.zl.d65.history.model.MessageStatus;
import com.zl.d65.observability.ModelObservabilityProperties;
import com.zl.d65.tool.DeviceStatusTool;
import com.zl.d65.tool.ToolAuditRecorder;
import com.zl.d65.tool.ToolExecutionService;
import com.zl.d65.tool.ToolInputValidator;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 角色：客户端测试面的<b>共享夹具</b>（非测试类，不带 Test 后缀）。
 * 判据来源：任务书 §9.1 支撑件行（"路径常量须现采"——本件相对 D58 同名件为<b>重写</b>而非复制：
 * 身份族 d65e2e、trace 前缀、桥接常量、props 构造器均为本代新增面）。
 *
 * <p><b>装配真实度声明（禁隐瞒，承 D58 定式）</b>：真 {@code ToolExecutionService +
 * ToolInputValidator + ToolAuditRecorder + DeviceStatusTool + DeviceInformationExtractor}
 * 完整委派链，仅 {@code ChatHistoryService} 为内存 stub（D216：库内 principal 全为 d54e2e/d55e2e
 * 存量，本代夹具 principal <b>必须全内存</b>、禁 INSERT——G-8 DB 只读承诺）。
 * 治理语义（授权/剥离/守卫/审计）因此与真实路径逐值一致，#9 的 DENIED 透出是<b>真裁决</b>而非桩造。</p>
 */
final class McpClientAssemblyFixture {

    /** 正向夹具文本：DEV-A1 同时命中 schema pattern 与 device_scopes=["DEV-A1"]（承 D57/D58 真值族）。 */
    static final String POSITIVE_MESSAGE = "设备编号 DEV-A1 出现异常振动，型号 MX-3000";

    /** 无编号文本：EMPTY 尺。 */
    static final String NO_SERIAL_MESSAGE = "设备出现异常振动，请协助排查";

    /** 越权目标编号（device_scopes 之外）。 */
    static final String OUT_OF_SCOPE_SERIAL = "DEV-B7";

    /** 子进程演示用临时工具名（C6 变化臂；来自主进程 -D 注入值，本常量仅为测试侧引用单点）。 */
    static final String EXTRA_TOOL_NAME = "d65_test_temp_probe";

    /** 子进程注入键：投影读前置睡眠毫秒（超时臂构造慢响应）。 */
    static final String KEY_SLOW_MS = "d65.test.slowms";

    /** 子进程注入键：addTool 通知延迟毫秒（-1=不演示变化）。 */
    static final String KEY_CHANGE_DELAY_MS = "d65.test.change-delay-ms";

    private McpClientAssemblyFixture() {
    }

    static AccessProperties access(boolean enabled) {
        AccessProperties a = new AccessProperties();
        a.setEnabled(enabled);
        return a;
    }

    static AuthContext user() {
        return new AuthContext("d65e2eUser", "D65E2E", "D65-DEPT-A", Set.of("DEV-A1"), AuthRole.USER);
    }

    static AuthContext admin() {
        return new AuthContext("d65e2eAdmin", "D65E2E", "D65-DEPT-A", Set.of("*"), AuthRole.ADMIN);
    }

    /**
     * 数据访问桩。行为面：①{@code windowUserMessage==null} → getContextWindow 抛（后端故障构造）；
     * ②非空 → 单条用户消息窗口（空串=空窗口）；③requireOwnedSession：{@code s-other-*} 抛归属拒绝；
     * ④{@code slowMs>0} 时 getContextWindow 前 sleep——子进程超时臂的慢响应源。
     */
    static ChatHistoryService history(String windowUserMessage, long slowMs) {
        ChatHistoryService history = Mockito.mock(ChatHistoryService.class);
        Mockito.when(history.getContextWindow(Mockito.anyString())).thenAnswer(invocation -> {
            if (slowMs > 0) {
                Thread.sleep(slowMs);
            }
            if (windowUserMessage == null) {
                throw new IllegalStateException("fixture projection read failure");
            }
            List<HistoryMessage> window = new ArrayList<>();
            if (!windowUserMessage.isEmpty()) {
                window.add(message(windowUserMessage));
            }
            return window;
        });
        Mockito.when(history.requireOwnedSession(Mockito.anyString(), Mockito.anyString()))
                .thenAnswer(invocation -> {
                    String sessionId = invocation.getArgument(1);
                    if (sessionId != null && sessionId.startsWith("s-other-")) {
                        throw new IllegalArgumentException("会话不存在或无权访问");
                    }
                    return null;
                });
        return history;
    }

    static ChatHistoryService history(String windowUserMessage) {
        return history(windowUserMessage, 0L);
    }

    static HistoryMessage message(String content) {
        HistoryMessage m = new HistoryMessage();
        m.setSessionId("s-d65-fixture-1");
        m.setOwnerId("d65e2eUser");
        m.setSequenceNo(1);
        m.setRole("user");
        m.setContent(content);
        m.setStatus(MessageStatus.COMPLETED);
        return m;
    }

    /** 真治理面（T1-only 短构造，承 D58 :107 定式：T2..T6 传 null=表外支）。 */
    static ToolExecutionService service(AccessProperties access, ChatHistoryService history) {
        DeviceStatusTool deviceStatusTool =
                new DeviceStatusTool(history, new DeviceInformationExtractor(), access);
        return new ToolExecutionService(deviceStatusTool, new ToolInputValidator(),
                new ToolAuditRecorder(new ModelObservabilityProperties()), access);
    }

    /** 通道①装配期绑定的唯一推导形态（scope 经 PermissionScope.of，禁手拼——C7-1）。 */
    static McpPrincipalBinding binding(AuthContext auth, AccessProperties access,
                                       String sessionId, String currentMessage) {
        return McpPrincipalBinding.of(auth, access, "d65-fixture-trace-0001", null, sessionId, currentMessage);
    }

    /** 完整委派件构造点（数据访问类型只出现在 test 树——G-2 尺成立前提，承 D183 外移纪律）。 */
    static DeviceStatusMcpTool assembledTool(AccessProperties access, ChatHistoryService history,
                                             AuthContext auth, String sessionId, String currentMessage) {
        return new DeviceStatusMcpTool(
                io.modelcontextprotocol.json.McpJsonDefaults.getMapper(),
                service(access, history),
                auth == null ? null : binding(auth, access, sessionId, currentMessage));
    }

    /**
     * 键位面测试构造器：默认值全关（等价 D58 终态）+ 客户端超时可控。
     * 注意本方法产出的 props <b>未 validate()</b>——非法值矩阵用例要的就是"未校验态入 validate"。
     */
    static McpLocalProperties props(boolean enabled, boolean deviceTool,
                                    long clientRequestMs, long clientInitMs,
                                    boolean toolsChanged, boolean bridge) {
        McpLocalProperties p = new McpLocalProperties();
        p.setEnabled(enabled);
        p.getDeviceTool().setEnabled(deviceTool);
        p.getClient().setRequestTimeoutMs(clientRequestMs);
        p.getClient().setInitializationTimeoutMs(clientInitMs);
        p.getClient().setToolsListChangedEnabled(toolsChanged);
        p.getClient().setDialogBridgeEnabled(bridge);
        return p;
    }

    /** 默认关闭态 props（§5.5 恒等臂基线）。 */
    static McpLocalProperties defaultProps() {
        return props(false, false,
                McpLocalSpec.CLIENT_DEFAULT_TIMEOUT_MS, McpLocalSpec.CLIENT_DEFAULT_TIMEOUT_MS, false, false);
    }

    /**
     * D231 回收臂："关闭后调用"（d4.3/d4.4/f10.9）触发 SDK 0.18.3 惰性补连——对<b>新</b>子进程
     * spawn+initialize 后握手失败滞留（R2 消息 "Client failed to initialize calling tool" 即直接
     * 佐证；awaitForExit 只收口本会话原进程）。Windows 下 {@code ProcessHandle.info()
     * .commandLine()} 恒空（S123）→ 必须走 WMI 命令行尺定位回收（S124：{@code -EncodedCommand}
     * UTF-16LE 通道 + 绝对路径 powershell.exe）。回收数与 REAP-DUMP 行入证据。
     */
    static void reapStrayD65Children(String tag) {
        String ps = "$r=@(Get-CimInstance Win32_Process -Filter \"Name like '%java%'\" | Where-Object"
                + " { $_.CommandLine -match 'com\\.zl\\.d65\\.mcp\\.Mcp(Test|Local)ServerMain' });"
                + " $r | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -EA SilentlyContinue };"
                + " \"REAPED=$($r.Count)\"";
        String b64 = java.util.Base64.getEncoder().encodeToString(
                ps.getBytes(java.nio.charset.StandardCharsets.UTF_16LE));
        try {
            Process p = new ProcessBuilder("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe",
                    "-NoProfile", "-EncodedCommand", b64).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
            System.err.println("REAP-DUMP[" + tag + "] " + out.replaceAll("\\R", " | "));
        } catch (java.io.IOException | InterruptedException ioe) {
            if (ioe instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            System.err.println("REAP-DUMP[" + tag + "] WMI-CHANNEL-FAIL " + ioe.getMessage());
        }
    }
}
