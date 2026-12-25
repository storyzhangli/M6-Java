/* 本代新写（非迁入）：MCP 核心路径 v5 冻结守卫（阶段验收代 N2 推荐项）。
   作用：把 判定为可冻结的对象面——成员类面、协议常量、错误码族、终态枚举、白名单、
   门禁顺序、装配四特征、JSON 入口、yml 键位三层——钉成机器断言；任何后续代无意改动这些
   冻结契约时，本件先红，而不是靠文档口头约束。
   尺来源：复用 GuardSourceScanner（剥块注释与字符串后取行，避免注释文本参与命中）。 */
package com.zl.d72.mcp;

import com.zl.d72.mcp.GuardSourceScanner;
import com.zl.d72.tool.ToolOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.util.*;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class McpV5FreezeGuardTest {

    private static final Set<String> FROZEN_MCP_MEMBERS = Set.of(
            "DeviceStatusMcpTool", "EquipmentPromptProvider", "FaultManualResourceProvider",
            "McpClientBridgeConfiguration", "McpClientDiagnostics", "McpClientSessionFactory",
            "McpConnectionHealthProbe", "McpDialogBridgeHolder", "McpDialogToolBridge",
            "McpLocalClient", "McpLocalConfigurationValidator", "McpLocalProperties",
            "McpLocalServer", "McpLocalServerMain", "McpLocalSpec", "McpPrincipalBinding",
            "McpPrincipalConsistency", "McpStdioChannelGuard", "McpToolChangeWatcher",
            "McpToolTurnRouter", "NativeToolMcpFacade", "OneLineRuntimeStatusTool");

    private static final Pattern CODE_PATTERN = Pattern.compile("-32\\d{3}");
    private static final Pattern RAW_MAPPER_PATTERN = Pattern.compile("new\\s+ObjectMapper\\s*\\(");

    /** 协议报文面（R2-⑥ 契约原范围）：负责 JSON-RPC 出入包，禁裸 ObjectMapper。
     *  既存内容序列化件（OneLineRuntimeStatusTool:63 与 tool 包 6 件）持有自有 mapper
     *  做 Map→JsonNode 与结果序列化，注记自述不经协议层，属在册事实、不在本尺范围。 */
    private static final List<String> PROTOCOL_JSON_FILES = List.of(
            "NativeToolMcpFacade.java", "FaultManualResourceProvider.java",
            "McpDialogToolBridge.java", "McpToolTurnRouter.java", "McpLocalServer.java");

    private static File configDir() {
        return new File(GuardSourceScanner.moduleSrcRoot().getParentFile(), "config");
    }

    private static Object constValue(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private static int hitLine(File file, String needle) throws Exception {
        String hit = GuardSourceScanner.firstCodeHit(file, needle);
        assertNotNull(hit, "冻结特征丢失: " + needle + " in " + file.getName());
        return Integer.parseInt(hit.substring(hit.lastIndexOf(':') + 1));
    }

    @Test
    @DisplayName("f1 冻结成员面：22 件必须在册；删除改名红，新增不红（R2 备选）")
    void memberSurfaceIsFrozen() throws Exception {
        List<String> names = new ArrayList<>();
        for (File f : GuardSourceScanner.javaFilesUnder(GuardSourceScanner.moduleSrcRoot())) {
            names.add(f.getName().replace(".java", ""));
        }
        Set<String> actual = new TreeSet<>(names);
        List<String> added = new ArrayList<>(actual);
        added.removeAll(FROZEN_MCP_MEMBERS);
        List<String> removed = new ArrayList<>(FROZEN_MCP_MEMBERS);
        removed.removeAll(actual);
        // R2 备选裁决：尺只锁"冻结件不被删除或改名"，允许同包新增件（新增属正常演进，不报红）。
        assertEquals(FROZEN_MCP_MEMBERS.size(), 22, "冻结集合自身被改动");
        assertTrue(removed.isEmpty(), "冻结件被删除或改名: " + removed);
        assertTrue(actual.containsAll(FROZEN_MCP_MEMBERS), "冻结件必须全部在册");
    }

    @Test
    @DisplayName("f2 协议常量钉死：前缀/名称/版本/URI 一处不可漂移")
    void protocolConstantsArePinned() throws Exception {
        assertEquals("d72.mcp.", constValue(McpLocalProperties.class, "SYS_PROP_PREFIX"));
        assertEquals("d72-local-server", constValue(McpLocalSpec.class, "SERVER_NAME"));
        assertEquals("1.0.0", constValue(McpLocalSpec.class, "SERVER_VERSION"));
        assertEquals("d72-local-client", constValue(McpLocalSpec.class, "CLIENT_NAME"));
        assertEquals("1.0.0", constValue(McpLocalSpec.class, "CLIENT_VERSION"));
        assertEquals("d72://equipment-manual/", constValue(McpLocalSpec.class, "RESOURCE_URI_PREFIX"));
        assertEquals("application/json", constValue(McpLocalSpec.class, "RESOURCE_MIME_TYPE"));
        assertEquals("stdio", constValue(McpLocalSpec.class, "TRANSPORT_STDIO"));
        assertEquals("one_line_runtime_status", constValue(McpLocalSpec.class, "TOOL_NAME"));
        assertEquals("get_device_status", constValue(McpLocalSpec.class, "DIALOG_BRIDGE_TOOL_NAME"));
    }

    @Test
    @DisplayName("f3 错误码族钉死：-32003 专用，且全模块码值集合封闭")
    void errorCodeFamilyIsPinned() throws Exception {
        assertEquals(-32003, constValue(McpLocalSpec.class, "RESOURCE_DENIED_CODE"));
        assertEquals("Resource access denied", constValue(McpLocalSpec.class, "RESOURCE_DENIED_MESSAGE"));
        assertEquals("Resource not found", constValue(McpLocalSpec.class, "RESOURCE_NOT_FOUND_MESSAGE"));
        assertEquals("Prompt not found", constValue(McpLocalSpec.class, "PROMPT_NOT_FOUND_MESSAGE"));
        Set<String> codes = new TreeSet<>();
        for (File dir : List.of(GuardSourceScanner.moduleSrcRoot(), configDir())) {
            for (File f : GuardSourceScanner.javaFilesUnder(dir)) {
                for (String h : GuardSourceScanner.codeHits(f, CODE_PATTERN)) {
                    codes.add(h.substring(h.indexOf('[') + 1, h.indexOf(']')));
                }
            }
        }
        assertEquals(Set.of("-32003"), codes,
                "协议码面冻结：源码只硬编码自定义码 -32003；-32002／-32602 由 SDK 静态工厂决定，"
                        + "仅在注释登记、不写死（写死即与 SDK 版本耦合，实测注释命中 7 处、代码区 0 处）");
    }

    @Test
    @DisplayName("f4 终态枚举封闭七值：顺序与名称双锁，禁扩")
    void toolOutcomeIsClosedSevenValues() {
        List<String> names = new ArrayList<>();
        for (ToolOutcome o : ToolOutcome.values()) {
            names.add(o.name());
        }
        assertEquals(List.of("SUCCESS", "EMPTY", "DENIED", "TIMEOUT", "INVALID_ARGS",
                "BACKEND_FAIL", "DISABLED"), names, "D45 封闭七值被改动");
    }

    @Test
    @DisplayName("f5 白名单与语料面钉死：allowlist 2／forbidden 5／语料 3／prompt 2")
    void allowlistAndCorpusArePinned() throws Exception {
        assertEquals(Set.of("one_line_runtime_status", "get_device_status"),
                constValue(McpLocalSpec.class, "MCP_TOOL_ALLOWLIST"));
        assertEquals(Set.of("search_fault_manual", "query_maintenance_ticket", "query_spare_part",
                "query_spare_stock", "create_ticket_draft"),
                constValue(McpLocalSpec.class, "MCP_TOOL_FORBIDDEN_ON_MCP"));
        assertEquals(Set.of("DOC-CNC-COOLING-001", "DOC-SERVO-TROUBLE-002", "DOC-WORKORDER-SPEC-003"),
                constValue(McpLocalSpec.class, "RESOURCE_DOCUMENT_IDS"));
        assertEquals(Set.of("technical_engineer", "device_customer_service"),
                constValue(McpLocalSpec.class, "PROMPT_NAMES"));
        assertEquals(1, constValue(McpLocalSpec.class, "TOOL_COUNT"));
    }

    @Test
    @DisplayName("f6 门禁顺序：身份校验先于 URI 白名单判定（R2-② 契约）")
    void identityGatePrecedesUriWhitelist() throws Exception {
        File provider = new File(GuardSourceScanner.moduleSrcRoot(), "FaultManualResourceProvider.java");
        int gate = hitLine(provider, "requireTrustedIdentity();");
        int whitelist = hitLine(provider, ".equals(uri)");
        assertTrue(gate < whitelist,
                "身份门禁必须在 URI 白名单判定之前，实测 gate=L" + gate + " whitelist=L" + whitelist);
        Method m = FaultManualResourceProvider.class.getDeclaredMethod("requireTrustedIdentity");
        assertTrue(Modifier.isPrivate(m.getModifiers()), "身份门禁必须私有（禁外部绕过调用）");
    }

    @Test
    @DisplayName("f7 装配四特征在册：三闸或／触发名／纯函数／包级可见性")
    void assemblyFeaturesAreInPlace() throws Exception {
        File main = new File(GuardSourceScanner.moduleSrcRoot(), "McpLocalServerMain.java");
        hitLine(main, "needsProductionAssembly");
        hitLine(main, "getDeviceTool().isEnabled()");
        hitLine(main, "getNativeTools().isEnabled()");
        hitLine(main, "getResource().isEnabled()");
        Class<?> asm = Class.forName("com.zl.d72.config.McpServerProductionAssembly");
        Method trigger = null;
        Method select = null;
        for (Method m : asm.getDeclaredMethods()) {
            if ("assemblyTrigger".equals(m.getName())) {
                trigger = m;
            }
            if ("selectFacadeDescriptors".equals(m.getName())) {
                select = m;
            }
        }
        assertNotNull(trigger, "assemblyTrigger 缺失（k3 格13 依赖其开关名前缀）");
        assertTrue(Modifier.isStatic(trigger.getModifiers())
                && Modifier.isPrivate(trigger.getModifiers()), "assemblyTrigger 须 private static");
        assertNotNull(select, "selectFacadeDescriptors 缺失（R2-① 门面选择纯函数）");
        int sm = select.getModifiers();
        assertTrue(Modifier.isStatic(sm) && !Modifier.isPublic(sm) && !Modifier.isPrivate(sm),
                "selectFacadeDescriptors 须包级 static（供同包测试直调，不外泄）");
    }

    @Test
    @DisplayName("f8 JSON 入口：协议面禁裸 ObjectMapper，门面只接受注入，唯一入口分布固定")
    void jsonEntryIsSingleSource() throws Exception {
        List<String> raw = new ArrayList<>();
        for (String name : PROTOCOL_JSON_FILES) {
            raw.addAll(GuardSourceScanner.codeHits(
                    new File(GuardSourceScanner.moduleSrcRoot(), name), RAW_MAPPER_PATTERN));
        }
        assertTrue(raw.isEmpty(), "协议报文面出现裸 ObjectMapper（R2-⑥ 已统一入口）: " + raw);
        File facade = new File(GuardSourceScanner.moduleSrcRoot(), "NativeToolMcpFacade.java");
        String facadeArea = GuardSourceScanner.codeArea(facade);
        assertFalse(facadeArea.contains("McpJsonDefaults"),
                "门面不得自造 JSON 入口：McpJsonMapper 必须由装配方注入，否则绕过唯一入口装配链");
        hitLine(facade, "McpJsonMapper mapper");
        hitLine(facade, "mapper.writeValueAsString(");
        Map<String, Integer> counts = new HashMap<>();
        for (File dir : List.of(GuardSourceScanner.moduleSrcRoot(), configDir())) {
            for (File g : GuardSourceScanner.javaFilesUnder(dir)) {
                int n = GuardSourceScanner.codeHits(g,
                        Pattern.compile("McpJsonDefaults\\.getMapper\\(\\)")).size();
                if (n > 0) {
                    counts.put(g.getName(), n);
                }
            }
        }
        Map<String, Integer> frozen = new HashMap<>();
        frozen.put("McpClientSessionFactory.java", 1);
        frozen.put("McpLocalClient.java", 1);
        frozen.put("McpLocalServer.java", 1);
        frozen.put("McpToolTurnRouter.java", 1);
        frozen.put("McpServerProductionAssembly.java", 3);
        assertEquals(frozen, counts, "唯一入口 getMapper() 的落点与数量属冻结面（合计 7 处）");
    }

    @Test
    @DisplayName("f9 键位三层：yml 代际前缀正确且无旧代暗伤")
    void configKeyLayersArePinned() throws Exception {
        File yml = new File("src/main/resources/application.yml");
        if (!yml.isFile()) {
            yml = new File(new File(".."), "src/main/resources/application.yml");
        }
        assertTrue(yml.isFile(), "application.yml 定位失败: " + yml.getAbsolutePath());
        String text = Files.readString(yml.toPath());
        assertTrue(text.contains("name: d72_SpringAI"), "spring.application.name 非 d72 代际值");
        assertTrue(text.contains("${D72_MCP_TRANSPORT:stdio}"), "transport 外层占位符漂移");
        assertTrue(text.contains("native-tools:") && text.contains("expose-disabled:")
                && text.contains("allowlist:"), "native-tools 子层三键缺失（R2-① 依赖）");
        assertTrue(text.contains("D72_MCP_RESOURCE_MAX_CHARS"), "resource 预算占位符漂移");
        assertFalse(text.contains("D62_MCP"), "yml 残留旧代环境变量（跨代暗伤）");
    }
}