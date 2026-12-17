package com.zl.d64.tool.draft;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 工单草稿幂等键派生（ <b>H24</b> 唯一实现，纯函数零依赖）。
 *
 * <p>键构成三段，顺序与分隔符均不可变：
 * {@code draft_key = SHA-256Hex(userId + '|' + faultCodeNorm + '|' + windowBucket)}。
 * 十六进制小写，定长 64。</p>
 *
 * <p><b>三段各自的裁决依据</b>：</p>
 * <ul>
 *   <li>{@code userId}：去重主体。<b>必填非空</b>且原样参与哈希（不 trim、不改大小写）——
 *       身份字段的大小写属调用方语义，服务端擅自归一会把两个不同身份折叠成一个，
 *       那是越权合并而非幂等。</li>
 *   <li>{@code faultCodeNorm}：{@code trim + toUpperCase(ROOT)}，空值折叠字面量
 *       {@link #FAULT_CODE_UNK}。归一是为把「同码不同写面」判为同一次故障；
 *       空值折叠成哨兵（而非留空串）保证三段<b>段数恒为三、每段非空</b>，
 *       配合 {@link #requireUserId} 对分隔符的封口，键空间不存在边界歧义。</li>
 *   <li>{@code windowBucket}：{@code floorDiv(epochSec, windowSeconds) * windowSeconds}，
 *       即左对齐到窗口起点。<b>窗口边界跳变属既定语义</b>（ 任务书 KP23 裁决），
 *       同一业务在相邻两窗口产生两行草稿是设计后果，不是缺陷。</li>
 * </ul>
 */
public final class IdempotencyKeyFactory {

    /** 故障码空值折叠哨兵（H24）。 */
    public static final String FAULT_CODE_UNK = "NA";

    /** 三段分隔符（不可变；换分隔符=换键=历史幂等全失效）。 */
    static final char SEGMENT_SEPARATOR = '|';

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private IdempotencyKeyFactory() {
    }

    /** 故障码归一：null/空白 -> NA；否则 trim 后按 ROOT 大写。 */
    public static String normalizeFaultCode(String raw) {
        if (raw == null) {
            return FAULT_CODE_UNK;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? FAULT_CODE_UNK : trimmed.toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * 窗口桶：左对齐到窗口起点。
     *
     * @param epochSecond   Unix 秒（允许负值：floorDiv 而非整除截断，禁 -1 秒落进 0 窗口）
     * @param windowSeconds 窗口长度秒，须 &gt; 0
     */
    public static long windowBucket(long epochSecond, long windowSeconds) {
        if (windowSeconds <= 0L) {
            throw new IllegalArgumentException("windowSeconds 须为正: " + windowSeconds);
        }
        return Math.floorDiv(epochSecond, windowSeconds) * windowSeconds;
    }

    /** 三段原文拼接（未哈希），单测据此核对键构成而非只看摘要。 */
    public static String canonicalSegmentString(String userId, String faultCodeRaw,
                                                long epochSecond, long windowSeconds) {
        return requireUserId(userId) + SEGMENT_SEPARATOR
                + normalizeFaultCode(faultCodeRaw) + SEGMENT_SEPARATOR
                + windowBucket(epochSecond, windowSeconds);
    }

    /** 派生 64 位十六进制小写幂等键（H24 缺省路径 L2）。 */
    public static String deriveDraftKey(String userId, String faultCodeRaw,
                                        long epochSecond, long windowSeconds) {
        return sha256HexLower(canonicalSegmentString(userId, faultCodeRaw, epochSecond, windowSeconds));
    }

    /**
     * userId 非空校验（<b>H24</b>：必填）。返回原样值，不做任何归一。
     *
     * <p><b>碰撞面封口</b>：段分隔符 {@code |} 出现在 userId 内时，三段拼接会退化——
     * 例如 {@code ("A|B", "", 100)} 与 {@code ("A", "B|", 100)} 在空串不折叠的写法下
     * 会拼出同一串，两个不同业务共享一个幂等键（=错误去重，比不去重更危险）。
     * 本实现另有一层防护（{@code faultCode} 空值折叠为 NA 后段数恒定），
     * 但仍对 userId 含 {@code |} 显式拒绝：身份字段含控制符属调用方异常，须 fail-closed
     * 而非替它猜测边界。</p>
     */
    public static String requireUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 必填非空（幂等主体缺失时禁派生键）");
        }
        if (userId.indexOf(SEGMENT_SEPARATOR) >= 0) {
            throw new IllegalArgumentException("userId 含段分隔符 '|'，会使三段拼接产生键碰撞，禁入键");
        }
        return userId;
    }

    /**
     * 调用方自持幂等键（L1 显式覆盖路径）的取值校验：原样作 {@code draft_key}，
     * 但必须落在安全字符集与长度内——列宽 {@code VARCHAR(128)} 且禁空白/控制字符，
     * 否则 MySQL {@code CHAR} 补空或首尾空白会让「同键不同值」的等值判定失真。
     */
    public static String requireExplicitKey(String requestKey) {
        if (requestKey == null || requestKey.isBlank()) {
            throw new IllegalArgumentException("requestKey 显式幂等键不可为空");
        }
        if (requestKey.length() > 128) {
            throw new IllegalArgumentException("requestKey 超长（>128）: " + requestKey.length());
        }
        for (int i = 0; i < requestKey.length(); i++) {
            char c = requestKey.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == ':' || c == '.';
            if (!ok) {
                throw new IllegalArgumentException("requestKey 含非法字符（位置 " + i + "）");
            }
        }
        return requestKey;
    }

    /** SHA-256 十六进制小写（JDK 原生，禁引入额外摘要依赖）。 */
    public static String sha256HexLower(String text) {
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用（JCE 环境异常）", e);
        }
        char[] out = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int v = digest[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }
}