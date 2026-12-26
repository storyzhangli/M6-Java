/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D73_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R01] 测试类 #9/11（§9.1）：不绕过授权面——真治理链（内存 principal，D216）+ C9 透出。
package com.zl.d73.mcp;

import com.zl.d73.mcp.McpClientAssemblyFixture;
import com.zl.d73.tool.ToolOutcome;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 判据来源：任务书 §9.1-#9、C7 全四款、§9.2"服务不可用≠授权通过"。
 *
 * <p><b>真实度</b>：授权判定由真 {@code ToolExecutionService} 链产出（夹具仅 stub 数据访问层，
 * 见 {@link McpClientAssemblyFixture} 声明），桥接映射层再落 C9——"不绕过"证明的是
 * <b>链路组合</b>而非桩造返回值。夹具 principal 全内存（D216：库内 8 行全 d54e2e/d55e2e 系，
 * 禁 INSERT——G-8）。</p>
 *
 * <p>本类为 in-process 委派面（{@code DeviceStatusMcpTool.handle → mapCallResult}）；
 * 同判据的跨进程臂在 #3/#10（真子进程批），两层共同覆盖"桥接路径与直连路径同守卫"。</p>
 */
class McpDialogBridgeAuthTest {

    private static McpSchema.CallToolResult handleWith(com.zl.d73.access.AuthContext auth,
                                                       com.zl.d73.access.AccessProperties access,
                                                       String sessionId, String message,
                                                       Map<String, Object> arguments) {
        var tool = McpClientAssemblyFixture.assembledTool(access,
                McpClientAssemblyFixture.history(message), auth, sessionId, message);
        return tool.handle(arguments);
    }

    /** a1：无绑定（通道①缺席）+ access.enabled=true → 既有 fail-closed 产出 DENIED，桥接层原样。 */
    @Test
    @DisplayName("a1 principal 缺失：fail-closed DENIED 透出（禁在 MCP 侧自写拒绝分支的镜像证明）")
    void missingPrincipalDenied() {
        var r = McpDialogToolBridge.mapCallResult(handleWith(null,
                McpClientAssemblyFixture.access(true), "s-d73-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE,
                Map.of("deviceSerial", "DEV-A1")));
        assertEquals(ToolOutcome.DENIED, r.outcome());
        assertEquals("4030", r.errorCode(), "deny-code 必须来自既有守卫码族（C7-3 禁降级）");
        assertNotNull(r.payloadJson());
        assertTrue(r.payloadJson().contains("\"error\":\"DENIED\""));
    }

    /** a2：user 域内 DEV-A1 → SUCCESS（授权非一刀切，证明确实进了治理链）。 */
    @Test
    @DisplayName("a2 域内设备：SUCCESS 且投影白名单出参")
    void inScopeDeviceSuccess() {
        var r = McpDialogToolBridge.mapCallResult(handleWith(McpClientAssemblyFixture.user(),
                McpClientAssemblyFixture.access(true), "s-d73-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE,
                Map.of("deviceSerial", "DEV-A1")));
        assertEquals(ToolOutcome.SUCCESS, r.outcome());
        assertTrue(r.payloadJson().contains("DEV-A1"));
    }

    /** a3：越权 serial（DEV-B7 不在 ["DEV-A1"] 可见域）。 */
    @Test
    @DisplayName("a3 越权 serial：DENIED（与 D57 B2 同判据）")
    void outOfScopeSerialDenied() {
        var r = McpDialogToolBridge.mapCallResult(handleWith(McpClientAssemblyFixture.user(),
                McpClientAssemblyFixture.access(true), "s-d73-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE,
                Map.of("deviceSerial", McpClientAssemblyFixture.OUT_OF_SCOPE_SERIAL)));
        assertEquals(ToolOutcome.DENIED, r.outcome());
        assertFalse(r.succeeded());
    }

    /** a4（run1 裁决修正）：租户字段<b>不在</b>本链裁决输入——PermissionScope 代数
     *  （DeviceStatusTool:84 {@code scope.admin()||wildcard||serial∈scopes}）单源判定；
     *  H7 租户边界在登录/DB 行层（D46-D48 既有证明链），MCP 面禁自写第二套闸（C7-1）。
     *  本臂锁的是"判定同源"：换 tenant 不改判，MCP 侧没有偷偷加严或放松。 */
    @Test
    @DisplayName("a4 异租户 admin：本链按 scope 代数放行（判定同源，禁 MCP 侧自造租户分支）")
    void crossTenantAdminJudgedByScopeAlgebraOnly() {
        var foreign = new com.zl.d73.access.AuthContext("d73e2eAdmin", "OTHER-TENANT",
                "D73-DEPT-A", java.util.Set.of("*"), com.zl.d73.access.AuthRole.ADMIN);
        var r = McpDialogToolBridge.mapCallResult(handleWith(foreign,
                McpClientAssemblyFixture.access(true), "s-d73-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE,
                Map.of("deviceSerial", "DEV-A1")));
        System.err.println("A4-DUMP crossTenantAdmin=" + r.outcome() + " payload=" + r.payloadJson());
        assertEquals(ToolOutcome.SUCCESS, r.outcome(),
                "admin 通配域内 serial=链上唯一裁决形态；若本代出现 DENIED 即 MCP 面私设闸——违 C7-1");
        // 同身份越域反证：域代数仍有效（DEV-B7 不在 "*" 通配豁免内？admin=true 恒可见——
        // 以 USER 越权臂 a3 为 DENIED 主证，本臂只锁 admin 代数值）。
    }

