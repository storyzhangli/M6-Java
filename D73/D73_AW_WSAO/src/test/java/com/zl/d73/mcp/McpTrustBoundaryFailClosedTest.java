/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D73_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 *//* 代际归属：M5-Java / D60 R2 补修「可信身份缺失时不得意外放行」。
   判据：D60-R2 补修任务 P0-1（缺可信身份或必要配置 fail-closed，不进 MCP Bridge）、
   P0-2（统一部门授权判定＝代数单源＋租户同主闸）、P1-1（stdio 直调身份隔离）。
   本件覆盖补修要求的九类场景（f1–f9），另加 stdio 错主臂（f10）与代数同源臂（f11）。
   手法：holder/bridge/service 全 mock，无进程无外呼——断言的是信任边界决策本身。
   注意「不进桥」的尺是 verify(bridge, never()).callDeviceStatus(...)，不是 never().acquire()：
   闸插在 acquire() 之后、callDeviceStatus() 之前（McpToolTurnRouter L89/L94）。 */
package com.zl.d73.mcp;

import com.zl.d73.access.AccessProperties;
import com.zl.d73.access.AuthContext;
import com.zl.d73.access.AuthRole;
import com.zl.d73.access.PermissionScope;
import com.zl.d73.tool.ToolContextKeys;
import com.zl.d73.tool.ToolExecutionService;
import com.zl.d73.tool.ToolOutcome;
import io.modelcontextprotocol.json.McpJsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 可信身份缺失与错配场景下的 fail-closed 边界（D60 R2 补修主测件）。
 *
 * <p>与上一轮 {@code McpPrincipalConsistencyGateTest} 的分工：那件守的是 §6.1「三处跳过」的
 * <b>恒等</b>义务（引入闸不得让原本能通的调用变红）；本件守的是 R2 补修后的<b>拒绝</b>义务
 * （生产安全模式下缺身份/缺配置必须拒）。两件的 c4/c5/c6 与 f5/f6 结论相反，这不是矛盾——
 * 分界线是 {@code app.access.enabled}：关态属运行模式（跳过）、开态属生产安全模式（拒绝）。</p>
 */
class McpTrustBoundaryFailClosedTest {

    private static final String BIND_USER = "d73r2BindUser";
    private static final String BIND_TENANT = "D73R2T";
    private static final String OTHER_USER = "d73r2OtherUser";
    private static final String OTHER_TENANT = "D73R2T2";
    private static final String DEPT_A = "D73R2DEPT-A";
    private static final String DEPT_B = "D73R2DEPT-B";
    private static final String ARGS_JSON = "{\"deviceSerial\":\"DEV-A1\"}";
    private static final String SENTINEL = "*";

