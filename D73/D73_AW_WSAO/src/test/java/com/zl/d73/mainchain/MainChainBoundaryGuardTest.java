package com.zl.d73.mainchain;

import com.zl.d73.mainchain.MainChainSourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 主链边界守卫（源码尺）：把「不在链上又写一套业务逻辑」从注释升级成可失败的门禁。
 *
 * <p>扫描口径统一走 {@link MainChainSourceScan}：先剥行注释、块注释、字符串与 text block，
 * 再在纯代码区上配平匹配。沿本线教训——裸子串扫描与含注释扫描都曾给出假阳与假阴，
 * 因此本件禁在任何断言里直接读文件原文。</p>
 */
class MainChainBoundaryGuardTest {

    /** 当代主链件数（13 件＝4 枚举/结论面 ＋ 3 数据类型 ＋ 3 契约面 ＋ 1 引擎 ＋ 2 端口实现）。 */
    private static final int MAINCHAIN_MAIN_FILES = 13;

    /** 前代冻结面（只读核对，本代零改动）。 */
    private static final int WORKFLOW_MAIN = 15;
    private static final int WORKFLOW_TEST = 7;
    private static final int STATEMACHINE_MAIN = 10;
    private static final int STATEMACHINE_TEST = 7;
    private static final int MCP_MAIN = 22;
    private static final int MCP_TEST = 24;

    @Test
    @DisplayName("G-01 主链主源码件数锁定且命名在册")
    void mainPackageIsLocked() {
        List<String> names = MainChainSourceScan.fileNamesUnder(MainChainSourceScan.mainRoot());
        assertEquals(MAINCHAIN_MAIN_FILES, names.size(), "主链主源码件: " + names);
        for (String expected : List.of("ChainIntent.java", "ChainPorts.java", "ChainRequest.java",
                "ChainRun.java", "ChainStage.java", "ChainVerdict.java",
                "DeterministicMainChain.java", "RuleIntentClassifier.java",
                "ServiceBackedChainPorts.java", "StageContract.java", "StageContracts.java",
                "StageOutcome.java", "StageTrace.java")) {
            assertTrue(names.contains(expected), "缺主链件: " + expected);
        }
        // R2-④⑤ 接线面子包（各自独立于内核包，件数同步锁死）
        assertEquals(List.of("MainChainConfiguration.java"), MainChainSourceScan
                .fileNamesUnder(MainChainSourceScan.wiringRoot("config")), "装配子包件数变化");
        assertEquals(List.of("ChainAskController.java"), MainChainSourceScan
                .fileNamesUnder(MainChainSourceScan.wiringRoot("controller")), "端点子包件数变化");
        assertEquals(List.of("ChainAskRequest.java", "ChainAskResponse.java"), MainChainSourceScan
                .fileNamesUnder(MainChainSourceScan.wiringRoot("dto")), "出入包子包件数变化");
    }

    @Test
    @DisplayName("G-02 测试件命名不使用 D&lt;NN&gt; 前缀（线规 §4.6）")
    void testNamesHaveNoGenerationPrefix() {
        for (String name : MainChainSourceScan.fileNamesUnder(MainChainSourceScan.testRoot())) {
            assertFalse(name.matches("^D\\d+.*"), "测试件名带代际前缀: " + name);
            assertFalse(name.contains("D65") || name.contains("D64"), "测试件名残留前代标识: " + name);
        }
    }

    @Test
    @DisplayName("G-03 主链包内不引用 MCP 与工具门面（链与门面分层，禁在此调 MCP）")
    void noMcpOrToolFacadeImports() throws Exception {
        for (String[] entry : MainChainSourceScan.codeAreaOfPackage()) {
            String code = entry[1];
            assertEquals(0, MainChainSourceScan.countMatches(code,
                    "import\\s+com\\.zl\\.d73\\.mcp\\b"), "主链件引用 MCP: " + entry[0]);
            assertEquals(0, MainChainSourceScan.countMatches(code,
                    "import\\s+com\\.zl\\.d73\\.tool\\.(mcp|native_)"),
                    "主链件引用工具门面: " + entry[0]);
        }
    }