    /** a5：非归属会话 s-other-* → 归属校验拒绝（requireOwnedSession 既有单一规则源）。 */
    @Test
    @DisplayName("a5 非归属会话：拒绝不外溢存在性（既有同一异常语义）")
    void foreignSessionRejected() {
        var r = McpDialogToolBridge.mapCallResult(handleWith(McpClientAssemblyFixture.user(),
                McpClientAssemblyFixture.access(true), "s-other-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE,
                Map.of("deviceSerial", "DEV-A1")));
        // 归属失败走执行体异常族→BACKEND_FAIL 或 DENIED 均非成功；关键尺：禁冒充 EMPTY/成功。
        assertFalse(r.succeeded(), "非归属会话绝不得产出成功族结果");
    }

    /** §9.3 负向 1 同族：表外写类工具在 SDK 注册表先挡——固定串归 DISABLED（D202 定稿）。 */
    @Test
    @DisplayName("a6 create_ticket_draft 表外名：DISABLED 精确映射（写类零进入 H84）")
    void writeToolNameDisabled() {
        var unknown = new McpSchema.JSONRPCResponse.JSONRPCError(-32602,
                McpLocalSpec.SDK_UNKNOWN_TOOL_MESSAGE, null);
        var r = McpDialogToolBridge.mapTransportFailure(new io.modelcontextprotocol.spec.McpError(unknown));
        assertEquals(ToolOutcome.DISABLED, r.outcome());
        assertFalse(r.succeeded());
    }

    /** 身份键注入不可信（D149 承继）：arguments 里塞 userId 不影响裁决——剥离纪律在治理面。 */
    @Test
    @DisplayName("a7 arguments 注入身份键：不改判且 ignoredIdentityKeys 有痕")
    void identityKeysInArgumentsIgnored() {
        var tool = McpClientAssemblyFixture.assembledTool(McpClientAssemblyFixture.access(true),
                McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE),
                McpClientAssemblyFixture.user(), "s-d73-1", McpClientAssemblyFixture.POSITIVE_MESSAGE);
        Map<String, Object> injected = new java.util.HashMap<>();
        injected.put("deviceSerial", "DEV-A1");
        injected.put("userId", "attacker");
        injected.put("role", "ADMIN");
        var frame = tool.handle(injected);
        var r = McpDialogToolBridge.mapCallResult(frame);
        assertEquals(ToolOutcome.SUCCESS, r.outcome(), "注入身份键不得升级为越权，也不得改变域内判定");
        assertFalse(frame.isError());
    }

    /** DENIED ≠ EMPTY：降级冒充是本类核心反例（C7-3）。 */
    @Test
    @DisplayName("a8 DENIED 不被降级为 EMPTY/SUCCESS（C7-3 字面反例）")
    void deniedNeverDowngrades() {
        var r = McpDialogToolBridge.mapCallResult(new McpSchema.CallToolResult(
                "{\"error\":\"DENIED\",\"code\":\"4030\",\"message\":\"x\"}", Boolean.TRUE));
        assertFalse(r.outcome() == ToolOutcome.EMPTY || r.outcome() == ToolOutcome.SUCCESS);
        assertFalse(r.succeeded(), "succeeded() 只含 SUCCESS/EMPTY——DENIED 必 false");
    }

    /** EMPTY 语义与授权正交：合法 serial 但窗口无该设备投影=合法空结果，非拒绝。
     *  （run1 修正：arguments 传空 Map 会在 ToolInputValidator 层落 INVALID_ARGS——required
     *  schema 前置于业务；EMPTY 臂必须带合法 deviceSerial 走投影重建不中路径。
     *  该 INVALID_ARGS 实测形态由 #8 b? 校验臂承载，不在本例混用。） */
    @Test
    @DisplayName("a9 合法空结果：EMPTY 与 DENIED 可区分（空≠拒）")
    void emptyIsNotDenied() {
        var r = McpDialogToolBridge.mapCallResult(handleWith(McpClientAssemblyFixture.user(),
                McpClientAssemblyFixture.access(true), "s-d73-1",
                McpClientAssemblyFixture.NO_SERIAL_MESSAGE, Map.of("deviceSerial", "DEV-A1")));
        assertEquals(ToolOutcome.EMPTY, r.outcome());
        assertTrue(r.succeeded());
        assertTrue(r.payloadJson().contains("\"resultCount\":0")
                && r.payloadJson().contains("\"matched\":false"), "EMPTY 双特征串: " + r.payloadJson());
    }

    /** access.enabled=false 环境（守卫未启）：域内判定照常放行——证 MCP 面不自造第二套闸。 */
    @Test
    @DisplayName("a10 守卫关环境：MCP 面不自造拒绝（判定单源在既有链）")
    void guardDisabledNoCustomBranch() {
        var r = McpDialogToolBridge.mapCallResult(handleWith(null,
                McpClientAssemblyFixture.access(false), "s-d73-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE,
                Map.of("deviceSerial", "DEV-A1")));
        // access 关=既有语义放行匿名投影读（非越权场景）；本用例锁"MCP 侧无独立拒绝分支"。
        assertTrue(r.succeeded(), "MCP/桥接层不得比既有链更严或更松——判定必须同源");
    }
}
