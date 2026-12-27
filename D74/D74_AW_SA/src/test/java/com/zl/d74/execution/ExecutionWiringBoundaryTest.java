package com.zl.d74.execution;

import com.zl.d74.execution.ExecutionSourceScan;
import com.zl.d74.execution.db.MybatisExecutionRowGateway;
import com.zl.d74.execution.journal.FileExecutionRowGateway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 接线边界与件面尺（本代 新增，R2 轮改尺：边界已从「不接线」移到「单点接线」）。
 *
 * <p><b>本件的来历</b>：R1 版把「零消费者」当作通过项——D70 有意只交付持久层与恢复层本身，
 * 不建 store 的 {@code @Bean}，主链仍用前代内存实现（任务书 Q3／Q5）。其 javadoc 当时写明：
 * 「一旦哪天有人接了线却没改本件，测试即红，逼着改动者显式承认边界已移动」。</p>
 *
 * <p><b>R2 轮即为那次「接了线」</b>：用户授权「把恢复层接进主链」。因此本件按上面那句话的规则
 * 同步改尺，而不是靠旧尺的扫描盲区过关。盲区是真实存在的——旧 {@code mainFilesMentioning()}
 * 只扫 {@code execution} 根＋{@code db}＋{@code journal} 三个目录，把装配落在别的包根本不会变红；
 * 利用该盲区等于把本件变成装饰。故 W-02／W-03 的扫描面本轮<b>扩到整棵主源码树</b>
 * （{@link ExecutionSourceScan#wholeMainFilesMentioning(String)}），
 * 并把期望值改成接线后的真实文件表。</p>
 *
 * <p><b>本轮仍然守住的三条前代边界</b>（由 W-05／W-13 钉住，是「接线」与「换引擎」的分界）：
 * ①不改 {@code ApprovalFlowLedger}，不把持久存储塞进 D69 已验收的审批链；
 * ②不改 {@code mainchain} 包（G-01 锁件数、G-15 禁主链声明写副作用与人工裁决阶段）；
 * ③持久存储的构造位全仓 main 侧唯一，通道配置内不得各建一份。</p>
 *
 * <p>用例编号 {@code W-xx}（W = wiring）。</p>
 */
class ExecutionWiringBoundaryTest {

    @Test
    @DisplayName("W-01 件面尺：持久层 main 侧 19 件（13＋5＋1）")
    void pieceCountIsLocked() {
        assertEquals(13, ExecutionSourceScan.mainFileNames().size(), "execution 包根件数");
        assertEquals(5, ExecutionSourceScan.fileNames(ExecutionSourceScan.dbRoot()).size(), "db 子包件数");
        assertEquals(1, ExecutionSourceScan.fileNames(ExecutionSourceScan.journalRoot()).size(), "journal 子包件数");
        assertEquals(19, ExecutionSourceScan.mainFileNames().size()
                + ExecutionSourceScan.fileNames(ExecutionSourceScan.dbRoot()).size()
                + ExecutionSourceScan.fileNames(ExecutionSourceScan.journalRoot()).size());
    }

    /** 接线单点所在包的相对路径（本轮唯一新增的 main 侧消费者面）。 */
    private static final String ASSEMBLY_DIR = "resumable/assembly";

    /** 属性件在 main 全树里的在册消费面（R2 接线后现算，缺一多一皆红）。 */
    private static final List<String> EXPECTED_PROPERTY_CONSUMERS = List.of(
            "execution/WorkflowExecutionProperties.java",
            ASSEMBLY_DIR + "/RecoveryAssemblySupport.java",
            ASSEMBLY_DIR + "/RecoveryDbChannelConfiguration.java",
            ASSEMBLY_DIR + "/RecoveryFileChannelConfiguration.java");

    /** 持久存储构造位的全仓 main 侧唯一落点（装配点之外的 {@code new} 一律视为旁路）。 */
    private static final List<String> EXPECTED_STORE_CONSTRUCTION_SITES =
            List.of(ASSEMBLY_DIR + "/RecoveryAssemblySupport.java");

    @Test
    @DisplayName("W-02 属性件消费面在册（R2 接线后由零消费者改为唯一装配面）")
    void propertiesConsumerSurfaceIsLocked() {
        List<String> referrers = ExecutionSourceScan.wholeMainFilesMentioning("WorkflowExecutionProperties");
        assertEquals(EXPECTED_PROPERTY_CONSUMERS, referrers,
                "属性件的 main 侧消费面已变化：接线件增删须同步改本尺（R2 前该表只含属性件自身）");
        String source = ExecutionSourceScan.codeBody(ExecutionSourceScan.read(ExecutionSourceScan.mainRoot(),
                "WorkflowExecutionProperties.java"));
        assertTrue(source.contains("@ConfigurationProperties(prefix = \"app.workflow-execution\")"));
        assertFalse(source.contains("@Component"), "主类已用 @ConfigurationPropertiesScan，禁重复注册");
        // 消费面必须真的取值，否则「已接线」只是引用了类型名而没建 bean（假接线）。
        assertTrue(ExecutionSourceScan.codeBody(
                        ExecutionSourceScan.read(new File(ExecutionSourceScan.wholeMainRoot(),
                                ASSEMBLY_DIR), "RecoveryAssemblySupport.java"))
                .contains("properties.toSettings()"), "接线面必须经属性件取值，禁另写一份默认数");
    }

    @Test
    @DisplayName("W-03 持久存储构造位全仓 main 侧唯一（R2 由零命中改为单点命中）")
    void storeHasSingleConstructionSite() {
        List<String> referrers = ExecutionSourceScan.wholeMainFilesMentioning("new DurableStateMachineStore(");
        assertEquals(EXPECTED_STORE_CONSTRUCTION_SITES, referrers,
                "持久存储的构造位必须唯一且在接线单点内（两条通道各自 new 会让参数面出现分叉）");
        for (String channel : List.of("RecoveryFileChannelConfiguration.java",
                "RecoveryDbChannelConfiguration.java")) {
            String code = ExecutionSourceScan.codeBody(
                    ExecutionSourceScan.read(new File(ExecutionSourceScan.wholeMainRoot(), ASSEMBLY_DIR), channel));
            assertFalse(code.contains("new DurableStateMachineStore("), "通道配置内不得自建存储: " + channel);
            assertTrue(code.contains("RecoveryAssemblySupport.store("), "通道配置须经单点工厂: " + channel);
        }
    }

    @Test
    @DisplayName("W-04 前代状态机包不认识本代（依赖方向只允许向下）")
    void previousGenerationStaysIgnorant() {
        File statemachine = new File(ExecutionSourceScan.mainRoot().getParentFile(), "statemachine");
        assertTrue(statemachine.isDirectory(), "前代包定位失败，尺无效");
        String all = ExecutionSourceScan.allCodeBodies(statemachine);
        assertFalse(all.contains("com.zl.d74.execution"), "前代不得反向依赖本代");
        assertFalse(all.contains("Durable"));
        assertFalse(all.contains("RowDigester"));
        assertFalse(all.contains("FileExecutionRowGateway"));
    }

    @Test
    @DisplayName("W-05 审批链主件未接持久存储（挂起现场仍随内存走）")
    void approvalLedgerUntouched() {
        File flow = new File(ExecutionSourceScan.mainRoot().getParentFile(), "approval/flow");
        assertTrue(flow.isDirectory(), "前代审批流包定位失败，尺无效");
        String ledger = ExecutionSourceScan.read(flow, "ApprovalFlowLedger.java");
        assertFalse(ledger.contains("DurableStateMachineStore"), "接入点应显式出现在下一代的任务书里");
        assertFalse(ledger.contains("ExecutionRow"));
        assertTrue(ledger.contains("WorkflowStateMachine"), "尺自校验：主件确在驱动状态机");
    }

    @Test
    @DisplayName("W-06 配置校验方向：四个上限任一非正即拒，读尺大于留尺亦拒")
    void settingsRejectsBadBounds() {
        assertThrows(IllegalArgumentException.class, () -> new WorkflowExecutionSettings(0L, 1, 1, 1L));
        assertThrows(IllegalArgumentException.class, () -> new WorkflowExecutionSettings(1L, 0, 1, 1L));
        assertThrows(IllegalArgumentException.class, () -> new WorkflowExecutionSettings(1L, 1, 0, 1L));
        assertThrows(IllegalArgumentException.class, () -> new WorkflowExecutionSettings(1L, 1, 1, 0L));
        assertThrows(IllegalArgumentException.class, () -> new WorkflowExecutionSettings(4L, 5, 1, 1L),
                "重建尺不得大于保留尺");
        WorkflowExecutionSettings ok = new WorkflowExecutionSettings(4L, 4, 1, 1L);
        assertEquals(4L, ok.maxEventRows());
        assertEquals(4, ok.historyReadLimit());
        assertFalse(ok.toString().contains("/"));
    }

    @Test
    @DisplayName("W-07 属性到配置的转换逐位一致，未赋值时按非法处理")
    void propertiesConvertsToSettings() {
        WorkflowExecutionProperties properties = new WorkflowExecutionProperties();
        assertThrows(IllegalArgumentException.class, properties::toSettings,
                "yml 未生效（四个值全为 0）时必须拒绝，禁静默降级成无限留痕");
        properties.setMaxEventRows(256L);
        properties.setHistoryReadLimit(256);
        properties.setUnfinishedScanLimit(200);
        properties.setStaleAfterSeconds(86400L);
        WorkflowExecutionSettings settings = properties.toSettings();
        assertEquals(256L, settings.maxEventRows());
        assertEquals(256, settings.historyReadLimit());
        assertEquals(200, settings.unfinishedScanLimit());
        assertEquals(86400L, settings.staleAfterSeconds());
        assertFalse(properties.toString().contains("token"), "属性面不含任何密钥位");
    }

    @Test
    @DisplayName("W-08 配置段四键齐备、缩进在 app: 之下且每键都走环境变量优先")
    void ymlSegmentIsWellFormed() {
        String yml = ExecutionSourceScan.readModuleFile("src/main/resources/application.yml");
        List<String> lines = ExecutionSourceScan.lines(yml);
        int appLine = -1;
        int sectionLine = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("app:")) {
                appLine = i;
            }
            if (lines.get(i).equals("  workflow-execution:")) {
                sectionLine = i;
            }
        }
        assertTrue(appLine >= 0, "缺 app: 父键");
        assertTrue(sectionLine > appLine, "workflow-execution 须挂在 app: 之下");
        List<String> keys = new ArrayList<>();
        for (int i = sectionLine + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith("    ")) {
                keys.add(line.split(":")[0].trim());
                assertTrue(line.contains("${") && line.contains(":"),
                        "每键须为 ${ENV:默认} 形式: " + line);
            } else if (!line.trim().isEmpty() && !line.trim().startsWith("#")) {
                break;
            }
        }
        assertEquals(List.of("max-event-rows", "history-read-limit", "unfinished-scan-limit",
                "stale-after-seconds"), keys);
        assertEquals(4, fieldsOfProperties().size(), "yml 键数须与属性字段数同源");
    }

    @Test
    @DisplayName("W-09 两套网关同端口不同层名，且都实现同一接口")
    void twoAdaptersSharePort() {
        assertNotEquals(MybatisExecutionRowGateway.LAYER, FileExecutionRowGateway.LAYER);
        assertEquals("REAL_DB", MybatisExecutionRowGateway.LAYER);
        assertEquals("FILE_JOURNAL", FileExecutionRowGateway.LAYER);
        assertTrue(ExecutionRowGateway.class.isAssignableFrom(MybatisExecutionRowGateway.class));
        assertTrue(ExecutionRowGateway.class.isAssignableFrom(FileExecutionRowGateway.class));
        assertTrue(com.zl.d74.statemachine.StateMachineStore.class
                .isAssignableFrom(DurableStateMachineStore.class));
    }

    @Test
    @DisplayName("W-10 存储层零业务内存态（一切状态读自网关，进程内不留 Map）")
    void durableStoreHoldsNoBusinessState() {
        String source = ExecutionSourceScan.codeBody(ExecutionSourceScan.read(ExecutionSourceScan.mainRoot(),
                "DurableStateMachineStore.java"));
        for (String banned : List.of("new HashMap", "new LinkedHashMap", "new ConcurrentHashMap",
                "new ArrayList<ExecutionRow>", "Collections.synchronizedMap")) {
            assertFalse(source.contains(banned), "持久存储出现内存态容器: " + banned);
        }
        assertTrue(source.contains("gateway.findRow"));
        assertTrue(source.contains("gateway.applyCas"));
    }

    @Test
    @DisplayName("W-11 测试件命名不用代际前缀（线规 §4.6）且全部落在 execution 包")
    void testNamingFollowsLineRule() {
        List<String> names = ExecutionSourceScan.testFileNames();
        assertTrue(names.size() >= 8, "本代测试件数现算为 " + names.size());
        for (String name : names) {
            assertFalse(name.startsWith("D74"), "新测试类禁带代际前缀: " + name);
            assertTrue(name.endsWith("Test.java") || name.endsWith(".java"), name);
        }
        assertTrue(names.contains("ExecutionFixtures.java"));
        assertTrue(names.contains("ExecutionSourceScan.java"));
    }

    @Test
    @DisplayName("W-12 忽略面未变：日志与临时件目录仍被忽略（过程件禁提交）")
    void ignoreSurfaceUnchanged() {
        File module = ExecutionSourceScan.mainRoot().getAbsoluteFile();
        File found = null;
        for (int i = 0; i < 14 && module != null; i++) {
            File candidate = new File(module, ".gitignore");
            if (candidate.isFile()) {
                found = candidate;
                break;
            }
            module = module.getParentFile();
        }
        assertNotNull(found, "自模块向上找不到 .gitignore，尺无效");
        try {
            String text = java.nio.file.Files.readString(found.toPath(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(text.contains("logs"), "日志目录应仍被忽略（口径沿用前代）");
            assertTrue(text.contains("temp_docs"), "临时件目录须仍被忽略，禁把过程件提交");
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("读取忽略件失败: " + found, ex);
        }
    }

    @Test
    @DisplayName("W-13 接线不外溢：前代审批链与主链包未被本轮触碰（接线不等于换引擎）")
    void wiringDoesNotLeakIntoPreviousChains() {
        // ① 审批链现场语义零改动（与 W-05 同对象，此处补判「也没接本轮新件」）。
        File flow = new File(ExecutionSourceScan.mainRoot().getParentFile(), "approval/flow");
        String ledger = ExecutionSourceScan.codeBody(ExecutionSourceScan.read(flow, "ApprovalFlowLedger.java"));
        for (String banned : List.of("DurableStateMachineStore", "resumable", "RecoveryAssemblySupport")) {
            assertFalse(ledger.contains(banned), "本轮接线不得伸进 D69 已验收的审批链: " + banned);
        }
        // ② 主链包零改动（G-01 锁件数，此处补判零引用）。
        File mainchain = new File(ExecutionSourceScan.mainRoot().getParentFile(), "mainchain");
        assertTrue(mainchain.isDirectory(), "主链包定位失败，尺无效");
        String mainchainCode = ExecutionSourceScan.allCodeBodies(mainchain);
        assertFalse(mainchainCode.contains("resumable"), "本轮接线不得伸进 D66 只读主链（G-15 语义边界）");
        assertFalse(mainchainCode.contains("DurableStateMachineStore"), "主链不得改用持久存储");
        // ③ 接线包不被外部引用：装配是终点，不是新的公共依赖面。
        List<String> outsiders = new ArrayList<>();
        for (String rel : ExecutionSourceScan.wholeMainFilesMentioning("com.zl.d74.resumable.assembly")) {
            if (!rel.startsWith(ASSEMBLY_DIR + "/")) {
                outsiders.add(rel);
            }
        }
        assertEquals(List.of(), outsiders, "接线包被外部引用，说明本轮把接线扩成了公共接口变更（未授权）");
    }

    @Test
    @DisplayName("W-14 调度位与接线位职责分离：扫描器只由接线点产出，现场位由处置面派生")
    void sweepSiteDelegatesRunnerToAssembly() {
        String sweep = ExecutionSourceScan.codeBody(ExecutionSourceScan.readModuleFile(
                "src/main/java/com/zl/d74/resumable/RecoverySweepConfiguration.java"));
        assertFalse(sweep.contains("@Bean"),
                "调度位再建扫描器会与接线点撞 bean 名（Boot 默认禁覆盖即启动失败），"
                        + "且 @ConditionalOnMissingBean 在普通配置里的判定顺序取决于扫描顺序");
        assertTrue(sweep.contains("ObjectProvider<RecoverySweepRunner>"),
                "调度位必须延迟取用扫描器，缺席时不阻断启动");
        assertTrue(sweep.contains("ConditionalOnProperty") && sweep.contains("havingValue = \"true\""),
                "调度开关缺省必须为关");
        // 现场位单点：接线侧的扫描器工厂必须指向本轮的派生件，禁退回恒冷启。
        String support = ExecutionSourceScan.codeBody(ExecutionSourceScan.read(
                new File(ExecutionSourceScan.wholeMainRoot(), ASSEMBLY_DIR), "RecoveryAssemblySupport.java"));
        assertTrue(support.contains("AssemblyResumeContexts::from"), "扫描器现场位工厂未接到派生点");
        String contexts = ExecutionSourceScan.codeBody(ExecutionSourceScan.read(
                new File(ExecutionSourceScan.wholeMainRoot(), ASSEMBLY_DIR), "AssemblyResumeContexts.java"));
        assertTrue(contexts.contains("new ResumeContext(false, false, humanAwaiting)"),
                "键位与效应位必须恒 false（持久行复原不出同一把幂等键，R1 实测结论）");
    }

    @Test
    @DisplayName("W-15 接线开关缺省为不装配，且新段键名与常量同源")
    void assemblySwitchIsOffByDefault() {
        String yml = ExecutionSourceScan.readModuleFile("src/main/resources/application.yml");
        List<String> lines = ExecutionSourceScan.lines(yml);
        int appLine = -1;
        int sectionLine = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("app:")) {
                appLine = i;
            }
            if (lines.get(i).equals("  workflow-recovery-assembly:")) {
                sectionLine = i;
            }
        }
        assertTrue(appLine >= 0 && sectionLine > appLine, "接线段缺失或未挂在 app: 之下");
        List<String> keys = new ArrayList<>();
        for (int i = sectionLine + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith("    ")) {
                keys.add(line.split(":")[0].trim());
                assertTrue(line.contains("${") && line.contains(":"), "每键须为 ${ENV:默认} 形式: " + line);
            } else if (!line.trim().isEmpty() && !line.trim().startsWith("#")) {
                break;
            }
        }
        assertEquals(List.of("channel", "journal-dir"), keys);
        assertTrue(yml.contains("WORKFLOW_RECOVERY_ASSEMBLY_CHANNEL:none"),
                "缺省值必须是 none——写 true 或写别的非 none 值等于主 profile 默认接线，改变 R1 行为");
        // 通道配置两侧都不得写 matchIfMissing（写了即翻转为默认开启）。
        // 注意：注解在本线形制下会折行写，故按「圆括号配平」取整段注解，禁按单行判——
        // R2 首跑正是被这一点假红（havingValue 落在第二行，单行判必然为假）。
        for (String channel : List.of("RecoveryFileChannelConfiguration.java",
                "RecoveryDbChannelConfiguration.java")) {
            String raw = ExecutionSourceScan.read(new File(ExecutionSourceScan.wholeMainRoot(), ASSEMBLY_DIR),
                    channel);
            for (String gate : annotationSlices(raw, "@ConditionalOnProperty(")) {
                assertTrue(gate.contains("havingValue"), "开关须给 havingValue: " + channel);
                assertFalse(gate.contains("matchIfMissing"), "开关带 matchIfMissing 即默认装配: " + channel);
                assertTrue(gate.contains("channel"), "开关须判 channel 键: " + channel);
            }
        }
    }

    /** 取以 {@code needle} 起头、圆括号配平的注解整段（支持折行书写）。 */
    private static List<String> annotationSlices(String text, String needle) {
        List<String> out = new ArrayList<>();
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            int depth = 0;
            for (int i = at + needle.length() - 1; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth == 0) {
                        out.add(text.substring(at, i + 1));
                        at = i + 1;
                        break;
                    }
                }
            }
            if (depth != 0) {
                throw new IllegalStateException("注解圆括号不配平，尺无效: " + needle);
            }
        }
        return out;
    }

    /** 属性件字段名（现算，供与 yml 键数对账）。 */
    private static List<String> fieldsOfProperties() {
        String source = ExecutionSourceScan.read(ExecutionSourceScan.mainRoot(),
                "WorkflowExecutionProperties.java");
        List<String> out = new ArrayList<>();
        for (String line : ExecutionSourceScan.lines(ExecutionSourceScan.codeBody(source))) {
            if (line.trim().startsWith("private ") && line.contains(";")) {
                out.add(line.trim());
            }
        }
        return out;
    }

    private static List<String> mainFilesMentioning(String needle) {
        List<String> out = new ArrayList<>();
        for (String name : ExecutionSourceScan.mainFileNames()) {
            if (ExecutionSourceScan.codeBody(ExecutionSourceScan.read(ExecutionSourceScan.mainRoot(), name))
                    .contains(needle)) {
                out.add(name);
            }
        }
        for (String name : ExecutionSourceScan.fileNames(ExecutionSourceScan.dbRoot())) {
            if (ExecutionSourceScan.codeBody(ExecutionSourceScan.read(ExecutionSourceScan.dbRoot(), name))
                    .contains(needle)) {
                out.add(name);
            }
        }
        for (String name : ExecutionSourceScan.fileNames(ExecutionSourceScan.journalRoot())) {
            if (ExecutionSourceScan.codeBody(ExecutionSourceScan.read(ExecutionSourceScan.journalRoot(), name))
                    .contains(needle)) {
                out.add(name);
            }
        }
        return out;
    }
}
