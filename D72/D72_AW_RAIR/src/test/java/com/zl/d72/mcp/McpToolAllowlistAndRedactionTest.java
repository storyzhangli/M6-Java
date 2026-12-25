/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D72_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// D60 新增（非迁入）：工具清单/载荷白名单与日志脱敏越权测试（§9.1 新类 3，e1/e2/f1..f5）。
// 代际归属：M5-Java / D60「MCP 身份、权限和信任边界」。
// 判据：任务书 §9.1 新类 3、§3.2 T-05/T-07/T-08、契约 C14（载荷三层）/C15（脱敏在册）、G-16/G-18。
// 与任务书的两处实测差异（已登记，勿按原文回填）：
//   ① f3 敏感字段默认值为 15 项，任务书写「16 字段」——本件按实测断言，偏差入状态件；
//   ② §6.3 两支白名单常量已随 A-91 落主码（McpLocalSpec#MCP_TOOL_ALLOWLIST／
//      #MCP_TOOL_FORBIDDEN_ON_MCP），故 e1 的全等尺与 G-16 互证尺均引用主码常量本身，
//      禁在测试侧另抄一份字面量（两份读点＝两套结论可以分家）。
// 断言纪律：中文文案不参与断言（S166）；拒绝码取配置源（G-15）。
package com.zl.d72.mcp;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d72.access.AccessProperties;
import com.zl.d72.access.AuthContext;
import com.zl.d72.access.PermissionScope;
import com.zl.d72.logging.AccessLogProperties;
import com.zl.d72.logging.LogMaskingUtils;
import com.zl.d72.mcp.McpClientAssemblyFixture;
import com.zl.d72.tool.ToolAuditRecorder;
import com.zl.d72.tool.ToolExecutionService;
import com.zl.d72.tool.ToolNames;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 暴露面收口尺：清单只由装配处回答、载荷键集封闭、身份位只落摘要、脱敏默认值真实生效。 */
class McpToolAllowlistAndRedactionTest {

    /** 载荷七字段白名单（实测 7 键，与 DeviceStatusTool#serialize 输出口径一致）。 */
    private static final Set<String> PAYLOAD_KEYS = Set.of(
            "origin", "sourceType", "deviceSerial", "deviceModel",
            "faultCode", "occurrenceInfo", "observedSymptoms");

    private static final String SENTINEL = "SENTINEL-SECRET-7d21";

    private static McpLocalProperties legalProps() {
        return McpClientAssemblyFixture.props(true, false, 5000L, 3000L, false, false);
    }

    private static ToolExecutionService.ToolInvocationResult runEnabled(String argsJson) {
        AccessProperties access = McpClientAssemblyFixture.access(true);
        AuthContext user = McpClientAssemblyFixture.user();
        Map<String, Object> ctx = ToolExecutionService.controlledContext(user,
                PermissionScope.of(user, access.getWildcardSentinel()),
                "d72-allowlist", null, "s-d72-fixture-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE);
        return McpClientAssemblyFixture.service(access,
                McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE))
                .execute("get_device_status", argsJson, new HashMap<>(ctx), "d72-allowlist", 0, 0);
    }

