package com.zl.d73.recovery;

import com.zl.d73.common.ResultCode;
import com.zl.d73.recovery.FailureFamily;
import com.zl.d73.recovery.FailureNature;
import com.zl.d73.recovery.FailureSite;

import java.util.Objects;

/**
 * 故障信号：策略表的唯一入参（除预算外不再接受任何其它判定输入）。
 *
 * @param site        故障位
 * @param family      故障族
 * @param nature      故障性质
 * @param attempt     该位<b>已经</b>执行的次数（1 起；即「刚失败的是第几次」）
 * @param sourceEnum  来源枚举字面（如 {@code ToolOutcome.BACKEND_FAIL}），供签名与排障溯源，
 *                    必须非空——空来源会让签名失去区分力，无进展检测形同虚设
 * @param note        补充说明（可空，禁携带正文与敏感 Prompt，只放标识类短串）
 */
public record FailureSignal(FailureSite site,
                            FailureFamily family,
                            FailureNature nature,
                            int attempt,
                            String sourceEnum,
                            String note,
                            ResultCode hintedCode) {

    /** 六件构造：无前代结果码提示（此时表内兜底码即收口码）。 */
    public FailureSignal(FailureSite site, FailureFamily family, FailureNature nature,
                         int attempt, String sourceEnum, String note) {
        this(site, family, nature, attempt, sourceEnum, note, null);
    }

    public FailureSignal {
        Objects.requireNonNull(site, "site");
        Objects.requireNonNull(family, "family");
        Objects.requireNonNull(nature, "nature");
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt 须从 1 起: " + attempt);
        }
        if (sourceEnum == null || sourceEnum.isBlank()) {
            throw new IllegalArgumentException("来源枚举字面不得为空（签名依赖它）");
        }
        if (note != null && note.length() > 96) {
            throw new IllegalArgumentException("note 过长（禁携带正文）: " + note.length());
        }
    }

    /** 携带前代结果码提示的副本（提示为空则原样返回，不新建对象）。 */
    public FailureSignal withHint(ResultCode code) {
        return code == null ? this : new FailureSignal(site, family, nature, attempt, sourceEnum, note, code);
    }

    /**
     * 收口结果码：<b>前代已给出的码优先</b>，其次才是策略表兜底码。
     *
     * <p>理由：同一族在前代可能有多个具体码（业务冲突族下「草稿冲突」{@code 4090} 与
     * 「草稿过期」{@code 4091}）。表按族给兜底码；若用兜底码覆盖前代已定的码，同一请求
     * 在两层会给出两个答案，违反跨层「结果与错误语义一致」。</p>
     */
    public ResultCode effectiveCode(ResultCode rowDefault) {
        return hintedCode != null ? hintedCode : Objects.requireNonNull(rowDefault, "rowDefault");
    }

    /**
     * 进展签名：只取「位＋族＋性质＋来源」四项，<b>刻意不含</b> attempt、note、时钟与提示码。
     *
     * <p>因为要判的是「这次重放到底有没有带来可观测变化」：只要四项全同，重放就是在
     * 原地打转，无论第几次、无论耗时多少。把 attempt 放进来会让签名永远不同，
     * 无进展检测立刻失效——这是本件最容易写错的一处，由 {@code LoopGuardTest} 钉住。</p>
     */
    public String signature() {
        return site.name() + "|" + family.name() + "|" + nature.name() + "|" + sourceEnum;
    }

    /** 同信号换 attempt 位（供脚本按执行序推进；提示码随信号走）。 */
    public FailureSignal withAttempt(int nextAttempt) {
        return new FailureSignal(site, family, nature, nextAttempt, sourceEnum, note, hintedCode);
    }

    /** 单行摘要（演示与 trace 同源取值位）。 */
    public String brief() {
        return site.name() + "/" + family.name() + "/" + nature.name() + "#" + attempt
                + "(" + sourceEnum + ")";
    }
}