    @Test
    @DisplayName("G-04 主链件不自取时钟与随机数（确定性来源为注入时钟）")
    void engineHasNoSelfClockOrRandom() throws Exception {
        String engine = MainChainSourceScan.codeAreaOf("DeterministicMainChain.java");
        assertEquals(0, MainChainSourceScan.countMatches(engine, "System\\s*\\.\\s*currentTimeMillis"));
        assertEquals(0, MainChainSourceScan.countMatches(engine, "System\\s*\\.\\s*nanoTime\\s*\\("));
        assertEquals(1, MainChainSourceScan.countMatches(engine, "System::nanoTime"),
                "自取时钟只允许出现在便捷装配工厂，且以注入形态交付");
        assertEquals(0, MainChainSourceScan.countMatches(engine, "java\\.util\\.Random"));
        assertEquals(0, MainChainSourceScan.countMatches(engine, "Math\\s*\\.\\s*random"));
        assertEquals(0, MainChainSourceScan.countMatches(engine, "ThreadLocal"));
        // 时钟以注入形态进入本类：构造参数位与字段位各一处，方法体内零自取
        assertEquals(2, MainChainSourceScan.countMatches(engine, "LongSupplier\\s+ticker"),
                "时钟注入位（构造参数＋字段）数量变化");
        assertEquals(1, MainChainSourceScan.countMatches(engine,
                "this\\.ticker\\s*=\\s*Objects\\.requireNonNull\\(ticker"));
    }

    @Test
    @DisplayName("G-05 端口实现零权限比较式、零检索谓词拼装、零状态流转")
    void servicePortsContainNoBusinessLogic() throws Exception {
        String code = MainChainSourceScan.codeAreaOf("ServiceBackedChainPorts.java");
        assertEquals(0, MainChainSourceScan.countMatches(code,
                "(tenantId|deptId|userId|role)\\s*\\(\\s*\\)\\s*\\.\\s*(equals|equalsIgnoreCase)"),
                "端口内出现权限比较式");
        assertEquals(0, MainChainSourceScan.countMatches(code, "Filter\\s*\\.\\s*(expression|and|or)"),
                "端口内拼装检索谓词");
        assertEquals(0, MainChainSourceScan.countMatches(code, "\\bPermissionScope\\b"),
                "端口内自造授权判定");
        assertEquals(0, MainChainSourceScan.countMatches(code, "setStatus|updateState|transition"),
                "端口内出现状态流转");
        assertEquals(0, MainChainSourceScan.countMatches(code, "INSERT|UPDATE\\s+|deleteById"),
                "端口内出现写操作");
        assertTrue(code.contains("accessPolicy.requireCurrent()"));
        assertTrue(code.contains("retrievalService.retrieve("));
        assertTrue(code.contains("generationService.generate("));
    }

    @Test
    @DisplayName("G-06 主链内核不挂装配注解，注解只允许出现在 R2-④⑤ 接线子包")
    void noSpringAnnotationsOnMainChain() throws Exception {
        List<String> forbidden = List.of("@Component", "@Service", "@Configuration",
                "@Bean", "@RestController", "@Controller");
        for (String[] entry : MainChainSourceScan.codeAreaOfPackage()) {
            for (String annotation : forbidden) {
                assertFalse(entry[1].contains(annotation),
                        "主链内核件挂了装配注解: " + entry[0] + " " + annotation);
            }
        }
        // 接线子包同样禁 @Component／@Service：装配只走显式 @Bean 工厂（G-17 单点可机检）。
        for (String[] entry : MainChainSourceScan.codeAreaOfWiringPackage("config", "controller", "dto")) {
            assertFalse(entry[1].contains("@Component"), "接线件用组件扫描: " + entry[0]);
            assertFalse(entry[1].contains("@Service"), "接线件用服务注解: " + entry[0]);
            assertFalse(entry[1].contains("@ConditionalOnProperty"),
                    "接线件按配置键开关装配（本代不开关，缺 Bean 即不接线）: " + entry[0]);
            assertFalse(entry[1].contains("@Autowired"), "接线件用字段注入: " + entry[0]);
        }
    }

