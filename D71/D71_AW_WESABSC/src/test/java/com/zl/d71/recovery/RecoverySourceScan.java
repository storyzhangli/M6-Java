package com.zl.d71.recovery;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 恢复包源码扫描尺（测试侧支撑件）：把「结构性禁令」变成可执行的文本判据。
 *
 * <p>与 D67 的 {@code RouteSourceScan} 同族，只管当代新增的 {@code recovery} 包，
 * 其结论不代表全模块。扫描前先粗剥块注释与行注释，避免 javadoc 里写的「禁 while(true)」
 * 反被自己的尺判红——这是本类唯一一处非平凡逻辑，故单独测（X-10 的负例）。</p>
 */
final class RecoverySourceScan {

    private RecoverySourceScan() {
    }

    /** 恢复包主源码目录（surefire basedir＝模块根，两级兜底防工作目录漂移）。 */
    static File recoveryRoot() {
        File direct = new File("src/main/java/com/zl/d71/recovery");
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), "src/main/java/com/zl/d71/recovery");
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException("恢复包源码目录定位失败，尺无效");
    }

    /** 目录下 .java 件名（不递归、排序稳定）。 */
    static List<String> fileNames(File dir) {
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
        Collections.sort(names);
        if (names.isEmpty()) {
            throw new IllegalStateException("扫描结果为空，尺无效: " + dir.getPath());
        }
        return names;
    }

    /** 读原文（UTF-8）。 */
    static String read(File dir, String name) {
        try {
            return Files.readString(new File(dir, name).toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 剥块注释与行注释后的代码体（仅用于判据扫描，禁用于取值）。 */
    static String codeBody(String raw) {
        String noBlock = raw.replaceAll("(?s)/\\*.*?\\*/", " ");
        List<String> out = new ArrayList<>();
        for (String line : noBlock.split("\n")) {
            int slash = line.indexOf("//");
            out.add(slash >= 0 ? line.substring(0, slash) : line);
        }
        return String.join("\n", out);
    }

    /** 全包代码体拼接（逐件标注文件名，便于失败定位）。 */
    static String allCodeBodies() {
        File root = recoveryRoot();
        StringBuilder sb = new StringBuilder();
        for (String name : fileNames(root)) {
            sb.append("/*FILE:").append(name).append("*/\n").append(codeBody(read(root, name))).append('\n');
        }
        return sb.toString();
    }
}