    // ---------------- 夹具 ----------------

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T value) {
        ObjectProvider<T> p = Mockito.mock(ObjectProvider.class);
        Mockito.when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    private static AccessProperties access(boolean enabled) {
        AccessProperties a = new AccessProperties();
        a.setEnabled(enabled);
        return a;
    }

    private static McpLocalProperties props(String bindUser, String bindTenant) {
        McpLocalProperties p = new McpLocalProperties();
        p.getDeviceTool().setBindUserId(bindUser);
        p.getDeviceTool().setBindTenantId(bindTenant);
        return p;
    }

    private static AuthContext dialog(String userId, String tenantId, String deptId) {
        return new AuthContext(userId, tenantId, deptId, Set.of("DEV-A1"), AuthRole.USER);
    }

    /** 生产安全模式路由器：access 开＋绑定段齐备。 */
    private static McpToolTurnRouter prodRouter(McpDialogBridgeHolder holder,
                                                ToolExecutionService service,
                                                AccessProperties access,
                                                McpLocalProperties props) {
        return new McpToolTurnRouter(holder, providerOf(service), providerOf(access), providerOf(props));
    }

    private static Map<String, Object> ctxWith(AuthContext auth) {
        Map<String, Object> ctx = new HashMap<>();
        if (auth != null) {
            ctx.put(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, auth);
        }
        return ctx;
    }

    /** 桥可用且回 SUCCESS 的 holder＋bridge（bridge 交回调用方做 never()/times() 复核）。 */
    private static McpDialogToolBridge okBridge() {
        McpDialogToolBridge bridge = Mockito.mock(McpDialogToolBridge.class);
        Mockito.when(bridge.callDeviceStatus(Mockito.anyMap())).thenReturn(
                new McpDialogToolBridge.BridgeResult(ToolOutcome.SUCCESS, null,
                        "{\"deviceSerial\":\"DEV-A1\",\"matched\":true}", null));
        return bridge;
    }

    private static String captureErr(Runnable body) {
        PrintStream original = System.err;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(buffer, true, StandardCharsets.UTF_8));
            body.run();
        } finally {
            System.setErr(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    /** 断言拒绝形态的四个共同要件：终态、取码、attempts=1、绝不回落本地。 */
    private static void assertDenied(ToolExecutionService.ToolInvocationResult got,
                                     ToolExecutionService service) {
        assertEquals(ToolOutcome.DENIED, got.outcome(), "生产安全模式下须 DENIED");
        assertEquals("4030", got.errorCode(), "取码须来自 AccessProperties#getDenyCode()（C16 禁新码）");
        assertEquals(1, got.attempts());
        assertTrue(got.ignoredIdentityKeys().isEmpty());
        Mockito.verify(service, Mockito.never()).execute(Mockito.anyString(), Mockito.anyString(),
                Mockito.anyMap(), Mockito.any(), Mockito.anyInt(), Mockito.anyInt());
    }

    // ---------------- f1–f4：同主／错主／跨租户／跨部门 ----------------

    @Test
    @DisplayName("f1 同身份＋同租户 → 放行进桥（正常访问不得被闸误伤）")
    void sameSubjectPassesIntoBridge() {
        McpDialogToolBridge bridge = okBridge();
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        McpToolTurnRouter router = prodRouter(holder, service, access(true), props(BIND_USER, BIND_TENANT));

        var got = router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                ctxWith(dialog(BIND_USER, BIND_TENANT, DEPT_A)), "tr-f1", 0, 0);

        assertEquals(ToolOutcome.SUCCESS, got.outcome());
        Mockito.verify(bridge, Mockito.times(1)).callDeviceStatus(Mockito.anyMap());
    }

    @Test
    @DisplayName("f2 同租户不同用户 → DENIED 且不进桥（D239 的 user 维，R2 主尺）")
    void sameTenantDifferentUserDenied() {
        McpDialogToolBridge bridge = okBridge();
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        McpToolTurnRouter router = prodRouter(holder, service, access(true), props(BIND_USER, BIND_TENANT));

        var got = router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                ctxWith(dialog(OTHER_USER, BIND_TENANT, DEPT_A)), "tr-f2", 0, 0);

        assertDenied(got, service);
        Mockito.verify(bridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());
    }

    @Test
    @DisplayName("f3 跨租户 → DENIED 且不进桥（tenant 维，用户位全等时才轮到该判定）")
    void crossTenantDenied() {
        McpDialogToolBridge bridge = okBridge();
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        McpToolTurnRouter router = prodRouter(holder, service, access(true), props(BIND_USER, BIND_TENANT));

        var got = router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                ctxWith(dialog(BIND_USER, OTHER_TENANT, DEPT_A)), "tr-f3", 0, 0);

        assertDenied(got, service);
        Mockito.verify(bridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());
    }

    @Test
    @DisplayName("f4 跨部门：设备路无判定对象（无 dept 标签）、RAG 路拒——双路差异如实固化")
    void crossDepartmentDifferenceIsRealNotFake() {
        AuthContext sameSubjectOtherDept = dialog(BIND_USER, BIND_TENANT, DEPT_B);
        // ① 闸侧：dept 不参与主体同一性判定（同一 user＋tenant、异 dept → 仍放行）。
        assertNull(McpPrincipalConsistency.refusalKind(sameSubjectOtherDept,
                props(BIND_USER, BIND_TENANT).getDeviceTool()),
                "一致性闸不得把部门维当身份维（部门不同仍可是同一主体）");

        // ② RAG 路：PermissionScope.matches 含 dept 判定 → 同租户异部门 chunk 拒。
        PermissionScope scope = PermissionScope.of(dialog(BIND_USER, BIND_TENANT, DEPT_A), SENTINEL);
        assertFalse(scope.matches(BIND_TENANT, DEPT_B, "DEV-A1"),
                "谓词代数的部门维必须真实存在（RAG 侧既有契约，本代不改）");

        // ③ 设备路：DeviceInformation 实测无 deptId/tenantId → 无判定对象，故 deviceVisible 不含 dept。
        assertTrue(scope.deviceVisible("DEV-A1"),
                "设备可见域只由 admin／deviceScopes／哨兵决定，部门维在设备投影上无对象");

        // ④ 前瞻守卫（反向）：一旦设备模型补上部门标签，必须改调 matches()，本断言即红。
        Set<String> deviceFields = Set.of("deviceModel", "deviceSerial", "faultCode",
                "occurrenceInfo", "observedSymptoms");
        long deptish = java.util.Arrays.stream(
                        com.zl.d73.device.model.DeviceInformation.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName)
                .filter(n -> n.equalsIgnoreCase("deptId") || n.equalsIgnoreCase("departmentId")
                        || n.equalsIgnoreCase("tenantId"))
                .count();
        assertEquals(0L, deptish,
                "设备投影若新增部门/租户标签（当前实测字段集=" + deviceFields
                        + "），必须把 DeviceStatusTool 的判定改为 PermissionScope#matches 以补齐部门维，"
                        + "不得继续用 deviceVisible 单维放行");
    }

    // ---------------- f5–f6：缺身份／缺配置（P0-1 核心） ----------------

    @Test
    @DisplayName("f5 生产态缺可信身份（ctx 无受控键、键在型不符、身份主键空白）→ DENIED 不进桥")
    void missingIdentityFailsClosed() {
        for (Map<String, Object> ctx : List.of(
                ctxWith(null),                                        // 键不存在
                typedJunkCtx(),                                       // 键在但类型不符（String 冒充）
                ctxWith(dialog(null, BIND_TENANT, DEPT_A)),           // userId 空白
                ctxWith(dialog(BIND_USER, "   ", DEPT_A)))) {         // tenantId 全空格
            McpDialogToolBridge bridge = okBridge();
            McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
            Mockito.when(holder.acquire()).thenReturn(bridge);
            ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
            McpToolTurnRouter router = prodRouter(holder, service, access(true), props(BIND_USER, BIND_TENANT));

            var got = router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON, ctx, "tr-f5", 0, 0);

            assertDenied(got, service);
            Mockito.verify(bridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());
            // 载荷 error 位实为 failPayload 定形的 "BACKEND_FAIL"（既有件语义瑕疵，登记 D256）——
            // 拒绝只能由 outcome＋code 判定，禁从 payload 的 error 名反推终态。
            assertTrue(got.payloadJson().contains("\"code\":\"4030\""), "取码结果须入载荷");
            assertFalse(got.payloadJson().contains(BIND_USER), "拒绝载荷禁落绑定身份明文（H88）");
        }
    }

    @Test
    @DisplayName("f5b 缺身份诊断落摘要非明文，且 dialog 缺席不 NPE（dialogDigest 的存在理由）")
    void missingIdentityDiagnosticIsDigestOnly() {
        McpDialogToolBridge bridge = okBridge();
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        McpToolTurnRouter router = prodRouter(holder, service, access(true), props(BIND_USER, BIND_TENANT));

        String err = captureErr(() -> router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                ctxWith(null), "tr-f5b", 0, 0));

        assertTrue(err.contains("reason=trust-boundary"), "须有可观测拒绝痕: " + err);
        assertTrue(err.contains("kind=" + McpPrincipalConsistency.KIND_MISSING_IDENTITY),
                "缺身份须给出对应维: " + err);
        assertFalse(err.contains(BIND_USER), "诊断禁落绑定身份明文（H88）");
        assertFalse(err.contains("null user"), "占位须走 DIGEST_NULL 而非裸 null 串: " + err);
    }

    @Test
    @DisplayName("f6 生产态缺必要配置（绑定段缺席／bind 两键空白）→ DENIED 不进桥")
    void missingBindingConfigFailsClosed() {
        for (McpLocalProperties p : List.of(
                props(null, BIND_TENANT),          // bind-user 未声明
                props("", BIND_TENANT),            // 空串
                props(BIND_USER, "   "),           // 全空格
                props(null, null))) {              // 两键全缺
            McpDialogToolBridge bridge = okBridge();
            McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
            Mockito.when(holder.acquire()).thenReturn(bridge);
            ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
            McpToolTurnRouter router = prodRouter(holder, service, access(true), p);

            var got = router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                    ctxWith(dialog(BIND_USER, BIND_TENANT, DEPT_A)), "tr-f6", 0, 0);

            assertDenied(got, service);
            Mockito.verify(bridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());
        }
        // bean 缺席属运行模式而非配置缺失：整闸跳过，与引入闸前恒等（承 DoD-1/H2）。
        McpDialogToolBridge bridge = okBridge();
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        McpToolTurnRouter unprovisioned = new McpToolTurnRouter(holder,
                providerOf(Mockito.mock(ToolExecutionService.class)),
                providerOf((AccessProperties) null), providerOf((McpLocalProperties) null));
        assertEquals(ToolOutcome.SUCCESS, unprovisioned.route(
                McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON,
                ctxWith(dialog(BIND_USER, BIND_TENANT, DEPT_A)), "tr-f6b", 0, 0).outcome(),
                "授权模块未装配时不得由本件自造拒绝");
    }

    // ---------------- f7：运行模式 vs 生产安全模式 ----------------

    @Test
    @DisplayName("f7 同一入参双态对照：enabled=false 运行模式放行且留 mode 痕；enabled=true 生产态拒绝")
    void runtimeModeAndProductionModeAreDistinguishable() {
        Map<String, Object> ctx = ctxWith(dialog(OTHER_USER, BIND_TENANT, DEPT_A)); // 错主入参

        McpDialogToolBridge bridgeOff = okBridge();
        McpDialogBridgeHolder holderOff = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holderOff.acquire()).thenReturn(bridgeOff);
        McpToolTurnRouter runtime = prodRouter(holderOff,
                Mockito.mock(ToolExecutionService.class), access(false), props(BIND_USER, BIND_TENANT));
        String errOff = captureErr(() -> assertEquals(ToolOutcome.SUCCESS, runtime.route(
                McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON, ctx, "tr-f7a", 0, 0).outcome()));
        Mockito.verify(bridgeOff, Mockito.times(1)).callDeviceStatus(Mockito.anyMap());
        assertTrue(errOff.contains("route=PASS mode=RUNTIME reason=access-disabled"),
                "运行模式须与生产态可区分（第 7 条验收）: " + errOff);

        McpDialogToolBridge bridgeOn = okBridge();
        McpDialogBridgeHolder holderOn = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holderOn.acquire()).thenReturn(bridgeOn);
        ToolExecutionService svcOn = Mockito.mock(ToolExecutionService.class);
        McpToolTurnRouter prod = prodRouter(holderOn, svcOn, access(true), props(BIND_USER, BIND_TENANT));
        var gotOn = prod.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON, ctx, "tr-f7b", 0, 0);
        assertEquals(ToolOutcome.DENIED, gotOn.outcome(), "同一入参在生产安全模式必须拒");
        Mockito.verify(bridgeOn, Mockito.never()).callDeviceStatus(Mockito.anyMap());
    }

    // ---------------- f8：并发无身份串线 ----------------

    @Test
    @DisplayName("f8 两用户并发请求同一 router：各自结论稳定、桥只收到放行方的参数、无身份串线")
    void concurrentTwoUsersNoCrossTalk() throws Exception {
        McpDialogToolBridge bridge = okBridge();
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        McpToolTurnRouter router = prodRouter(holder, service, access(true), props(BIND_USER, BIND_TENANT));

        Map<String, Object> ctxOwner = ctxWith(dialog(BIND_USER, BIND_TENANT, DEPT_A));
        Map<String, Object> ctxIntruder = ctxWith(dialog(OTHER_USER, BIND_TENANT, DEPT_A));
        String argsOwner = "{\"deviceSerial\":\"DEV-A1\"}";
        String argsIntruder = "{\"deviceSerial\":\"DEV-Z9\"}";

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<ToolExecutionService.ToolInvocationResult> ownerCall = () -> {
                for (int i = 0; i < 20; i++) {
                    var r = router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, argsOwner,
                            ctxOwner, "tr-f8-owner", 0, 0);
                    if (r.outcome() != ToolOutcome.SUCCESS) {
                        return r;
                    }
                }
                return router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, argsOwner,
                        ctxOwner, "tr-f8-owner", 0, 0);
            };
            Callable<ToolExecutionService.ToolInvocationResult> intruderCall = () -> {
                ToolExecutionService.ToolInvocationResult last = null;
                for (int i = 0; i < 20; i++) {
                    last = router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, argsIntruder,
                            ctxIntruder, "tr-f8-intruder", 0, 0);
                    if (last.outcome() != ToolOutcome.DENIED) {
                        return last;
                    }
                }
                return last;
            };
            Future<ToolExecutionService.ToolInvocationResult> fa = pool.submit(ownerCall);
            Future<ToolExecutionService.ToolInvocationResult> fb = pool.submit(intruderCall);
            assertEquals(ToolOutcome.SUCCESS, fa.get(30, TimeUnit.SECONDS).outcome(),
                    "放行方 20 轮并发中不得被误伤");
            assertEquals(ToolOutcome.DENIED, fb.get(30, TimeUnit.SECONDS).outcome(),
                    "越权方 20 轮并发中不得被意外放行");
        } finally {
            pool.shutdownNow();
        }

        // 桥收到的参数集合只能来自放行方——侵入方的 DEV-Z9 一旦出现在桥上即为串线。
        var captor = MockitoArgumentCaptorFactory.mapCaptor();
        Mockito.verify(bridge, Mockito.times(21)).callDeviceStatus(captor.capture());
        for (Map<String, Object> sent : captor.getAllValues()) {
            assertEquals("DEV-A1", sent.get("deviceSerial"),
                    "桥上出现非放行方的设备序列号＝身份串线: " + sent);
        }
    }

    // ---------------- f9：拒绝时桥与业务查询均未执行 ----------------

    @Test
    @DisplayName("f9 拒绝臂零副作用：Bridge.callDeviceStatus 与本地 execute 均未发生")
    void refusalHasNoSideEffectOnBridgeOrBusinessQuery() {
        McpDialogToolBridge bridge = okBridge();
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        McpToolTurnRouter router = prodRouter(holder, service, access(true), props(BIND_USER, BIND_TENANT));

        for (Map<String, Object> ctx : List.of(
                ctxWith(dialog(OTHER_USER, BIND_TENANT, DEPT_A)),   // 错用户
                ctxWith(dialog(BIND_USER, OTHER_TENANT, DEPT_A)),   // 跨租户
                ctxWith(null),                                      // 缺身份
                ctxWith(dialog(BIND_USER, BIND_TENANT, DEPT_A)))) { // 放行（占位，下面单独验）
            if (ctx.get(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT) instanceof AuthContext a
                    && BIND_USER.equals(a.userId()) && BIND_TENANT.equals(a.tenantId())) {
                continue;
            }
            router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, ARGS_JSON, ctx, "tr-f9", 0, 0);
        }
        Mockito.verify(bridge, Mockito.never()).callDeviceStatus(Mockito.anyMap());
        Mockito.verifyNoInteractions(service);
    }

    // ---------------- f10：stdio 直调错主绑定（P1-1） ----------------

    @Test
    @DisplayName("f10 stdio 直调：绑定段 auth↔scope 错主时入口即拒，不进治理面、不做业务查询")
    void stdioDirectCallRejectsCrossBinding() {
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        AuthContext alice = dialog("d73r2Alice", BIND_TENANT, DEPT_A);
        AuthContext bob = dialog("d73r2Bob", OTHER_TENANT, DEPT_B);
        // 绕过 McpPrincipalBinding.of：A 的身份 ＋ B 的权限域（of() 不可能产出该组合）。
        McpPrincipalBinding crossBound = new McpPrincipalBinding(alice,
                PermissionScope.of(bob, SENTINEL), "tr-f10", 5000L, "s-1", "查询 DEV-A1");
        assertFalse(crossBound.isSelfConsistent(), "错主组合必须被判为不自洽");

        McpJsonMapper mapper = Mockito.mock(McpJsonMapper.class);
        DeviceStatusMcpTool tool = new DeviceStatusMcpTool(mapper, service, crossBound);
        McpSchemaCallToolResultAdapter.CallResult got = McpSchemaCallToolResultAdapter.of(
                tool.handle(Map.of("deviceSerial", "DEV-A1")));

        assertTrue(got.isError(), "错主回包须 isError=true");
        assertTrue(got.text().contains("DENIED"), "回包须为拒绝语义: " + got.text());
        assertTrue(got.text().contains("绑定身份与权限域不同源"));
        Mockito.verifyNoInteractions(service);
    }

    @Test
    @DisplayName("f10b 经 of() 正常装配的绑定段恒自洽（本闸不构成收紧，防误伤真链路）")
    void normalAssemblyStaysSelfConsistent() {
        AccessProperties a = access(true);
        a.setWildcardSentinel(SENTINEL);
        AuthContext auth = dialog(BIND_USER, BIND_TENANT, DEPT_A);
        assertTrue(McpPrincipalBinding.of(auth, a, "tr-f10b", 5000L, "s-1", "hi").isSelfConsistent());
        assertNull(McpPrincipalBinding.of(null, a, "tr-f10c", 5000L, null, null).auth());
        assertTrue(McpPrincipalBinding.of(null, a, "tr-f10d", 5000L, null, null).isSelfConsistent(),
                "无绑定演示形态交由既有 fail-closed，本容器不重复判定");
    }

    // ---------------- f11：代数单源（P0-2） ----------------

    @Test
    @DisplayName("f11 deviceVisible 与 matches 的 admin／device 两维规则同源；derivedFrom 逐字段可辨")
    void devicePredicateIsSingleSourcedFromAlgebra() {
        PermissionScope user = PermissionScope.of(dialog(BIND_USER, BIND_TENANT, DEPT_A), SENTINEL);
        assertTrue(user.deviceVisible("DEV-A1"), "scopes 命中必须可见");
        assertFalse(user.deviceVisible("DEV-B7"), "scopes 外必须不可见");
        assertFalse(user.deviceVisible(null), "无 serial 不得凭哨兵放行");
        assertFalse(user.deviceVisible("   "), "空白 serial 不是通配命中");

        PermissionScope wildcardUser = new PermissionScope(BIND_TENANT, DEPT_A, Set.of(SENTINEL),
                false, SENTINEL);
        assertTrue(wildcardUser.deviceVisible("ANYTHING"), "scopes 含哨兵＝全设备可见");

        // 反向守卫（P0-2 的放宽防线）：请求串写成哨兵字面，不得让调用方自证通配权限。
        assertFalse(user.deviceVisible(SENTINEL), "设备路只认授权集合含哨兵，不认入参等于哨兵");

        PermissionScope admin = PermissionScope.of(
                new AuthContext(BIND_USER, BIND_TENANT, DEPT_A, Set.of(), AuthRole.ADMIN), SENTINEL);
        assertTrue(admin.deviceVisible("DEV-ANY"), "admin 租户内 bypass 设备维（H7 不跨租户由 derivedFrom 兜）");

        // 同源性逐字段可辨：任一维不同即判错主。
        assertTrue(user.derivedFrom(dialog(BIND_USER, BIND_TENANT, DEPT_A)));
        // D257 如实固化：PermissionScope 不携 userId（权限域按租户/部门/设备集定义），
        // 故同租户同部门同设备集下的「换用户」在本判定域外——该维由 requireOwnedSession
        // （auth.userId 贯穿）与 C11 一致性闸（f2 已验同租户异用户 → DENIED）分别覆盖。
        assertTrue(user.derivedFrom(dialog(OTHER_USER, BIND_TENANT, DEPT_A)),
                "权限域与用户解耦是本代设计事实；若改用例冒充 userId 维即假绿");
        assertFalse(user.derivedFrom(dialog(BIND_USER, OTHER_TENANT, DEPT_A)), "tenantId 参与");
        assertFalse(user.derivedFrom(dialog(BIND_USER, BIND_TENANT, DEPT_B)), "deptId 参与");
        assertFalse(user.derivedFrom(null), "null 身份不得判为同源");
        assertFalse(new PermissionScope(BIND_TENANT, DEPT_A, Set.of("DEV-X1"), false, SENTINEL)
                .derivedFrom(dialog(BIND_USER, BIND_TENANT, DEPT_A)), "deviceScopes 参与");
    }

    // ---------------- 辅助 ----------------

    /** 键在但类型不符（String 冒充 AuthContext）——判型 fail-closed 的另一臂。 */
    private static Map<String, Object> typedJunkCtx() {
        Map<String, Object> ctx = new HashMap<>();
        ctx.put(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, "not-an-auth-context");
        return ctx;
    }

    /** Mockito ArgumentCaptor 的泛型工厂（避免测试方法内 @SuppressWarnings 满天飞）。 */
    private static final class MockitoArgumentCaptorFactory {
        @SuppressWarnings("unchecked")
        static org.mockito.ArgumentCaptor<Map<String, Object>> mapCaptor() {
            return org.mockito.ArgumentCaptor.forClass(Map.class);
        }
    }

    /** CallToolResult 的只读视图适配（该 record 的字段访问器名跨 SDK 版本有差异，此处集中一处）。 */
    private static final class McpSchemaCallToolResultAdapter {
        record CallResult(boolean isError, String text) {
        }

        static CallResult of(Object callToolResult) {
            McpSchemaCallResultAccess access = new McpSchemaCallResultAccess(callToolResult);
            return new CallResult(access.errorFlag(), access.firstText());
        }

        private static final class McpSchemaCallResultAccess {
            private final Object target;

            McpSchemaCallResultAccess(Object target) {
                this.target = target;
            }

            boolean errorFlag() {
                try {
                    Object flag = target.getClass().getMethod("isError").invoke(target);
                    return Boolean.TRUE.equals(flag);
                } catch (ReflectiveOperationException absent) {
                    throw new IllegalStateException("CallToolResult.isError() 不可用，须改判据而非静默通过", absent);
                }
            }

            String firstText() {
                try {
                    Object content = target.getClass().getMethod("content").invoke(target);
                    if (content instanceof List<?> list && !list.isEmpty()) {
                        Object first = list.get(0);
                        Object text = first.getClass().getMethod("text").invoke(first);
                        return String.valueOf(text);
                    }
                    return String.valueOf(content);
                } catch (ReflectiveOperationException absent) {
                    throw new IllegalStateException("CallToolResult.content() 不可用，须改判据而非静默通过", absent);
                }
            }
        }
    }
}
