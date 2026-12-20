package com.zl.d66.mainchain;

import com.zl.d66.access.AccessPolicyService;
import com.zl.d66.access.AuthContext;
import com.zl.d66.access.AuthRole;
import com.zl.d66.document.retrieval.dto.SimilarityMatchView;
import com.zl.d66.mainchain.config.MainChainConfiguration;
import com.zl.d66.mainchain.controller.ChainAskController;
import com.zl.d66.rag.citation.CitationVerificationService;
import com.zl.d66.rag.config.RagProperties;
import com.zl.d66.rag.context.ContextAssemblyResult;
import com.zl.d66.rag.context.ContextAssemblyService;
import com.zl.d66.rag.context.EvidenceItem;
import com.zl.d66.rag.generation.GenerationResult;
import com.zl.d66.rag.generation.GenerationService;
import com.zl.d66.rag.model.RetrievalStatus;
import com.zl.d66.rag.retrieval.RagRetrievalQuery;
import com.zl.d66.rag.retrieval.RagRetrievalResult;
import com.zl.d66.rag.retrieval.RagRetrievalService;
import com.zl.d66.rag.validation.CitationValidationResult;
import com.zl.d66.rag.validation.ResponseValidationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * D66 主链装配接线测试（R2-④，裁决 ④＝备选：补 {@code @Configuration} 装配与启动接线证据）。
 *
 * <p><b>本件证明什么</b>：{@link MainChainConfiguration} 能在真实 Spring 容器里把
 * {@link DeterministicMainChain} 与 {@link ChainAskController} 装出来，并且容器里那颗端口
 * 一定出自 {@link ServiceBackedChainPorts#production} 工厂（{@code devModeAllowed} 恒假、
 * 两个权威核验件必接）。R1 的主链只在测试里手工 {@code new}，容器从未验证过接线可行性，
 * 属典型「单测全绿但起不来」风险面。</p>
 *
 * <p><b>为什么用 {@link AnnotationConfigApplicationContext} 而不是 {@code @SpringBootTest}</b>：
 * 实测本线既有 468 项用例<b>零</b> {@code @SpringBootTest}、<b>零</b> {@code MockMvc}
 * （见 {@code docs\temp_docs\D66\d66-dep-classpath.txt} 与守卫件统计）。整栈启动会连带
 * {@code application.yml} 的 MySQL／Redis 真实依赖（线规 §5 数据源口径），把「装配是否成立」
 * 混成「环境是否可用」。这里只注册装配件的显式入参：不建 {@code DataSource}、不做组件扫描、
 * 不起 Web 服务。因此本件 PASS 的结论边界是「Bean 定义与依赖闭合」，
 * <b>不等于</b>「整栈启动通过」——后者仍为 {@code NOT RUN}（需用户授权起栈与连库）。</p>
 *
 * <p><b>mock 的定位</b>：本件的替身是<b>装配替身</b>，只为让容器无外部依赖即可实例化，
 * 行为正确性由 {@code ServiceBackedChainPortsTest} 的真实服务接缝用例负责，两本账不互认。</p>
 *
 * @author zl
 * @date 2026-12-19
 */
@DisplayName("D66 主链装配接线（R2-④）")
class MainChainAssemblyTest {

    private AnnotationConfigApplicationContext context;

    @AfterEach
    void closeContext() {
        if (context != null) {
            context.close();
            context = null;
        }
    }

    /**
     * 注册一颗协作者单例。
     *
     * <p><b>为什么用 {@code registerSingleton} 而不是 {@code registerBean(name, type, supplier)}</b>
     * （独立探针 {@code docs\temp_docs\D66\D66AssemblyProbe3.java} 实测）：在同一 classpath 下，
     * supplier 形态注册的 Mockito 替身 {@code getBeanNamesForType(AccessPolicyService.class)} 返回
     * <b>空数组</b>、{@code ObjectProvider.getIfAvailable()} 返回 <b>null</b>，
     * 于是主链端口被判 {@code ACCESS_POLICY_ABSENT}——即「替身注册方式」会直接改变被测对象的判定结果。
     * {@code registerSingleton} 形态同查则返回 {@code [ap]} 且 provider 命中。
     * 结论入台账：本线以后写容器级测试一律用 {@code registerSingleton} 注入替身，
     * 并在断言消息里带上首阶段原因码，避免把「桩没接上」误读成「行为不对」。</p>
     */
    private <T> void register(AnnotationConfigApplicationContext ctx, String name, T bean) {
        ctx.getBeanFactory().registerSingleton(name, bean);
    }

    /** 七类件齐备的容器（生产形态接线）。 */
    private AnnotationConfigApplicationContext fullContext(AccessPolicyService access,
            RagRetrievalService retrieval, ContextAssemblyService assembly,
            GenerationService generation, CitationVerificationService citation,
            ResponseValidationService validation) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        register(ctx, "accessPolicy", access);
        register(ctx, "retrievalService", retrieval);
        register(ctx, "contextAssemblyService", assembly);
        register(ctx, "generationService", generation);
        register(ctx, "citationVerification", citation);
        register(ctx, "responseValidation", validation);
        register(ctx, "ragProperties", new RagProperties());
        ctx.register(MainChainConfiguration.class, ChainAskController.class);
        ctx.refresh();
        return ctx;
    }

    // ───────────────────────────── 正向接线 ─────────────────────────────

    @Test
    @DisplayName("A-01 件齐备时容器装出主链与端点 Bean，且端口真在调下游服务")
    void assemblesChainAndControllerBeans() {
        AccessPolicyService access = mock(AccessPolicyService.class);
        RagRetrievalService retrieval = mock(RagRetrievalService.class);
        ContextAssemblyService assembly = mock(ContextAssemblyService.class);
        GenerationService generation = mock(GenerationService.class);
        CitationVerificationService citation = mock(CitationVerificationService.class);
        ResponseValidationService validation = mock(ResponseValidationService.class);

        context = fullContext(access, retrieval, assembly, generation, citation, validation);

        DeterministicMainChain chain = context.getBean(DeterministicMainChain.class);
        assertNotNull(chain, "主链 Bean 未装出");
        // 端点持有的链必须是容器里那一颗（而非端点内部另建，否则观测面分裂）
        assertSame(chain, readField(context.getBean(ChainAskController.class), "mainChain"),
                "端点未持有容器内那颗主链单例");

        stubHappy(access, retrieval, assembly, generation, citation, validation);
        ChainRun run = chain.run(request());

        assertEquals(ChainVerdict.ANSWERED, run.verdict(),
                "装配链未答出，首阶段原因码=" + run.traces().get(0).reasonCode()
                        + " 轨迹=" + run.trace());
        assertEquals(4, run.portCallCount());
        assertEquals(4, run.traces().size());
        verify(retrieval).retrieve(any(RagRetrievalQuery.class), any());
        verify(generation).generate(anyString(), any(ContextAssemblyResult.class));
        verify(citation).verify(anyList());
        verify(validation).validate(anyString(), anyList());
    }

    @Test
    @DisplayName("A-02 主链与端点均为单例（禁每请求新建链，否则观测计数被静默清零）")
    void beansAreSingletons() {
        context = fullContext(mock(AccessPolicyService.class), mock(RagRetrievalService.class),
                mock(ContextAssemblyService.class), mock(GenerationService.class),
                mock(CitationVerificationService.class), mock(ResponseValidationService.class));

        assertSame(context.getBean(DeterministicMainChain.class),
                context.getBean(DeterministicMainChain.class));
        assertSame(context.getBean(ChainAskController.class), context.getBean(ChainAskController.class));
        // 链里的端口位也必须就是容器那颗端口 Bean（禁引擎私藏另一套端口）
        assertSame(context.getBean(ServiceBackedChainPorts.class),
                readField(context.getBean(DeterministicMainChain.class), "ports"));
    }

    // ───────────────────────────── 生产形态尺 ─────────────────────────────

    @Test
    @DisplayName("A-03 容器内端口的开发模式旁路恒假且核验已接线（生产不可达 dev 分支）")
    void assembledPortsAreProductionShaped() {
        context = fullContext(mock(AccessPolicyService.class), mock(RagRetrievalService.class),
                mock(ContextAssemblyService.class), mock(GenerationService.class),
                mock(CitationVerificationService.class), mock(ResponseValidationService.class));

        ServiceBackedChainPorts ports = context.getBean(ServiceBackedChainPorts.class);
        assertFalse(ports.devModeAllowed(), "容器形态下 devModeAllowed 必须为假");
        assertTrue(ports.validationWired(), "容器形态下核验件必须在位");
    }

    @Test
    @DisplayName("A-04 缺任一致命件即装配失败（禁半接线态静默上线）")
    void missingFatalServiceFailsAssembly() {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        register(ctx, "retrievalService", mock(RagRetrievalService.class));
        register(ctx, "contextAssemblyService", mock(ContextAssemblyService.class));
        register(ctx, "generationService", mock(GenerationService.class));
        register(ctx, "ragProperties", new RagProperties());
        // 故意缺 AccessPolicyService（可缺）、CitationVerificationService 与 ResponseValidationService（必接）
        ctx.register(MainChainConfiguration.class, ChainAskController.class);

        assertThrows(BeansException.class, ctx::refresh,
                "缺核验件仍装配成功＝把不可信产出放上线");
        ctx.close();
    }

    @Test
    @DisplayName("A-05 缺鉴权件不炸启动，但每次请求判主体不可信且下游零调用（fail-closed）")
    void missingAccessPolicyStartsButDenies() {
        RagRetrievalService retrieval = mock(RagRetrievalService.class);
        ContextAssemblyService assembly = mock(ContextAssemblyService.class);
        GenerationService generation = mock(GenerationService.class);

        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        register(ctx, "retrievalService", retrieval);
        register(ctx, "contextAssemblyService", assembly);
        register(ctx, "generationService", generation);
        register(ctx, "citationVerification", mock(CitationVerificationService.class));
        register(ctx, "responseValidation", mock(ResponseValidationService.class));
        register(ctx, "ragProperties", new RagProperties());
        ctx.register(MainChainConfiguration.class, ChainAskController.class);
        ctx.refresh();
        context = ctx;

        ChainRun run = ctx.getBean(DeterministicMainChain.class).run(request());

        // 实测形态：缺鉴权 Bean 落 CONFIG_MISSING／ACCESS_POLICY_ABSENT（比 PRINCIPAL_UNTRUSTED
        // 更早一档——「没装权限件」属配置缺陷，「装了但当前请求无身份」才属身份不可信）。
        assertEquals(ChainVerdict.CONFIG_MISSING, run.verdict(), "缺鉴权件必须按配置缺失 fail-closed");
        assertEquals("ACCESS_POLICY_ABSENT", run.traces().get(0).reasonCode());
        assertFalse(run.verdict().isAnswered());
        assertNull(run.answer());
        assertEquals(1, run.portCallCount(), "阶段 1 之后一律不得推进");
        assertEquals(StageOutcome.NOT_REACHED, run.outcomeOf(ChainStage.RAG_RETRIEVE));
        verify(retrieval, never()).retrieve(any(RagRetrievalQuery.class));
        verify(retrieval, never()).retrieve(any(RagRetrievalQuery.class), any());
        verify(generation, never()).generate(anyString(), any(ContextAssemblyResult.class));
    }

    @Test
    @DisplayName("A-06 时钟位经装配注入为 LongSupplier（链不自取墙钟，装配形态确定性契约不变）")
    void clockIsInjectedThroughAssembly() {
        context = fullContext(mock(AccessPolicyService.class), mock(RagRetrievalService.class),
                mock(ContextAssemblyService.class), mock(GenerationService.class),
                mock(CitationVerificationService.class), mock(ResponseValidationService.class));

        Object ticker = readField(context.getBean(DeterministicMainChain.class), "ticker");
        assertTrue(ticker instanceof LongSupplier, "时钟位未以注入形态交付: " + ticker);

        long first = ((LongSupplier) ticker).getAsLong();
        long second = ((LongSupplier) ticker).getAsLong();
        assertTrue(second >= first, "注入时钟非单调（本代时序断言的前提）");
        assertNotNull(readField(context.getBean(DeterministicMainChain.class), "ports"));
    }

    @Test
    @DisplayName("A-07 同容器两次运行互不污染（链单例只读，计数为观测位不参与判定）")
    void repeatedRunsDoNotLeakState() {
        AccessPolicyService access = mock(AccessPolicyService.class);
        RagRetrievalService retrieval = mock(RagRetrievalService.class);
        ContextAssemblyService assembly = mock(ContextAssemblyService.class);
        GenerationService generation = mock(GenerationService.class);
        CitationVerificationService citation = mock(CitationVerificationService.class);
        ResponseValidationService validation = mock(ResponseValidationService.class);

        context = fullContext(access, retrieval, assembly, generation, citation, validation);
        stubHappy(access, retrieval, assembly, generation, citation, validation);
        DeterministicMainChain chain = context.getBean(DeterministicMainChain.class);

        ChainRun first = chain.run(request());
        ChainRun second = chain.run(request());

        assertEquals(first.verdict(), second.verdict());
        assertEquals(first.answer(), second.answer());
        // A-07 判定对象是「两次运行互不污染」，而 trace 含每阶段耗时位，注入时钟必然推进——
        // 原写法提示语写「除耗时与序号位」却做全串相等，属测试自身的时序竞态（D67 b0 轮实测 1F）。
        // 修法与 D67 侧同源：剥离耗时位后全串相等，另补耗时非负断言，结论位/原因码/命中数仍逐字符比对。
        assertEquals(stripElapsed(first.trace()), stripElapsed(second.trace()),
                "逐阶段轨迹应同源（结论、原因码、命中数、阶段序一致，仅耗时位允许不同）");
        assertTrue(first.totalMillis() >= 0 && second.totalMillis() >= 0, "耗时位必须非负");
        assertEquals(2L, chain.answeredCount(), "运行计数随实例累加，禁被请求重置");
    }

    // ───────────────────────────── 桩与工具 ─────────────────────────────

    /** 耗时位归一：把 {@code (12ms} 之类替换为 {@code (0ms}，供「除耗时」型相等断言使用（D67 R2 回填）。 */
    private static String stripElapsed(String trace) {
        return trace.replaceAll("\\(\\d+ms", "(0ms");
    }

    private static ChainRequest request() {
        return new ChainRequest("chain-a", "session-a", "主轴温度报警怎么处理", "VM-850", "e-12", 5);
    }

    /** 恒等放行桩：核验件把入参原样作为有效集返回，证明「接线」而非「桩造绿」。 */
    private void stubHappy(AccessPolicyService access, RagRetrievalService retrieval,
            ContextAssemblyService assembly, GenerationService generation,
            CitationVerificationService citation, ResponseValidationService validation) {
        doReturn(new AuthContext("u-1", "t-1", "d-1", Set.of("DEV-1"), AuthRole.USER))
                .when(access).requireCurrent();
        doReturn(new RagRetrievalResult(RetrievalStatus.SUCCESS,
                List.of(SimilarityMatchView.from("chunk-1", "温度阈值 85 度", Map.of(), 0.1d, 0.9d)), null))
                .when(retrieval).retrieve(any(RagRetrievalQuery.class), any());
        doReturn(contextWith(1)).when(assembly).assemble(anyList());
        doAnswer(invocation -> new CitationVerificationService.CitationVerification(
                invocation.getArgument(0), List.of(), Map.of())).when(citation).verify(anyList());
        doReturn(GenerationResult.success("按手册 3.2 处理[S1]。", false, 42L))
                .when(generation).generate(anyString(), any(ContextAssemblyResult.class));
        doReturn(CitationValidationResult.pass()).when(validation).validate(anyString(), anyList());
    }

    private static ContextAssemblyResult contextWith(int evidenceCount) {
        ContextAssemblyResult result = new ContextAssemblyResult();
        java.util.List<EvidenceItem> items = new java.util.ArrayList<>();
        for (int i = 1; i <= evidenceCount; i++) {
            EvidenceItem item = new EvidenceItem();
            item.setSourceRef("S" + i);
            item.setChunkId("chunk-" + i);
            item.setContent("温度阈值 85 度");
            items.add(item);
        }
        result.setEvidence(items);
        return result;
    }

    private static Object readField(Object target, String name) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("反射读字段失败: " + name, e);
        }
    }
}
