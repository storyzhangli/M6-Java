package com.zl.d69.workflow;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 源码尺支撑件（<b>非测试类</b>，不带 Test 后缀，surefire 不当用例）。
 *
 * <p>为什么不复用既有 {@code com.zl.d69.mcp.GuardSourceScanner}：该类是 {@code mcp} 包的
 * 包私有件，且根目录定位硬编码到 {@code .../com/zl/d69/mcp}。本代若为复用而把它改成 public
 * 或往 {@code mcp} 包加件，就会撞上 {@code McpV5FreezeGuardTest} 对 mcp 成员面（22 件）
 * 与件数的冻结断言——那属前代冻结契约，本代无授权改动。故在 workflow 包内做等价的局部尺，
 * 剥离口径与既有件同源：<b>行注释、块注释、字符串/字符字面量、text block 一律出尺</b>，
 * 避免把注释与文档里的字面当代码命中（本线教训：裸子串假阳与注释命中都曾给出过错数据）。</p>
 */
final class WorkflowSourceScan {

    private WorkflowSourceScan() {
    }

    /** 主源码 workflow 包目录（surefire basedir＝模块根；两级兜底防工作目录漂移）。 */
    static File mainRoot() {
        File direct = new File("src/main/java/com/zl/d69/workflow");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/main/java/com/zl/d69/workflow");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("主源码 workflow 目录定位失败，尺无效");
    }

    /** 当代主源码根（跨包核对用）。 */
    static File mainJavaRoot() {
        File direct = new File("src/main/java");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/main/java");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("主源码根定位失败，尺无效");
    }

    /** 模块根（resources 与 docs 定位用）。 */
    static File moduleRoot() {
        File direct = new File("src/main/resources");
        if (direct.isDirectory()) {
            return new File("").getAbsoluteFile();
        }
        File viaParent = new File(new File(".."), "src/main/resources");
        if (viaParent.isDirectory()) {
            return viaParent.getParentFile().getParentFile().getParentFile();
        }
        throw new IllegalStateException("模块根定位失败，尺无效");
    }

    /**
     * 仓库根（{@code M6-Java}）：自模块根向上找 {@code .gitattributes} 所在目录——
     * 本代文档与证据落在仓级 {@code docs\}，禁硬编码 {@code ..\..\..\} 级数
     * （级数随目录深度变化即静默失配，是前代踩过的假阴成因）。
     */
    static File repoRoot() {
        File cur = moduleRoot().getAbsoluteFile();
        for (int i = 0; i < 8 && cur != null; i++) {
            if (new File(cur, ".gitattributes").isFile() && new File(cur, "docs").isDirectory()) {
                return cur;
            }
            cur = cur.getParentFile();
        }
        throw new IllegalStateException("仓库根定位失败，尺无效");
    }

    /** 目录下全部 .java（递归）；结果为空即抛，防「扫了个空目录」伪装零命中。 */
    static List<File> javaFilesUnder(File dir, List<File> outSkipped) {
        if (!dir.isDirectory()) {
            throw new IllegalStateException("扫描目录不存在，尺无效: " + dir.getPath());
        }
        List<File> out = new ArrayList<>();
        collect(dir, out, outSkipped);
        if (out.isEmpty()) {
            throw new IllegalStateException("扫描结果为空，尺无效: " + dir.getPath());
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

    /** 测试源码 workflow 包目录（守卫本代测试件命名与数量用）。 */
    static File testRoot() {
        File direct = new File("src/test/java/com/zl/d69/workflow");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/test/java/com/zl/d69/workflow");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("测试源码 workflow 目录定位失败，尺无效");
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
        java.util.Collections.sort(names);
        return names;
    }

    /** 主源码 workflow 包内单文件的代码区逐行（剥注释与字面量）。 */
    static List<String> codeOnlyLinesOf(String fileName) throws IOException {
        File file = new File(mainRoot(), fileName);
        if (!file.isFile()) {
            throw new IllegalStateException("待扫文件不存在，尺无效: " + fileName);
        }
        return codeOnlyLines(Files.readString(file.toPath(), StandardCharsets.UTF_8));
    }

    /** 文件代码区全文（已剥注释与字面量，行以 \n 连接）。 */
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

    /** 取某方法体切片（自方法签名起，至配平闭合止），找不到返回 null。 */
    static String methodSlice(String codeArea, String signatureNeedle) {
        int start = codeArea.indexOf(signatureNeedle);
        if (start < 0) {
            return null;
        }
        int open = codeArea.indexOf('{', start);
        if (open < 0) {
            return null;
        }
        int depth = 0;
        for (int i = open; i < codeArea.length(); i++) {
            char c = codeArea.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return codeArea.substring(start, i + 1);
                }
            }
        }
        return null;
    }
}
