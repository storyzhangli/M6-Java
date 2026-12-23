/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D70_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 *//* D60 新建件（§9.1 新类 2，A-91 授权落码后编写）：一致性闸（C11／修 D239）的行为验收。
   判据来源：任务书 §6.1 闸语义五条件表、§6.2 诊断双身份摘要、§9.1 c1–c6、DoD-1／DoD-9／H2／H88／C16。
   断言值一律取 A-91 落码后实跑终态，禁照抄任务书设计值；身份夹具全内存构造，不触库。
   注：c6 的"诊断行摘要形态"在 bind 空白态由闸跳过、Router 不产诊断行，故该尺落点是
   McpPrincipalConsistency#subjectDigest 直测（同一判据、不同取数面），已在本件注明。 */
package com.zl.d70.mcp;

import com.zl.d70.access.AccessProperties;
import com.zl.d70.access.AuthContext;
import com.zl.d70.access.AuthRole;
import com.zl.d70.tool.ToolContextKeys;
import com.zl.d70.tool.ToolExecutionService;
import com.zl.d70.tool.ToolOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 绑定身份 ↔ 对话身份一致性闸的行为验收（c1–c6）。
 *
 * <p>本件证的是 D239 的闭合面：错配不再静默放行，且三种"无对比源"情形一律<b>不得新增拒绝</b>。
 * 后者比前者更容易写错——闸若在无身份时保守拒绝，就把"缺省恒等"（H2）破掉了，而 D59 迁入的
 * 132 例里大量用例本就处在 {@code access} 关闭态，一旦误拒会连锁变红（已由
 * {@code McpToolTurnRouterR2Test} 10 例零回归反证，见 c4）。</p>
 *
 * <p>尺的取舍：桥调用计数用 {@code verify(bridge, never()/times(1))} 而非 holder——闸插在
 * {@code holder.acquire()} 之后、{@code callDeviceStatus()} 之前（§6.1 指定 L78/L79 之间），
 * 所以"取桥"本代仍会发生，真正的"不进桥"只体现在后者上。断错方法会让尺形同虚设。</p>
 *
 * <p>代际归属：M5-Java / D60「MCP 身份、权限和信任边界」。</p>
 */
class McpPrincipalConsistencyGateTest {

    private static final String BIND_USER = "d70gateUser";
    private static final String BIND_TENANT = "D70GATE";
    private static final String DIALOG_USER = "d70gateOther";
    private static final String DIALOG_TENANT = "D70GATE2";
    private static final String ARGS_JSON = "{\"deviceSerial\":\"DEV-A1\"}";

