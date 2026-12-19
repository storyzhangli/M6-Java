package com.zl.d66.statemachine;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 状态机包的<b>源码尺</b>支撑件（非测试类，不带 Test 后缀，surefire 不当用例）。
 *
 * <p>不复用 {@code com.zl.d66.workflow.WorkflowSourceScan}：那是 workflow 测试包的<b>包私有</b>件，
 * 跨包不可见；为复用而把它改 public 会动到前代交付件（本代无该授权），
 * 往 workflow 包加件又会让前代的包成员面断言出现新命中。故在本包做等价的局部尺，
 * 剥离算法与前代同源（行注释／块注释／字符串／字符／text block 一律剥离，逐行对应原文行号）。</p>
 *
 * <p>尺的失效方式是<b>抛异常而不是返回空</b>：目录定位失败或结果为空即「尺无效」，
 * 绝不允许「扫了个空目录」伪装成零命中通过——那是本线记录过的假阴成因。</p>
 */
final class StateMachineSourceScan {

    private StateMachineSourceScan() {
    }

    /** 主源码 statemachine 包目录（surefire basedir＝模块根；两级兜底防工作目录漂移）。 */
    static File mainRoot() {
        File direct = new File("src/main/java/com/zl/d66/statemachine");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/main/java/com/zl/d66/statemachine");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("主源码 statemachine 目录定位失败，尺无效");
    }

    /** 测试源码 statemachine 包目录。 */
    static File testRoot() {
        File direct = new File("src/test/java/com/zl/d66/statemachine");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/test/java/com/zl/d66/statemachine");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("测试源码 statemachine 目录定位失败，尺无效");
    }

    /** 目录下 .java 文件名（不递归，排序稳定，供件数与命名守卫）。 */
    static List<String> fileNamesUnder(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            throw new IllegalStateException("扫描目录不可读，尺无效: " + dir.getPath());
        }
        List<String> names = new ArrayList<>();
        for (File f : kids) {
            if (f.isFile() && f.getName().endsWith(".java")) {
                names.add(f.getName());
            }
        }
        if (names.isEmpty()) {
            throw new IllegalStateException("扫描结果为空，尺无效: " + dir.getPath());
        }
        Collections.sort(names);
        return names;
    }

    /** 主源码包内全部 .java 文件（递归；不可解码件跳过并回报）。 */
    static List<File> mainJavaFiles(List<File> outSkipped) {
        List<File> out = new ArrayList<>();
        collect(mainRoot(), out, outSkipped);
        if (out.isEmpty()) {
            throw new IllegalStateException("扫描结果为空，尺无效");
        }
        return out;
    }

    private static void collect(File dir, List<File> sink, List<File> skipped) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        for (File f : kids) {
            if (f.isDirectory()) {
                collect(f, sink, skipped);
            } else if (f.getName().endsWith(".java")) {
                try {
                    Files.readString(f.toPath(), StandardCharsets.UTF_8);
                    sink.add(f);
                } catch (IOException decodeFailure) {
                    skipped.add(f);
                }
            }
        }
    }

    /** 单文件代码区全文（已剥注释与字面量）。 */
    static String codeArea(File file) throws IOException {
        return String.join("\n", codeOnlyLines(Files.readString(file.toPath(), StandardCharsets.UTF_8)));
    }

    /** 逐行剥注释与字面量，行号与原文一一对应。 */
    static List<String> codeOnlyLines(String src) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inBlock = false;
        boolean inStr = false;
        boolean inChar = false;
        boolean inTextBlock = false;
        boolean esc = false;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            char n = (i + 1 < src.length()) ? src.charAt(i + 1) : '\0';
            if (c == '\n') {
                out.add(cur.toString());
                cur.setLength(0);
                inStr = false;
                esc = false;
                continue;
            }
            if (inTextBlock) {
                if (c == '"' && n == '"' && i + 2 < src.length() && src.charAt(i + 2) == '"') {
                    inTextBlock = false;
                    i += 2;
                }
                continue;
            }
            if (inBlock) {
                if (c == '*' && n == '/') {
                    inBlock = false;
                    i++;
                }
                continue;
            }
            if (inStr || inChar) {
                if (esc) {
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (inStr && c == '"') {
                    inStr = false;
                } else if (inChar && c == '\'') {
                    inChar = false;
                }
                continue;
            }
            if (c == '/' && n == '/') {
                while (i < src.length() && src.charAt(i) != '\n') {
                    i++;
                }
                i--;
                continue;
            }
            if (c == '/' && n == '*') {
                inBlock = true;
                i++;
                continue;
            }
            if (c == '"' && n == '"' && i + 2 < src.length() && src.charAt(i + 2) == '"') {
                inTextBlock = true;
                i += 2;
                continue;
            }
            if (c == '"') {
                inStr = true;
                continue;
            }
            if (c == '\'') {
                inChar = true;
                continue;
            }
            cur.append(c);
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    /** 主源码包全文代码区（按文件名字典序拼接，附文件头标记便于定位命中处）。 */
    static String mainPackageCodeArea() throws IOException {
        List<File> skipped = new ArrayList<>();
        List<File> files = mainJavaFiles(skipped);
        files.sort((a, b) -> a.getName().compareTo(b.getName()));
        StringBuilder sb = new StringBuilder();
        for (File f : files) {
            sb.append("== ").append(f.getName()).append(" ==\n").append(codeArea(f)).append('\n');
        }
        return sb.toString();
    }

    /** 不可解码件数（守卫用例据此断言「零跳过」而非默认忽略）。 */
    static int skippedCount() {
        List<File> skipped = new ArrayList<>();
        mainJavaFiles(skipped);
        return skipped.size();
    }
}