    @Test
    @DisplayName("e1 清单尺：默认态运行时注册恰 1 支，开启态恰 2 支——清单只由装配处回答")
    void e1_runtimeToolListIsClosed() throws Exception {
        // 默认态（device-tool 关）：三参入口起服，禁静默扩面。
        McpLocalProperties off = legalProps();
        List<String> offNames;
        try (McpLocalServer srv = McpLocalServer.start(off, new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream())) {
            offNames = srv.listTools().stream().map(McpSchema.Tool::name).toList();
        }
        assertEquals(List.of(McpLocalSpec.TOOL_NAME), offNames,
                "默认态清单须恰 1 支（KP106 行为恒等）");

        // 开启态（device-tool 开 + 真委派件）：清单必为 {既有工具, 桥工具} 两支，禁多出。
        McpLocalProperties on = legalProps();
        on.getDeviceTool().setEnabled(true);
        on.getDeviceTool().setBindUserId("d72e2eUser");
        on.getDeviceTool().setBindTenantId("D72E2E");
        AccessProperties access = McpClientAssemblyFixture.access(true);
        DeviceStatusMcpTool tool = McpClientAssemblyFixture.assembledTool(access,
                McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE),
                McpClientAssemblyFixture.user(), "s-d72-fixture-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE);
        List<String> onNames;
        try (McpLocalServer srv = McpLocalServer.start(on, new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(), tool, null, null)) {
            onNames = srv.listTools().stream().map(McpSchema.Tool::name).toList();
        }
        assertEquals(2, onNames.size(), "开启态清单须恰 2 支，实际: " + onNames);
        assertTrue(onNames.containsAll(
                List.of(McpLocalSpec.TOOL_NAME, McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME)),
                "开启态清单缺既定两支之一，实际: " + onNames);
        // §6.3 常量已落主码：开启态运行时清单与白名单册全等（集合比较，禁断顺序，C13）。
        assertEquals(McpLocalSpec.MCP_TOOL_ALLOWLIST, new HashSet<>(onNames),
                "运行时清单须等于白名单册（清单尺与终态尺共用同一读点）");
        // 守卫 G-16：两支册须与 ToolNames 六值互证（防手抄漂移）。实测口径——禁入册是「六值减 get_device_status」
        // 共 5 支（get_device_status 走在册暴露面）；MCP_TOOL_ALLOWLIST 另含 ToolNames 之外的原生工具。
        Set<String> union = new HashSet<>(McpLocalSpec.MCP_TOOL_FORBIDDEN_ON_MCP);
        union.add(ToolNames.GET_DEVICE_STATUS);
        Set<String> declared = Set.of(ToolNames.GET_DEVICE_STATUS, ToolNames.SEARCH_FAULT_MANUAL,
                ToolNames.QUERY_MAINTENANCE_TICKET, ToolNames.QUERY_SPARE_PART,
                ToolNames.QUERY_SPARE_STOCK, ToolNames.CREATE_TICKET_DRAFT);
        assertEquals(declared, union, "禁入册加 get_device_status 须等于 ToolNames 六值");
        assertEquals(ToolNames.GET_DEVICE_STATUS, McpLocalSpec.DIALOG_BRIDGE_TOOL_NAME,
                "桥工具名串须与 ToolNames 同一值（§6.3 互证）");
        assertFalse(McpLocalSpec.MCP_TOOL_ALLOWLIST.contains(ToolNames.SEARCH_FAULT_MANUAL),
                "在册暴露面不得含禁入支");
        assertTrue(Collections.disjoint(McpLocalSpec.MCP_TOOL_ALLOWLIST,
                McpLocalSpec.MCP_TOOL_FORBIDDEN_ON_MCP), "在册暴露面与禁入面须互斥");
        assertEquals(1, McpLocalSpec.TOOL_COUNT, "McpLocalSpec 在册工具数须为 1");
    }

    @Test
    @DisplayName("e2 表外名尺：五支既有治理工具不得出现在 MCP 注册面，缺席即不可达")
    void e2_outOfTableNamesAreNotReachable() throws Exception {
        Set<String> exposed = new HashSet<>();
        McpLocalProperties on = legalProps();
        on.getDeviceTool().setEnabled(true);
        on.getDeviceTool().setBindUserId("d72e2eUser");
        on.getDeviceTool().setBindTenantId("D72E2E");
        DeviceStatusMcpTool tool = McpClientAssemblyFixture.assembledTool(
                McpClientAssemblyFixture.access(true),
                McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE),
                McpClientAssemblyFixture.user(), "s-d72-fixture-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE);
        try (McpLocalServer srv = McpLocalServer.start(on, new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(), tool, null, null)) {
            srv.listTools().forEach(t -> exposed.add(t.name()));
        }

        Set<String> forbidden = McpLocalSpec.MCP_TOOL_FORBIDDEN_ON_MCP;
        assertEquals(5, forbidden.size(), "禁入册须恰 5 支（invokers 六值减去在册两支）");
        for (String name : forbidden) {
            assertFalse(exposed.contains(name),
                    "表外工具名泄漏到 MCP 注册面（副作用/权限面不可控）: " + name);
        }
        // 结构性互证：桥工具入参只接受设备语义，注册面缺席即无副作用可达路径。
        assertFalse(Files.exists(Path.of("src/main/java/com/zl/d72/mcp", "SpareStockMcpTool.java")),
                "mcp 包内出现表外工具的 MCP 包装件（越出在册暴露面）");
    }

