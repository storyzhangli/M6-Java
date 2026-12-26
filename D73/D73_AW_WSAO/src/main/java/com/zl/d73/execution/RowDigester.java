package com.zl.d73.execution;

import com.zl.d73.execution.ExecutionRow;
import com.zl.d73.statemachine.ExecutionRecord;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/**
 * 行指纹器（本代 新增：把「乐观锁」升级成「整值锁」的唯一计算点）。
 *
 * <p><b>它解决的问题</b>：{@code StateMachineStore} 接口第 1 条要求
 * 「CAS 以 expected 的<b>整值</b>为条件，不只看版本字段；版本相等但内容被并发改写时也必须拒收」。
 * 内存实现靠 {@code ConcurrentHashMap.compute} 拿整个槽比较，天然满足；
 * 落库以后如果 WHERE 只写 {@code version = ?}，那么「同版本、不同内容」的行（
 * 例如有人手工改过一列、或另一路写了同版本）会被当成合法基准，乐观锁退化成先到先得。</p>
 *
 * <p><b>做法</b>：给每行算一个覆盖全部业务列的 sha-256 摘要，取前 {@value #DIGEST_HEX_LENGTH} 位十六进制小写
 * （64 bit）存进 {@code row_digest} 列；CAS 谓词写成
 * {@code WHERE record_id = ? AND version = ? AND row_digest = ?}。
 * 三位一体的好处是：判定仍在一条语句内完成（保住「禁先查后改」的既有红线），
 * 而比较范围却覆盖整行——不必把十几个列全塞进 WHERE，也不必为「整值」再开一条查询。</p>
 *
 * <p><b>为什么取 16 位而不是全长</b>：本指纹不是防伪用途，而是<b>并发基准与自校验</b>。
 * 64 bit 下，「同 recordId 同 version 却撞到同一指纹」的概率与工程无关（真正的冲突源是内容变化，
 * 而内容一旦变化指纹必变）；16 个十六进制字符又恰好让它可以进 {@code VARCHAR(32)} 列、
 * 直接印在日志与证据表里而不撑爆行宽。全长 sha-256 在这里只增加噪声。</p>
 *
 * <p><b>计算输入是规范串</b>（{@code ExecutionRow#canonical()}）：列序固定、空值统一占位、
 * 文本位经 {@link JournalText} 转义。<b>不参与</b>计算的只有 {@code rowDigest} 自身
 * （否则自引用）与前代交给我们维护的 {@code created_at}/{@code updated_at}
 * （那两列由数据库时钟写，应用侧既读不到也不该参与基准）。</p>
 *
 * <p>记忆简语：版本锁「第几版」，指纹锁「是不是这一版」。</p>
 */
public final class RowDigester {

    /** 指纹保留长度（16 个十六进制位＝64 bit）。 */
    public static final int DIGEST_HEX_LENGTH = 16;

    /** 指纹形态尺（读侧与守卫共用，禁各处再写一份字面正则）。 */
    private static final String DIGEST_PATTERN = "[0-9a-f]{" + DIGEST_HEX_LENGTH + "}";

    /**
     * 建行过程中的占位指纹位（16 个 0）。
     *
     * <p>{@link ExecutionRow#of(ExecutionRecord)} 需要先用「不含指纹的 12 位」
     * 建一个临时行才能算出规范串，而 record 的构造期会校验指纹位形态（R-5）。
     * 与其把校验拆给两条路径，不如给一个<b>形态合法但必然与内容不符</b>的占位值：
     * 它保证临时行只能被 {@link ExecutionRow#withRecomputedDigest()} 立刻换成真指纹行，
     * 任何把这个占位值漏出去的行都会在读侧被 {@link #matches} 判为不可信——
     * 也就是说「忘记算指纹」这类缺陷的方向是<b>显式失败</b>，不是静默通过。</p>
     */
    public static final String PRE_WRITE_MARK = "0000000000000000";

    private RowDigester() {
    }

    /**
     * 计算行指纹。
     *
     * @param row 待算行（其 {@code rowDigest} 位被忽略）
     * @return 十六进制小写、长度恰为 {@value #DIGEST_HEX_LENGTH}
     */
    public static String digest(ExecutionRow row) {
        Objects.requireNonNull(row, "row");
        return sha256HexLower(row.canonical()).substring(0, DIGEST_HEX_LENGTH);
    }

    /**
     * 校验行的指纹位与其内容是否自洽。
     *
     * <p>{@code false} 只有三种成因：① 写侧绕过了本类（手工 UPDATE 未同步指纹列）；
     * ② 行被外部工具改过任一列；③ 规范串口径变了而库里是旧口径的行（跨代漂移）。
     * 三种都属「行不可信」，读侧一律不得当作正常记录返回。</p>
     */
    public static boolean matches(ExecutionRow row) {
        if (row == null) {
            return false;
        }
        String held = row.rowDigest();
        return held != null && held.matches(DIGEST_PATTERN) && held.equals(digest(row));
    }

    /** 指纹形态是否合法（不校验内容，供「行是否存在」早于「行是否可信」的分层判定）。 */
    public static boolean hasWellFormedDigest(String value) {
        return value != null && value.matches(DIGEST_PATTERN);
    }

    /**
     * 计算规范串的字节数（守卫用：规范串长度直接决定指纹的碰撞面与计算成本，超线要报）。
     *
     * <p>上限取值口径：单行规范串由 12 个业务段构成，标识位前代限 64 字符、摘要段前代限
     * {@code ErrorSummary.MAX_CODEPOINTS}，两者相加再加定界与数值位后仍远低于本上限，
     * 因此本上限是「结构异常告警线」而不是业务校验线。</p>
     */
    public static int canonicalBytes(ExecutionRow row) {
        return Objects.requireNonNull(row, "row").canonical().getBytes(StandardCharsets.UTF_8).length;
    }

    /** 规范串上限（现算依据见 {@link #canonicalBytes(ExecutionRow)} 注；本代单链最长路径下实测远低于此值）。 */
    public static final int CANONICAL_WARN_LIMIT = 1024;

    /** sha-256 十六进制小写（本包独立实现，禁跨包借工具面，避免把无关耦合带进持久层）。 */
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
            throw new IllegalStateException("SHA-256 不可用，行指纹无法计算", ex);
        }
    }
}
