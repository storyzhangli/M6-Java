package com.zl.d70.recovery;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 恢复层测试夹具（支撑件，不含断言）。
 *
 * <p>时钟一律注入且<b>只</b>喂给耗时位：本夹具的 ticker 每调用一次推进 1，
 * 因此任何把时钟混进判定的写法都会让「同输入同输出」断言当场红。</p>
 */
final class RecoveryFixtures {

    private RecoveryFixtures() {
    }

    /** 单调推进的注入时钟（仅耗时位）。 */
    static LongSupplier ticker() {
        AtomicLong clock = new AtomicLong();
        return clock::incrementAndGet;
    }

    /** 按前代契约建账本。 */
    static RecoveryLedger ledger() {
        return RecoveryLedger.fromContract(ticker());
    }

    /** 自定义步限账本（用于验全局护栏）。 */
    static RecoveryLedger ledgerWithStepLimit(int stepLimit) {
        return new RecoveryLedger(RecoveryLedger.contractBudgets(), stepLimit, ticker());
    }

    /** 把某位预算改大（负向夹具：证明步限闸独立于预算，不靠预算收口）。 */
    static Map<FailureSite, RecoveryBudget> budgetsWith(FailureSite site, int maxAttempts) {
        Map<FailureSite, RecoveryBudget> m = new EnumMap<>(FailureSite.class);
        m.putAll(RecoveryLedger.contractBudgets());
        m.put(site, new RecoveryBudget(site, maxAttempts, "test-fixture"));
        return m;
    }

    static FailureSignal signal(FailureSite site, FailureFamily family, FailureNature nature,
                                int attempt, String source) {
        return new FailureSignal(site, family, nature, attempt, source, null);
    }

    /** 同一信号按执行序连发（永久故障）。 */
    static FailureScript repeated(FailureSite site, FailureFamily family, FailureNature nature,
                                  String source, int times) {
        return FailureScript.permanentFault("RPT-" + site.name() + "-" + family.name() + "-"
                + nature.name(), "同一结论连发", site, family, nature, source, times);
    }
}