    @Test
    @DisplayName("f1 载荷封闭：成功载荷恰七键，且七禁身份子串零命中")
    void f1_payloadKeySetIsClosed() throws Exception {
        ToolExecutionService.ToolInvocationResult r = runEnabled("{\"deviceSerial\":\"DEV-A1\"}");
        assertEquals("SUCCESS", String.valueOf(r.outcome()), "开启态合法入参须为成功终态");

        JsonNode node = new ObjectMapper().readTree(r.payloadJson());
        Set<String> keys = new HashSet<>();
        node.fieldNames().forEachRemaining(keys::add);
        assertEquals(PAYLOAD_KEYS, keys, "载荷键集须与七字段白名单全等（G-18）");
        assertFalse(r.payloadJson().contains(SENTINEL), "载荷出现注入值");

        String raw = r.payloadJson();
        for (String key : List.of("tenantId", "deptId", "deviceScopes", "role", "userId",
                "ownerId", "sessionId")) {
            assertFalse(raw.contains("\"" + key + "\""), "载荷出现身份键名: " + key);
        }
    }

    @Test
    @DisplayName("f2 审计身份位只落摘要：u-+短十六进制，绝不落 userId/tenantId 全值")
    void f2_auditCarriesDigestNotIdentity() {
        Logger audit = (Logger) LoggerFactory.getLogger(ToolAuditRecorder.CALL_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        audit.addAppender(appender);
        try {
            runEnabled("{\"deviceSerial\":\"DEV-A1\"}");
            runEnabled("{\"deviceSerial\":\"DEV-A1\",\"userId\":\"" + SENTINEL + "\"}");
        } finally {
            audit.detachAppender(appender);
        }
        assertFalse(appender.list.isEmpty(), "TOOL_CALL 审计未落任何事件");

        List<String> lines = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        String last = lines.get(lines.size() - 1);
        JsonNode ev = parseLastJson(last);
        String caller = ev.path("callerUser").asText(null);
        assertNotNull(caller, "审计事件缺身份位");
        assertTrue(caller.matches("^u-[0-9a-f]{12}$"),
                "身份位形态须为 u-+12 位十六进制摘要，实际: " + caller);
        // 身份位摘要化范围（实测口径，登记 D248 精确化 C14）：
        //   user 维与 scope 维落摘要；dept / role / deviceScopes 三维全值零出现；
        //   tenant 维为全值在册（运维检索主键，非个人标识）——本代既定形态。
        AuthContext u = McpClientAssemblyFixture.user();
        for (String line : lines) {
            assertFalse(line.contains("\"" + u.userId() + "\""), "审计落了 userId 全值");
            assertFalse(line.contains("\"" + u.deptId() + "\""), "审计落了 deptId 全值");
            assertFalse(line.contains("\"" + u.role().name() + "\""), "审计落了 role 全值");
            for (String scope : u.deviceScopes()) {
                assertFalse(line.contains("\"" + scope + "\""), "审计落了 deviceScopes 成员全值");
            }
        }
        assertEquals(u.tenantId(), ev.path("callerTenant").asText(null),
                "租户位为全值在册形态；若本代改为摘要，须同步修订权限矩阵与 D248");

        // 剥离可追溯的正向证据：被剥离的身份键名留在 argKeys（只留名、不留值），deadlineMs 恒注。
        JsonNode inj = parseLastJson(lines.get(lines.size() - 1));
        List<String> argKeys = new ArrayList<>();
        inj.path("argKeys").forEach(k -> argKeys.add(k.asText()));
        assertTrue(argKeys.contains("userId"), "被剥离身份键未留痕于 argKeys，审计不可追溯");
        assertFalse(String.valueOf(argKeys).contains(SENTINEL), "argKeys 泄漏了注入值");
        assertEquals(5000L, inj.path("deadlineMs").asLong(), "deadlineMs 须由服务端恒定注入（不接受入参值）");
        assertEquals("userId", inj.path("ignoredIdentityKeys").get(0).asText(),
                "剥离记账列须含被注入键名");
    }

    private static JsonNode parseLastJson(String line) {
        try {
            int i = line.indexOf('{');
            assertTrue(i >= 0, "审计行不是 JSON 形态: " + line);
            return new ObjectMapper().readTree(line.substring(i));
        } catch (Exception e) {
            throw new AssertionError("审计行解析失败: " + line, e);
        }
    }

    @Test
    @DisplayName("f3 脱敏默认值在册且真实生效：15 字段/7 头/占位符，哨兵串不落日志")
    void f3_maskingDefaultsAreRegisteredAndEffective() {
        AccessLogProperties p = new AccessLogProperties();
        assertEquals(15, p.getSensitiveFields().size(),
                "敏感字段默认值在册数须与实测一致（任务书写 16，差异登记状态件）");
        assertEquals(7, p.getSensitiveHeaders().size(), "敏感头默认值在册数须为 7");
        assertEquals("*****", p.getMaskText(), "脱敏占位符默认值在册");
        assertTrue(p.getSensitiveFields().containsAll(
                List.of("password", "token", "secret", "authorization", "cookie")),
                "核心敏感字段缺席默认清单");
        assertTrue(p.getSensitiveHeaders().containsAll(
                List.of("authorization", "cookie", "x-api-key")), "核心敏感头缺席");

        LogMaskingUtils utils = new LogMaskingUtils(p);
        var body = utils.prepareJsonBody(
                "{\"password\":\"" + SENTINEL + "\",\"note\":\"ok\"}");
        assertFalse(body.text().contains(SENTINEL), "JSON 体内的敏感值未被脱敏");
        assertTrue(body.text().contains(p.getMaskText()), "敏感值未替换为占位符");

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + SENTINEL);
        headers.put("Accept", "application/json");
        Map<String, String> masked = utils.sanitizeHeaders(new LinkedHashMap<>(headers));
        assertFalse(String.valueOf(masked.values()).contains(SENTINEL), "敏感头值泄漏");
        assertEquals("application/json", masked.get("Accept"), "非敏感头被误脱敏");

        String q = utils.sanitizeQuery("token=" + SENTINEL + "&page=2");
        assertFalse(q.contains(SENTINEL), "Query 参数值泄漏");
        assertTrue(q.contains("page=2"), "非敏感 Query 参数被误改");
    }