    @Test
    @DisplayName("G-17 devModeAllowed 置真位只有一处调用点，且位于同包测试构造器")
    void devModeOverrideIsTestOnly() throws Exception {
        String ports = MainChainSourceScan.codeAreaOf("ServiceBackedChainPorts.java");
        // 全参构造器为包私有：包外的生产装配点物理上无法置真（编译期不可达）。
        assertEquals(1, MainChainSourceScan.countMatches(ports, "(?m)^\\s*ServiceBackedChainPorts\\("),
                "全参构造器出现多个声明位");
        assertEquals(0, MainChainSourceScan.countMatches(ports,
                "public\\s+ServiceBackedChainPorts\\s*\\([^)]*devModeAllowed"),
                "含 devModeAllowed 的构造器不得为 public");
        assertEquals(1, MainChainSourceScan.countMatches(ports, "this\\.devModeAllowed\\s*=\\s*devModeAllowed"),
                "置真只允许经唯一赋值位");
        // 生产工厂必须硬编码 false，且不得把该形参透传出去。
        String production = MainChainSourceScan.methodSlice(ports, "public static ServiceBackedChainPorts production");
        assertEquals(1, MainChainSourceScan.countMatches(production, "false\\s*\\)"),
                "生产工厂未把 devModeAllowed 硬编码为 false");
        assertEquals(0, MainChainSourceScan.countMatches(production, "devModeAllowed"),
                "生产工厂不得出现该形参名（只能以字面常量收尾）");
        assertEquals(1, MainChainSourceScan.countMatches(production,
                "Objects\\.requireNonNull\\(citationVerificationService"),
                "来源核验件必须为必传（缺即装配失败）");
        assertEquals(1, MainChainSourceScan.countMatches(production,
                "Objects\\.requireNonNull\\(responseValidationService"),
                "响应核验件必须为必传（缺即装配失败）");

        // 主链内核与接线面一律禁读环境/系统属性来置真。
        for (String[] entry : MainChainSourceScan.codeAreaOfPackage()) {
            assertEquals(0, MainChainSourceScan.countMatches(entry[1],
                    "System\\s*\\.\\s*getProperty|System\\s*\\.\\s*getenv"),
                    "主链内核读系统属性: " + entry[0]);
        }
        for (String[] entry : MainChainSourceScan.codeAreaOfWiringPackage("config", "controller", "dto")) {
            assertEquals(0, MainChainSourceScan.countMatches(entry[1], "devModeAllowed"),
                    "接线面不得触碰开发模式开关: " + entry[0]);
            assertEquals(0, MainChainSourceScan.countMatches(entry[1],
                    "System\\s*\\.\\s*getProperty|System\\s*\\.\\s*getenv"),
                    "接线面读系统属性: " + entry[0]);
            assertEquals(0, MainChainSourceScan.countMatches(entry[1], "new\\s+ServiceBackedChainPorts\\s*\\("),
                    "接线面绕过工厂直接构造端口: " + entry[0]);
        }
    }

    @Test
    @DisplayName("G-07 主链不读环境变量与配置文件（开关只能由 Java 装配置真）")
    void noEnvironmentOrConfigReads() throws Exception {
        for (String[] entry : MainChainSourceScan.codeAreaOfPackage()) {
            String code = entry[1];
            assertEquals(0, MainChainSourceScan.countMatches(code, "System\\s*\\.\\s*getenv"),
                    "主链件读环境变量: " + entry[0]);
            assertEquals(0, MainChainSourceScan.countMatches(code, "@Value\\s*\\(|@ConfigurationProperties"),
                    "主链件读配置占位: " + entry[0]);
            assertEquals(0, MainChainSourceScan.countMatches(code, "devModeAllowed\\s*=\\s*true"),
                    "开发模式开关出现硬编码置真: " + entry[0]);
        }
    }

