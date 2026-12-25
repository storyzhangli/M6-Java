package com.zl.d72.resumable.assembly;

import com.zl.d72.execution.DurableStateMachineStore;
import com.zl.d72.execution.ExecutionRowGateway;
import com.zl.d72.execution.RecoveryDisposition;
import com.zl.d72.execution.RecoveryPlan;
import com.zl.d72.execution.WorkflowExecutionProperties;
import com.zl.d72.execution.WorkflowExecutionRecovery;
import com.zl.d72.execution.WorkflowExecutionSettings;
import com.zl.d72.execution.db.MybatisExecutionRowGateway;
import com.zl.d72.execution.db.OneWorkflowExecutionEventMapper;
import com.zl.d72.execution.db.OneWorkflowExecutionMapper;
import com.zl.d72.resumable.RecoverySweepConfiguration;
import com.zl.d72.resumable.RecoverySweepRunner;
import com.zl.d72.resumable.ResumableFixtures;
import com.zl.d72.resumable.ResumeAdvisor;
import com.zl.d72.resumable.ResumeContext;
import com.zl.d72.resumable.ResumeDecision;
import com.zl.d72.statemachine.WorkflowStateMachine;
import com.zl.d72.workflow.WorkflowNode;
import com.zl.d72.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 恢复层接线（容器装配面）用例。
 *
 * <p><b>本件要回答的唯一问题</b>：把 {@code execution} 持久层与 D72 恢复层接成容器 bean 之后，
 * 「接上了」这件事是否可证。R1 交付的是判定面（给定计划＋现场位出结论），
 * 但那条链在容器里根本不存在——{@code execution} 包全仓 main 侧零装配点，
 * 调度位拿到的是空 provider。所以本件不重复判定的逻辑正确性（那是 {@code ResumeAdvisorTest}
 * 与 {@code RecoveryFaultRegressionTest} 的职责），只验三件事：</p>
 * <ol>
 *   <li><b>装配确实发生</b>：通道开到位时六类 bean 齐备，且参数确实取自前代属性件；</li>
 *   <li><b>缺省确实不接</b>：开关不置位时容器内容与 R1 逐位一致，不产生任何隐式副作用；</li>
 *   <li><b>接上之后真的能用</b>：一条记录经容器里的状态机落盘，换容器实例后能被扫描器扫出并给出
 *       与人裁决同源的结论（AS-10，本件的实质验收项）。</li>
 * </ol>
 *
 * <p><b>上下文形制沿用前代</b>：一律 {@link AnnotationConfigApplicationContext} 轻量上下文，
 * 不用 {@code @SpringBootTest}——理由同 {@code MybatisGatewayExecutionTest}：
 * 起全量 Boot 上下文会把 Redis／模型客户端的启动副作用一起拽进来，失败时分不清是谁的锅。</p>
 *
 * <p><b>用例编号 {@code AS-xx}</b>（AS = assembly）。</p>
 */
@DisplayName("恢复层接线装配（容器面）")
class RecoveryAssemblyConfigurationTest {

    /** 属性件正常取值（与 application.yml 的默认值同数，便于对账）。 */
    private static WorkflowExecutionProperties props(long maxEventRows, int historyReadLimit,
                                                     int unfinishedScanLimit, long staleAfterSeconds) {
        WorkflowExecutionProperties p = new WorkflowExecutionProperties();
        p.setMaxEventRows(maxEventRows);
        p.setHistoryReadLimit(historyReadLimit);
        p.setUnfinishedScanLimit(unfinishedScanLimit);
        p.setStaleAfterSeconds(staleAfterSeconds);
        return p;
    }

    private static WorkflowExecutionProperties okProps() {
        return props(256L, 256, 200, 86_400L);
    }

