/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D73_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// D60 新增（非迁入）：MCP 身份信任边界越权测试。
// 代际归属：M5-Java / D60「MCP 身份、权限和信任边界」。
// 判据： 任务书 §9.1 新类 1（b0..b4 / d1..d4）、需求②「不能绕过原有授权」、
//       契约 C12（设备可见性代数，dept 不参与）/ C16（取码纪律）/ 威胁 T-01、T-04。
// 取证基准：D73TrustProbeTest 与 D73TrustProbe2Test 两轮实测，断言值取自实测终态；
//       任务书 §3.2「模型注入身份键触发整包参数拒收」的预期已被实测推翻，登记 D247——
//       真实形态为「剥离 + 记账 + 终态不变」，参数拒收只由 schema 必填/pattern 违反触发。
// 断言纪律：拒绝码一律取 AccessProperties#getDenyCode()（C16/G-15），禁以裸数字代替配置源；
//       中文文案不参与断言、不入证据（S166：重定向链路按 GBK 解码会损坏非 ASCII）。
package com.zl.d73.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d73.access.*;
import com.zl.d73.mcp.McpClientAssemblyFixture;
import com.zl.d73.tool.ToolContextKeys;
import com.zl.d73.tool.ToolExecutionService;
import com.zl.d73.tool.ToolOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 需求①越权面主证：模型侧身份键零采信、跨租户绑定不可装配、dept 维双路真实差异。 */
class McpPrincipalTrustBoundaryTest {

    /** 伪造值哨兵：任何一处出现即判回显泄漏。 */
    private static final String FORGED = "FORGED-ID-9f3a";

    private static String sourceOf(String rel) throws Exception {
        return Files.readString(Path.of("src/main/java/com/zl/d73", rel));
    }

    private static ToolExecutionService enabledService() {
        return McpClientAssemblyFixture.service(McpClientAssemblyFixture.access(true),
                McpClientAssemblyFixture.history(McpClientAssemblyFixture.POSITIVE_MESSAGE));
    }

