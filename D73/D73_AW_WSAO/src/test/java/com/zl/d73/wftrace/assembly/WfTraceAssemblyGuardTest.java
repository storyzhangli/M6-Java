package com.zl.d73.wftrace.assembly;

import com.zl.d73.statemachine.ExecutionRecord;
import com.zl.d73.wftrace.TraceIds;
import com.zl.d73.wftrace.WfTraceBudget;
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
 * 观测层接线的结构尺（用例编号 AS-01～AS-08）。
 *
 * <p><b>为什么要给「接线」本身立尺</b>：装配层最容易烂掉的方式不是报错，而是悄悄多出第二个构造点——
 * 半年后有人在别处 {@code new ServiceBackedWorkflowPorts(...)}，那条链就绕过了观测面，
 * 而所有测试照样绿。本件的职责是把「唯一入口」这件事变成会失败的断言，
 * 而不是靠注释和口头约定。</p>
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
    @DisplayName("AS-04 生产端口构造点全仓唯一，别处再 new 即绕过观测面")
    void productionPortsSingleConstructionSite() {
        String literal = "new ServiceBackedWorkflowPorts(";
        List<String> hitFiles = allMainJava().stream()
                .filter(p -> countIn(code(read(p)), literal) > 0)
                .map(p -> p.getFileName().toString()).toList();
        assertEquals(List.of("WfTraceAssemblySupport.java"), hitFiles,
                "工作流生产端口出现新构造点，观测面可能被绕过");
        assertEquals(1, countIn(code(read(assemblyDir().resolve("WfTraceAssemblySupport.java"))), literal));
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
    @DisplayName("AS-06 依赖方向单向：只有接线层引用观测层，五个既有包不得反向依赖")
    void dependencyDirection() {
        List<String> importers = allMainJava().stream()
                .filter(p -> {
                    boolean inAssembly = p.toString().replace('\\', '/').contains("wftrace/assembly/");
                    return countIn(read(p), "com.zl.d73.wftrace") > 0 && !inAssembly
                            && !p.toString().replace('\\', '/').contains("wftrace/");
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
    @DisplayName("AS-08 保活封顶为硬不变量：超容量后在册数不越界且丢失可计数")
    void capacityIsHardBound() {
        assertThrows(IllegalArgumentException.class, () -> new WfTraceRegistry(0, WfTraceBudget.defaults()));
        WfTraceRegistry registry = new WfTraceRegistry(2, WfTraceBudget.defaults());
        List<WfTraceRegistry.BeginResult> begun = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            // 不同实例名但同一线程无 MDC：TraceIds.currentOrNew 每次新发，等价于五个并发请求。
            begun.add(registry.begin("inst-" + i));
            registry.finish(begun.get(i).traceId(), false, null);
        }
        assertTrue(registry.size() <= registry.capacity(),
                "在册实例越界：容量已不再是上限，而是建议值");
        assertEquals(5, registry.beginCount());
        assertEquals(5, registry.finished());
        // 每次 begin 后立刻 finish ⇒ 前一个已进入可淘汰集合，容量 2 时必有一次以上淘汰。
        assertTrue(registry.evicted() >= 1, "淘汰未发生说明淘汰顺序按错了队列");
        assertEquals("NONE", registry.lastExportFailure());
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
