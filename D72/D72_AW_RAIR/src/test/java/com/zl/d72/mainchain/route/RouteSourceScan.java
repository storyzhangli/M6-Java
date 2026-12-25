package com.zl.d72.mainchain.route;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 路由包源码扫描尺（测试支撑件）。
 *
 * <p>与 D66 {@code MainChainSourceScan} 同一手法：<b>先剥注释与字符串字面量再匹配</b>。
 * 这条不是洁癖——文档注释里出现「不得写 {@code tenantId.equals}」是正常表达，
 * 若不做剥离，守卫会把解释自身规则的注释当成违反规则，第一周就会被关掉。</p>
 *
 * <p>包可见性说明：本尺只管 {@code mainchain/route} 包（当代新增面）。
 * 主链内核面另有 D66 的尺，两者互不覆盖，禁把本尺的结论当成全模块结论。</p>
 */
final class RouteSourceScan {

    private RouteSourceScan() {
    }

    /** 路由包主源码目录（surefire basedir＝模块根，两级兜底防工作目录漂移）。 */
    static File routeRoot() {
        File direct = new File("src/main/java/com/zl/d72/mainchain/route");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/main/java/com/zl/d72/mainchain/route");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("路由包源码目录定位失败，尺无效");
    }

    /** 路由包测试目录。 */
    static File routeTestRoot() {
        File direct = new File("src/test/java/com/zl/d72/mainchain/route");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/test/java/com/zl/d72/mainchain/route");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("路由包测试目录定位失败，尺无效");
    }

    /** 目录下 .java 文件名（不递归、排序稳定）。 */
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

    /** 剥注释与字符串字面量后的代码区（逐行，行号与原文件对应不了，只用于内容匹配）。 */
    static List<String> codeOnlyLines(String src) {
        List<String> out = new ArrayList<>();
        boolean block = false;
        for (String raw : src.split("\n", -1)) {
            StringBuilder line = new StringBuilder();
            boolean inString = false;
            boolean inChar = false;
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                char next = i + 1 < raw.length() ? raw.charAt(i + 1) : '\0';
                if (block) {
                    if (c == '*' && next == '/') {
                        block = false;
                        i++;
                    }
                    continue;
                }
                if (inString) {
                    if (c == '\\') {
                        i++;
                    } else if (c == '"') {
                        inString = false;
                    }
                    continue;
                }
                if (inChar) {
                    if (c == '\\') {
                        i++;
                    } else if (c == '\'') {
                        inChar = false;
                    }
                    continue;
                }
                if (c == '/' && next == '/') {
                    break;
                }
                if (c == '/' && next == '*') {
                    block = true;
                    i++;
                    continue;
                }
                if (c == '"') {
                    inString = true;
                    continue;
                }
                if (c == '\'') {
                    inChar = true;
                    continue;
                }
                line.append(c);
            }
            if (!line.toString().isBlank()) {
                out.add(line.toString());
            }
        }
        return out;
    }

    /** 单文件代码区全文。 */
    static String codeAreaOf(File dir, String fileName) throws IOException {
        File file = new File(dir, fileName);
        if (!file.isFile()) {
            throw new IllegalStateException("待扫文件不存在，尺无效: " + fileName);
        }
        return String.join("\n", codeOnlyLines(Files.readString(file.toPath(), StandardCharsets.UTF_8)));
    }

    /** 整个路由包主源码的代码区（件名＋内容，供逐件尺使用）。 */
    static List<String[]> codeAreaOfPackage() throws IOException {
        List<String[]> result = new ArrayList<>();
        for (String name : fileNamesUnder(routeRoot())) {
            result.add(new String[]{name, codeAreaOf(routeRoot(), name)});
        }
        return result;
    }

    /** 正则命中数。 */
    static int countMatches(String text, String regex) {
        int count = 0;
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(regex).matcher(text);
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    /** 某件是否包含给定片段（原文匹配，含注释，供「必须写明」类尺）。 */
    static boolean rawContains(File dir, String fileName, String needle) throws IOException {
        return Files.readString(new File(dir, fileName).toPath(), StandardCharsets.UTF_8).contains(needle);
    }
}