    @Test
    @DisplayName("G-08 结论面零新增错误码（回读码名全部在册且不在本包重定义）")
    void noNewErrorCodesIntroduced() throws Exception {
        List<String> ragNames = new ArrayList<>();
        for (Object v : Class.forName("com.zl.d73.rag.model.RagErrorCode").getEnumConstants()) {
            ragNames.add(((Enum<?>) v).name());
        }
        List<String> resultNames = new ArrayList<>();
        for (Object v : Class.forName("com.zl.d73.common.ResultCode").getEnumConstants()) {
            resultNames.add(((Enum<?>) v).name());
        }
        assertTrue(ragNames.size() >= 20, "RagErrorCode 计数异常: " + ragNames.size());
        assertEquals(11, resultNames.size(), "ResultCode 计数异常: " + resultNames.size());

        for (ChainVerdict verdict : ChainVerdict.values()) {
            String rag = verdict.ragErrorCodeName();
            if (rag != null) {
                assertTrue(ragNames.contains(rag), "回读的 RagErrorCode 不在册: " + rag);
            }
            assertTrue(resultNames.contains(verdict.resultCodeName()),
                    "回读的 ResultCode 不在册: " + verdict.resultCodeName());
        }
        for (String[] entry : MainChainSourceScan.codeAreaOfPackage()) {
            assertEquals(0, MainChainSourceScan.countMatches(entry[1],
                    "\\benum\\s+(ResultCode|RagErrorCode)\\b"),
                    "主链包重定义错误码枚举: " + entry[0]);
        }
    }

    @Test
    @DisplayName("G-09 引擎无跨运行可变状态（仅四个计数位）")
    void engineStateIsCountersOnly() throws Exception {
        String code = MainChainSourceScan.codeAreaOf("DeterministicMainChain.java");
        List<String> fields = new ArrayList<>();
        for (String line : MainChainSourceScan.codeOnlyLines(code)) {
            if (line.matches(".*\\bprivate\\s+final\\s+\\w.*;.*")) {
                fields.add(line.trim());
            }
        }
        assertEquals(6, fields.size(), "引擎字段面变化: " + fields);
        assertEquals(4, MainChainSourceScan.countMatches(code, "AtomicLong\\s+\\w+\\s*=\\s*new AtomicLong"));
        assertEquals(0, MainChainSourceScan.countMatches(code, "static\\s+(?!final)[\\w<>,\\[\\]\\. ]+\\s+\\w+\\s*;"),
                "引擎出现非 final 静态字段");
        assertEquals(0, MainChainSourceScan.countMatches(code, "Map<|HashMap|ConcurrentHashMap"),
                "引擎出现跨请求登记表（并发串线入口）");
    }

    @Test
    @DisplayName("G-10 链入参与生成入参均无身份自证位（身份只能由端口产出）")
    void requestCarriesNoIdentity() throws Exception {
        String req = MainChainSourceScan.codeAreaOf("ChainRequest.java");
        assertEquals(0, MainChainSourceScan.countMatches(req,
                "\\b(userId|tenantId|deptId|role|token|principal|authContext)\\b"));
        String ports = MainChainSourceScan.codeAreaOf("ChainPorts.java");
        assertEquals(1, MainChainSourceScan.countMatches(ports,
                "record GenerateInput\\(String normalizedQuestion, ContextAssemblyResult context, AuthContext principal\\)"));
        assertEquals(0, MainChainSourceScan.countMatches(ports, "record ClassifyInput\\([^)]*AuthContext"));
        assertEquals(0, MainChainSourceScan.countMatches(ports, "record RetrieveInput\\([^)]*AuthContext"));
    }

    @Test
    @DisplayName("G-11 契约表规模与阶段数同源（时序图与文档同源生成）")
    void contractTableIsDerivedFromStages() {
        assertEquals(4, ChainStage.values().length);
        assertEquals(ChainStage.count(), StageContracts.all().size());
        assertEquals(ChainStage.count() - 1, StageContracts.edges().size());
        assertEquals(ChainVerdict.values().length, StageContracts.verdictRows().size());
        assertDoesNotThrow(StageContracts::selfCheck);
    }

    @Test
    @DisplayName("G-12 前代冻结件数未被本代改动（跨代零回归的字节面证据）")
    void previousGenerationsRemainUntouched() {
        File mainRoot = MainChainSourceScan.mainJavaRoot();
        assertEquals(WORKFLOW_MAIN, countJavaUnder(new File(mainRoot, "com/zl/d73/workflow")));
        assertEquals(STATEMACHINE_MAIN, countJavaUnder(new File(mainRoot, "com/zl/d73/statemachine")));
        assertEquals(MCP_MAIN, countJavaUnder(new File(mainRoot, "com/zl/d73/mcp")));

        File testRoot = MainChainSourceScan.testRoot().getParentFile().getParentFile()
                .getParentFile().getParentFile();
        assertEquals(WORKFLOW_TEST, countJavaUnder(new File(testRoot, "com/zl/d73/workflow")));
        assertEquals(STATEMACHINE_TEST, countJavaUnder(new File(testRoot, "com/zl/d73/statemachine")));
        assertEquals(MCP_TEST, countJavaUnder(new File(testRoot, "com/zl/d73/mcp")));
    }

