package com.zl.d70.execution;

import com.zl.d70.statemachine.ErrorSummary;
import com.zl.d70.statemachine.StateErrorKind;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 错误摘要的<b>持久字段组</b>（执行记录行与事件行共用的「摘要位」形态，本代 D70 新增）。
 *
 * <p><b>为什么需要这一层，而不是直接把 {@link ErrorSummary} 当列组用</b>：
 * {@code ErrorSummary} 是「构造即脱敏」的值对象，它的构造入口只有一个——
 * {@link ErrorSummary#of(StateErrorKind, String)}，入参是<b>原文</b>。
 * 持久化侧的读回路径恰恰相反：库里只有已经脱敏的六个字段，原文按设计根本不存在。
 * 若让 {@code ErrorSummary} 直接充当行形态，读回时只有两条坏路：
 * 要么把摘要当原文二次喂回 {@code of()}（非脱敏态的 {@code rawChars} 会漂移、脱敏态的指纹会重算成另一个值），
 * 要么用反射改私有字段（绕过不变式，且一旦前代收紧字段就静默失效）。
 * 本类把「六个可落库字段」独立出来，回建统一走 {@link ErrorSummary#restore}，
 * 原文自始至终没有落点，二次脱敏也不存在。</p>
 *
 * <p><b>六列语义</b>（与 {@code one_workflow_execution} 的 {@code error_*} 列一一对应）：</p>
 * <ol>
 *   <li>{@link #kind()}——失败类别，取既有 {@code StateErrorKind}（11 值），<b>不新建第二套</b>；</li>
 *   <li>{@link #digest()}——唯一可落库的文本，形如 {@code KIND: 一句人话} 或 {@code KIND#指纹}；</li>
 *   <li>{@link #rawCodePoints()}／{@link #rawChars()}——原文码点数与字符数，两列分立（口径禁混用），
 *       运维靠「长度＋指纹」与日志原始行对齐，而不必把原文搬进状态表；</li>
 *   <li>{@link #redacted()}——是否被脱敏（true＝原文从未进过任何存储面）；</li>
 *   <li>{@link #fingerprint()}——原文 sha-256 前缀，仅脱敏态非空。</li>
 * </ol>
 *
 * <p><b>三条构造期硬校验</b>（违例抛 {@link IllegalArgumentException}，禁静默修正）：
 * ① {@code digest} 非空且码点数不得超 {@link ErrorSummary#MAX_CODEPOINTS}——
 * 库里出现更长的摘要只可能是被人绕过构造直接写行，必须拒绝而不是截断；
 * ② {@code digest} 必须以 {@code kind.name()} 开头，否则类别位与文本位自相矛盾（改库位不改类别是最常见的错位）；
 * ③ {@code fingerprint} 与 {@code redacted} 互锁：脱敏态必须有指纹、未脱敏态必须无指纹。
 * 另外摘要内禁含换行（{@code digest} 由 {@code of()} 归一为单行，出现换行即非本类型产物）。</p>
 *
 * <p>记忆简语：原文不进库，六字段进库；回建只认校验。</p>
 */
public record ExecutionErrorFields(StateErrorKind kind,
                                   String digest,
                                   int rawCodePoints,
                                   int rawChars,
                                   boolean redacted,
                                   String fingerprint) {

    /** 摘要列的库内宽度余量（列宽只放宽物理约束，不放宽 {@link #digest()} 的语义上限）。 */
    public static final int DIGEST_COLUMN_WIDTH = 220;

    public ExecutionErrorFields {
        Objects.requireNonNull(kind, "kind 不可为空（摘要没有类别就等于没有结论）");
        if (digest == null || digest.isBlank()) {
            throw new IllegalArgumentException("digest 不可为空（ErrorSummary.of 在任何入参下都会给出非空摘要）");
        }
        digest = digest.trim();
        int codePoints = digest.codePointCount(0, digest.length());
        if (codePoints > ErrorSummary.MAX_CODEPOINTS) {
            throw new IllegalArgumentException("digest 码点数超上限 " + ErrorSummary.MAX_CODEPOINTS + "，实为 "
                    + codePoints + "（拒绝写入而非截断，截断会让指纹与长度对不上）");
        }
        if (digest.length() > DIGEST_COLUMN_WIDTH) {
            throw new IllegalArgumentException("digest 超列宽余量 " + DIGEST_COLUMN_WIDTH);
        }
        if (digest.indexOf('\n') >= 0 || digest.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("digest 含换行，疑似原文而非脱敏摘要");
        }
        if (!digest.startsWith(kind.name())) {
            throw new IllegalArgumentException("digest 前缀与类别位不一致：kind=" + kind.name()
                    + " digest 起头=" + digest.substring(0, Math.min(digest.length(), kind.name().length())));
        }
        if (rawCodePoints < 0 || rawChars < 0) {
            throw new IllegalArgumentException("原文长度位不得为负：cp=" + rawCodePoints + " chars=" + rawChars);
        }
        if (redacted && (fingerprint == null || fingerprint.isBlank())) {
            throw new IllegalArgumentException("redacted=true 必须携带指纹（否则降级不可追溯）");
        }
        if (!redacted && fingerprint != null) {
            throw new IllegalArgumentException("redacted=false 不应携带指纹（未降级却留指纹＝字段自相矛盾）");
        }
        if (fingerprint != null && !fingerprint.matches("[0-9a-f]{6,64}")) {
            throw new IllegalArgumentException("指纹形态非法（须为 6~64 位十六进制小写）");
        }
    }

    /** 由已脱敏的摘要对象取字段组（唯一正向入口）。 */
    public static ExecutionErrorFields of(ErrorSummary summary) {
        Objects.requireNonNull(summary, "summary");
        return new ExecutionErrorFields(summary.kind(), summary.digest(), summary.rawCodePoints(),
                summary.rawChars(), summary.redacted(), summary.fingerprint());
    }

    /** 回建摘要对象（只走前代新增的 {@code restore} 端口，禁反射、禁二次脱敏）。 */
    public ErrorSummary toSummary() {
        return ErrorSummary.restore(kind, digest, rawCodePoints, rawChars, redacted, fingerprint);
    }

    /** 该摘要是否属「原文已被挡住」。 */
    public boolean originalBlocked() {
        return redacted;
    }

    /** 摘要码点数（自校验位，与 {@link ErrorSummary#digestCodePoints()} 同口径）。 */
    public int digestCodePoints() {
        return digest.codePointCount(0, digest.length());
    }

    /**
     * 参与行指纹计算的规范串（与列序一致，空值统一用 {@code -}，文本位经转义）。
     *
     * <p>转义表刻意只三条：反斜杠、竖线定界符、换行（含回车）。摘要文本本身已由
     * {@code ErrorSummary} 归一为单行，这里再转义是纵深防御——防止有人日后放宽摘要规则时，
     * 用一行文本把字段边界撑开（字段撑开＝行指纹可被伪造）。</p>
     */
    public String canonical() {
        return String.join("|",
                kind.name(),
                JournalText.escape(digest),
                Integer.toString(rawCodePoints),
                Integer.toString(rawChars),
                redacted ? "Y" : "N",
                fingerprint == null ? "-" : fingerprint);
    }

    /**
     * 从规范串还原字段组（读侧内部使用；与 {@link #canonical()} 严格互逆）。
     *
     * @throws IllegalArgumentException 段数不符或字段非法
     */
    public static ExecutionErrorFields fromCanonical(String value) {
        String[] parts = JournalText.splitRequired(value, 6);
        return new ExecutionErrorFields(
                StateErrorKind.valueOf(parts[0]),
                JournalText.unescape(parts[1]),
                Integer.parseInt(parts[2]),
                Integer.parseInt(parts[3]),
                "Y".equals(parts[4]),
                "-".equals(parts[5]) ? null : JournalText.unescape(parts[5]));
    }

    /**
     * 日志与证据表用形式：只出类别与长度，<b>不</b>输出摘要文本本身。
     *
     * <p>刻意比 {@link ErrorSummary#toString()} 更少输出：本类的实例来自库里，
     * 摘要文本的可靠性低于内存对象（可能被手工改列），把它打进日志会让排障误信。</p>
     */
    @Override
    public String toString() {
        return "ExecutionErrorFields[" + kind.name() + ", redacted=" + redacted
                + ", rawCp=" + rawCodePoints + ", digestCp=" + digestCodePoints()
                + ", fp=" + (fingerprint == null ? "-" : fingerprint.length()) + "]";
    }

    /** 摘要串的 utf-8 字节数（列宽核对用，禁与码点数混用）。 */
    public int digestUtf8Bytes() {
        return digest.getBytes(StandardCharsets.UTF_8).length;
    }
}
