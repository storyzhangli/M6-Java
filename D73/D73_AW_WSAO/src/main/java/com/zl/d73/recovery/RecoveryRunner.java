package com.zl.d73.recovery;

import com.zl.d73.recovery.FailureScript;
import com.zl.d73.recovery.FailureSignal;
import com.zl.d73.recovery.RecoveryDecision;
import com.zl.d73.recovery.RecoveryLedger;
import com.zl.d73.recovery.RecoveryRunReport;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 故障注入执行器：按剧本序把信号喂给账本，收口即停。
 *
 * <p>本类刻意极薄——不含任何判定逻辑，只做「取下一个信号 → 问账本 → 若收口则停」。
 * 判定全在 {@link RecoveryLedger}，策略全在 {@link RecoveryPolicy}。这样「达到上限后终止」
 * 的证据不会被执行器的隐式行为污染：报告里的步数、重放数、终止原因全部可回溯到账本计数。</p>
 *
 * <p>记忆简语：执行器只喂料，判与止都在账本。</p>
 */
public final class RecoveryRunner {

    private final RecoveryLedger ledger;

    public RecoveryRunner(RecoveryLedger ledger) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
    }

    /** 用前代契约预算建一个执行器（每次新建账本，跨运行零状态泄漏）。 */
    public static RecoveryRunner withContractBudget(LongSupplier ticker) {
        return new RecoveryRunner(RecoveryLedger.fromContract(ticker));
    }

    /** 跑一份剧本。 */
    public RecoveryRunReport run(FailureScript script) {
        Objects.requireNonNull(script, "script");
        List<RecoveryDecision> decisions = new ArrayList<>();
        RecoveryDecision last = null;
        boolean stoppedEarly = false;
        for (FailureSignal signal : script.signals()) {
            RecoveryDecision decision = ledger.decide(signal);
            decisions.add(decision);
            last = decision;
            if (decision.terminatesRun()) {
                stoppedEarly = true;
                break;
            }
        }
        if (last == null) {
            throw new IllegalStateException("剧本未产生任何决策: " + script.scriptId());
        }
        return new RecoveryRunReport(script, decisions, last, !stoppedEarly,
                ledger.counters(), ledger.trace(), ledger.stepLimit());
    }

    public RecoveryLedger ledger() {
        return ledger;
    }
}