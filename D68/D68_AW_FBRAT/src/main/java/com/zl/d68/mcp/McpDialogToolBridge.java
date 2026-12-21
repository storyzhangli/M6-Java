package com.zl.d68.mcp;

import com.zl.d68.mcp.McpClientDiagnostics;
import com.zl.d68.mcp.McpLocalClient;
import com.zl.d68.mcp.McpLocalProperties;
import com.zl.d68.mcp.McpLocalSpec;
import com.zl.d68.tool.ToolOutcome;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 对话桥接件（新增，§6.2 第 2 件；A-75 推荐落法的载体）。
 *
 * <p><b>一句话定位</b>：把对话侧对 {@code get_device_status} 的一次工具调用，转成经
 * 子进程（P2）的真实 {@code tools/call} MCP 回环，并把返回信封按 <b>C9 七值映射表</b>
 * 翻译回 {@link ToolOutcome}——工具名不变、schema 单源不变、执行仍走
 * {@code ToolExecutionService.invokers}（授权/守卫/审计全在既有链内，本件零裁决）。</p>
 *
 * <p><b>三条禁令的代码形态（§6.2/§6.3）</b>：
 * ①禁自己查库——本件不 import 任何 Mapper/PO/DataSource 类型（G-2 可机检），
 * 唯一出口是一次 {@code client.callTool}；
 * ②禁复制 {@code executeDeviceStatus} 逻辑——P2 侧 {@code DeviceStatusMcpTool.handle}
 * 才是委派点，本件只是信道；
 * ③<b>fail-closed 禁回落 local</b>——传输层失败（断连/超时/服务不可用）一律映射
 * {@code BACKEND_FAIL} 并留诊断行，<b>绝不</b>在同一次调用里改走本地直连（C9 本代新增行；
 * §6.3-2 理由：回落=静默降级，同一请求因 P2 存活与否得到不同链路，破坏可观测性，
 * 且"绕过授权"的怀疑无法排除）。</p>
 *
 * <p><b>DISABLED 判据（C9 表末位＋D202 实测定稿）</b>：表外名（如写类
 * {@code create_ticket_draft}）在 SDK 注册表就被挡，抛 {@code McpError -32602}，message
 * 恒为 {@link McpLocalSpec#SDK_UNKNOWN_TOOL_MESSAGE}（固定串，不随请求名变——D150/D161，
 * <b>禁断请求名</b>）。本件据此把"未注册名"精确映射 {@code DISABLED}；其余 {@code McpError}
 * 形态（非固定串）无法在本侧区分对端拒绝原因，保守映射 {@code BACKEND_FAIL}——
 * 两分支的分离判据就是固定串等值，见 {@link #mapTransportFailure}。</p>
 *
 * <p><b>不绕过授权（C7）</b>：身份只在 <b>P2 装配期</b>经通道①{@code McpPrincipalBinding}
 * 或通道②yml 带外绑定注入；本件入参只有业务 arguments，<b>没有任何身份注入口</b>——
 * 想"从对话侧塞 principal"在本件签名上就不可表达。P2 未绑定身份时既有 fail-closed
 * 自然产出 DENIED 4030，本件原样透出（禁降级，C7-3）。</p>
 */
public final class McpDialogToolBridge implements AutoCloseable {

    /** 桥接目标：既有单源名（H84 零扩大——不是新工具，只是同一名字的传输路径变化）。 */
    public static final String BRIDGE_TOOL_NAME = McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME;

    private final McpSyncClient client;
    private final McpLocalClient.Session session;

    /**
     * 装配期即按开关裁决（§7.3：{@code client.dialog-bridge-enabled} 的构造期条件）。
     *
     * <p>开关关闭=本件不可构建（{@link DisabledException}），而不是"构建成功但调用时拒绝"——
     * 后者会让误装配晚爆。session 必须已提供<b>已装配</b>的 client（本件不 spawn、不握手，
     * 握手时序属调用方取证面，承 {@code McpLocalClient} javadoc 的 D151 理由）。</p>
     */
    public McpDialogToolBridge(McpLocalProperties props, McpLocalClient.Session session) {
        if (props == null) {
            throw new IllegalStateException("桥接件需要 props（null=装配错误）");
        }
        // 开关裁决最先——"配置性关闭"的语义必须早于任何句柄检查（DisabledException 可精确捕获）。
        if (!props.getClient().isDialogBridgeEnabled()) {
            throw new DisabledException(
                    "app.mcp.client.dialog-bridge-enabled=false——桥接面未开启（默认关闭态零监听/零回环）");
        }
        if (session == null || session.client() == null) {
            throw new IllegalStateException("桥接件需要已装配的 session（null=装配错误；本件不 spawn）");
        }
        // 依赖尺同 validate()：桥接开而 device-tool 关=桥到未注册工具的假通（§9.3-3）。
        if (!props.getDeviceTool().isEnabled()) {
            throw new IllegalStateException("dialog-bridge-enabled=true 但 device-tool.enabled=false，拒装");
        }
        this.session = session;
        this.client = session.client();
    }

    /** 开关未开启的专用异常类型：调用方可精确区分"配置性关闭"与"传输性失败"。 */
    public static final class DisabledException extends IllegalStateException {
        public DisabledException(String message) {
            super(message);
        }
    }

    /** 桥接结果：七值 outcome + 载荷透传 + 错误码/异常类名（诊断用，禁含口令）。 */
    public record BridgeResult(
            ToolOutcome outcome,
            String errorCode,
            String payloadJson,
            String transportException) {

        public boolean succeeded() {
            return outcome == ToolOutcome.SUCCESS
                    || outcome == ToolOutcome.EMPTY;
        }
    }

    /**
     * 唯一对话出口：一次真实 {@code tools/call} 回环。
     *
     * <p>返回永远不抛（与 P2 侧 {@code DeviceStatusMcpTool.handle} 同纪律——失败以
     * {@code BridgeResult} 表达），但传输层失败与业务失败在 {@code outcome}/{@code
     * transportException} 字段上可区分。elapsedMs 走诊断行（G-5/证据面）。</p>
     */
    public BridgeResult callDeviceStatus(Map<String, Object> arguments) {
        long start = System.nanoTime();
        try {
            McpSchema.CallToolResult result = client.callTool(
                    new McpSchema.CallToolRequest(BRIDGE_TOOL_NAME,
                            arguments == null ? Map.of() : arguments));
            BridgeResult mapped = mapCallResult(result);
            McpClientDiagnostics.emit("bridge", "outcome=" + mapped.outcome()
                    + " elapsedMs=" + ((System.nanoTime() - start) / 1_000_000L));
            return mapped;
        } catch (McpError protocolError) {
            BridgeResult mapped = mapTransportFailure(protocolError);
            McpClientDiagnostics.emit("bridge", "outcome=" + mapped.outcome()
                    + " mcpError=" + mapped.errorCode()
                    + " elapsedMs=" + ((System.nanoTime() - start) / 1_000_000L));
            return mapped;
        } catch (RuntimeException transportFailure) {
            // 断连/超时/管道断（含 SDK 的超时 RuntimeException 形态）：C9 本代新增行——
            // 统一 BACKEND_FAIL，fail-closed。异常类名只入诊断与结果字段，消息原文不外传（防泄敏感串）。
            McpClientDiagnostics.emit("bridge", "outcome=BACKEND_FAIL"
                    + " exception=" + transportFailure.getClass().getName()
                    + " elapsedMs=" + ((System.nanoTime() - start) / 1_000_000L));
            return new BridgeResult(ToolOutcome.BACKEND_FAIL,
                    "5000", null, transportFailure.getClass().getName());
        }
    }

    /** P2 存活探测（演示/用例的 pre-flight）：ping 往返即证管道双向可用。 */
    public boolean probe() {
        try {
            return client.ping() != null;
        } catch (RuntimeException probeFailure) {
            return false;
        }
    }

    /**
     * R2：桥侧失败载荷的唯一书写位（七值失败族定形 {@code {"error","code","message"}}，
     * 与 P2 侧 {@code DeviceStatusMcpTool.handle} 的失败载荷同构——路由器回 BACKEND_FAIL 时
     * 复用本形，禁在调用方各自手拼第二份 JSON 串，D-13 收敛定式）。
     */
    public static String failPayload(String code, String message) {
        return "{\"error\":\"BACKEND_FAIL\",\"code\":\"" + (code == null ? "5000" : code)
                + "\",\"message\":\"" + (message == null ? "MCP 桥接失败" : message) + "\"}";
    }

    /** 当前服务端工具名集合（集合尺，禁断序——D203；C1 白名单断言的数据源）。 */
    public Set<String> exposedToolNames() {
        McpSchema.ListToolsResult tools = client.listTools();
        Set<String> names = new LinkedHashSet<>();
        if (tools != null && tools.tools() != null) {
            for (McpSchema.Tool t : tools.tools()) {
                names.add(t.name());
            }
        }
        return names;
    }

    /**
     * C9 正向段：result 帧 → 七值。
     *
     * <p>{@code isError=false} 时 SUCCESS/EMPTY 的区分不用猜：P2 空结果载荷含
     * {@code "resultCount":0,"matched":false} 双特征串（{@code DeviceStatusTool:121-124}
     * 的既有定形）；成功载荷（{@code serialize} 设备字段族）<b>不含</b> resultCount 字段
     * （D225 注释纠偏：首稿误称"成功含 resultCount:1"，判据不变——双特征串缺席即成功）。</p>
     */
    static BridgeResult mapCallResult(McpSchema.CallToolResult result) {
        if (result == null) {
            return new BridgeResult(ToolOutcome.BACKEND_FAIL, "5000", null, "NULL_RESULT");
        }
        String payload = extractText(result);
        if (!Boolean.TRUE.equals(result.isError())) {
            // 成功信封但零文本载荷=残缺帧（P2 两 handler 均必带 text），保守 BACKEND_FAIL。
            if (payload == null) {
                return new BridgeResult(ToolOutcome.BACKEND_FAIL,
                        "5000", null, "EMPTY_CONTENT");
            }
            ToolOutcome outcome =
                    (payload.contains("\"resultCount\":0") && payload.contains("\"matched\":false"))
                            ? ToolOutcome.EMPTY
                            : ToolOutcome.SUCCESS;
            return new BridgeResult(outcome, null, payload, null);
        }
        // isError=true：P2 失败族载荷定形 {"error":"<七值名>","code":"…","message":"…"}。
        // 按既有前缀定位 error 字段值——前缀含引号，"error" 字面在业务成功载荷中不存在（子串尺安全）。
        String errorName = payload != null ? between(payload, "\"error\":\"", "\"") : null;
        ToolOutcome outcome;
        // D222（本代首跑前自查修复）：Enum.valueOf(null) 抛 NullPointerException 而非
        // IllegalArgumentException——载荷无 error 字段时原实现会击穿下方保守兜底 catch，
        // 把"意图 BACKEND_FAIL"变成向调用方外抛 NPE（违 C9 乐观禁止行）。null 显式归入不可识别族。
        try {
            outcome = errorName == null
                    ? ToolOutcome.BACKEND_FAIL
                    : ToolOutcome.valueOf(errorName);
        } catch (IllegalArgumentException unparsable) {
            // 信封声称失败但载荷不可识别：保守 BACKEND_FAIL，禁乐观归 SUCCESS。
            outcome = ToolOutcome.BACKEND_FAIL;
        }
        String code = payload != null ? between(payload, "\"code\":\"", "\"") : null;
        return new BridgeResult(outcome, code, payload, null);
    }

    /**
     * C9 协议错误段：{@code McpError} → 七值。
     *
     * <p>唯一精确分支=未知工具固定串等值判定 → {@code DISABLED}（C9 表"工具未注册（表外名）"
     * 的对话侧映射，承 D202：SDK 注册表先挡，线路不可达业务层）。其余 error envelope 一律
     * 保守 {@code BACKEND_FAIL}——本件无法区分"对端参数校验拒绝"与"对端异常"，
     * 宁可让调用方看到后端失败，也禁把协议错误误映射成 {@code INVALID_ARGS} 误导对话侧重试。</p>
     */
    static BridgeResult mapTransportFailure(McpError error) {
        McpSchema.JSONRPCResponse.JSONRPCError rpc = error.getJsonRpcError();
        String code = rpc != null ? String.valueOf(rpc.code()) : "null";
        String message = rpc != null && rpc.message() != null ? rpc.message() : "";
        if (McpLocalSpec.SDK_UNKNOWN_TOOL_MESSAGE.equals(message)) {
            return new BridgeResult(ToolOutcome.DISABLED, code, null,
                    error.getClass().getName());
        }
        return new BridgeResult(ToolOutcome.BACKEND_FAIL, code, null,
                error.getClass().getName());
    }

    /** text content 提取（CallToolResult 的载荷在首 TextContent；多段时拼接，SDK 序列化后即完整 JSON）。 */
    private static String extractText(McpSchema.CallToolResult result) {
        List<McpSchema.Content> contents = result.content();
        if (contents == null || contents.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (McpSchema.Content c : contents) {
            if (c instanceof McpSchema.TextContent tc && tc.text() != null) {
                sb.append(tc.text());
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String between(String text, String open, String close) {
        int a = text.indexOf(open);
        if (a < 0) {
            return null;
        }
        int b = text.indexOf(close, a + open.length());
        return b < 0 ? null : text.substring(a + open.length(), b);
    }

    /** 只关句柄不裁决：closeGracefully 的返回值语义属 C4 用例断言面，不由本件吞掉。 */
    @Override
    public void close() {
        session.client().closeGracefully();
        session.transport().awaitForExit();
        McpClientDiagnostics.emit("close", McpClientDiagnostics.describe(session.client()));
    }
}
