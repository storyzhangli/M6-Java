/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D66_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R01] 支撑件（承 D58 同名件"本代重写"口径）：新增正则尺 API（A-80 G-1 扩尺）；剥离逻辑同源复刻并现采路径。
package com.zl.d66.mcp;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 角色：L3 守卫的<b>共享支撑类</b>（非测试类，不带 Test 后缀，surefire 不当用例）。
 * 判据来源：任务书 §9.4（G-1 扩尺 A-80：{@code new\s+(java\.io\.)?File\(}）、§9.1 支撑件行
 * （"与 D58 同名件不得复制粘贴后不改"——本件新增 {@link #codeHits} 正则面与
 * {@link #moduleSrcRoot()} 现采定位，剥离机主体为语义等价重写）。
 *
 * <p><b>剥离口径</b>：行注释、块注释（含 javadoc）、字符串/字符字面量内容、text block
 * 一律出尺；保留行号一一对应。教训①（不可解码件不静默跳过）与教训②（裸子串假阳，如
 * {@code System.out} 在注释里命中 9）沿用 D56–D58 定式。</p>
 */
final class GuardSourceScanner {

    private GuardSourceScanner() {
    }

    /**
     * 目录下全部 .java（递归）。目录不存在/结果为空即抛——防"扫了个空目录"伪装零命中。
     *
     * @param outSkipped UTF-8 不可解码件（调用方必须断言其数量与类型，防 GBK/二进制假阴）
     */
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

    static List<File> javaFilesUnder(File dir) {
        return javaFilesUnder(dir, new ArrayList<>());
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

    /** 逐行剥注释与字面量，返回与原文行号一一对应的代码区行列表。 */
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
                    cur.append(c);
                } else if (inChar && c == '\'') {
                    inChar = false;
                    cur.append(c);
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
                cur.append(c);
                continue;
            }
            if (c == '\'') {
                inChar = true;
                cur.append(c);
                continue;
            }
            cur.append(c);
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    /** 文件代码区全文（行以 \n 连接）。 */
    static String codeArea(File file) throws IOException {
        return String.join("\n", codeOnlyLines(Files.readString(file.toPath())));
    }

    /** 子串首命中（File.java:行号），无命中 null。 */
    static String firstCodeHit(File file, String needle) throws IOException {
        List<String> lines = codeOnlyLines(Files.readString(file.toPath()));
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(needle)) {
                return file.getName() + ":" + (i + 1);
            }
        }
        return null;
    }

    /** 新增：正则尺命中行列表（File.java:行号 形）——G-1 扩尺 A-80 的执行面。 */
    static List<String> codeHits(File file, Pattern regex) throws IOException {
        List<String> hits = new ArrayList<>();
        List<String> lines = codeOnlyLines(Files.readString(file.toPath()));
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = regex.matcher(lines.get(i));
            if (m.find()) {
                hits.add(file.getName() + ":" + (i + 1) + " [" + m.group() + "]");
            }
        }
        return hits;
    }

    /** 模块根定位（surefire basedir=模块根；两级兜底防工作目录漂移——D58 教训沿用）。 */
    static File moduleSrcRoot() {
        File direct = new File("src/main/java/com/zl/d66/mcp");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/main/java/com/zl/d66/mcp");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("主源码 mcp 目录定位失败（尺无效）");
    }

    /** 测试树 mcp 目录（本代守卫对 test 侧同样有尺：G-11 命名、G-1 新件禁词）。 */
    static File testSrcRoot() {
        File direct = new File("src/test/java/com/zl/d66/mcp");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/test/java/com/zl/d66/mcp");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("测试 mcp 目录定位失败（尺无效）");
    }
}