    /** 固定返回值 provider：模拟 bean 在位（与缺席态对照即 c4/c5 的跳过分支）。 */
    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> fixed(T value) {
        ObjectProvider<T> p = Mockito.mock(ObjectProvider.class);
        Mockito.when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    /** 开启态 AccessProperties：deny-code 取实例默认值，断言侧一律读 getter，禁写死字面（C16）。 */
    private static AccessProperties accessEnabled(boolean enabled) {
        AccessProperties a = new AccessProperties();
        a.setEnabled(enabled);
        return a;
    }

    /** 声明了绑定身份的 app.mcp 配置面（bind 两键非空白即触发比对）。 */
    private static McpLocalProperties propsWithBind(String bindUser, String bindTenant) {
        McpLocalProperties p = new McpLocalProperties();
        McpLocalProperties.DeviceTool dt = p.getDeviceTool();
        dt.setEnabled(true);
        dt.setBindUserId(bindUser);
        dt.setBindTenantId(bindTenant);
        return p;
    }

    private static AuthContext dialog(String userId, String tenantId) {
        return new AuthContext(userId, tenantId, "D70-DEPT-A", Set.of("DEV-A1"), AuthRole.USER);
    }

    private static McpDialogToolBridge bridging(McpDialogToolBridge.BridgeResult back) {
        McpDialogToolBridge bridge = Mockito.mock(McpDialogToolBridge.class);
        Mockito.when(bridge.callDeviceStatus(Mockito.anyMap())).thenReturn(back);
        return bridge;
    }

    private static McpDialogBridgeHolder holderOf(McpDialogToolBridge bridge) {
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        return holder;
    }

    /** 全链装配：Router 四参（桥持有者 + 本地回落 + 闸的两枚软依赖）。 */
    private static McpToolTurnRouter router(AccessProperties access, McpLocalProperties props,
                                            McpDialogToolBridge bridge) {
        return new McpToolTurnRouter(holderOf(bridge),
                fixed(Mockito.mock(ToolExecutionService.class)),
                fixed(access), fixed(props));
    }

    /** 捕获 System.err 跑一段代码，回 (终态, 诊断文本)。 */
    private static Object[] routeCapturing(McpToolTurnRouter router, Map<String, Object> ctx) {
        PrintStream origin = System.err;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(buf, true, StandardCharsets.UTF_8));
            Object got = router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON, ctx,
                    "d70-gate-trace", 0, 0);
            return new Object[]{got, buf.toString(StandardCharsets.UTF_8)};
        } finally {
            System.setErr(origin);
        }
    }

    @Test
    @DisplayName("c1 user 不等 → DENIED + 拒绝码取 getDenyCode() + 桥调用计数 0 + 诊断双摘要零明文")
    void userMismatchFailsClosed() {
        AccessProperties access = accessEnabled(true);
        McpDialogToolBridge bridge = bridging(new McpDialogToolBridge.BridgeResult(
                ToolOutcome.SUCCESS, null, "{\"matched\":true}", null));
        McpToolTurnRouter router = router(access, propsWithBind(BIND_USER, BIND_TENANT), bridge);

        Object[] cap = routeCapturing(router,
                Map.of(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, dialog(DIALOG_USER, BIND_TENANT)));
        ToolExecutionService.ToolInvocationResult got =
                (ToolExecutionService.ToolInvocationResult) cap[0];
        String diag = (String) cap[1];

        assertEquals(ToolOutcome.DENIED, got.outcome(), "绑定用户与对话用户不等必须 fail-closed");
        assertEquals(String.valueOf(access.getDenyCode()), got.errorCode(),
                "拒绝码取 AccessProperties#getDenyCode（禁新码，C16）");
        assertEquals(1, got.attempts(), "拒绝发生在调用桥之前，attempts 恒为 1");
        assertEquals(List.of(), got.ignoredIdentityKeys(), "闸不产 ignored 键，禁与七禁剥离面混淆");
        Mockito.verify(bridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());

        // §6.2：诊断走既有事件通道，双身份只落摘要。
        assertTrue(diag.contains(McpClientDiagnostics.LINE_PREFIX), "诊断行须带既有前缀");
        assertTrue(diag.contains("stage=router"), "诊断行 stage 位在册: " + diag);
        assertTrue(diag.contains("reason=trust-boundary"), "诊断须给信任边界因: " + diag);
        assertTrue(diag.contains("kind=" + McpPrincipalConsistency.KIND_USER),
                "错配维须回 user: " + diag);
        assertTrue(diag.contains("bound=") && diag.contains("dialog="), "双身份摘要并列: " + diag);
        assertFalse(diag.contains(BIND_USER), "诊断行禁落绑定身份明文（H88）");
        assertFalse(diag.contains(DIALOG_USER), "诊断行禁落对话身份明文（H88）");
    }

    @Test
    @DisplayName("c2 tenant 不等 → 同上且 kind=tenant（短路顺序：先 user 后 tenant）")
    void tenantMismatchFailsClosed() {
        AccessProperties access = accessEnabled(true);
        McpDialogToolBridge bridge = bridging(new McpDialogToolBridge.BridgeResult(
                ToolOutcome.SUCCESS, null, "{\"matched\":true}", null));
        McpToolTurnRouter router = router(access, propsWithBind(BIND_USER, BIND_TENANT), bridge);

        Object[] cap = routeCapturing(router,
                Map.of(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, dialog(BIND_USER, DIALOG_TENANT)));
        ToolExecutionService.ToolInvocationResult got =
                (ToolExecutionService.ToolInvocationResult) cap[0];
        String diag = (String) cap[1];

        assertEquals(ToolOutcome.DENIED, got.outcome());
        assertEquals(String.valueOf(access.getDenyCode()), got.errorCode());
        Mockito.verify(bridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());
        assertTrue(diag.contains("kind=" + McpPrincipalConsistency.KIND_TENANT),
                "user 位全等时才轮到 tenant 判定: " + diag);
        assertFalse(diag.contains(DIALOG_TENANT), "租户明文同样禁入诊断行");
    }

    @Test
    @DisplayName("c3 同源（user+tenant 全等）→ 进桥计数 1，终态与 r2.t3 逐字段恒等")
    void sameSubjectStillBridges() {
        McpDialogToolBridge.BridgeResult back = new McpDialogToolBridge.BridgeResult(
                ToolOutcome.SUCCESS, null, "{\"matched\":true}", null);
        McpDialogToolBridge bridge = bridging(back);
        McpToolTurnRouter router = router(accessEnabled(true),
                propsWithBind(BIND_USER, BIND_TENANT), bridge);

        ToolExecutionService.ToolInvocationResult got = router.route(
                McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                Map.of(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, dialog(BIND_USER, BIND_TENANT)),
                "d70-gate-trace", 0, 0);

        Mockito.verify(bridge, Mockito.times(1)).callDeviceStatus(Mockito.anyMap());
        assertEquals(ToolOutcome.SUCCESS, got.outcome(), "同源不得因闸而变红（DoD-1）");
        assertEquals(back.payloadJson(), got.payloadJson(), "载荷透传，闸不改成功路径");
        assertEquals(List.of(), got.ignoredIdentityKeys());
    }

    @Test
    @DisplayName("c4 access.enabled=false → 整闸跳过、计数 1（D59 R2 Router 族 10 例零回归同因）")
    void gateSkippedWhenAccessDisabled() {
        McpDialogToolBridge bridge = bridging(new McpDialogToolBridge.BridgeResult(
                ToolOutcome.SUCCESS, null, "{\"matched\":true}", null));
        // 错配数据照给：唯一能放行的是 enabled=false，据此排除"是数据巧合放行"。
        McpToolTurnRouter router = router(accessEnabled(false),
                propsWithBind(BIND_USER, BIND_TENANT), bridge);

        ToolExecutionService.ToolInvocationResult got = router.route(
                McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                Map.of(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, dialog(DIALOG_USER, DIALOG_TENANT)),
                "d70-gate-trace", 0, 0);

        assertEquals(ToolOutcome.SUCCESS, got.outcome(), "关闭态必须与引入闸前逐字恒等（H2）");
        Mockito.verify(bridge, Mockito.times(1)).callDeviceStatus(Mockito.anyMap());
    }

    @Test
    @DisplayName("c5 生产态 ctx 无身份键／键型不符 → DENIED 且不进桥（D70-R2 P0-1 语义反转）")
    void gateSkippedWithoutDialogSource() {
        AccessProperties access = accessEnabled(true);
        McpLocalProperties props = propsWithBind(BIND_USER, BIND_TENANT);

        McpDialogToolBridge emptyCtxBridge = bridging(new McpDialogToolBridge.BridgeResult(
                ToolOutcome.SUCCESS, null, "{\"matched\":true}", null));
        ToolExecutionService.ToolInvocationResult emptyCtx = router(access, props, emptyCtxBridge)
                .route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON, Map.of(),
                        "d70-gate-trace", 0, 0);
        assertEquals(ToolOutcome.DENIED, emptyCtx.outcome(), "生产态缺可信身份必须 fail-closed（R2 P0-1）");
        Mockito.verify(emptyCtxBridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());

        // 键在但型不符：读取即判型（C7-2），非 AuthContext 视同无源，不得误拒也不得误比对。
        McpDialogToolBridge wrongTypeBridge = bridging(new McpDialogToolBridge.BridgeResult(
                ToolOutcome.SUCCESS, null, "{\"matched\":true}", null));
        ToolExecutionService.ToolInvocationResult wrongType =
                router(access, props, wrongTypeBridge).route(
                        McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                        Map.of(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, "not-an-auth-context"),
                        "d70-gate-trace", 0, 0);
        assertEquals(ToolOutcome.DENIED, wrongType.outcome(), "键在型不符等同无身份源，生产态须拒");
        Mockito.verify(wrongTypeBridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());
    }

    @Test
    @DisplayName("c6 生产态 bind 空白（空串/全空格）→ DENIED 不进桥；subjectDigest 形态 u-12hex 且零明文")
    void blankBindSkipsAndDigestShapeIsNonPlain() {
        AccessProperties access = accessEnabled(true);

        for (String blank : List.of("", "   ")) {
            McpDialogToolBridge bridge = bridging(new McpDialogToolBridge.BridgeResult(
                    ToolOutcome.SUCCESS, null, "{\"matched\":true}", null));
            ToolExecutionService.ToolInvocationResult got =
                    router(access, propsWithBind(blank, blank), bridge).route(
                            McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                            Map.of(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT,
                                    dialog(DIALOG_USER, DIALOG_TENANT)),
                            "d70-gate-trace", 0, 0);
            assertEquals(ToolOutcome.DENIED, got.outcome(),
                    "生产态缺必要绑定配置须 fail-closed（空白值=[" + blank + "]）");
            Mockito.verify(bridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());
        }

        // 摘要形态尺（bind 空白态 Router 不产诊断行，故此处直测形态判据，见件头注记）。
        String digest = McpPrincipalConsistency.subjectDigest(BIND_USER);
        assertTrue(digest.matches("^u-[0-9a-f]{12}$"), "摘要须为 u- + 12 位小写十六进制: " + digest);
        assertEquals(McpPrincipalConsistency.DIGEST_PREFIX.length()
                + McpPrincipalConsistency.DIGEST_LEN, digest.length(), "摘要长度与既有审计位同尺");
        assertEquals("u-null", McpPrincipalConsistency.subjectDigest(null),
                "无身份回占位，禁落 null 字面或空串");
        assertFalse(digest.contains(BIND_USER), "摘要不得含身份原文（H88）");
        // 同输入必同摘要（诊断行跨日志可串联），不同输入不同摘要（不塌缩）。
        assertEquals(digest, McpPrincipalConsistency.subjectDigest(BIND_USER));
        assertFalse(digest.equals(McpPrincipalConsistency.subjectDigest(DIALOG_USER)),
                "不同身份摘要须可区分，否则串联取证失效");
    }
}