    @Test
    @DisplayName("G-13 主链不使用无约束 Map 作为阶段间契约")
    void noUnboundedMapContracts() throws Exception {
        for (String[] entry : MainChainSourceScan.codeAreaOfPackage()) {
            assertEquals(0, MainChainSourceScan.countMatches(entry[1], "Map<String,\\s*Object>"),
                    "阶段间契约出现无约束 Map: " + entry[0]);
            assertEquals(0, MainChainSourceScan.countMatches(entry[1], "\\bHashMap<"),
                    "契约面出现可变散列表: " + entry[0]);
        }
    }

    @Test
    @DisplayName("G-14 观测面无自由文本位（仅封闭字面形状）")
    void observabilityHasNoFreeTextField() throws Exception {
        String trace = MainChainSourceScan.codeAreaOf("StageTrace.java");
        assertEquals(1, MainChainSourceScan.countMatches(trace, "ChainPorts\\.requireCodeShape"));
        assertFalse(trace.contains("append(String prompt"), "记录里出现 Prompt 位");

        String run = MainChainSourceScan.codeAreaOf("ChainRun.java");
        assertEquals(0, MainChainSourceScan.countMatches(run, "AuthContext|ContextAssemblyResult|prompt"),
                "运行快照持有敏感对象");
    }

    @Test
    @DisplayName("G-15 主链不声明写副作用与人工裁决阶段")
    void chainIsReadonlyWithoutApproval() throws Exception {
        for (StageContract contract : StageContracts.all()) {
            assertFalse(contract.repeatPolicy().hasWriteEffect(), "阶段声明写副作用: " + contract.stage());
            assertNull(contract.keySource(), "阶段声明键来源: " + contract.stage());
            assertEquals(1, contract.maxAttempts(), "阶段允许重试: " + contract.stage());
        }
        for (ChainStage stage : ChainStage.values()) {
            assertNotEquals("APPROVAL", stage.name());
            assertTrue(stage.isBoundaryCoherent());
        }
    }

    @Test
    @DisplayName("G-16 主链测试规模达标（覆盖顺序、失败态、信任边界、契约表、分类器、端口接缝、确定性）")
    void testSuiteHasRequiredBreadth() throws Exception {
        List<String> testFiles = new ArrayList<>();
        for (String name : MainChainSourceScan.fileNamesUnder(MainChainSourceScan.testRoot())) {
            if (name.endsWith("Test.java")) {
                testFiles.add(name);
            }
        }
        assertEquals(List.of("ChainAskControllerTest.java",
                        "DeterministicMainChainOrderingTest.java",
                        "MainChainAssemblyTest.java",
                        "MainChainBoundaryGuardTest.java",
                        "MainChainDeterminismTest.java",
                        "MainChainFailureSemanticsTest.java",
                        "MainChainTrustBoundaryTest.java",
                        "RuleIntentClassifierTest.java",
                        "ServiceBackedChainPortsTest.java",
                        "StageContractTableTest.java"),
                sortedCopy(testFiles), "主链测试件清单变化（R2-④⑤ 新增装配与端点两件）");

        int tests = 0;
        for (String name : testFiles) {
            File f = new File(MainChainSourceScan.testRoot(), name);
            String raw = java.nio.file.Files.readString(f.toPath(), java.nio.charset.StandardCharsets.UTF_8);
            tests += countLinesStartingWithTest(raw);
        }
        assertTrue(tests >= 160, "主链用例数不足，实测: " + tests);
    }

