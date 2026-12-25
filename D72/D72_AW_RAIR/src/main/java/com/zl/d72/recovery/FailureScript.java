package com.zl.d72.recovery;

import com.zl.d72.recovery.FailureNature;
import com.zl.d72.recovery.FailureSignal;
import com.zl.d72.recovery.FailureSite;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 故障剧本：一串按执行序到达的故障信号，供 {@link RecoveryRunner} 注入。
 *
 * <p>本类<b>不</b>决定「故障怎么产生」——那属端口与前代引擎；它只描述「第 n 次尝试观察到
 * 什么结论」，因此同一份剧本既能在单测里驱动账本，也能在演示探针里产出可核对的 trace。
 * 剧本本身是无副作用的值对象，可进证据件。</p>
 */
public final class FailureScript {

    private final String scriptId;
    private final String intent;
    private final List<FailureSignal> signals;

    private FailureScript(String scriptId, String intent, List<FailureSignal> signals) {
        this.scriptId = Objects.requireNonNull(scriptId, "scriptId");
        this.intent = Objects.requireNonNull(intent, "intent");
        this.signals = Collections.unmodifiableList(new ArrayList<>(signals));
        if (signals.isEmpty()) {
            throw new IllegalArgumentException("空剧本无意义（无故障即无恢复）");
        }
    }

    public static FailureScript of(String scriptId, String intent, FailureSignal... signals) {
        return new FailureScript(scriptId, intent, List.of(signals));
    }

    public static FailureScript of(String scriptId, String intent, List<FailureSignal> signals) {
        return new FailureScript(scriptId, intent, signals);
    }

    /**
     * 永久故障剧本：同一位置同一结论连打 {@code times} 次（签名完全相同）。
     *
     * <p>这是验「禁止无限循环」最狠的一类输入——每次失败都一模一样，任何靠「下次也许不同」
     * 的写法都会在这里露馅。</p>
     */
    public static FailureScript permanentFault(String scriptId, String intent, FailureSite site,
                                               FailureFamily family, FailureNature nature,
                                               String sourceEnum, int times) {
        List<FailureSignal> seq = new ArrayList<>(times);
        for (int i = 1; i <= times; i++) {
            seq.add(new FailureSignal(site, family, nature, i, sourceEnum, null));
        }
        return new FailureScript(scriptId, intent, seq);
    }

    public String scriptId() {
        return scriptId;
    }

    public String intent() {
        return intent;
    }

    public List<FailureSignal> signals() {
        return signals;
    }

    public int size() {
        return signals.size();
    }

    /** 剧本摘要（一行，供 trace 与证据件）。 */
    public String brief() {
        StringBuilder sb = new StringBuilder(scriptId).append("[").append(intent).append("] ");
        for (FailureSignal s : signals) {
            sb.append(s.brief()).append(" ; ");
        }
        return sb.toString().trim();
    }
}