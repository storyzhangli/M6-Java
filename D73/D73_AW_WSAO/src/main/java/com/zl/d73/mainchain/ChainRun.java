package com.zl.d73.mainchain;

import com.zl.d73.mainchain.ChainIntent;
import com.zl.d73.mainchain.ChainStage;
import com.zl.d73.mainchain.ChainVerdict;
import com.zl.d73.mainchain.StageOutcome;
import com.zl.d73.mainchain.StageTrace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 一次主链运行的结果快照（不可变）。
 *
 * <p><b>构造期即完成一致性核对</b>，而不是留给调用方自己判读：四条阶段记录、序号严格递增且等于
 * 声明序、{@code verdict} 的终止阶段必须与「最后一条已执行记录」的阶段相同、
 * 非 {@link ChainVerdict#ANSWERED} 结论禁携带答案文本。这几条一旦能在构造期被打破，
 * 「链说它走到了哪一步」就重新变得可信——本代要防的正是
 * 「结论写着已回答、阶段记录里生成阶段却是未达」这类自相矛盾的交付物。</p>
 *
 * <p>本类<b>不持有</b>主体、Prompt、上下文原文或检索命中列表：
 * 只有结论、阶段记录、答案文本与意图。原因见 {@link StageTrace} 的白名单说明——
 * 观测面留一个自由文本位，就永远需要一条脱敏规则，而规则会漏。</p>
 */
public final class ChainRun {

    private final String chainId;
    private final String sessionId;
    private final List<StageTrace> traces;
    private final ChainVerdict verdict;
    private final ChainIntent intent;
    private final String answer;
    private final long totalMillis;

    ChainRun(String chainId, String sessionId, List<StageTrace> traces, ChainVerdict verdict,
             ChainIntent intent, String answer, long totalMillis) {
        this.chainId = Objects.requireNonNull(chainId, "chainId");
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.verdict = Objects.requireNonNull(verdict, "verdict");
        this.intent = intent;
        this.answer = answer;
        this.totalMillis = totalMillis;
        List<StageTrace> copy = List.copyOf(Objects.requireNonNull(traces, "traces"));
        if (copy.size() != ChainStage.count()) {
            throw new IllegalArgumentException("阶段记录数须恒等于阶段数: " + copy.size());
        }
        for (int i = 0; i < copy.size(); i++) {
            StageTrace t = copy.get(i);
            if (t.stage() != ChainStage.values()[i]) {
                throw new IllegalArgumentException("阶段记录顺序与声明序不符: 位置" + i + " 实为 " + t.stage());
            }
            if (t.sequence() != i + 1) {
                throw new IllegalArgumentException("阶段序号不连续: 位置" + i + " 实为 " + t.sequence());
            }
            if (!t.consistent()) {
                throw new IllegalArgumentException("阶段记录自相矛盾（端口调用位与结论不一致）: " + t.stage());
            }
        }
        this.traces = copy;
        ChainStage lastExecuted = null;
        for (StageTrace t : copy) {
            if (t.outcome().isExecuted()) {
                lastExecuted = t.stage();
            }
        }
        if (lastExecuted == null) {
            throw new IllegalArgumentException("至少链首阶段应已执行: " + chainId);
        }
        // 结论的定型阶段必须真的被执行过（PORT_FAILURE 属阶段无关，terminalStage 为 null 时跳过核对）
        ChainStage terminal = verdict.terminalStage();
        if (terminal != null && terminal.index() > lastExecuted.index()) {
            throw new IllegalArgumentException("结论定型阶段未执行: "
                    + verdict + " 定型于 " + terminal + " 最后执行为 " + lastExecuted);
        }
        if (verdict.isAnswered() != (answer != null && !answer.isBlank())) {
            throw new IllegalArgumentException("答案文本与结论不匹配: " + verdict);
        }
        if (intent != null && terminal != null && intent == ChainIntent.KNOWLEDGE_QA
                && terminal.index() < ChainStage.INTENT_CLASSIFY.index()) {
            throw new IllegalArgumentException("意图与结论阶段矛盾: " + verdict + " 却带 KNOWLEDGE_QA");
        }
        if (intent != null && executedStages().isEmpty()) {
            throw new IllegalArgumentException("意图存在但无已执行阶段: " + chainId);
        }
        if (intent != null && !executed(ChainStage.INTENT_CLASSIFY)) {
            throw new IllegalArgumentException("意图只能在分类阶段执行后出现: " + chainId);
        }
    }

    /** 链实例标识。 */
    public String chainId() {
        return chainId;
    }

    /** 会话标识（并发无串线断言的归属位）。 */
    public String sessionId() {
        return sessionId;
    }

    /** 业务结论（唯一对外语义位）。 */
    public ChainVerdict verdict() {
        return verdict;
    }

    /** 收敛后的意图；校验阶段即止时为 {@code null}。 */
    public ChainIntent intent() {
        return intent;
    }

    /** 答案文本（仅 {@link ChainVerdict#ANSWERED} 非空）。 */
    public String answer() {
        return answer;
    }

    /** 全链耗时（由注入时钟计算）。 */
    public long totalMillis() {
        return totalMillis;
    }

    /** 四条阶段记录（不可变副本，声明序）。 */
    public List<StageTrace> traces() {
        return traces;
    }

    /** 阶段序列（时序图与文档同源取值位：恒为四值固定序）。 */
    public List<ChainStage> stageSequence() {
        List<ChainStage> out = new ArrayList<>(traces.size());
        for (StageTrace t : traces) {
            out.add(t.stage());
        }
        return Collections.unmodifiableList(out);
    }

    /** 已执行的阶段（按声明序）。 */
    public List<ChainStage> executedStages() {
        List<ChainStage> out = new ArrayList<>(traces.size());
        for (StageTrace t : traces) {
            if (t.outcome().isExecuted()) {
                out.add(t.stage());
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** 取某阶段结论。 */
    public StageOutcome outcomeOf(ChainStage stage) {
        for (StageTrace t : traces) {
            if (t.stage() == stage) {
                return t.outcome();
            }
        }
        throw new IllegalArgumentException("阶段记录缺失: " + stage);
    }

    /** 某阶段是否执行过。 */
    public boolean executed(ChainStage stage) {
        return outcomeOf(stage).isExecuted();
    }

    /** 端口实际被调用次数（顺序与零副作用断言的计数源，≤4）。 */
    public int portCallCount() {
        int n = 0;
        for (StageTrace t : traces) {
            if (t.portInvoked()) {
                n++;
            }
        }
        return n;
    }

    /** 检索命中数（未走到检索阶段为 0）。 */
    public int hitCount() {
        for (StageTrace t : traces) {
            if (t.stage() == ChainStage.RAG_RETRIEVE) {
                return t.hitCount();
            }
        }
        return 0;
    }

    /** 生成阶段耗时（未执行为 0）。 */
    public long generationMillis() {
        for (StageTrace t : traces) {
            if (t.stage() == ChainStage.ANSWER_GENERATE) {
                return t.latencyMillis();
            }
        }
        return 0L;
    }

    /** 单行轨迹（进日志与演示输出，无自由文本、无敏感位）。 */
    public String trace() {
        StringBuilder sb = new StringBuilder(128);
        sb.append("chain=").append(chainId).append(" verdict=").append(verdict.name());
        for (StageTrace t : traces) {
            sb.append(" | ").append(t.sequence()).append(':').append(t.stage().name())
                    .append('=').append(t.outcome().name());
            if (t.reasonCode() != null) {
                sb.append('/').append(t.reasonCode());
            }
            if (t.outcome().isExecuted()) {
                sb.append('(').append(t.latencyMillis()).append("ms");
                if (t.stage() == ChainStage.RAG_RETRIEVE) {
                    sb.append(",hit=").append(t.hitCount());
                }
                sb.append(')');
            }
        }
        return sb.toString();
    }
}
