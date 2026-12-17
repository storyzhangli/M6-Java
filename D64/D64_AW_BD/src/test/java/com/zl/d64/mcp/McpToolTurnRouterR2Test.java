/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D64_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R2] 测试类 #1：对话回合路由器（需求②/④/⑤的对话侧判定面，无进程无外呼）。
package com.zl.d64.mcp;

import com.zl.d64.tool.ToolExecutionService;
import com.zl.d64.tool.ToolOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / D60 R2「生产装配与真 E2E」。
 * 判据：R2 任务书②（对话链接入路由）、④（异常经桥统一 BACKEND_FAIL）、⑤（身份不透传）。
 * 手法：holder/bridge/service 全 mock——本类断言的是<b>路由决策与映射适配</b>，
 * 传输真实性由 process 臂（同包 *RealProcess* 类）承担。
 */
class McpToolTurnRouterR2Test {

    /** 构造一个 router：bridge=null（acquire 失败态）+ 可用 service。 */
    private static McpToolTurnRouter routerWith(ToolExecutionService service,
                                                McpDialogBridgeHolder holder) {
        @SuppressWarnings("unchecked")
        ObjectProvider<ToolExecutionService> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable()).thenReturn(service);
        return new McpToolTurnRouter(holder, provider, absentProvider(), absentProvider());
    }

    /** D64/§6.1 闸软依赖的缺席态 provider：bean 不存在则整闸跳过（跳过条件 1），使 R2 原 10 例结论与引入闸前恒等（DoD-9）。 */
    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> absentProvider() {
        ObjectProvider<T> p = Mockito.mock(ObjectProvider.class);
        Mockito.when(p.getIfAvailable()).thenReturn(null);
        return p;
    }

    private static McpDialogBridgeHolder holderReturning(McpDialogToolBridge bridge) {
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(bridge);
        return holder;
    }

    @Test
    @DisplayName("r2.t1 非桥目标工具 → 委托既有 execute 逐参透传（DoD-10 恒等面）")
    void nonBridgeToolDelegates() {
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        ToolExecutionService.ToolInvocationResult expected =
                new ToolExecutionService.ToolInvocationResult(ToolOutcome.EMPTY, null, "{}", 1, List.of());
        Mockito.when(service.execute(Mockito.eq("query_spare_stock"), Mockito.anyString(),
                Mockito.anyMap(), Mockito.any(), Mockito.eq(2), Mockito.eq(1))).thenReturn(expected);
        McpToolTurnRouter router = routerWith(service, holderReturning(null));
        ToolExecutionService.ToolInvocationResult got = router.route(
                "query_spare_stock", "{\"sku\":\"A\"}", new HashMap<>(), "tr-1", 2, 1);
        assertSame(expected, got);
    }

    @Test
    @DisplayName("r2.t2 桥目标但桥不可用 → BACKEND_FAIL 5000 且禁回落本地（C9 fail-closed 机检）")
    void bridgeUnavailableFailsClosedNoFallback() {
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        McpDialogBridgeHolder holder = Mockito.mock(McpDialogBridgeHolder.class);
        Mockito.when(holder.acquire()).thenReturn(null);
        Mockito.when(holder.lastFailure()).thenReturn("java.io.IOException: spawn refused");
        McpToolTurnRouter router = routerWith(service, holder);
        ToolExecutionService.ToolInvocationResult got = router.route(
                McpDialogToolBridge.BRIDGE_TOOL_NAME, "{\"deviceSerial\":\"DEV-A1\"}",
                new HashMap<>(), "tr-1", 0, 0);
        assertEquals(ToolOutcome.BACKEND_FAIL, got.outcome());
        assertEquals("5000", got.errorCode());
        assertNotNull(got.payloadJson());
        assertTrue(got.payloadJson().contains("BACKEND_FAIL"), "载荷须为七值失败族定形");
        Mockito.verify(service, Mockito.never()).execute(Mockito.anyString(), Mockito.anyString(),
                Mockito.anyMap(), Mockito.any(), Mockito.anyInt(), Mockito.any());
    }

    @Test
    @DisplayName("r2.t3 桥 SUCCESS → BridgeResult 逐字段适配 ToolInvocationResult")
    void bridgeSuccessAdapts() {
        McpDialogToolBridge bridge = Mockito.mock(McpDialogToolBridge.class);
        Mockito.when(bridge.callDeviceStatus(Mockito.anyMap())).thenReturn(
                new McpDialogToolBridge.BridgeResult(ToolOutcome.SUCCESS, null,
                        "{\"deviceSerial\":\"DEV-A1\",\"matched\":true}", null));
        McpToolTurnRouter router = routerWith(Mockito.mock(ToolExecutionService.class),
                holderReturning(bridge));
        ToolExecutionService.ToolInvocationResult got = router.route(
                McpDialogToolBridge.BRIDGE_TOOL_NAME, "{\"deviceSerial\":\"DEV-A1\"}",
                new HashMap<>(), "tr-1", 0, 0);
        assertEquals(ToolOutcome.SUCCESS, got.outcome());
        assertNull(got.errorCode());
        assertTrue(got.payloadJson().contains("\"matched\":true"));
        assertEquals(1, got.attempts());
    }

    @Test
    @DisplayName("r2.t4 桥失败且无载荷 → failPayload 合成（error/code/message 定形，D-13 单书写位）")
    void bridgeFailurePayloadSynthesized() {
        McpDialogToolBridge bridge = Mockito.mock(McpDialogToolBridge.class);
        Mockito.when(bridge.callDeviceStatus(Mockito.anyMap())).thenReturn(
                new McpDialogToolBridge.BridgeResult(ToolOutcome.BACKEND_FAIL, "5000",
                        null, "java.lang.IllegalStateException"));
        McpToolTurnRouter router = routerWith(Mockito.mock(ToolExecutionService.class),
                holderReturning(bridge));
        ToolExecutionService.ToolInvocationResult got = router.route(
                McpDialogToolBridge.BRIDGE_TOOL_NAME, "{}", new HashMap<>(), "tr-1", 0, 0);
        assertEquals(ToolOutcome.BACKEND_FAIL, got.outcome());
        assertTrue(got.payloadJson().startsWith("{\"error\":\"BACKEND_FAIL\",\"code\":\"5000\""));
    }

    @Test
    @DisplayName("r2.t5 七值全谱映射（DISABLED/TIMEOUT/DENIED 原样透出，禁乐观归 SUCCESS）")
    void outcomeFamilyPassthrough() {
        McpDialogToolBridge bridge = Mockito.mock(McpDialogToolBridge.class);
        McpToolTurnRouter router = routerWith(Mockito.mock(ToolExecutionService.class),
                holderReturning(bridge));
        for (ToolOutcome o : new ToolOutcome[]{ToolOutcome.DISABLED, ToolOutcome.TIMEOUT,
                ToolOutcome.DENIED, ToolOutcome.INVALID_ARGS, ToolOutcome.EMPTY}) {
            Mockito.when(bridge.callDeviceStatus(Mockito.anyMap())).thenReturn(
                    new McpDialogToolBridge.BridgeResult(o, "5002", "{\"x\":1}", null));
            assertEquals(o, router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, "{}",
                    new HashMap<>(), "tr-1", 0, 0).outcome(), "映射须恒等: " + o);
        }
    }

    @Test
    @DisplayName("r2.t6 非法/非对象 arguments → 委托 execute 治理判型（规则③禁第二套校验；桥在位也不撞桥）")
    void malformedArgumentsDelegate() {
        ToolExecutionService service = Mockito.mock(ToolExecutionService.class);
        ToolExecutionService.ToolInvocationResult invalid =
                new ToolExecutionService.ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                        "{\"error\":\"INVALID_ARGS\"}", 1, List.of());
        Mockito.when(service.execute(Mockito.anyString(), Mockito.anyString(), Mockito.anyMap(),
                Mockito.any(), Mockito.anyInt(), Mockito.any())).thenReturn(invalid);
        // 桥可用——但非法 arguments 根本不该走到 callDeviceStatus（治理面 INVALID_ARGS 单源）。
        McpDialogToolBridge bridge = Mockito.mock(McpDialogToolBridge.class);
        McpToolTurnRouter router = routerWith(service, holderReturning(bridge));
        // 非对象 JSON
        assertSame(invalid, router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, "[1,2]",
                new HashMap<>(), "tr-1", 0, 0));
        // 坏 JSON
        assertSame(invalid, router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME, "{oops",
                new HashMap<>(), "tr-1", 0, 0));
        Mockito.verify(service, Mockito.times(2)).execute(Mockito.eq(McpDialogToolBridge.BRIDGE_TOOL_NAME),
                Mockito.anyString(), Mockito.anyMap(), Mockito.any(), Mockito.anyInt(), Mockito.any());
        Mockito.verifyNoInteractions(bridge);
    }

    @Test
    @DisplayName("r2.t7 身份不透传：ctx 内受控键不得进桥 arguments（任务书⑤对话侧保证点）")
    void identityNeverEntersBridgeArguments() {
        McpDialogToolBridge bridge = Mockito.mock(McpDialogToolBridge.class);
        Mockito.when(bridge.callDeviceStatus(Mockito.anyMap())).thenReturn(
                new McpDialogToolBridge.BridgeResult(ToolOutcome.SUCCESS, null, "{\"matched\":true}", null));
        McpToolTurnRouter router = routerWith(Mockito.mock(ToolExecutionService.class),
                holderReturning(bridge));
        Map<String, Object> ctx = new HashMap<>();
        ctx.put("com.zl.d64.tool.sessionId", "s-secret");
        ctx.put("principal", Map.of("userId", "host-user"));
        router.route(McpDialogToolBridge.BRIDGE_TOOL_NAME,
                "{\"deviceSerial\":\"DEV-A1\",\"userId\":\"model-forged\"}", ctx, "tr-1", 0, 0);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(bridge).callDeviceStatus(captor.capture());
        Map<String, Object> sent = captor.getValue();
        assertEquals(2, sent.size(), "只透传模型业务 arguments 原键");
        assertTrue(sent.containsKey("deviceSerial"));
        // 注意：模型写的 userId 字段随 arguments 原样进线是<b>预期行为</b>——剥离在治理面
        // （ToolExecutionService controlledContext 七禁键），本件零复制；此处断言的是
        // <b>宿主 ctx 的受控键没有搭车进线</b>（那才是第二身份通道）。
        assertTrue(!sent.containsKey("principal") && !sent.containsKey("com.zl.d64.tool.sessionId"),
                "宿主受控键禁经桥 arguments 传播");
    }

    @Test
    @DisplayName("r2.t8 空 arguments（null/空白）→ 桥收到空 Map（无会话上下文形态）")
    void blankArgumentsEmptyMap() {
        McpDialogToolBridge bridge = Mockito.mock(McpDialogToolBridge.class);
        Mockito.when(bridge.callDeviceStatus(Mockito.anyMap())).thenReturn(
                new McpDialogToolBridge.BridgeResult(ToolOutcome.EMPTY, null,
                        "{\"resultCount\":0,\"matched\":false}", null));
        McpToolTurnRouter router = routerWith(Mockito.mock(ToolExecutionService.class),
                holderReturning(bridge));
        ToolExecutionService.ToolInvocationResult got = router.route(
                McpDialogToolBridge.BRIDGE_TOOL_NAME, "  ", new HashMap<>(), "tr-1", 0, 0);
        assertEquals(ToolOutcome.EMPTY, got.outcome());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(bridge).callDeviceStatus(captor.capture());
        assertTrue(captor.getValue().isEmpty());
    }

    @Test
    @DisplayName("r2.t9 本地委托面 service 缺席 → BACKEND_FAIL（软依赖缺位显式回断，非 NPE）")
    void localServiceAbsentExplicitFail() {
        @SuppressWarnings("unchecked")
        ObjectProvider<ToolExecutionService> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable()).thenReturn(null);
        McpToolTurnRouter router = new McpToolTurnRouter(
                Mockito.mock(McpDialogBridgeHolder.class), provider, absentProvider(), absentProvider());
        ToolExecutionService.ToolInvocationResult got = router.route(
                "query_spare_stock", "{}", new HashMap<>(), "tr-1", 0, 0);
        assertEquals(ToolOutcome.BACKEND_FAIL, got.outcome());
        assertEquals(0, got.attempts());
    }

    @Test
    @DisplayName("r2.t10 parseArguments 静态矩阵（对象/空/null/数组/坏串五形；数值原形不锁）")
    void parseArgumentsMatrix() {
        Map<String, Object> parsed = McpToolTurnRouter.parseArguments("{\"a\":1}");
        assertEquals(1, parsed.size());
        org.junit.jupiter.api.Assertions.assertNotNull(parsed.get("a"));
        assertEquals(Map.of(), McpToolTurnRouter.parseArguments(""));
        assertEquals(Map.of(), McpToolTurnRouter.parseArguments(null));
        assertNull(McpToolTurnRouter.parseArguments("[1,2]"));
        assertNull(McpToolTurnRouter.parseArguments("{broken"));
    }
}