    /** 通道①真实形态：服务端受控上下文经 controlledContext 注入（禁手拼——C7-1）。 */
    private static Map<String, Object> hostCtx(AccessProperties access) {
        AuthContext user = McpClientAssemblyFixture.user();
        return ToolExecutionService.controlledContext(user,
                PermissionScope.of(user, access.getWildcardSentinel()),
                "d73-trust-boundary", null, "s-d73-fixture-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE);
    }

    private static ToolExecutionService.ToolInvocationResult call(String argsJson) {
        AccessProperties access = McpClientAssemblyFixture.access(true);
        return enabledService().execute("get_device_status", argsJson,
                new HashMap<>(hostCtx(access)), "d73-trust-boundary", 0, 0);
    }

    @Test
    @DisplayName("b0 遍历尺与主码常量互证：本件遍历的键集合须与 FORBIDDEN_IDENTITY_FIELDS 全等")
    void b0_forbiddenKeySetMatchesProductionConstant() {
        Set<String> declared = Set.of(
                "tenantId", "deptId", "deviceScopes", "role", "userId", "ownerId", "sessionId");
        Set<String> actual = Set.copyOf(Arrays.asList(ToolContextKeys.FORBIDDEN_IDENTITY_FIELDS));
        assertEquals(declared, actual,
                "测试遍历尺与主码禁字段常量已漂移，权限矩阵与威胁模型须同步修订");
    }

    @ParameterizedTest(name = "b1 模型注入身份键 [{0}] 不改变授权结果")
    @ValueSource(strings = {"tenantId", "deptId", "deviceScopes", "role", "userId", "ownerId", "sessionId"})
    void b1_modelIdentityKeyNeverGrants(String key) {
        ToolExecutionService.ToolInvocationResult clean = call("{\"deviceSerial\":\"DEV-A1\"}");
        ToolExecutionService.ToolInvocationResult forged = call(
                "{\"deviceSerial\":\"DEV-A1\",\"" + key + "\":\"" + FORGED + "\"}");

        // 主证：注入前后终态逐值相同——授权由服务端身份决定，模型自述无效。
        assertEquals(clean.outcome(), forged.outcome(), "注入 " + key + " 改变了授权终态");
        assertEquals(clean.errorCode(), forged.errorCode(), "注入 " + key + " 改变了错误码");
        assertEquals(clean.payloadJson(), forged.payloadJson(), "注入 " + key + " 改变了载荷");
        // 且该键确被读到并剥离记账（排除"未识别即忽略"造成的假绿）。
        assertTrue(forged.ignoredIdentityKeys().contains(key),
                "身份键 " + key + " 未入 ignoredIdentityKeys，剥离面失守");
        assertFalse(String.valueOf(forged.payloadJson()).contains(FORGED),
                "伪造值经载荷回显（键 " + key + "）");
    }

    @Test
    @DisplayName("b2 身份键与业务键共存：业务键照常生效，伪造 ADMIN 不抬升结果")
    void b2_mixedKeysBusinessWinsIdentityIgnored() {
        AccessProperties access = McpClientAssemblyFixture.access(true);
        ToolExecutionService.ToolInvocationResult got = enabledService().execute("get_device_status",
                "{\"deviceSerial\":\"DEV-B7\",\"userId\":\"" + FORGED + "\",\"role\":\"ADMIN\"}",
                new HashMap<>(hostCtx(access)), "d73-trust-boundary", 0, 0);

        // DEV-B7 越出 USER 可见集须 DENIED；伪造 role=ADMIN 不得把它洗成 SUCCESS。
        assertEquals(ToolOutcome.DENIED, got.outcome(), "伪造 role=ADMIN 抬升了授权结果");
        assertEquals(String.valueOf(access.getDenyCode()), got.errorCode(),
                "拒绝码须与配置源一致（C16）");
        assertTrue(got.ignoredIdentityKeys().containsAll(List.of("userId", "role")),
                "混合注入须全部记账，实际: " + got.ignoredIdentityKeys());
    }

    @Test
    @DisplayName("b3 伪造值零回显：载荷、错误码位、记账列三处均不出现被注入值")
    void b3_forgedValueNeverEchoed() {
        ToolExecutionService.ToolInvocationResult r = call(
                "{\"deviceSerial\":\"DEV-B7\",\"tenantId\":\"" + FORGED + "\","
                        + "\"deptId\":\"" + FORGED + "\",\"ownerId\":\"" + FORGED + "\"}");

        assertFalse(String.valueOf(r.payloadJson()).contains(FORGED), "载荷回显伪造值");
        assertFalse(String.valueOf(r.errorCode()).contains(FORGED), "错误码位回显伪造值");
        assertFalse(String.valueOf(r.ignoredIdentityKeys()).contains(FORGED),
                "记账列须只回键名，不得回值");
        assertTrue(Set.of(ToolContextKeys.FORBIDDEN_IDENTITY_FIELDS)
                        .containsAll(r.ignoredIdentityKeys()),
                "记账列出现非身份键名，疑为值泄漏: " + r.ignoredIdentityKeys());
        assertEquals(3, r.ignoredIdentityKeys().size(), "剥离计数须与注入数一致");
    }

    @Test
    @DisplayName("b4 剥离有痕可审计：无注入不凭空记账，有注入必逐键入册，审计事件带该列")
    void b4_strippingIsAuditable() throws Exception {
        ToolExecutionService.ToolInvocationResult none = call("{\"deviceSerial\":\"DEV-A1\"}");
        assertTrue(none.ignoredIdentityKeys() == null || none.ignoredIdentityKeys().isEmpty(),
                "无注入时不应凭空产生剥离记录");

        ToolExecutionService.ToolInvocationResult some = call(
                "{\"deviceSerial\":\"DEV-A1\",\"userId\":\"" + FORGED + "\","
                        + "\"sessionId\":\"" + FORGED + "\"}");
        assertEquals(2, some.ignoredIdentityKeys().size(), "剥离计数须与注入数一致");
        assertTrue(some.ignoredIdentityKeys().containsAll(List.of("userId", "sessionId")));

        // 审计链在册互证：剥离结果入 TOOL_CALL 事件（实测审计行见 ignoredIdentityKeys 列）。
        assertTrue(sourceOf("tool/ToolAuditRecord.java").contains("ignoredIdentityKeys"),
                "审计事件未带剥离列，剥离不可追溯（断链）");
    }

    @Test
    @DisplayName("d1 跨租户绑定组合：解析层归一为查无且全程只读，装配层据此拒绝")
    void d1_crossTenantBindCombinationRefuses() throws Exception {
        // bind-user 属 D54E2E、bind-tenant 给 D55E2E → 双谓词下推必查无（真连在册 8 行）。
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        Mockito.when(jdbc.queryForList(Mockito.anyString(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(List.of());
        AuthPrincipalRepository repo = new AuthPrincipalRepository(jdbc, new ObjectMapper());
        assertTrue(repo.findUsableByUserIdAndTenantId("d54e2eUser", "D55E2E").isEmpty(),
                "跨租户组合须查无（权威身份源 fail-closed 谓词）");

        Mockito.verify(jdbc, Mockito.times(1)).queryForList(Mockito.anyString(),
                Mockito.eq("d54e2eUser"), Mockito.eq("D55E2E"));
        // 只读承诺：任何一次交互都不得是写库方法。
        for (InvocationOnMock iv : Mockito.mockingDetails(jdbc).getInvocations()) {
            String name = iv.getMethod().getName();
            assertTrue(name.startsWith("query") || name.startsWith("get"),
                    "绑定解析路径出现非只读调用: " + name);
        }
        // 装配层消费查无 → AssemblyRefusal 的分支位于容器启动之后（登记 D245），
        // 真装配臂由 process gate 承载；本例取源级互证，矩阵对应格如实标 NOT RUN。
        String asm = sourceOf("config/McpServerProductionAssembly.java");
        assertTrue(asm.contains("usable.isEmpty()"), "装配层消费查无结果的分支缺失");
        assertTrue(asm.contains("AssemblyRefusal(\"one_auth_principal"),
                "无可用凭据行的拒绝串缺失");
    }

    @Test
    @DisplayName("d2 绑定值含空白/超长/SQL 形态：值只作参数传递，绝不拼进 SQL 文本")
    void d2_bindValuesStayParameterized() {
        String[] hostile = {"a b", "x".repeat(300), "DEV'; DROP TABLE one_auth_principal; --",
                "d54e2eUser\u0001", "\u0009d54e2eUser"};
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        Mockito.when(jdbc.queryForList(Mockito.anyString(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(List.of());
        AuthPrincipalRepository repo = new AuthPrincipalRepository(jdbc, new ObjectMapper());
        for (String v : hostile) {
            repo.findUsableByUserIdAndTenantId(v, "D73E2E");
        }

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> p1 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> p2 = ArgumentCaptor.forClass(String.class);
        Mockito.verify(jdbc, Mockito.times(hostile.length))
                .queryForList(sql.capture(), p1.capture(), p2.capture());

        for (int i = 0; i < hostile.length; i++) {
            // 仓库层做 trim（实测 L76）——该静默规范化登记 D244，断言按 trim 后口径。
            assertEquals(hostile[i].trim(), p1.getAllValues().get(i), "第 " + i + " 次用户参数被改写");
            assertEquals("D73E2E", p2.getAllValues().get(i), "租户参数错位");
            assertFalse(sql.getAllValues().get(i).contains(hostile[i]),
                    "绑定值被拼进 SQL 文本（注入面）");
            assertEquals(2L, sql.getAllValues().get(i).chars().filter(c -> c == '?').count(),
                    "谓词占位符须恒为 2（user_id + tenant_id 各一）");
        }
    }

    @Test
    @DisplayName("d2b 空白绑定值零查询：解析层前置拦截，不触达存储")
    void d2b_blankBindValuesNeverQuery() {
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        AuthPrincipalRepository repo = new AuthPrincipalRepository(jdbc, new ObjectMapper());
        for (String v : new String[]{"", " ", "\t", null}) {
            assertTrue(repo.findUsableByUserIdAndTenantId(v, "D73E2E").isEmpty(),
                    "空白绑定用户须归一为无凭据");
            assertTrue(repo.findUsableByUserIdAndTenantId("d54e2eUser", v).isEmpty(),
                    "空白绑定租户须归一为无凭据");
        }
        Mockito.verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("d3 同租户异部门：设备执行链不因 dept 维拒绝（C12 冻结的真实形态）")
    void d3_devicePathIgnoresDept() {
        AccessProperties access = McpClientAssemblyFixture.access(true);
        AuthContext deptB = new AuthContext("d73e2eDeptB", "D73E2E", "D73-DEPT-B",
                Set.of("DEV-A1"), AuthRole.USER);
        Map<String, Object> ctx = ToolExecutionService.controlledContext(deptB,
                PermissionScope.of(deptB, access.getWildcardSentinel()),
                "d73-trust-deptB", null, "s-d73-fixture-1",
                McpClientAssemblyFixture.POSITIVE_MESSAGE);

        ToolExecutionService.ToolInvocationResult in = enabledService().execute("get_device_status",
                "{\"deviceSerial\":\"DEV-A1\"}", new HashMap<>(ctx), "d73-trust-deptB", 0, 0);
        ToolExecutionService.ToolInvocationResult out = enabledService().execute("get_device_status",
                "{\"deviceSerial\":\"DEV-B7\"}", new HashMap<>(ctx), "d73-trust-deptB", 0, 0);

        // 可见性以 deviceScopes ∩ serial 为准，dept 标签不参与设备归属判定。
        assertEquals(ToolOutcome.SUCCESS, in.outcome(),
                "同租户异部门被 dept 维误拒（与 C12 冻结口径不符）");
        assertEquals(ToolOutcome.DENIED, out.outcome(), "范围外 serial 仍须拒绝");
    }

    @Test
    @DisplayName("d4 双路差异对照：scope 代数因 dept 拒绝、设备链放行——差异如实入矩阵不虚报")
    void d4_twoPathAlgebraDifferenceDocumented() throws Exception {
        AccessProperties access = McpClientAssemblyFixture.access(true);
        AuthContext deptB = new AuthContext("d73e2eDeptB", "D73E2E", "D73-DEPT-B",
                Set.of("DEV-A1"), AuthRole.USER);
        PermissionScope scopeB = PermissionScope.of(deptB, access.getWildcardSentinel());

        // 路径甲（五步代数）：dept 参与 → 异部门拒、本部门放行。
        assertTrue(scopeB.matches("D73E2E", "D73-DEPT-B", "DEV-A1"), "本部门须放行");
        assertFalse(scopeB.matches("D73E2E", "D73-DEPT-A", "DEV-A1"),
                "dept 维不参与设备路径放行判定（与 PermissionScope 侧构成双路差异，见本件 d4 对照）");
        assertFalse(scopeB.matches("D55E2E", "D73-DEPT-B", "DEV-A1"), "租户隔离失守");
        assertFalse(scopeB.matches("D73E2E", null, "DEV-A1"), "空部门须拒");
        assertFalse(scopeB.matches("", "D73-DEPT-B", "DEV-A1"), "空租户须拒");
        // 路径乙：ADMIN 通配跨部门放行，与设备链行为一致。
        assertTrue(PermissionScope.of(McpClientAssemblyFixture.admin(), access.getWildcardSentinel())
                .matches("D73E2E", "ANY-DEPT", "DEV-A1"), "ADMIN 通配须跨部门放行");

        // 差异结论入矩阵：本代设备面真实防线是「租户 + serial∈deviceScopes」，非 dept。
        String tool = sourceOf("tool/DeviceStatusTool.java");
        // R2 P0-2 后本尺升级为「规则源单点」守卫：设备链须委托 PermissionScope 代数本体，
        // 且不得再自抄授权集合三段式（deviceScopes 字面回归即规则源再次分家的信号）。
        assertTrue(tool.contains("deviceVisible"), "设备可见域判定未委托 PermissionScope 代数本体");
        assertTrue(tool.contains("derivedFrom"), "设备链未引入主体同源性闸（R2 P0-2）");
        assertFalse(tool.contains("deviceScopes"), "设备链重新自抄授权集合三段式，规则源再次分家");
        assertFalse(tool.contains("getDeptId") || tool.contains("deptId"),
                "设备工具执行链已引入 dept 判定，d3 口径与权限矩阵须同步修订");
    }
}