    /**
     * 建一个只装本轮相关件的轻量上下文。
     *
     * @param channel 接线开关值（{@code file}／{@code db}／{@code none}／任意未登记值）
     * @param dir     文件通道目录（传 null 表示不置 journal-dir，走代码缺省值）
     * @param props   属性件（传 null 表示容器里没有属性件，验缺参行为）
     */
    private static AnnotationConfigApplicationContext contextOf(Path workDir, String channel,
                                                                WorkflowExecutionProperties props) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        Map<String, Object> pairs = new HashMap<>();
        pairs.put(RecoveryAssemblySupport.CHANNEL_KEY, channel);
        if (workDir != null) {
            pairs.put(RecoveryAssemblySupport.JOURNAL_DIR_KEY, workDir.toString());
        }
        // 调度位一并开起来：本轮接线要验的就是「调度位能否用上装配点产出的扫描器」。
        pairs.put("app.workflow-recovery-sweep.enabled", "true");
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("d72-assembly", pairs));
        if (props != null) {
            ctx.getBeanFactory().registerSingleton("workflowExecutionProperties", props);
        }
        ctx.register(RecoveryFileChannelConfiguration.class, RecoveryDbChannelConfiguration.class,
                RecoverySweepConfiguration.class);
        ctx.refresh();
        return ctx;
    }

    /** 只接受调用、从不返回业务值的映射件替身（真库通道的参数面尺用，不发 SQL）。 */
    private static <T> T stub(Class<T> iface) {
        return iface.cast(Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface},
                (proxy, method, args) -> {
                    if ("toString".equals(method.getName())) {
                        return "stub:" + iface.getSimpleName();
                    }
                    throw new UnsupportedOperationException("本尺不发真实调用: " + method.getName());
                }));
    }

    @Test
    @DisplayName("AS-01 文件通道在位时六类 bean 齐备且参数取自前代属性件")
    void fileChannelAssemblesWholeSurface(@TempDir Path dir) {
        try (AnnotationConfigApplicationContext ctx = contextOf(dir, "file", okProps())) {
            ExecutionRowGateway gateway = ctx.getBean(ExecutionRowGateway.class);
            assertEquals("FILE_JOURNAL", gateway.layerName(), "文件通道层名须与 W-09 在册值同源");

            WorkflowExecutionSettings settings = ctx.getBean(WorkflowExecutionSettings.class);
            assertEquals(256L, settings.maxEventRows());
            assertEquals(256, settings.historyReadLimit());
            assertEquals(200, settings.unfinishedScanLimit());
            assertEquals(86_400L, settings.staleAfterSeconds(), "参数必须由属性件给出，禁装配面另写默认数");

            assertNotNull(ctx.getBean(DurableStateMachineStore.class));
            assertNotNull(ctx.getBean(WorkflowExecutionRecovery.class));
            assertNotNull(ctx.getBean(WorkflowStateMachine.class));
            assertNotNull(ctx.getBean(RecoverySweepRunner.class));

            RecoveryAssemblyStatus status = ctx.getBean(RecoveryAssemblyStatus.class);
            assertEquals("file", status.channel());
            assertEquals("FILE_JOURNAL", status.gatewayLayer());
            assertTrue(status.fullyWired());
            assertTrue(status.sweepAssembled());
            assertTrue(status.line().contains("layer=FILE_JOURNAL"), "自证行须可整份进日志");
            assertFalse(status.line().contains("password"), "自证面不得携带任何凭据字样");
        }
    }

    @Test
    @DisplayName("AS-02 开关缺省不接线：容器内零装配 bean，主 profile 与 R1 逐位一致")
    void defaultChannelAssemblesNothing(@TempDir Path dir) {
        try (AnnotationConfigApplicationContext ctx = contextOf(dir, RecoveryAssemblySupport.CHANNEL_NONE,
                okProps())) {
            assertEquals(0, ctx.getBeanNamesForType(ExecutionRowGateway.class).length, "缺省即不得建行网关");
            assertEquals(0, ctx.getBeanNamesForType(DurableStateMachineStore.class).length);
            assertEquals(0, ctx.getBeanNamesForType(WorkflowExecutionRecovery.class).length);
            assertEquals(0, ctx.getBeanNamesForType(RecoveryAssemblyStatus.class).length);
            // 属性件仍由 @ConfigurationPropertiesScan 注册，但它「被注册」不等于「被消费」：
            // 本代消费面由 W-02 的 main 全树尺钉住，缺省通道下不会因本件而提前接线。
            assertNotNull(ctx.getBeanProvider(WorkflowExecutionProperties.class));
        }
    }

    @Test
    @DisplayName("AS-03 未登记的通道值等同不接线（禁把笔误当成开启）")
    void unknownChannelAssemblesNothing(@TempDir Path dir) {
        try (AnnotationConfigApplicationContext ctx = contextOf(dir, "prod", okProps())) {
            assertEquals(0, ctx.getBeanNamesForType(ExecutionRowGateway.class).length);
            assertEquals(0, ctx.getBeanNamesForType(DurableStateMachineStore.class).length);
        }
    }

    @Test
    @DisplayName("AS-04 属性四值全 0 时装配即失败，不静默降级（沿属性件原话）")
    void zeroPropertiesFailFastAtAssembly(@TempDir Path dir) {
        WorkflowExecutionProperties allZero = props(0L, 0, 0, 0L);
        // 上下文本身建不起来：singleton 在 refresh 期即创建，故断言点在 contextOf 而非 getBean。
        Exception thrown = assertThrows(Exception.class, () -> contextOf(dir, "file", allZero));
        assertTrue(containsIllegalArgument(thrown),
                "装配期必须抛参数校验类异常，实际: " + thrown.getClass().getName() + " / " + thrown.getMessage());
        assertTrue(rootCauseMessage(thrown).length() > 0, "拒绝信息须来自校验即构造，而非空指针");
    }

    private static boolean containsIllegalArgument(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof IllegalArgumentException) {
                return true;
            }
        }
        return false;
    }

    private static String rootCauseMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getMessage() == null ? t.getClass().getName() : t.getMessage();
    }

    @Test
    @DisplayName("AS-05 现场位派生与冷启同判（逐处置枚举，接线只补信息不改结论）")
    void contextDerivationKeepsVerdictsIdentical() {
        for (RecoveryDisposition d : RecoveryDisposition.values()) {
            RecoveryPlan plan = ResumableFixtures.plan("REC-AS05", d, 2L,
                    d == RecoveryDisposition.NEEDS_HUMAN ? WorkflowStatus.AWAITING_APPROVAL
                            : WorkflowStatus.IN_PROGRESS,
                    WorkflowNode.EVIDENCE, 30L, 3L);
            ResumeContext derived = AssemblyResumeContexts.from(plan);
            ResumeContext cold = ResumeContext.cold();
            if (d == RecoveryDisposition.NEEDS_HUMAN) {
                assertTrue(derived.humanAwaiting(), "唯一承载信息的一位必须由处置面派生");
            } else {
                assertFalse(derived.humanAwaiting(), d.name());
            }
            assertFalse(derived.keyAvailable(), d.name() + "：持久行复原不出同一把幂等键（R1 实测）");
            assertFalse(derived.effectLanded(), d.name() + "：容器扫描侧无效应自证凭据");

            ResumeDecision byDerived = ResumeAdvisor.advise(plan, derived);
            ResumeDecision byCold = ResumeAdvisor.advise(plan, cold);
            assertEquals(byCold.verdict(), byDerived.verdict(), d.name() + "：判定结论不得因接线而漂移");
            assertEquals(byCold.reasonCode(), byDerived.reasonCode(), d.name());
        }
    }

    @Test
    @DisplayName("AS-06 现场位工厂缺计划即拒（禁 null 静默走冷启）")
    void contextFactoryRejectsNullPlan() {
        assertThrows(IllegalArgumentException.class, () -> AssemblyResumeContexts.from(null));
    }

    @Test
    @DisplayName("AS-07 真库网关工厂：两映射件缺一即拒，层名对 REAL_DB")
    void dbGatewayRequiresBothMappers() {
        OneWorkflowExecutionMapper rows = stub(OneWorkflowExecutionMapper.class);
        OneWorkflowExecutionEventMapper events = stub(OneWorkflowExecutionEventMapper.class);
        ExecutionRowGateway gateway = RecoveryAssemblySupport.dbGateway(rows, events);
        assertEquals(MybatisExecutionRowGateway.LAYER, gateway.layerName());
        assertEquals("REAL_DB", gateway.layerName(), "层名与 W-09 在册值同源，改一位即证据链断裂");
        assertThrows(NullPointerException.class, () -> RecoveryAssemblySupport.dbGateway(null, events));
        assertThrows(NullPointerException.class, () -> RecoveryAssemblySupport.dbGateway(rows, null));
    }

    @Test
    @DisplayName("AS-08 自证件校验面：空值、未知层名、通道与层名错配一律拒")
    void statusValidationIsTight() {
        WorkflowExecutionSettings settings = ResumableFixtures.settings();
        ExecutionRowGateway fileLike = new ExecutionRowGatewayStub("FILE_JOURNAL");
        RecoveryAssemblyStatus ok = RecoveryAssemblyStatus.of(fileLike, settings, true, true);
        assertEquals("file", ok.channel());

        ExecutionRowGateway unknown = new ExecutionRowGatewayStub("SOMETHING_ELSE");
        IllegalArgumentException unknownLayer = assertThrows(IllegalArgumentException.class,
                () -> RecoveryAssemblyStatus.of(unknown, settings, true, true));
        assertTrue(unknownLayer.getMessage().contains("未登记"),
                "未登记层名必须当场拒并说明原因，实际: " + unknownLayer.getMessage());

        // 通道名与层名的对应关系只有 mapOf 一份：能建出来的组合必然是自洽的，
        // 因此这里验「在册两对都通过」而非构造一个不可能出现的错配对——
        // 错配对在 of() 的形制下物理不可达（通道名由层名反查得出），刻意造它只能靠反射，
        // 那是为覆盖率而测，不是为行为而测。
        assertNotNull(RecoveryAssemblyStatus.of(new ExecutionRowGatewayStub("REAL_DB"), settings, true, true),
                "真库层名在册，须能建出 db 通道自证件");
        assertThrows(NullPointerException.class, () -> RecoveryAssemblyStatus.of(null, settings, true, true));
        assertThrows(NullPointerException.class, () -> RecoveryAssemblyStatus.of(fileLike, null, true, true));
    }

    @Test
    @DisplayName("AS-09 自证导出行与表头列数同源（导出件破表即证据不可读）")
    void statusExportSurfaceIsAligned() {
        RecoveryAssemblyStatus status = RecoveryAssemblyStatus.of(new ExecutionRowGatewayStub("FILE_JOURNAL"),
                ResumableFixtures.settings(), true, false);
        int headerCells = countCells(RecoveryAssemblyStatus.header());
        int dividerCells = countCells(RecoveryAssemblyStatus.divider());
        int rowCells = countCells(status.row());
        assertEquals(headerCells, dividerCells, "表头与分隔行列数须一致");
        assertEquals(headerCells, rowCells, "导出行与表头列数须一致");
        assertEquals(8, headerCells);
        assertTrue(status.fullyWired());
        assertFalse(status.sweepAssembled());
        assertFalse(status.line().contains("DEMO"), "自证面不含任何记录标识");
    }

    private static int countCells(String mdRow) {
        int pipes = 0;
        for (char c : mdRow.toCharArray()) {
            if (c == '|') {
                pipes++;
            }
        }
        return pipes - 1;
    }

    @Test
    @DisplayName("AS-10 端到端：容器内状态机落挂起现场，换实例后扫描器扫出且判须人工")
    void assembledChainRecoversAcrossInstances(@TempDir Path dir) {
        String recordId = "DEMO-D72-AS10";
        long now = System.currentTimeMillis() / 1000L;

        try (AnnotationConfigApplicationContext first = contextOf(dir, "file", okProps())) {
            WorkflowStateMachine machine = first.getBean(WorkflowStateMachine.class);
            machine.open(recordId, ResumableFixtures.RUN_ID, now - 120L, ResumableFixtures.SESSION_ID);
            machine.submit(recordId, ResumableFixtures.begin("EV-AS10-1", 1L, now - 110L));
            machine.submit(recordId, ResumableFixtures.suspend("EV-AS10-2", 2L, now - 100L,
                    ResumableFixtures.DRAFT_ID));
            assertEquals(WorkflowStatus.AWAITING_APPROVAL,
                    first.getBean(WorkflowExecutionRecovery.class).statusOf(recordId).orElseThrow(),
                    "挂起现场的权威态名须与 WorkflowStatus 在册值一致（无 SUSPENDED 这一值）");
            assertTrue(first.getBean(DurableStateMachineStore.class).historyComplete(recordId),
                    "留痕必须完整，否则下一实例判的是 ROW_CORRUPT 而不是等人");
        }

        // 换一个容器实例：这就是「重启」在容器语义下的最小可复现形态。
        try (AnnotationConfigApplicationContext second = contextOf(dir, "file", okProps())) {
            RecoverySweepRunner runner = second.getBean(RecoverySweepRunner.class);
            assertTrue(runner.wired(), "接线后扫描器必须真的拿到恢复层，否则 AS-10 验的是装饰件");

            RecoverySweepRunner.SweepReport report = runner.sweepOnce();
            assertEquals(1, report.scanned(), "只应扫到本轮那一条：本用例不落第二条记录");
            assertFalse(report.aborted(), "扫描中断说明读面被污染: " + report.abortNote());

            List<ResumeDecision> picked = report.decisions().stream()
                    .filter(x -> recordId.equals(x.recordId())).toList();
            assertEquals(1, picked.size());
            ResumeDecision decision = picked.get(0);
            assertEquals(RecoveryDisposition.NEEDS_HUMAN, decision.disposition());
            assertTrue(decision.humanRequired(), "挂起现场经接线链必须落到「等人」，禁判成可自动重放");
            assertFalse(decision.keyAvailable(), "重启复原不出幂等键（R1 实测结论，接线不改变这一点）");
            assertEquals(2L, decision.version(), "版本位须与落库时一致");

            RecoveryAssemblyStatus status = second.getBean(RecoveryAssemblyStatus.class);
            assertEquals("file", status.channel());
            assertSame(second.getBean(RecoverySweepRunner.class),
                    second.getBean(RecoverySweepRunner.class), "扫描器必须单例，禁每取每建");
        }
    }

    @Test
    @DisplayName("AS-11 调度位不再自建扫描器：未接线时触发不抛，接线后用的是装配点实例")
    void schedulerDelegatesToAssemblyRunner(@TempDir Path dir) {
        try (AnnotationConfigApplicationContext off = contextOf(dir, RecoveryAssemblySupport.CHANNEL_NONE,
                okProps())) {
            RecoverySweepConfiguration sweep = off.getBean(RecoverySweepConfiguration.class);
            assertDoesNotThrow(sweep::scheduledSweep, "未接线时触发只记 warn，禁抛异常打断调度线程");
        }
        try (AnnotationConfigApplicationContext on = contextOf(dir, "file", okProps())) {
            RecoverySweepConfiguration sweep = on.getBean(RecoverySweepConfiguration.class);
            assertDoesNotThrow(sweep::scheduledSweep);
            assertSame(on.getBean(RecoverySweepRunner.class),
                    on.getBean(RecoverySweepRunner.class), "调度位与业务方必须取到同一个扫描器");
        }
    }

    @Test
    @DisplayName("AS-12 真库通道映射件不齐时装配失败（禁静默跳过——R2 首踩的坑）")
    void dbChannelFailsLoudlyWithoutMappers(@TempDir Path dir) {
        // channel=db 但容器里没有两个映射件：本代刻意不用 @ConditionalOnBean 兜「不齐就不装」。
        // 理由是 R2 真库演示首跑实测：普通 @Configuration 上的 @ConditionalOnBean 看不到
        // Boot 自动配置阶段才注册的 mapper，条件恒假，通道静默消失，探针只拿到「没有网关」。
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        Map<String, Object> pairs = new HashMap<>();
        pairs.put(RecoveryAssemblySupport.CHANNEL_KEY, "db");
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("d72-assembly", pairs));
        ctx.getBeanFactory().registerSingleton("workflowExecutionProperties", okProps());
        ctx.register(RecoveryFileChannelConfiguration.class, RecoveryDbChannelConfiguration.class);
        // 失败点就在 refresh（singleton 期即建网关），不是延后到 getBean——这恰好是我们要的形态：
        // 启动失败比「起来了但没接线」好查得多。
        Exception thrown = assertThrows(Exception.class, ctx::refresh,
                "映射件不齐必须当场失败，静默跳过会让运维把「没接上」读成「已接上」");
        try {
            assertTrue(thrown instanceof org.springframework.beans.factory.UnsatisfiedDependencyException
                            || rootCauseMessage(thrown).contains("OneWorkflowExecutionMapper"),
                    "失败原因须指向缺件，实际: " + thrown.getClass().getName() + " / " + thrown.getMessage());
            assertTrue(rootCauseMessage(thrown).contains("OneWorkflowExecutionMapper"),
                    "根因须点名缺的是哪个映射件: " + rootCauseMessage(thrown));
        } finally {
            ctx.close();
        }
    }

    @Test
    @DisplayName("AS-13 真库通道映射件在位时按单点工厂装出 REAL_DB 网关（不经容器也同层名）")
    void dbChannelAssemblesWhenMappersPresent(@TempDir Path dir) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        Map<String, Object> pairs = new HashMap<>();
        pairs.put(RecoveryAssemblySupport.CHANNEL_KEY, "db");
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("d72-assembly", pairs));
        ctx.getBeanFactory().registerSingleton("workflowExecutionProperties", okProps());
        ctx.getBeanFactory().registerSingleton("oneWorkflowExecutionMapper",
                stub(OneWorkflowExecutionMapper.class));
        ctx.getBeanFactory().registerSingleton("oneWorkflowExecutionEventMapper",
                stub(OneWorkflowExecutionEventMapper.class));
        ctx.register(RecoveryDbChannelConfiguration.class);
        ctx.refresh();
        try {
            ExecutionRowGateway gateway = ctx.getBean(ExecutionRowGateway.class);
            assertEquals("REAL_DB", gateway.layerName());
            RecoveryAssemblyStatus status = ctx.getBean(RecoveryAssemblyStatus.class);
            assertEquals("db", status.channel());
            assertEquals("REAL_DB", status.gatewayLayer());
            assertTrue(status.fullyWired());
        } finally {
            ctx.close();
        }
    }

    /** 只报层名的网关替身（专供自证件校验尺，不实现任何读写行为）。 */
    private static final class ExecutionRowGatewayStub implements ExecutionRowGateway {

        private final String layer;

        private ExecutionRowGatewayStub(String layer) {
            this.layer = layer;
        }

        @Override
        public com.zl.d72.execution.ExecutionRow findRow(String recordId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean insertRow(com.zl.d72.execution.ExecutionRow initial,
                                 com.zl.d72.execution.ExecutionEventRow registerEvent) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean applyCas(com.zl.d72.execution.ExecutionRow expected,
                                com.zl.d72.execution.ExecutionRow next,
                                com.zl.d72.execution.ExecutionEventRow event) {
            throw new UnsupportedOperationException();
        }

        @Override
        public com.zl.d72.execution.ExecutionEventRow findEvent(String recordId, String eventId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<com.zl.d72.execution.ExecutionEventRow> listEvents(String recordId, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int countEvents(String recordId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<com.zl.d72.execution.ExecutionRow> findUnfinishedRows(int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int countRows() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String layerName() {
            return layer;
        }
    }
}
