package com.zl.d70.approval.flow;

import com.zl.d70.tool.draft.IdempotencyKeyFactory;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 驳回理由的<b>摘要位</b>——「保留理由」与「不把理由正文写进审计」这两条要求的交汇点。
 *
 * <p><b>需求为什么要留理由</b>：驳回是人侧有权行为，事后必须能回答「当时依据什么判的」，
 * 否则审批台账只剩「有人按了一下」，权责无法回溯（同库表 {@code reason_code} 列的设计动机）。</p>
 *
 * <p><b>为什么不能存原文</b>：审计行会被查询、导出、进日志，还可能进监控采样。
 * 人工驳回理由常含设备现场描述、客户原话，甚至被粘贴进来的 Prompt 片段——
 * 一旦入审计表，等于开了一条「以查台账为名读业务正文」的后门。
 * 本线既有同型处置见 D65「执行记录不存不必要的敏感 Prompt」（{@code ExecutionRecord}
 * 对 {@code ErrorSummary} 的码点上限约束）与 {@code WorkflowRun#trace()} 的锚值禁入注记。</p>
 *
 * <p><b>本位的语义</b>：三个数——原文长度、原文码点数、12 位十六进制摘要——
 * 足以证明「理由存在、当时是什么长度、今天有没有被人改写」，而不复现任何内容。
 * 要复核原文只能回到工单系统，不能回到审计表。</p>
 *
 * <p><b>摘要构造复用既有唯一事实源</b>：走 {@link IdempotencyKeyFactory#sha256HexLower(String)}，
 * 加 {@value #DOMAIN} 域前缀防止「同一字符串在别的用途上撞出同一摘要」被误当证据。
 * 本类不自造哈希实现。</p>
 *
 * <p><b>结构上就装不下原文</b>：{@code digest} 分量被 {@value #DIGEST_MAX_LENGTH} 字符上限锁死，
 * 因此不存在「把理由原文塞进摘要位」的写法（由 {@code ApprovalFlowGuardTest} 反射核对分量集）。</p>
 */
public record ApprovalReasonDigest(int rawLength, int codePoints, String digest) {

    /** 摘要域前缀（哈希输入的一部分，禁改：改了历史摘要全部对不上）。 */
    public static final String DOMAIN = "APPROVAL_REASON|";

    /** 摘要位最大长度（前缀标签 3 ＋ 12 位十六进制）。 */
    public static final int DIGEST_MAX_LENGTH = 16;

    /** 无理由时的占位摘要（长度与码点均为 0）。 */
    public static final String NO_DIGEST = "-";

    /** 空理由常量（复用此实例，避免每次分配）。 */
    public static final ApprovalReasonDigest EMPTY = new ApprovalReasonDigest(0, 0, NO_DIGEST);

    public ApprovalReasonDigest {
        Objects.requireNonNull(digest, "digest 不可为空（无理由请用 EMPTY）");
        if (rawLength < 0) {
            throw new IllegalArgumentException("rawLength 须 >= 0: " + rawLength);
        }
        if (codePoints < 0) {
            throw new IllegalArgumentException("codePoints 须 >= 0: " + codePoints);
        }
        if (digest.length() > DIGEST_MAX_LENGTH) {
            throw new IllegalArgumentException("摘要位上限 " + DIGEST_MAX_LENGTH + " 字符，实取 "
                    + digest.length() + "（禁把原文写进本位）");
        }
        if (rawLength == 0 && !NO_DIGEST.equals(digest)) {
            throw new IllegalArgumentException("无原文却带摘要，属来源不明: " + digest);
        }
        if (rawLength > 0 && NO_DIGEST.equals(digest)) {
            throw new IllegalArgumentException("有原文却无摘要，理由不可回溯");
        }
        if (rawLength > 0 && codePoints > rawLength) {
            throw new IllegalArgumentException("码点数不可能大于字符数: cp=" + codePoints
                    + " len=" + rawLength);
        }
    }

    /**
     * 由理由原文构造摘要位。
     *
     * <p>{@code null} 与全空白一律收敛为 {@link #EMPTY}（不是「理由为空串」，
     * 而是「本次未提供理由」——两者在台账上都是空，但入参语义不同，故显式区分于空串长度 0）。</p>
     *
     * @param raw 人工填写的驳回／批准理由，可为空
     * @return 摘要位（长度、码点数、12 位摘要）
     */
    public static ApprovalReasonDigest of(String raw) {
        if (raw == null || raw.isBlank()) {
            return EMPTY;
        }
        String trimmed = raw.trim();
        String full = IdempotencyKeyFactory.sha256HexLower(DOMAIN + trimmed);
        return new ApprovalReasonDigest(trimmed.length(),
                trimmed.codePointCount(0, trimmed.length()),
                "rd-" + full.substring(0, 12));
    }

    /** 本次操作是否携带了理由文本（不返回内容）。 */
    public boolean hasText() {
        return rawLength > 0;
    }

    /** 字节数（供「审计行不膨胀」核对，仍不含原文）。 */
    public int utf8BytesOfLengthFieldOnly() {
        return Integer.BYTES * 2 + digest.getBytes(StandardCharsets.UTF_8).length;
    }

    /** 台账展示形态（定长，禁含原文）。 */
    public String describe() {
        return "len=" + rawLength + ",cp=" + codePoints + "," + digest;
    }
}
