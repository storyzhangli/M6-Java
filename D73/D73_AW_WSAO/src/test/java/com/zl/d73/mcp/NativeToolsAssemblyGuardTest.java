/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D73_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */package com.zl.d73.mcp;

import com.zl.d73.mcp.GuardSourceScanner;
import com.zl.d73.mcp.McpClientAssemblyFixture;
import com.zl.d73.tool.meta.ToolDescriptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class NativeToolsAssemblyGuardTest {

    private static final List<String> SIX = List.of("get_device_status", "search_fault_manual",
            "query_maintenance_ticket", "query_spare_part", "query_spare_stock", "create_ticket_draft");

    /** a1 关闭态值域恒等：默认三键下 validate 不抛（DoD-2 的键位面）。 */
    @Test
    @DisplayName("a1 默认关闭态 validate 不抛（native-tools 三键默认值合法）")
    void disabledDefaultsPassValidate() {
        McpLocalProperties props = McpClientAssemblyFixture.defaultProps();
        assertFalse(props.getNativeTools().isEnabled(), "默认总闸必须关闭（恒等锚）");
        assertFalse(props.getNativeTools().isExposeDisabled(), "裁决 C：禁用态工具默认不注册");
        assertTrue(props.getNativeTools().isAllowlistEmpty(), "默认白名单为空表=按总闸全放行");
        props.validate();
    }

    /** a2 开启态缺集合 → 拒启（禁降级为「清单少几支但启动不报错」）。 */
    @Test
    @DisplayName("a2 enabled=true 而门面集合缺席 → 拒启（假暴露禁止）")
    void enabledWithoutCollectionRefusesStartup() {
        McpLocalProperties props = McpClientAssemblyFixture.defaultProps();
        props.setEnabled(true);
        props.getNativeTools().setEnabled(true);
        List<NativeToolMcpFacade> empty = List.of();
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> McpLocalServer.start(props, null, null, null, null, null, empty));
        assertTrue(ex.getMessage().contains("native-tools"), "拒启原因必须可归因: " + ex.getMessage());
    }

    /** a3 关闭态却传入集合 → 同样拒启（子开关关而委派件在场属静默组合）。 */
    @Test
    @DisplayName("a3 enabled=false 而集合非空 → 拒启（静默组合禁止，对齐 §7.2-3）")
    void disabledWithCollectionRefusesStartup() throws Exception {
        McpLocalProperties props = McpClientAssemblyFixture.defaultProps();
        props.setEnabled(true);
        NativeToolMcpFacade probe = facadeForFirstDescriptor();
        List<NativeToolMcpFacade> set = List.of(probe);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> McpLocalServer.start(props, null, null, null, null, null, set));
        assertTrue(ex.getMessage().contains("native-tools"), "拒启原因必须可归因: " + ex.getMessage());
    }

    /** 构造一支真门面（仅用于集合在场性，不触发业务执行）。 */
    private static NativeToolMcpFacade facadeForFirstDescriptor() {
        return new NativeToolMcpFacade(ToolDescriptor.T1,
                io.modelcontextprotocol.json.McpJsonDefaults.getMapper(),
                MockitoServiceHolder.service(), null);
    }

    /** 治理面惰性持有者（避免 a3 用例在构造期触碰 fixture 装配细节）。 */
    static final class MockitoServiceHolder {
        static com.zl.d73.tool.ToolExecutionService service() {
            return org.mockito.Mockito.mock(com.zl.d73.tool.ToolExecutionService.class);
        }
    }

    /** a4 白名单拼错名 → validate 拒启，禁静默忽略。 */
    @Test
    @DisplayName("a4 allowlist 含未在册名 → validate 抛且消息含该名")
    void allowlistRejectsUnknownName() {
        McpLocalProperties props = McpClientAssemblyFixture.defaultProps();
        props.getNativeTools().setEnabled(true);
        props.getNativeTools().setAllowlist(List.of("get_device_statss"));
        IllegalStateException ex = assertThrows(IllegalStateException.class, props::validate);
        assertTrue(ex.getMessage().contains("get_device_statss"), "必须指名是哪个错名: " + ex.getMessage());
    }

    /** a5 白名单全为在册名 → 通过；关闭态下不校验（对齐"其它键非法值不炸启动"）。 */
    @Test
    @DisplayName("a5 allowlist 在册名通过；关闭态不校验（不误升为硬门禁）")
    void allowlistAcceptsRegisteredNames() {
        McpLocalProperties on = McpClientAssemblyFixture.defaultProps();
        on.getNativeTools().setEnabled(true);
        on.getNativeTools().setAllowlist(SIX);
        on.validate();
        McpLocalProperties off = McpClientAssemblyFixture.defaultProps();
        off.getNativeTools().setAllowlist(List.of("typo-while-disabled"));
        off.validate();
        // 关闭态只免"启动校验"，不改"判定语义"：表内名仍放行、表外名仍拒绝（禁把免校验读成放行一切）。
        assertTrue(off.getNativeTools().isAllowed("typo-while-disabled"),
                "表内名放行（validate 未校验未在册名，但 isAllowed 语义不受开关影响）");
        assertFalse(off.getNativeTools().isAllowed("query_spare_stock"),
                "表外名仍拒绝——关闭态不等于全放行");
    }

    /** a6 白名单精确匹配语义：空表全放行，非空不含前缀/通配。 */
    @Test
    @DisplayName("a6 isAllowed 语义：空表全放行，非空精确匹配（禁前缀匹配）")
    void allowlistIsExactMatch() {
        McpLocalProperties.NativeTools nt = new McpLocalProperties.NativeTools();
        assertTrue(nt.isAllowed("anything"), "空表=全放行");
        nt.setAllowlist(List.of("query_spare_stock"));
        assertTrue(nt.isAllowed("query_spare_stock"));
        assertFalse(nt.isAllowed("query_spare"), "前缀不得算命中");
        assertFalse(nt.isAllowed("QUERY_SPARE_STOCK"), "大小写不得折叠");
        nt.setAllowlist(null);
        assertTrue(nt.isAllowlistEmpty(), "null 归一为空表形态");
    }

    /** a7 G-17：门面与装配位代码区不得出现任何工具名字面量（名单唯一来源=ToolDescriptor）。 */
    @Test
    @DisplayName("a7 G-17 结构尺：mcp 侧代码区零工具名字面量")
    void noToolNameLiteralsInMcpLayer() throws Exception {
        File root = GuardSourceScanner.moduleSrcRoot();
        for (String file : List.of("NativeToolMcpFacade.java", "McpLocalServer.java")) {
            String code = GuardSourceScanner.codeArea(new File(root, file));
            assertNotNull(code, "守卫扫描对象必须可读: " + file);
            for (String name : SIX) {
                assertFalse(code.contains(name), file + " 代码区出现工具名字面量 " + name
                        + "（应经 ToolDescriptor 取值，否则即第二套名单）");
            }
            // 阳性对照（防"读空恒零"假绿，KP124）：门面必须真引用登记表。
            if (file.equals("NativeToolMcpFacade.java")) {
                assertFalse(GuardSourceScanner.codeHits(new File(root, file),
                        Pattern.compile("ToolDescriptor")).isEmpty(), "阳性对照：门面应引用 ToolDescriptor");
            }
        }
    }

    /** a8 G-16：mcp 包代码区不得出现业务执行体/数据访问类型（禁在 MCP 侧再写一套工单·知识逻辑）。 */
    @Test
    @DisplayName("a8 G-16 结构尺：mcp 包零业务执行体与数据访问类型自建")
    void mcpLayerReimplementsNothing() throws Exception {
        File root = GuardSourceScanner.moduleSrcRoot();
        List<String> banned = List.of("TicketDraftTool", "MaintenanceTicketTool", "SpareStockTool",
                "SparePartTool", "DeviceStatusMapper", "VectorStore", "JdbcTemplate", "DataSource",
                "Files.", "Path.of", "FileReader");
        List<String> offenders = new ArrayList<>();
        for (String file : List.of("NativeToolMcpFacade.java", "McpLocalServer.java",
                "DeviceStatusMcpTool.java", "McpLocalProperties.java")) {
            String code = GuardSourceScanner.codeArea(new File(root, file));
            for (String token : banned) {
                if (code.contains(token)) {
                    offenders.add(file + ":" + token);
                }
            }
        }
        assertTrue(offenders.isEmpty(), "G-16 违例（MCP 侧出现第二套实现/数据访问原语）: " + offenders);
    }

    /** a9 三源 documentId 名单一致（闭合"javadoc 声称互证而实测无测试"的偏差）。 */
    @Test
    @DisplayName("a9 资源白名单与 T2/T4 执行体枚举三源逐字一致")
    void documentIdListsAgreeAcrossSources() throws Exception {
        Set<String> fromSpec = McpLocalSpec.RESOURCE_DOCUMENT_IDS;
        Set<String> fromT2 = readEnumConstant("com.zl.d73.tool.FaultManualSearchTool", "DOCUMENT_ID_ENUM");
        Set<String> fromT4 = readEnumConstant("com.zl.d73.tool.SparePartTool", "DOCUMENT_ID_ENUM");
        assertEquals(fromT2, fromSpec, "资源白名单必须与 T2 枚举同源");
        assertEquals(fromT4, fromSpec, "资源白名单必须与 T4 枚举同源");
        assertEquals(3, fromSpec.size(), "口径：H80 冻结三支 documentId");
    }

    @SuppressWarnings("unchecked")
    private static Set<String> readEnumConstant(String fqcn, String field) throws Exception {
        Class<?> c = Class.forName(fqcn);
        Field f = c.getDeclaredField(field);
        f.setAccessible(true);
        return (Set<String>) f.get(null);
    }

    /** a10 六参 start 为纯委托（既有调用方签名与行为零变化）。 */
    @Test
    @DisplayName("a10 G-19 恒等结构尺：六参 start 仅委托七参并传空集合")
    void sixArgOverloadIsPureDelegation() throws Exception {
        String code = GuardSourceScanner.codeArea(new File(GuardSourceScanner.moduleSrcRoot(),
                "McpLocalServer.java"));
        assertTrue(code.contains("return start(props, in, out, deviceTool, resourceProvider, promptProvider,"),
                "六参必须纯委托七参");
        assertTrue(code.contains("java.util.List.of()"), "委托时必须传空集合而非 null（禁装配方漏判）");
        // 恒等锚：native-tools 相关装配段必须被总闸条件包裹，关闭态整体不执行。
        assertFalse(GuardSourceScanner.codeHits(new File(GuardSourceScanner.moduleSrcRoot(),
                        "McpLocalServer.java"),
                Pattern.compile("specs\\.add\\(new McpServerFeatures\\.SyncToolSpecification\\(facade")).isEmpty(),
                "阳性对照：门面入表语句在册（否则本尺恒真）");
        assertTrue(code.contains("if (props.getNativeTools().isEnabled()) {"),
                "门面入表必须在总闸之内");
    }
}