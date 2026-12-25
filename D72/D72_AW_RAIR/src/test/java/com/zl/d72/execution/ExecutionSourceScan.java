package com.zl.d72.execution;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 执行记录面的<b>源码扫描尺</b>（测试侧支撑件，零 {@code @Test}）。
 *
 * <p>与前代同族件（{@code ApprovalFlowSourceScan}／{@code RecoverySourceScan}）同纪律：
 * 目录定位一律走「相对 surefire basedir（模块根）＋两级兜底」，<b>禁硬编码 {@code ..\..\..}</b>——
 * 硬编码层级一旦与实际目录深度不符，尺不会报错，只会静默扫到空目录然后让断言假绿。
 * 因此这里所有取数方法在拿到空结果时一律抛「尺无效」，而不是返回空集合。</p>
 */
final class ExecutionSourceScan {

    /** 本代持久层主源码目录（相对模块根）。 */
    private static final String MAIN_DIR = "src/main/java/com/zl/d72/execution";

    /** 本代真库适配目录（相对模块根）。 */
    private static final String DB_DIR = "src/main/java/com/zl/d72/execution/db";

    /** 本代文件日志通道目录（相对模块根）。 */
    private static final String JOURNAL_DIR = "src/main/java/com/zl/d72/execution/journal";

    /** 本代测试源码目录（相对模块根）。 */
    private static final String TEST_DIR = "src/test/java/com/zl/d72/execution";

    /** 建表草案（相对模块根）。 */
    static final String EXECUTION_DDL = "src/main/resources/db/schema-one-workflow-execution.sql";

    /** 装配配置（相对模块根）。 */
    static final String APPLICATION_YML = "src/main/resources/application.yml";

    /** 前代工单草稿建表（列面与范式参照）。 */
    static final String DRAFT_DDL = "src/main/resources/db/schema-one-ticket-draft.sql";

    private ExecutionSourceScan() {
    }

    /** 持久层主源码目录。 */
    static File mainRoot() {
        return locate(MAIN_DIR, "执行记录主源码目录");
    }

    /** 真库适配目录。 */
    static File dbRoot() {
        return locate(DB_DIR, "执行记录真库适配目录");
    }

    /** 文件日志通道目录。 */
    static File journalRoot() {
        return locate(JOURNAL_DIR, "文件日志通道目录");
    }

    /** 测试源码目录。 */
    static File testRoot() {
        return locate(TEST_DIR, "执行记录测试源码目录");
    }

    private static File locate(String relative, String what) {
        File direct = new File(relative);
        if (direct.isDirectory()) {
            return direct;
        }
        File viaParent = new File(new File(".."), relative);
        if (viaParent.isDirectory()) {
            return viaParent;
        }
        throw new IllegalStateException(what + "定位失败，尺无效: " + relative);
    }

    /** 目录下 .java 件名（不递归、排序稳定；空结果视为尺无效）。 */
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

    /** 持久层主源码件名（含子目录外的本层件）。 */
    static List<String> mainFileNames() {
        return fileNames(mainRoot());
    }

    /** 测试源码件名。 */
    static List<String> testFileNames() {
        return fileNames(testRoot());
    }

    /** 读目录下单件原文。 */
    static String read(File dir, String name) {
        File target = new File(dir, name);
        if (!target.isFile()) {
            throw new IllegalStateException("源码件不存在，尺无效: " + target.getName());
        }
        try {
            return Files.readString(target.toPath(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** 读模块根下的相对文件。 */
    static String readModuleFile(String relative) {
        File direct = new File(relative);
        File target = direct.isFile() ? direct : new File(new File(".."), relative);
        if (!target.isFile()) {
            throw new IllegalStateException("模块文件定位失败，尺无效: " + relative);
        }
        try {
            return Files.readString(target.toPath(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** 剥块注释与行注释后的代码体（只用于判据扫描，禁用于取值）。 */
    static String codeBody(String raw) {
        String noBlock = raw.replaceAll("(?s)/\\*.*?\\*/", " ");
        List<String> out = new ArrayList<>();
        for (String line : noBlock.split("\n")) {
            int slash = line.indexOf("//");
            out.add(slash >= 0 ? line.substring(0, slash) : line);
        }
        return String.join("\n", out);
    }

    /** 目录内全部代码体拼接（逐件标注文件名，便于失败定位）。 */
    static String allCodeBodies(File root) {
        StringBuilder sb = new StringBuilder();
        for (String name : fileNames(root)) {
            sb.append("/*FILE:").append(name).append("*/\n").append(codeBody(read(root, name))).append('\n');
        }
        return sb.toString();
    }

    /** 持久层主面代码体。 */
    static String mainCode() {
        return allCodeBodies(mainRoot());
    }

    /** 真库面代码体。 */
    static String dbCode() {
        return allCodeBodies(dbRoot());
    }

    /** 文件通道代码体。 */
    static String journalCode() {
        return allCodeBodies(journalRoot());
    }

    /** 测试面代码体。 */
    static String testCode() {
        return allCodeBodies(testRoot());
    }

    /** 统计出现次数（0 也要如实返回，禁把「零命中」当成失败）。 */
    static int count(String text, String needle) {
        int at = 0;
        int hits = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            hits++;
            at += needle.length();
        }
        return hits;
    }

    /** 非注释行列表（供按行核对 SQL／YAML 结构）。 */
    static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            out.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
        }
        return out;
    }
}
