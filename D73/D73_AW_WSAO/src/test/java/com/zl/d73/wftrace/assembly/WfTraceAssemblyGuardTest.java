package com.zl.d73.wftrace.assembly;

import com.zl.d73.statemachine.ExecutionRecord;
import com.zl.d73.wfentry.WorkflowEntrySupport;
import com.zl.d73.wftrace.TraceIds;
import com.zl.d73.wftrace.WfTraceBudget;
import com.zl.d73.wftrace.lifecycle.WorkflowRunIds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 观测层接线的结构尺（用例编号 AS-01～AS-12；AS-01～AS-08 为 R2 立尺，R3 改钉并新增四条）。
 *
 * <p><b>为什么要给「接线」本身立尺</b>：装配层最容易烂掉的方式不是报错，而是悄悄多出第二个构造点——
 * 半年后有人在别处 {@code new ServiceBackedWorkflowPorts(...)}，那条链就绕过了观测面，
 * 而所有测试照样绿。本件的职责是把「唯一入口」这件事变成会失败的断言，
 * 而不是靠注释和口头约定。</p>
 *
 * <p><b>R3 的三条改钉</b>：① AS-04 的期望位置从观测层移到业务入口层
 * （构造权交还业务侧，见决策 D-R3-3），尺仍钉「全仓唯一」；② AS-06 放行
 * {@code wfentry} 包——生产入口是观测生命周期的合法调用方，其余五个包仍禁止反向依赖；
 * ③ AS-08 的登记口径从 traceId 改为 WorkflowRunId（P0-03），用例同时验证「同一 TraceId
 * 多次 begin 得到不同实例」。</p>
 *
 * <p><b>R3 新增的四条</b>：AS-09 生产端口 Bean 名双向一致（按名注入的静默失败面）；
 * AS-10 生命周期构造点唯一；AS-11 入口层零库面符号（与 AS-05 同源尺面）；
 * AS-12 执行标识形状闸门（外部 TraceId 误传不得污染索引）。</p>
 *
 * <p><b>扫描一律先去注释</b>（{@link #code(String)}）：否则本件自己的 javadoc 会变成命中源，
 * 尺就成了自证。目录定位用 {@code Files.list}（非递归），因此 {@code wftrace} 包自身的
 * 件数尺（WF-01/WF-04/WF-07）不受本子包影响——这是刻意选择的落点，不是巧合。</p>
 */
@DisplayName("观测层接线结构尺")
class WfTraceAssemblyGuardTest {

    /** 接线主件名单（加件/删件必须显式改本尺，并说明为什么）。 */
    private static final List<String> ASSEMBLY_FILES = List.of(
            "WfTraceAssemblyConfiguration.java", "WfTraceAssemblyProperties.java",
            "WfTraceAssemblyStatus.java", "WfTraceAssemblySupport.java",
            "WfTraceRegistry.java", "WfTraceScopedPorts.java");

    /**
     * 接线层不该碰的东西：库面、SQL、执行记录层与状态机。
     * 一旦命中，说明「观测接线」被做成了「顺带改数据层」——那是越权变更。
     */
    private static final List<String> FORBIDDEN_SYMBOLS = List.of(
            "java.sql", "javax.sql", "org.apache.ibatis", "com.baomidou",
            "org.springframework.jdbc", "com.zl.d73.execution", "com.zl.d73.statemachine",
            "@Mapper", "CREATE TABLE", "ALTER TABLE", "JdbcTemplate", "DataSource");

    private static Path moduleRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("src/main/java"))) {
            dir = dir.getParent();
        }
        return dir;
    }

    private static Path assemblyDir() {
        return moduleRoot().resolve("src/main/java/com/zl/d73/wftrace/assembly");
    }

    private static String read(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 去注释后的代码区。 */
    private static String code(String src) {
        return src.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//[^\\n]*", " ");
    }

    private static List<Path> javaFiles(Path dir) {
        assertTrue(Files.isDirectory(dir), "目录不存在，尺已失效：" + dir);
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 递归取 main 侧全部 java 文件（跨包方向尺需要全树）。 */
    private static List<Path> allMainJava() {
        Path root = moduleRoot().resolve("src/main/java");
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int countIn(String text, String literal) {
        return (int) java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(literal))
                .matcher(text).results().count();
    }

    @Test
    @DisplayName("AS-01 接线主件名单钉死（恰 6 件，一件不多一件不少）")
    void inventory() {
        List<String> names = javaFiles(assemblyDir()).stream()
                .map(p -> p.getFileName().toString()).toList();
        assertEquals(ASSEMBLY_FILES, names, "接线件名单变化：新增须说明为何不能并进既有件");
    }

    @Test
    @DisplayName("AS-02 配置键前缀唯一声明位在支撑件，其余件零硬编码")
    void configKeySingleSource() {
        int total = 0;
        for (Path p : javaFiles(assemblyDir())) {
            int hits = countIn(read(p), "\"app.workflow-trace\"");
            if (p.getFileName().toString().equals("WfTraceAssemblySupport.java")) {
                assertEquals(1, hits, "前缀字面量应只在支撑件声明一次");
            } else {
                assertEquals(0, hits, "其它件不得硬编码前缀：" + p.getFileName());
            }
            total += hits;
        }
        assertEquals(1, total);
        // 键名拼装必须走常量，禁散落拼接串。
        assertTrue(countIn(read(assemblyDir().resolve("WfTraceAssemblySupport.java")),
                "CONFIG_PREFIX + \".") >= 5, "六个键应由前缀常量拼装");
    }

    @Test
    @DisplayName("AS-03 系统时钟唯一注入点在支撑件，装饰器与登记处一律不自己读表")
    void clockSingleSource() {
        for (Path p : allMainJavaUnder("wftrace")) {
            int hits = countIn(code(read(p)), "System.nanoTime");
            if (p.getFileName().toString().equals("WfTraceAssemblySupport.java")) {
                assertEquals(1, hits, "时钟点应唯一");
            } else {
                assertEquals(0, hits, "时钟不得散落：" + p.getFileName());
            }
        }
    }

    @Test
    @DisplayName("AS-04 生产端口构造点全仓唯一（R3 已迁至业务入口层，观测层不再自己造端口）")
    void productionPortsSingleConstructionSite() {
        String literal = "new ServiceBackedWorkflowPorts(";
        List<String> hitFiles = allMainJava().stream()
                .filter(p -> countIn(code(read(p)), literal) > 0)
                .map(p -> p.getFileName().toString()).toList();
        assertEquals(List.of("WorkflowEntrySupport.java"), hitFiles,
                "工作流生产端口出现新构造点：要么绕过观测面，要么把业务端口的命脉交回观测层");
        assertEquals(1, countIn(code(read(entryDir().resolve("WorkflowEntrySupport.java"))), literal));
        // 观测层保留端口构造能力＝关掉观测会连带让业务链路起不来（任务单 P0-01 第 7 条）。
        for (Path p : javaFiles(assemblyDir())) {
            assertEquals(0, countIn(code(read(p)), literal),
                    "观测装配层不得构造生产端口：" + p.getFileName());
        }
    }

    @Test
    @DisplayName("AS-05 接线层零库面符号（本代不建表、不发 SQL、不碰状态机）")
    void noDataLayerSymbols() {
        for (Path p : javaFiles(assemblyDir())) {
            String src = code(read(p));
            for (String forbidden : FORBIDDEN_SYMBOLS) {
                assertEquals(0, countIn(src, forbidden),
                        p.getFileName() + " 不得出现库面符号 " + forbidden);
            }
        }
    }

    @Test
    @DisplayName("AS-06 依赖方向单向：只有接线层与生产入口层引用观测层，五个既有包不得反向依赖")
    void dependencyDirection() {
        List<String> importers = allMainJava().stream()
                .filter(p -> {
                    String rel = p.toString().replace('\\', '/');
                    return countIn(read(p), "com.zl.d73.wftrace") > 0
                            && !rel.contains("wftrace/")
                            // wfentry 是 R3 的生产入口层，观测生命周期的合法调用方。
                            && !rel.contains("wfentry/");
                })
                .map(p -> p.getFileName().toString()).toList();
        assertEquals(List.of(), importers,
                "workflow/statemachine/approval/mainchain/mcp 一旦引用观测层，链路就长出了第二套判定");
    }

    @Test
    @DisplayName("AS-07 关联号宽度与执行记录同上限（同一条 id 能在两层之间原样传递）")
    void correlationWidthMatchesExecutionLayer() {
        assertEquals(64, TraceIds.MAX_LENGTH);
        assertEquals(TraceIds.MAX_LENGTH, ExecutionRecord.MAX_CORRELATION_LENGTH,
                "轨迹关联号若比执行记录列更宽，落库就会被截断成看不懂的残值");
        assertTrue(TraceIds.isValid("a".repeat(64)));
        assertFalse(TraceIds.isValid("a".repeat(65)), "超宽关联号必须判为非法");
    }

    @Test
    @DisplayName("AS-08 保活封顶为硬不变量：登记主键是执行标识，同一 TraceId 多实例互不覆盖")
    void capacityIsHardBound() {
        assertThrows(IllegalArgumentException.class, () -> new WfTraceRegistry(0, WfTraceBudget.defaults()));
        WfTraceRegistry registry = new WfTraceRegistry(2, WfTraceBudget.defaults());
        List<String> runIds = new java.util.ArrayList<>();
        String trace = TraceIds.newTraceId();
        // 把 TraceId 绑进 MDC，模拟同一轮请求内连开五次（HTTP 入口一次请求只开一次，这里压的是容量面）。
        try (TraceIds.Scope ignored = TraceIds.bind(trace)) {
            for (int i = 0; i < 5; i++) {
                // 入参故意用 TraceId 形状：R2 会以它为主键并复用采集器，R3 必须换发新执行标识。
                WfTraceRegistry.BeginResult begun = registry.begin(trace);
                assertTrue(WorkflowRunIds.isValid(begun.workflowRunId()),
                        "非法入参必须被替换成合法执行标识，否则索引里会混进两类标识");
                assertFalse(trace.equals(begun.workflowRunId()), "外部 TraceId 不得成为本地主键");
                assertEquals(trace, begun.traceId(), "采集器的关联号应取自当轮 MDC");
                runIds.add(begun.workflowRunId());
                registry.finish(begun.workflowRunId(), false, null);
            }
        }
        assertEquals(5, runIds.stream().distinct().count(), "同 TraceId 二次进入复用了采集器");
        assertTrue(registry.size() <= registry.capacity(),
                "在册实例越界：容量已不再是上限，而是建议值");
        assertEquals(5, registry.beginCount());
        assertEquals(5, registry.replacedRunIds(), "五个入参全是 TraceId 形状，必须逐个计数替换");
        assertEquals(5, registry.finished());
        // 每次 begin 后立刻 finish ⇒ 前一个已进入可淘汰集合，容量 2 时必有一次以上淘汰。
        assertTrue(registry.evicted() >= 1, "淘汰未发生说明淘汰顺序按错了队列");
        assertEquals("NONE", registry.lastExportFailure());
        // 按 TraceId 反查得到的是「这一轮请求下仍在册的执行」，被淘汰的不留悬挂引用。
        assertEquals(runIds.subList(3, 5), registry.runIdsOfTrace(trace), "TraceId 反查与在册集合不一致");
        assertEquals(List.of(), registry.runIdsOfTrace(TraceIds.newTraceId()), "未登记的 TraceId 反查应为空");
    }

    @Test
    @DisplayName("AS-09 生产端口 Bean 名单一来源：两侧常量同值且字面量只声明一次")
    void productionBeanNameSingleSource() {
        assertEquals("workflowProductionPorts", WfTraceAssemblySupport.PRODUCTION_PORTS_BEAN);
        assertEquals(WfTraceAssemblySupport.PRODUCTION_PORTS_BEAN,
                WorkflowEntrySupport.PRODUCTION_PORTS_BEAN,
                "两侧 Bean 名一旦不同，按名注入就拿不到端口：观测层会静默变成无轨迹");
        // 字面量在整个 main 树里只允许出现在两个常量声明位。
        String literal = "\"workflowProductionPorts\"";
        List<String> sites = new java.util.ArrayList<>();
        for (Path p : allMainJava()) {
            if (countIn(code(read(p)), literal) > 0) {
                sites.add(p.getFileName().toString());
            }
        }
        java.util.Collections.sort(sites);
        assertEquals(List.of("WfTraceAssemblySupport.java", "WorkflowEntrySupport.java"), sites,
                "Bean 名出现第三个硬编码位，常量约束已失效");
        // 注册点全仓唯一。
        List<String> beanSites = allMainJava().stream()
                .filter(p -> countIn(code(read(p)), "@Bean(name = WorkflowEntrySupport.PRODUCTION_PORTS_BEAN)") > 0)
                .map(p -> p.getFileName().toString()).toList();
        assertEquals(List.of("WorkflowEntryConfiguration.java"), beanSites, "同名端口 Bean 出现第二个注册点");
    }

    @Test
    @DisplayName("AS-10 生命周期与审计构造点唯一：入口装配层之外不得自己 new 一套观测生命周期")
    void lifecycleSingleConstructionSite() {
        assertSingleSite("new WfTraceLifecycle(", List.of("WorkflowEntryConfiguration.java"), 1);
        assertSingleSite("new DeviceIssueWorkflowRunner(", List.of("WorkflowEntryConfiguration.java"), 1);
        assertSingleSite("new WorkflowTraceQueryService(", List.of("WorkflowEntryConfiguration.java"), 1);
        assertSingleSite("new DeviceIssueWorkflow(", List.of("WorkflowEntryConfiguration.java"), 1);
        // 审计账允许类内一个缺省工厂（无容器场景），容器路径仍必须只从入口装配层构造一次。
        assertSingleSite("new SecurityAuditLedger(",
                List.of("SecurityAuditLedger.java", "WorkflowEntryConfiguration.java"), 2);
    }

    @Test
    @DisplayName("AS-11 生产入口层零库面符号（入口只做接线与观测，不建表、不发 SQL）")
    void entryLayerHasNoDataLayerSymbols() {
        for (Path p : javaFiles(entryDir())) {
            String src = code(read(p));
            for (String forbidden : FORBIDDEN_SYMBOLS) {
                assertEquals(0, countIn(src, forbidden),
                        p.getFileName() + " 不得出现库面符号 " + forbidden);
            }
        }
    }

    @Test
    @DisplayName("AS-12 执行标识形状闸门：前缀封闭、长度封顶，外部 TraceId 不可能被当成本地主键")
    void runIdShapeIsClosed() {
        assertEquals("WR-", WorkflowRunIds.PREFIX);
        assertEquals(64, WorkflowRunIds.MAX_LENGTH, "上限须与 TraceIds/ExecutionRecord 同宽，可原样落库");
        assertEquals(64, TraceIds.MAX_LENGTH);
        assertTrue(WorkflowRunIds.isValid(WorkflowRunIds.newRunId()));
        assertFalse(WorkflowRunIds.isValid(TraceIds.newTraceId()), "外部 TraceId 必须落在本闸门之外");
        assertFalse(WorkflowRunIds.isValid("wr-" + "a".repeat(32)), "前缀大小写不放宽");
        assertFalse(WorkflowRunIds.isValid("WR-" + "a".repeat(64)), "超上限必须判非法");
        assertEquals(WorkflowRunIds.PREFIX.length() + 32, WorkflowRunIds.newRunId().length());
    }

    /** 断言某字面量在 main 树内的命中文件名单与命中次数（去注释后统计）。 */
    private static void assertSingleSite(String literal, List<String> expectedFiles, int expectedHits) {
        List<String> hitFiles = new java.util.ArrayList<>();
        int total = 0;
        for (Path p : allMainJava()) {
            int hits = countIn(code(read(p)), literal);
            if (hits > 0) {
                hitFiles.add(p.getFileName().toString());
                total += hits;
            }
        }
        java.util.Collections.sort(hitFiles);
        assertEquals(expectedFiles, hitFiles, "构造点扩散：" + literal);
        assertEquals(expectedHits, total, "构造次数不符：" + literal);
    }

    private static Path entryDir() {
        return moduleRoot().resolve("src/main/java/com/zl/d73/wfentry");
    }

    private static List<Path> allMainJavaUnder(String pkg) {
        Path dir = moduleRoot().resolve("src/main/java/com/zl/d73/" + pkg);
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