    @Test
    @DisplayName("G-19 装配面尺：只经 production 工厂构造端口，端点只调链不碰服务")
    void wiringUsesProductionFactoryOnly() throws Exception {
        String config = MainChainSourceScan.codeAreaOfWiring("config", "MainChainConfiguration.java");
        assertEquals(1, MainChainSourceScan.countMatches(config,
                "ServiceBackedChainPorts\\.production\\s*\\("), "装配面必须经唯一生产工厂");
        assertEquals(0, MainChainSourceScan.countMatches(config, "new\\s+ServiceBackedChainPorts\\s*\\("),
                "装配面不得直接构造端口（会绕开 devModeAllowed=false）");
        assertEquals(0, MainChainSourceScan.countMatches(config, "new\\s+DeterministicMainChain\\s*\\("),
                "装配面必须经 create 工厂（时钟注入位单一）");
        for (String required : List.of("CitationVerificationService", "ResponseValidationService",
                "AccessPolicyService", "RagRetrievalService", "ContextAssemblyService",
                "GenerationService", "RagProperties", "ObjectProvider")) {
            assertTrue(config.contains(required), "装配面缺必备入参类型: " + required);
        }

        String controller = MainChainSourceScan.codeAreaOfWiring("controller", "ChainAskController.java");
        assertTrue(controller.contains("mainChain.run("), "端点必须走主链");
        assertEquals(0, MainChainSourceScan.countMatches(controller, "Thread"),
                "端点自建线程即绕开唯一身份载体");
        for (String forbidden : List.of("RagRetrievalService", "AnswerGenerationService",
                "ContextAssemblyService", "PermissionScope", "Mcp")) {
            assertEquals(0, MainChainSourceScan.countMatches(controller, "\\b" + forbidden + "\\b"),
                    "端点绕过主链直接触碰" + forbidden);
        }

        // 接线子包同样受 G-03 分层约束：禁 import MCP 与工具门面。
        for (String[] entry : MainChainSourceScan.codeAreaOfWiringPackage("config", "controller", "dto")) {
            assertEquals(0, MainChainSourceScan.countMatches(entry[1], "import\\s+com\\.zl\\.d73\\.mcp\\b"),
                    "接线件引用 MCP: " + entry[0]);
            assertEquals(0, MainChainSourceScan.countMatches(entry[1],
                    "import\\s+com\\.zl\\.d73\\.tool\\.(mcp|native_)"), "接线件引用工具门面: " + entry[0]);
        }
    }

    @Test
    @DisplayName("G-20 端点入参零身份字段（身份唯一来源为服务端鉴权上下文）")
    void requestCarrierCarriesNoIdentity() throws Exception {
        String request = MainChainSourceScan.codeAreaOfWiring("dto", "ChainAskRequest.java");
        for (String forbidden : List.of("userId", "tenantId", "deptId", "role", "AuthContext",
                "principal", "departmentScope", "access")) {
            assertEquals(0, MainChainSourceScan.countMatches(request, "\\b" + forbidden + "\\b"),
                    "端点入参出现身份字样: " + forbidden);
        }
        // 出参同样不外泄可信身份对象，只带链产出的可见字段。
        String response = MainChainSourceScan.codeAreaOfWiring("dto", "ChainAskResponse.java");
        assertEquals(0, MainChainSourceScan.countMatches(response, "\\bAuthContext\\b"),
                "响应体不得外泄可信身份");
        assertTrue(response.contains("run.verdict().name()"), "响应结论名须同源枚举");
        assertTrue(response.contains("run.verdict().resultCodeName()"), "响应码须回读既有 ResultCode");
        assertTrue(response.contains("run.verdict().category().label()"), "响应归类须取枚举中文名同源");
    }

    private static List<String> sortedCopy(List<String> in) {
        List<String> out = new ArrayList<>(in);
        java.util.Collections.sort(out);
        return out;
    }

    private static int countLinesStartingWithTest(String raw) {
        int n = 0;
        for (String line : raw.split("\n")) {
            String t = line.strip();
            if (t.startsWith("@Test") || t.startsWith("@ParameterizedTest")) {
                n++;
            }
        }
        return n;
    }

    private static int countJavaUnder(File dir) {
        File[] kids = dir.listFiles();
        assertNotNull(kids, "目录不可读: " + dir.getPath());
        int n = 0;
        for (File f : kids) {
            if (f.isFile() && f.getName().endsWith(".java")) {
                n++;
            }
        }
        assertTrue(n > 0, "目录为空，尺无效: " + dir.getPath());
        return n;
    }
}
