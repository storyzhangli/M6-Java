package com.zl.d73.resumable;

import com.zl.d73.tool.draft.IdempotencyKeyFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * 幂等键审计：把「键到底稳不稳」从一次性断言变成可反复运行的回归件。
 *
 * <p><b>为什么本代要补这一件</b>：{@code IdempotencyKeyFactory} 的单测（H24 在册）验证的是
 * 「实现符合设计」。恢复语境下问的是另一件事——<b>重启后拿同一份业务输入，还会不会算出同一把键</b>。
 * 两者结论相同但成因不同：前者错在算法，后者错在调用方少传了一段（比如把 epoch 传成
 * 当前秒而非记录落库秒）。窗口桶会把后者放大成「跨桶必不同键」，于是重启一次就多一张草稿，
 * 而单测全绿。本审计就是专门盯这一类「实现没错、用法会错」的形状。</p>
 *
 * <p><b>纯函数、零状态、不碰存储</b>：只调用工厂的公开方法，不复算 SHA-256、不复制三段拼接
 * （分隔符 {@code |} 在工厂内是包私有，本类刻意不跨包取用，改为通过
 * {@link IdempotencyKeyFactory#canonicalSegmentString} 的公开出口核对段构成）。</p>
 *
 * <p>记忆简语：工厂管怎么算，审计管还能不能算回同一把。</p>
 */
public final class IdempotencyKeyAudit {

    /** 单条核对结论。 */
    public record Finding(String check, String expected, String actual, boolean pass) {

        /** 导出行。 */
        public String line() {
            return check + "|" + expected + "|" + actual + "|" + (pass ? "PASS" : "FAIL");
        }
    }

    /** 导出表头。 */
    public static String header() {
        return "核对项|期望|实测|结论";
    }

    /** 核对项数量（尺用）。 */
    public static int checkCount() {
        return 11;
    }

    /**
     * 运行全量核对。
     *
     * @param userId        去重主体（正常态样本，如 {@code u_audit}）
     * @param faultCodeRaw  故障码原样输入（用于验归一）
     * @param epochSecond   记录落库秒（窗口桶左端）
     * @param windowSeconds 窗口长度秒（须为正，否则只验拒绝方向）
     * @param explicitKey   调用方自持键样本（可为 {@code null}）
     */
    public static List<Finding> run(String userId,
                                    String faultCodeRaw,
                                    long epochSecond,
                                    long windowSeconds,
                                    String explicitKey) {
        List<Finding> out = new ArrayList<>(checkCount());
        String uid = (userId == null || userId.isBlank()) ? "u_audit" : userId;
        long win = windowSeconds <= 0L ? 3600L : windowSeconds;
        long base = epochSecond <= 0L ? 1_766_000_000L : epochSecond;

        // C-01 派生键形态：64 位十六进制小写。
        String k1 = IdempotencyKeyFactory.deriveDraftKey(uid, faultCodeRaw, base, win);
        out.add(new Finding("C-01 键形为64位小写hex", "64/hex/lower",
                k1.length() + "/" + (k1.matches("[0-9a-f]{64}") ? "hex" : "非hex"), isHex64Lower(k1)));

        // C-02 同输入稳定：两次调用必得同键（重启复原性的最小形状）。
        String k2 = IdempotencyKeyFactory.deriveDraftKey(uid, faultCodeRaw, base, win);
        out.add(new Finding("C-02 同输入同键", "相等", k1.equals(k2) ? "相等" : "不等", k1.equals(k2)));

        // C-03 段数恒为三（每段非空，边界无歧义）。
        String canonical = IdempotencyKeyFactory.canonicalSegmentString(uid, faultCodeRaw, base, win);
        int segs = canonical.split("\\|", -1).length;
        boolean segNonBlank = true;
        for (String s : canonical.split("\\|", -1)) {
            if (s.isEmpty()) {
                segNonBlank = false;
            }
        }
        out.add(new Finding("C-03 三段且每段非空", "3/无空段", segs + "/" + (segNonBlank ? "无空段" : "含空段"),
                segs == 3 && segNonBlank));

        // C-04 故障码大小写归一（同码不同写面判为同一次故障）。
        String kLower = IdempotencyKeyFactory.deriveDraftKey(uid, lowerCopy(faultCodeRaw), base, win);
        out.add(new Finding("C-04 故障码大小写归一", "同键", k1.equals(kLower) ? "同键" : "异键",
                k1.equals(kLower)));

        // C-05 空故障码折叠为哨兵（禁留空段）。
        String kBlank = IdempotencyKeyFactory.deriveDraftKey(uid, "   ", base, win);
        boolean sentry = IdempotencyKeyFactory.canonicalSegmentString(uid, "   ", base, win)
                .contains("|" + IdempotencyKeyFactory.FAULT_CODE_UNK + "|");
        out.add(new Finding("C-05 空故障码折叠NA", "含／NA／", sentry ? "含" : "不含",
                sentry && kBlank != null && !kBlank.equals(k1)));

        // C-06 跨窗口桶必不同键（既定语义，本审计只登记不自愈）。
        String kNext = IdempotencyKeyFactory.deriveDraftKey(uid, faultCodeRaw, base + win, win);
        out.add(new Finding("C-06 跨桶异键（设计后果）", "不等", k1.equals(kNext) ? "相等" : "不等",
                !k1.equals(kNext)));

        // C-07 同桶内必同键（左对齐，桶内抖动不得换键）。
        String kInBucket = IdempotencyKeyFactory.deriveDraftKey(uid, faultCodeRaw,
                IdempotencyKeyFactory.windowBucket(base, win) + Math.max(1L, win / 2L), win);
        out.add(new Finding("C-07 桶内同键", "相等", k1.equals(kInBucket) ? "相等" : "不等",
                k1.equals(kInBucket)));

        // C-08 桶起点左对齐（floor 语义，负秒不落入 0 窗）。
        long bucket = IdempotencyKeyFactory.windowBucket(base, win);
        boolean aligned = base - bucket >= 0L && base - bucket < win;
        out.add(new Finding("C-08 桶左对齐", "0<=偏移<窗口", String.valueOf(base - bucket), aligned));

        // C-09 userId 含段分隔符必须拒（防键碰撞优于防失败）。
        boolean pipeRejected = throwsIAE(() -> IdempotencyKeyFactory.deriveDraftKey(
                "bad|uid", faultCodeRaw, base, win));
        out.add(new Finding("C-09 userId含竖线被拒", "抛", pipeRejected ? "已抛" : "未抛", pipeRejected));

        // C-10 空 userId 必须拒（主体缺失禁派生）。
        boolean emptyRejected = throwsIAE(() -> IdempotencyKeyFactory.deriveDraftKey(
                " ", faultCodeRaw, base, win));
        out.add(new Finding("C-10 空userId被拒", "抛", emptyRejected ? "已抛" : "未抛", emptyRejected));

        // C-11 显式键字符域与长度封口（列宽 128，非法字符必拒）。
        String sample = (explicitKey == null || explicitKey.isBlank()) ? "req-01_A.b:c" : explicitKey;
        boolean okShape = !throwsIAE(() -> IdempotencyKeyFactory.requireExplicitKey(sample));
        boolean badCharRejected = throwsIAE(() -> IdempotencyKeyFactory.requireExplicitKey("bad key"));
        boolean overLongRejected = throwsIAE(() -> IdempotencyKeyFactory.requireExplicitKey("x".repeat(129)));
        out.add(new Finding("C-11 显式键字符域封口", "合法放行/空白与超长拒",
                (okShape ? "放行" : "误拒") + "/" + (badCharRejected ? "空白拒" : "漏拒")
                        + "/" + (overLongRejected ? "超长拒" : "漏拒"),
                okShape && badCharRejected && overLongRejected));

        return List.copyOf(out);
    }

    /** 违例清单（空表＝全通过）。 */
    public static List<String> failures(List<Finding> findings) {
        List<String> bad = new ArrayList<>();
        for (Finding f : findings) {
            if (!f.pass()) {
                bad.add(f.check() + "：期望 " + f.expected() + "，实测 " + f.actual());
            }
        }
        return List.copyOf(bad);
    }

    /** Markdown 表格导出（文档与证据件共用）。 */
    public static String exportMarkdown(String userId, String faultCodeRaw, long epochSecond,
                                        long windowSeconds, String explicitKey) {
        List<Finding> findings = run(userId, faultCodeRaw, epochSecond, windowSeconds, explicitKey);
        StringBuilder sb = new StringBuilder();
        String[] cols = header().split("\\|");
        sb.append("| ").append(String.join(" | ", cols)).append(" |\n");
        sb.append("|").append("---|".repeat(cols.length)).append("\n");
        for (Finding f : findings) {
            sb.append("| ").append(String.join(" | ", f.line().split("\\|"))).append(" |\n");
        }
        List<String> bad = failures(findings);
        sb.append("\n审计结论：").append(bad.isEmpty()
                ? "PASS（核对 " + findings.size() + " 项，违例 0 项）"
                : "FAIL（核对 " + findings.size() + " 项，违例 " + bad.size() + " 项）").append("\n");
        for (String b : bad) {
            sb.append("- 违例：").append(b).append("\n");
        }
        return sb.toString();
    }

    private static boolean isHex64Lower(String s) {
        return s != null && s.length() == 64 && s.matches("[0-9a-f]{64}");
    }

    private static String lowerCopy(String raw) {
        return raw == null ? null : raw.toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean throwsIAE(Runnable r) {
        try {
            r.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private IdempotencyKeyAudit() {
    }
}