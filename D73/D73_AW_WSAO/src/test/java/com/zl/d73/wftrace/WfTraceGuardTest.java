package com.zl.d73.wftrace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 观测层边界守卫（WF 组）。
 *
 * <p>行为用例只能证明「现在跑对了」，守卫生的是<b>结构</b>：一旦有人把原文字段加回记录行、
 * 把时钟改成直接读系统时间、或把观测件塞进主链包，行为用例可能依旧是绿的，而边界已经破了。</p>
 */
@DisplayName("观测层边界守卫（WF）")
class WfTraceGuardTest {

    private static final Set<String> MAIN_FILES = Set.of("DataAccessKind.java", "FlowTraceRecord.java",
            "FlowTraceRecorder.java", "StepVerdict.java", "TracedStep.java", "TraceIds.java",
            "TracingWorkflowPorts.java", "WfTraceBudget.java");

    private static Path moduleRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("src/main/java"))) {
            dir = dir.getParent();
        }
        return dir;
    }

    private static Path pkg(Path root, String... seg) {
        StringBuilder sb = new StringBuilder("src/main/java/com/zl/d73");
        for (String s : seg) {
            sb.append('/').append(s);
        }
        return root.resolve(sb.toString());
    }

    private static String read(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 去注释后的代码区（守卫扫的是实现，不是文档措辞）。 */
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

    @Test
    @DisplayName("WF-01 观测层主件清单钉死（加件必须显式改本尺）")
    void mainInventory() {
        List<Path> files = javaFiles(pkg(moduleRoot(), "wftrace"));
        assertEquals(MAIN_FILES.size(), files.size(),
                "实到 " + files.size() + " 件：" + files.stream().map(p -> p.getFileName().toString()).toList());
        for (Path p : files) {
            assertTrue(MAIN_FILES.contains(p.getFileName().toString()), "未在册件：" + p.getFileName());
        }
    }

    @Test
    @DisplayName("WF-02 观测面不存在可放原文的字段位")
    void noFreeTextField() {
        String[] forbidden = {"String detail", "String message", "String note", "String text",
                "String prompt", "Map<String, Object>", "List<String> refs"};
        for (Path p : javaFiles(pkg(moduleRoot(), "wftrace"))) {
            String body = code(read(p));
            for (String f : forbidden) {
                assertFalse(body.contains(f), p.getFileName() + " 出现自由文本/无约束位：" + f);
            }
        }
        String record = code(read(pkg(moduleRoot(), "wftrace").resolve("FlowTraceRecord.java")));
        assertTrue(record.contains("CODE_SHAPE.matcher"), "记录行必须逐位过封闭形状闸门");
        assertTrue(record.contains("PrincipalStatus"), "principal 位必须校验为身份结论枚举取值");
    }

    @Test
    @DisplayName("WF-03 本轮只记录不接线：主链与审批包对观测层零引用")
    void notWiredIntoMainChain() {
        Path root = moduleRoot();
        for (String pkgName : new String[]{"workflow", "mainchain", "approval"}) {
            Path dir = pkg(root, pkgName);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> s = Files.walk(dir)) {
                List<Path> hits = s.filter(p -> p.toString().endsWith(".java"))
                        .filter(p -> code(read(p)).contains("wftrace")).toList();
                assertTrue(hits.isEmpty(), pkgName + " 包已引用观测层，接线未获授权："
                        + hits.stream().map(p -> p.getFileName().toString()).toList());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        // 反向：观测层也不得依赖 mcp / tool 包，否则「记录」会变成一条新的业务调用路径。
        for (Path p : javaFiles(pkg(root, "wftrace"))) {
            String body = read(p);
            assertFalse(body.contains("import com.zl.d73.mcp"), p.getFileName() + " 反向依赖 mcp");
            assertFalse(body.contains("import com.zl.d73.tool"), p.getFileName() + " 反向依赖 tool");
        }
    }

    @Test
    @DisplayName("WF-04 时钟只能注入，观测层不得自行读系统时间")
    void clockIsInjected() {
        String[] forbidden = {"System.nanoTime", "System.currentTimeMillis", "Instant.now", "new Date("};
        int scanned = 0;
        for (Path p : javaFiles(pkg(moduleRoot(), "wftrace"))) {
            String body = code(read(p));
            for (String f : forbidden) {
                assertFalse(body.contains(f), p.getFileName() + " 直接读系统时间：" + f);
            }
            scanned++;
        }
        assertEquals(MAIN_FILES.size(), scanned, "扫描件数与清单不符，尺已空转");
        String ports = read(pkg(moduleRoot(), "wftrace").resolve("TracingWorkflowPorts.java"));
        assertTrue(ports.contains("LongSupplier microClock"), "耗时来源必须是注入的时钟");
    }

    @Test
    @DisplayName("WF-05 轮数阈值取节点契约，禁在观测层另立一套")
    void roundsComeFromContracts() {
        String body = code(read(pkg(moduleRoot(), "wftrace").resolve("TracedStep.java")));
        assertTrue(body.contains("NodeContracts.of("), "阈值必须现取节点契约");
        assertFalse(Pattern.compile("maxRounds\\(\\)\\s*\\{[^}]*return\\s+\\d").matcher(body).find(),
                "禁把轮数写死成字面量");
    }

    @Test
    @DisplayName("WF-06 采集入口不抛异常（观测件不得成为业务故障源）")
    void recordPathDoesNotThrow() {
        String src = read(pkg(moduleRoot(), "wftrace").resolve("FlowTraceRecorder.java"));
        int at = src.indexOf("public synchronized FlowTraceRecord record(");
        assertTrue(at > 0, "采集入口签名变动，尺需同步");
        String body = slice(src, at);
        assertFalse(code(body).contains("throw"), "record 主路径禁抛，越预算只能丢行");
        assertTrue(body.contains("droppedByBudget++"), "丢行必须计数，否则静默失血无人知晓");
        assertTrue(body.contains("droppedAfterSeal++"), "封存后追加同样要计数");
    }

    @Test
    @DisplayName("WF-07 测试面件数与用例规模在册，且类名不带代际前缀")
    void testInventory() {
        Path dir = moduleRoot().resolve("src/test/java/com/zl/d73/wftrace");
        List<Path> files = javaFiles(dir);
        assertEquals(7, files.size(), "实到 " + files.size() + " 件："
                + files.stream().map(p -> p.getFileName().toString()).toList());
        int tests = 0;
        for (Path p : files) {
            String name = p.getFileName().toString();
            assertFalse(name.matches("D\\d{2}.*"), "类名不得带代际前缀：" + name);
            String body = read(p);
            Matcher m = Pattern.compile("@Test\\b").matcher(body);
            while (m.find()) {
                tests++;
            }
            if (!name.equals("WfTraceFixtures.java")) {
                assertTrue(body.contains("@DisplayName"), name + " 缺少分组命名");
            }
        }
        assertTrue(tests >= 38, "用例规模不足：现测 " + tests + " 项");
    }

    @Test
    @DisplayName("WF-08 守卫自身有效性：包不存在时必须炸，不得空转通过")
    void guardFailsLoudlyOnMissingPackage() {
        Path missing = pkg(moduleRoot(), "wftrace_typo");
        assertFalse(Files.isDirectory(missing));
        assertThrows(AssertionError.class, () -> javaFiles(missing));
    }

    /** 从起点按大括号配平切出方法体。 */
    private static String slice(String src, int from) {
        int open = src.indexOf('{', from);
        int depth = 0;
        for (int i = open; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return src.substring(open, i + 1);
                }
            }
        }
        return src.substring(open);
    }
}
