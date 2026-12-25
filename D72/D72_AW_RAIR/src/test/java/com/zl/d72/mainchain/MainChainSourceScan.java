package com.zl.d72.mainchain;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 主链源码尺支撑件（<b>非测试类</b>，不带 Test 后缀，surefire 不当用例）。
 *
 * <p>为什么不复用既有 {@code com.zl.d72.workflow.WorkflowSourceScan}：该类是 {@code workflow}
 * 测试包的包私有件，根目录定位硬编码到 {@code .../com/zl/d72/workflow}。本代若为复用而把它改成
 * public 或往该包加件，会撞上 {@code WorkflowBoundaryGuardTest} 对 workflow 测试面（7 件）
 * 的冻结断言——那属前代冻结契约，本代无授权改动。故在 mainchain 测试包内做等价的局部尺，
 * 剥离口径与既有件同源：<b>行注释、块注释、字符串/字符字面量、text block 一律出尺</b>，
 * 避免把注释与文档里的字面当代码命中（本线教训：裸子串假阳与注释命中都曾给出过错数据）。</p>
 */
final class MainChainSourceScan {

    private MainChainSourceScan() {
    }

    /** 主源码 mainchain 包目录（surefire basedir＝模块根；两级兜底防工作目录漂移）。 */
    static File mainRoot() {
        File direct = new File("src/main/java/com/zl/d72/mainchain");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/main/java/com/zl/d72/mainchain");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("主源码 mainchain 目录定位失败，尺无效");
    }

    /** 测试源码 mainchain 包目录。 */
    static File testRoot() {
        File direct = new File("src/test/java/com/zl/d72/mainchain");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/test/java/com/zl/d72/mainchain");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("测试源码 mainchain 目录定位失败，尺无效");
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

    /** 主源码 mainchain 包内单文件的代码区逐行（剥注释与字面量）。 */
    static List<String> codeOnlyLinesOf(String fileName) throws IOException {
        File file = new File(mainRoot(), fileName);
        if (!file.isFile()) {
            throw new IllegalStateException("待扫文件不存在，尺无效: " + fileName);
        }
        return codeOnlyLines(Files.readString(file.toPath(), StandardCharsets.UTF_8));
    }

    /** 主源码 mainchain 包内单文件的代码区全文。 */
    static String codeAreaOf(String fileName) throws IOException {
        return String.join("\n", codeOnlyLinesOf(fileName));
    }

    /** 接线子包目录（R2-④⑤ 落点：装配 / 端点 / 出入参，主链内核之外）。 */
    static File wiringRoot(String subPackage) {
        File dir = new File(mainRoot(), subPackage);
        if (!dir.isDirectory()) {
            throw new IllegalStateException("接线子包不存在，尺无效: " + dir.getPath());
        }
        return dir;
    }

    /** 接线子包内单文件的代码区全文（{@code subPackage}＋文件名定位）。 */
    static String codeAreaOfWiring(String subPackage, String fileName) throws IOException {
        File file = new File(wiringRoot(subPackage), fileName);
        if (!file.isFile()) {
            throw new IllegalStateException("待扫接线文件不存在，尺无效: " + fileName);
        }
        return String.join("\n", codeOnlyLines(Files.readString(file.toPath(), StandardCharsets.UTF_8)));
    }

    /** 接线子包全部主源码文件的代码区合集（{@code "子包/文件名" -> 代码区}）。 */
    static List<String[]> codeAreaOfWiringPackage(String... subPackages) throws IOException {
        List<String[]> out = new ArrayList<>();
        for (String sub : subPackages) {
            for (String name : fileNamesUnder(wiringRoot(sub))) {
                out.add(new String[] {sub + "/" + name, codeAreaOfWiring(sub, name)});
            }
        }
        return out;
    }

    /** mainchain 包全部主源码文件的代码区合集（{@code fileName -> 代码区}）。 */
    static List<String[]> codeAreaOfPackage() throws IOException {
        List<String[]> out = new ArrayList<>();
        for (String name : fileNamesUnder(mainRoot())) {
            out.add(new String[] {name, codeAreaOf(name)});
        }
        return out;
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

    /** 取某方法体切片（自方法签名起，至配平闭合止），找不到返回 {@code null}。 */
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

    /** 代码区里某模式的命中次数（守卫统一走此处，禁在测试里裸读文件）。 */
    static int countMatches(String codeArea, String regex) {
        return java.util.regex.Pattern.compile(regex).matcher(codeArea).results()
                .collect(java.util.stream.Collectors.counting()).intValue();
    }
}