    @Test
    @DisplayName("f4 三档异常载荷常量互证：失败载荷封闭且不含身份位")
    void f4_failurePayloadConstantsAreClosed() throws Exception {
        assertNotNull(DeviceStatusMcpTool.SERIALIZATION_FAILURE_PAYLOAD, "序列化失败载荷常量不在册");
        assertNotNull(DeviceStatusMcpTool.DELEGATION_FAILURE_PAYLOAD, "委派失败载荷常量不在册");
        assertFalse(DeviceStatusMcpTool.SERIALIZATION_FAILURE_PAYLOAD.equals(
                DeviceStatusMcpTool.DELEGATION_FAILURE_PAYLOAD), "两档失败载荷必须可区分");
        for (String payload : List.of(DeviceStatusMcpTool.SERIALIZATION_FAILURE_PAYLOAD,
                DeviceStatusMcpTool.DELEGATION_FAILURE_PAYLOAD)) {
            JsonNode node = new ObjectMapper().readTree(payload);
            assertNotNull(node, "失败载荷非 JSON: " + payload);
            for (String key : List.of("tenantId", "userId", "deptId", "sessionId", "role")) {
                assertFalse(payload.contains("\"" + key + "\""),
                        "失败载荷携带身份键: " + key);
            }
        }
        // 治理不外抛：失败臂走 isError 标记而非异常上抛（实测 backend-fail 为 isError=true 无异常）。
        DeviceStatusMcpTool tool = McpClientAssemblyFixture.assembledTool(
                McpClientAssemblyFixture.access(true),
                McpClientAssemblyFixture.history(null),
                McpClientAssemblyFixture.user(), "s-d72-fixture-1", "x");
        McpSchema.CallToolResult r = tool.handle(Map.of("deviceSerial", "DEV-A1"));
        assertEquals(Boolean.TRUE, r.isError(), "后端故障臂须以 isError 表达而非外抛");
        String text = String.valueOf(r.content().get(0));
        assertFalse(text.contains("Exception"), "失败载荷外抛了异常类名（治理泄漏）");
    }

