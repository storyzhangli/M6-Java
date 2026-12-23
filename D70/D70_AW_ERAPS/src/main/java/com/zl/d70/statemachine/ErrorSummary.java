package com.zl.d70.statemachine;

import com.zl.d70.statemachine.StateErrorKind;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 执行记录里的<b>错误摘要</b>（值对象，构造即脱敏）。
 *
 * <p>本类是「不存不必要的敏感 Prompt」这条需求的<b>唯一执行点</b>：敏感与否不靠调用方自觉，
 * 而是让不合规的原文根本无法进入持久形态——三条规则：</p>
 *
 * <ol>
 *   <li><b>长度上限</b>：摘要最多 {@value #MAX_CODEPOINTS} 码点。超限即整体降级为指纹，
 *       刻意不做「截断保留前若干字符」——异常栈与提示词前缀都集中在开头，截断等于把最敏感的部分留下。</li>
 *   <li><b>形态黑名单</b>：命中提示词标记（见 {@link #sensitiveMarkers()}）或含换行的多行文本，
 *       一律视为「疑似提示词或会话正文」而非「一句人话的原因」，整体降级为指纹。</li>
 *   <li><b>可追溯不丢失</b>：降级后仍保留 {@link #rawCodePoints()} 与 {@link #fingerprint()}，
 *       运维可按长度＋指纹与日志原始行对齐，而不必把原文搬进状态表。</li>
 * </ol>
 *
 * <p>{@link #digest()} 是唯一允许进记录、进日志、进序列化的字段；本类<b>不保存</b>入参原文
 * （没有 {@code raw} 字段），因此不存在「对象还活着但已经忘了脱敏」的中间状态。</p>
 */
public final class ErrorSummary {

    /** 摘要码点上限（超出即整体指纹化，见类注规则 1）。 */
    public static final int MAX_CODEPOINTS = 160;

    /** 指纹保留长度（12 个十六进制位＝48 bit，够与日志行对齐，不足以反推原文）。 */
    public static final int FINGERPRINT_HEX_LENGTH = 12;

    /** 标记：全小写模板前缀（装配产物的段落头）。 */
    private static final String MARK_TEMPLATE_HEAD = "prompt_";
    /** 标记：模板花括号占位起始两字符。 */
    private static final String MARK_PLACEHOLDER_OPEN = "{" + "{";
    /** 标记：模板花括号占位结束两字符。 */
    private static final String MARK_PLACEHOLDER_CLOSE = "}" + "}";
    /** 标记：角色行前缀（会话正文特征）。 */
    private static final String MARK_ROLE_SYSTEM = "system:";
    /** 标记：角色行前缀（用户轮）。 */
    private static final String MARK_ROLE_USER = "user:";
    /** 标记：特殊 token 定界左（三字符拼接，避免本行自身形成字面量）。 */
    private static final String MARK_TOKEN_LEFT = "<" + "|" + "e";
    /** 标记：分隔线（多行正文特征）。 */
    private static final String MARK_RULE = "-" + "-" + "-" + " ";

    /**
     * 疑似提示词／会话正文的标记集（大小写不敏感匹配）。
     *
     * <p>选取「会出现在提示词装配产物里、但不会出现在一句正常故障描述里」的字面。
     * 宁可多判（降级为指纹仍可运维），不可漏判（原文进状态表）。</p>
     */
    public static List<String> sensitiveMarkers() {
        List<String> marks = new ArrayList<>(8);
        marks.add("system prompt");
        marks.add("user prompt");
        marks.add("prompttemplate");
        marks.add(MARK_TEMPLATE_HEAD);
        marks.add(MARK_PLACEHOLDER_OPEN);
        marks.add(MARK_PLACEHOLDER_CLOSE);
        marks.add(MARK_ROLE_SYSTEM);
        marks.add(MARK_ROLE_USER);
        marks.add(MARK_TOKEN_LEFT);
        marks.add(MARK_RULE);
        return Collections.unmodifiableList(marks);
    }

    /** 类别（封闭，决定运维查哪一处）。 */
    private final StateErrorKind kind;
    /** 唯一可持久化的摘要文本。 */
    private final String digest;
    /** 原始输入码点数（降级与否都保留，供与日志对齐）。 */
    private final int rawCodePoints;
    /** 原始输入字符数（{@code length()} 口径，与码点数分列，禁混用）。 */
    private final int rawChars;
    /** 是否被脱敏（true＝原文未进摘要）。 */
    private final boolean redacted;
    /** 原文指纹前缀（sha-256，十六进制小写，截 {@value #FINGERPRINT_HEX_LENGTH} 位）。 */
    private final String fingerprint;

    private ErrorSummary(StateErrorKind kind, String digest, int rawCodePoints, int rawChars,
                         boolean redacted, String fingerprint) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.digest = digest;
        this.rawCodePoints = rawCodePoints;
        this.rawChars = rawChars;
        this.redacted = redacted;
        this.fingerprint = fingerprint;
    }

    /**
     * 由原始故障描述构造摘要（唯一入口）。
     *
     * @param kind 失败类别，不可为空
     * @param raw  原始描述（异常消息、端口返回文本等）；{@code null}／空白时只留类别
     * @return 已脱敏的摘要对象
     */
    public static ErrorSummary of(StateErrorKind kind, String raw) {
        Objects.requireNonNull(kind, "kind 不可为空");
        if (raw == null || raw.isBlank()) {
            return new ErrorSummary(kind, kind.name(), 0, raw == null ? 0 : raw.length(), false, null);
        }
        int chars = raw.length();
        int codePoints = raw.codePointCount(0, chars);
        String normalized = raw.strip().replaceAll("\\s+", " ");
        boolean sensitive = hitsSensitiveMarker(raw) || raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0;
        if (sensitive || codePoints > MAX_CODEPOINTS) {
            String fp = sha256HexLower(raw);
            return new ErrorSummary(kind, kind.name() + "#" + fp.substring(0, FINGERPRINT_HEX_LENGTH),
                    codePoints, chars, true, fp);
        }
        return new ErrorSummary(kind, kind.name() + ": " + normalized, codePoints, chars, false, null);
    }

    /**
     * 由<b>已落库的六个字段</b>回建摘要（本代 D70 追加的唯一入口，纯增量：既有 {@link #of} 行为一字未改）。
     *
     * <p><b>为什么必须有它，而不能复用 {@link #of(StateErrorKind, String)}</b>：
     * 摘要一旦进库，库里存的恰恰是「已经脱敏的结果」——{@code digest}／{@code rawCodePoints}／
     * {@code rawChars}／{@code redacted}／{@code fingerprint} 五个值。重启后要把这些列还原成对象，
     * 若走 {@code of(kind, digest)}，等于<b>把摘要当原文再脱敏一次</b>，三处必然失真：
     * ① {@code fingerprint} 会按摘要文本重算，得到与原文无关的另一串（原文线索就此断裂）；
     * ② {@code rawCodePoints}/{@code rawChars} 变成摘要自身的长度，运维看到的「原始长度」是假的；
     * ③ {@code redacted} 被写成 {@code false}，等于宣称「这段文本就是原文」——
     * 而 {@code ExecutionRecord} 的 I-3 恰恰要求终态摘要与真实故障对齐。
     * 反射改私有字段也被排除：那会绕过本类全部不变式，把「构造即脱敏」变成一句空话。</p>
     *
     * <p><b>本方法不放松任何一条规则</b>：入参必须自洽，否则拒收。校验取向是
     * 「宁可拒绝一条被写坏的库行，也不让一个不符合形态的摘要进入状态机」——
     * 拒收后由持久层翻译为「行不可信」类错误，绝不静默降级。</p>
     *
     * @param kind          类别，不可为空
     * @param digest        摘要文本；非空、禁换行、码点数须 {@code <= } {@value #MAX_CODEPOINTS}
     * @param rawCodePoints 原始码点数，须 {@code >= 0}
     * @param rawChars      原始字符数，须 {@code >= 0}
     * @param redacted      是否已脱敏
     * @param fingerprint   原文指纹；{@code redacted} 为真时须为 64 位十六进制小写，为假时须为 {@code null}
     * @return 与入参逐字段一致、且满足本类全部形态不变式的对象
     * @throws IllegalArgumentException 任一自洽性校验不通过
     */
    public static ErrorSummary restore(StateErrorKind kind, String digest, int rawCodePoints, int rawChars,
                                       boolean redacted, String fingerprint) {
        Objects.requireNonNull(kind, "kind 不可为空");
        if (digest == null || digest.isBlank()) {
            throw new IllegalArgumentException("digest 不可为空（回建不接受空摘要，缺失应在写侧拦住）");
        }
        if (digest.indexOf('\n') >= 0 || digest.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("digest 含换行，不符合本类单行不变式");
        }
        if (digest.codePointCount(0, digest.length()) > MAX_CODEPOINTS) {
            throw new IllegalArgumentException("digest 码点数超上限 " + MAX_CODEPOINTS);
        }
        if (!digest.startsWith(kind.name())) {
            throw new IllegalArgumentException("digest 必须以类别名前缀起头（疑跨类别串行或列错位）");
        }
        if (rawCodePoints < 0 || rawChars < 0) {
            throw new IllegalArgumentException("长度位不得为负: rawCodePoints=" + rawCodePoints
                    + ", rawChars=" + rawChars);
        }
        if (redacted) {
            if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("redacted=true 时 fingerprint 须为 64 位十六进制小写");
            }
            if (!digest.startsWith(kind.name() + "#")) {
                throw new IllegalArgumentException("redacted=true 时 digest 须为「类别#指纹前缀」形态");
            }
        } else if (fingerprint != null) {
            throw new IllegalArgumentException("redacted=false 时不得携带 fingerprint（互锁位被写坏）");
        }
        return new ErrorSummary(kind, digest, rawCodePoints, rawChars, redacted, fingerprint);
    }

    /** 是否命中提示词／会话正文标记（大小写不敏感）。 */
    private static boolean hitsSensitiveMarker(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        for (String mark : sensitiveMarkers()) {
            if (lower.contains(mark)) {
                return true;
            }
        }
        return false;
    }

    /** sha-256 十六进制小写（本线既有工具面已有同名实现，此处独立实现以避免跨包耦合）。 */
    static String sha256HexLower(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    /** 类别。 */
    public StateErrorKind kind() {
        return kind;
    }

    /** 可持久化摘要文本（禁含原文）。 */
    public String digest() {
        return digest;
    }

    /** 原始码点数。 */
    public int rawCodePoints() {
        return rawCodePoints;
    }

    /** 原始字符数。 */
    public int rawChars() {
        return rawChars;
    }

    /** 是否已脱敏。 */
    public boolean redacted() {
        return redacted;
    }

    /** 原文指纹（未脱敏时为 {@code null}）。 */
    public String fingerprint() {
        return fingerprint;
    }

    /** 摘要自身的码点数（自校验用：任何情况下都不得超上限）。 */
    public int digestCodePoints() {
        return digest.codePointCount(0, digest.length());
    }

    /** 日志友好形式：只输出类别＋摘要码点，不回带原文。 */
    @Override
    public String toString() {
        return "ErrorSummary[" + kind.name() + ", redacted=" + redacted
                + ", rawCp=" + rawCodePoints + ", digestCp=" + digestCodePoints() + "]";
    }
}
