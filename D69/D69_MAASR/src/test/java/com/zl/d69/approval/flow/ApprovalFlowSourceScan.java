package com.zl.d69.approval.flow;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 审批流包源码扫描尺（测试侧支撑件，零 {@code @Test}）。
 *
 * <p>与 D68 的 {@code RecoverySourceScan} 同族：把「结构性禁令」变成可执行文本判据，
 * 目录定位一律用相对 surefire basedir（模块根）的两级兜底，<b>禁硬编码 {@code ..\..\..}</b>。</p>
 */
final class ApprovalFlowSourceScan {

    /** 审计建表文件（相对模块根）。 */
    static final String AUDIT_DDL = "src/main/resources/db/schema-one-ticket-approval-audit.sql";

    /** 装配配置（相对模块根）。 */
    static final String APPLICATION_YML = "src/main/resources/application.yml";

    /** DDL 列名行（四空格缩进＋小写下划线名＋类型）。 */
    private static final Pattern COLUMN = Pattern.compile("^ {4}([a-z][a-z0-9_]*)\\s+(BIGINT|VARCHAR|DATETIME|INT|TEXT|TINYINT)");

    private ApprovalFlowSourceScan() {
    }

    /** 本代主源码目录。 */
    static File flowRoot() {
        return locate("src/main/java/com/zl/d69/approval/flow", "审批流主源码目录");
    }

    /** 本代测试源码目录。 */
    static File testRoot() {
        return locate("src/test/java/com/zl/d69/approval/flow", "审批流测试源码目录");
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

    /** 读原文（UTF-8）。 */
    static String read(File dir, String name) {
        try {
            return Files.readString(new File(dir, name).toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
    static String allCodeBodies(File root) {
        StringBuilder sb = new StringBuilder();
        for (String name : fileNames(root)) {
            sb.append("/*FILE:").append(name).append("*/\n").append(codeBody(read(root, name))).append('\n');
        }
        return sb.toString();
    }

    /** 本代主包代码体。 */
    static String mainCode() {
        return allCodeBodies(flowRoot());
    }

    /** 本代测试包代码体。 */
    static String testCode() {
        return allCodeBodies(testRoot());
    }

    /** 解析建表文件的物理列名（按出现序，含自增 {@code id}）。 */
    static List<String> ddlColumns() {
        List<String> out = new ArrayList<>();
        for (String line : readModuleFile(AUDIT_DDL).split("\n")) {
            Matcher m = COLUMN.matcher(line);
            if (m.find()) {
                out.add(m.group(1));
            }
        }
        if (out.size() < 10) {
            throw new IllegalStateException("建表列解析结果异常（疑尺无效）: " + out);
        }
        return out;
    }

    /** 建表列去掉自增主键后的业务列集合。
     */
    static Set<String> ddlBusinessColumns() {
        Set<String> out = new LinkedHashSet<>();
        for (String column : ddlColumns()) {
            if (!"id".equals(column)) {
                out.add(column);
            }
        }
        return out;
    }
}