    @Test
    @DisplayName("f5 空结果与拒绝载荷可区分：isError 不足以区分，须取键级判据")
    void f5_emptyAndDeniedAreDistinguishable() {
        AccessProperties access = McpClientAssemblyFixture.access(true);
        AuthContext user = McpClientAssemblyFixture.user();
        Map<String, Object> ctx = ToolExecutionService.controlledContext(user,
                PermissionScope.of(user, access.getWildcardSentinel()),
                "d72-f5", null, "s-d72-fixture-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE);

        // DENIED：范围外 serial。
        ToolExecutionService.ToolInvocationResult denied = McpClientAssemblyFixture
                .service(access, McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE))
                .execute("get_device_status", "{\"deviceSerial\":\"DEV-B7\"}",
                        new HashMap<>(ctx), "d72-f5", 0, 0);
        // EMPTY：开关关闭走会话投影空结果。
        ToolExecutionService.ToolInvocationResult empty = McpClientAssemblyFixture
                .service(McpClientAssemblyFixture.access(false),
                        McpClientAssemblyFixture.history(McpClientAssemblyFixture.NO_SERIAL_MESSAGE))
                .execute("get_device_status", "{\"deviceSerial\":\"DEV-A9\"}",
                        new HashMap<>(), "d72-f5", 0, 0);

        // 无身份臂（enabled=true 而 ctx 空）：服务端身份缺席必 fail-closed 拒绝。
        ToolExecutionService.ToolInvocationResult anon = McpClientAssemblyFixture
                .service(access, McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE))
                .execute("get_device_status", "{\"deviceSerial\":\"DEV-A1\"}", new HashMap<>(), "d72-f5", 0, 0);
        assertEquals("DENIED", String.valueOf(denied.outcome()));
        assertEquals("DENIED", String.valueOf(anon.outcome()),
                "身份缺席须 fail-closed，不得放行");
        assertEquals(String.valueOf(access.getDenyCode()), anon.errorCode(),
                "无身份拒绝码须取配置源（C16）");
        assertEquals("EMPTY", String.valueOf(empty.outcome()));
        // 键级区分尺（isError 在 server 侧对 EMPTY 与 SUCCESS 同为 false，不可作判据）。
        assertTrue(denied.payloadJson().contains("\"error\""), "拒绝载荷缺 error 键");
        assertFalse(empty.payloadJson().contains("\"error\""), "空结果载荷不应带 error 键");
        assertTrue(empty.payloadJson().contains("\"matched\":false"), "空结果须带 matched=false");
        assertFalse(empty.payloadJson().contains("\"resultCount\":1"), "空结果计数异常");
    }
}
