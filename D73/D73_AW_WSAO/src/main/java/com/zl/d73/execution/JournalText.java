package com.zl.d73.execution;

import com.zl.d73.execution.RowDigester;

import java.util.ArrayList;
import java.util.List;

/**
 * 持久串编码工具（内部件：行指纹规范串与文件日志行的<b>同一套</b>转义与定界规则）。
 *
 * <p><b>为什么把转义单独成件</b>：本代有两个地方需要「把一条记录写成一行文本且能原样读回」——
 * ① {@link RowDigester} 算行指纹前的规范串；② 文件日志通道落盘的一行。
 * 两处若各写一套转义，就会出现「同一行在指纹里是一个值、在落盘里是另一个值」的错位，
 * 而这类错位只在含特殊字符的数据上进库才暴露。共用一个编码器，让「参与指纹的字节」与
 * 「落盘的字节」由同一段代码保证一致。</p>
 *
 * <p><b>转义表（封闭四条，禁扩展成通用序列化器）</b>：
 * 反斜杠 {@code \} → {@code \\}；定界符 {@code |} → {@code \p}；换行 {@code \n} → {@code \n}；
 * 回车 {@code \r} → {@code \r}。其余字符原样。选 {@code \p} 而不是 {@code \|}，
 * 是为了让「转义后的串里出现裸竖线」直接等于非法（竖线只可能是未转义的定界符），
 * 读侧因此可以用一个循环同时完成切分与还原，无需两趟。</p>
 *
 * <p><b>不处理 UTF-8 与换行符之外的控制字符</b>：文件通道落盘按 UTF-8，
 * 摘要文本进本编码器前已由 {@code ErrorSummary} 归一为单行，标识位由前代限长且禁换行。
 * 这里刻意不做「通用转义」，避免把未验证的分支留在编码层。</p>
 */
final class JournalText {

    /** 字段定界符（一行内不允许出现裸竖线，见类注）。 */
    static final char SEPARATOR = '|';

    private JournalText() {
    }

    /** 规范串的空值占位（与「空串」区分：空串是真值缺失但字段存在，占位表示该位本就为 null）。 */
    static final String NULL_MARK = "-";

    /** 转义（可空入参原样返回 {@code null}）。 */
    static String escape(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case SEPARATOR -> sb.append("\\p");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 还原（与 {@link #escape(String)} 严格互逆；遇到未定义转义序列即抛，禁静默丢字符）。 */
    static String unescape(String value) {
        if (value == null) {
            return null;
        }
        if (value.indexOf('\\') < 0) {
            return value;
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (i + 1 >= value.length()) {
                throw new IllegalArgumentException("转义串以孤立反斜杠结尾");
            }
            char next = value.charAt(++i);
            switch (next) {
                case '\\' -> sb.append('\\');
                case 'p' -> sb.append(SEPARATOR);
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                default -> throw new IllegalArgumentException("未定义的转义序列: \\" + next);
            }
        }
        return sb.toString();
    }

    /**
     * 按未转义的定界符切分。
     *
     * <p>一趟扫描同时识别 {@code \\x} 转义对，因此被转义的竖线不会被当定界符。</p>
     */
    static List<String> split(String line) {
        List<String> out = new ArrayList<>(16);
        StringBuilder current = new StringBuilder(32);
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                current.append(c).append(line.charAt(++i));
                continue;
            }
            if (c == SEPARATOR) {
                out.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        out.add(current.toString());
        return out;
    }

    /**
     * 切分并要求段数恰好为 {@code expected}（读侧防窄化：列数少了＝行被截断，必须拒绝）。
     *
     * @return 已还原的字段数组（{@link #unescape(String)} 逐段处理）
     * @throws IllegalArgumentException 段数不符
     */
    static String[] splitRequired(String line, int expected) {
        List<String> parts = split(line);
        if (parts.size() != expected) {
            throw new IllegalArgumentException("规范串段数应为 " + expected + "，实为 " + parts.size());
        }
        String[] out = new String[expected];
        for (int i = 0; i < expected; i++) {
            out[i] = unescape(parts.get(i));
        }
        return out;
    }

    /** 可空文本位编码：{@code null} → 占位，其余转义。 */
    static String encodeOptional(String value) {
        return value == null ? NULL_MARK : escape(value);
    }

    /** {@link #encodeOptional(String)} 的逆：占位还原为 {@code null}。 */
    static String decodeOptional(String value) {
        return NULL_MARK.equals(value) ? null : unescape(value);
    }
}
