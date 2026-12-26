package com.zl.d73.mainchain;

import com.zl.d73.mainchain.ScriptedChainPorts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 主链顺序与短路测试（任务书验收项①：用固定输入验证各步骤顺序）。
 *
 * <p>断言分两层：一层看 {@link ChainRun} 的观测记录，一层看 {@link ScriptedChainPorts}
 * 自己的调用账。后者是关键——只断言结论会漏掉「结论说没执行、实际执行了」这类假绿，
 * 而调用账是端口侧的第一手证据。</p>
 *
 * <p>时钟走注入步进器（每取一次加 1 毫秒），使耗时成为可断言的确定值而非真实毫秒噪声。</p>
 */
class DeterministicMainChainOrderingTest {

    /** 步进时钟：每次调用前进 1 毫秒（1_000_000 纳秒），使耗时成为可断言的确定值。 */
    private static DeterministicMainChain chain(ScriptedChainPorts ports) {
        AtomicLong counter = new AtomicLong();
        return new DeterministicMainChain(ports, () -> counter.getAndAdd(1_000_000L));
    }

    private static ChainRequest request() {
        return new ChainRequest("chain-1", "session-1", ScriptedChainPorts.QUESTION,
                "VM-850", "E-12", 5);
    }

    @Test
    @DisplayName("O-01 全链直通时端口调用顺序恒等于阶段声明序")
    void invokedInDeclaredOrder() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath();
        ChainRun run = chain(ports).run(request());

        assertEquals(ScriptedChainPorts.declaredOrder(), ports.invocations(),
                "端口调用序必须与 ChainStage.values() 完全一致");
        assertEquals(List.of(ChainStage.INPUT_VALIDATE, ChainStage.INTENT_CLASSIFY,
                ChainStage.RAG_RETRIEVE, ChainStage.ANSWER_GENERATE), run.stageSequence());
        assertEquals(ChainVerdict.ANSWERED, run.verdict());
    }

    @Test
    @DisplayName("O-02 每阶段至多一次端口调用（本代不自动重试）")
    void eachStageCalledAtMostOnce() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath();
        chain(ports).run(request());

        for (ChainStage stage : ChainStage.values()) {
            assertEquals(1, ports.times(stage), "阶段被重复调用: " + stage);
        }
    }

    @Test
    @DisplayName("O-03 观测记录恒为四条且序号连续递增")
    void traceAlwaysHasFourRows() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath();
        ChainRun run = chain(ports).run(request());

        List<StageTrace> traces = run.traces();
        assertEquals(ChainStage.count(), traces.size());
        for (int i = 0; i < traces.size(); i++) {
            assertEquals(i + 1, traces.get(i).sequence());
            assertEquals(ChainStage.values()[i], traces.get(i).stage());
        }
    }

    @Test
    @DisplayName("O-04 校验拒绝时后三阶段未达且端口零调用")
    void validateRejectionStopsChainWithoutDownstreamCalls() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .validation(ChainPorts.ValidationTicket.reject(
                        ChainPorts.ValidationVerdict.INPUT_TOO_LONG, "QUESTION_TOO_LONG"));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.INPUT_REJECTED, run.verdict());
        assertEquals(StageOutcome.REJECTED, run.outcomeOf(ChainStage.INPUT_VALIDATE));
        for (ChainStage stage : List.of(ChainStage.INTENT_CLASSIFY, ChainStage.RAG_RETRIEVE,
                ChainStage.ANSWER_GENERATE)) {
            assertEquals(StageOutcome.NOT_REACHED, run.outcomeOf(stage), "阶段应为未达: " + stage);
            assertEquals(0, ports.times(stage), "阶段端口不应被调用: " + stage);
        }
        assertEquals(1, run.portCallCount());
        assertEquals(1, ports.invocations().size());
    }

    @Test
    @DisplayName("O-05 意图分流时检索与生成均未执行")
    void intentHandoffSkipsRetrievalAndGeneration() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .intent(ChainPorts.IntentDecision.handoffTool("RULE_HIT"));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.HANDOFF_TOOL, run.verdict());
        assertEquals(ChainIntent.TOOL_LOOKUP, run.intent());
        assertFalse(ports.invoked(ChainStage.RAG_RETRIEVE));
        assertFalse(ports.invoked(ChainStage.ANSWER_GENERATE));
        assertEquals(2, run.portCallCount());
    }

    @Test
    @DisplayName("O-06 空检索时生成阶段未执行（零模型调用的链上证据）")
    void emptyRetrievalSkipsGeneration() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .retrieval(ChainPorts.RetrievalSlice.empty());
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.NO_EVIDENCE, run.verdict());
        assertEquals(StageOutcome.EMPTY, run.outcomeOf(ChainStage.RAG_RETRIEVE));
        assertEquals(StageOutcome.NOT_REACHED, run.outcomeOf(ChainStage.ANSWER_GENERATE));
        assertEquals(0, ports.times(ChainStage.ANSWER_GENERATE));
    }

    @Test
    @DisplayName("O-07 检索被拒时生成阶段未执行")
    void deniedRetrievalSkipsGeneration() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .retrieval(ChainPorts.RetrievalSlice.denied());
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.SCOPE_DENIED, run.verdict());
        assertEquals(0, ports.times(ChainStage.ANSWER_GENERATE));
        assertEquals(3, run.portCallCount());
    }

    @Test
    @DisplayName("O-08 阶段耗时来自注入时钟而非真实时间")
    void latencyComesFromInjectedTicker() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath();
        ChainRun run = chain(ports).run(request());

        for (StageTrace t : run.traces()) {
            if (t.outcome().isExecuted() && t.stage() != ChainStage.ANSWER_GENERATE) {
                assertEquals(1L, t.latencyMillis(),
                        "步进时钟下每阶段耗时须恰为 1 毫秒: " + t.stage());
            }
        }
        assertTrue(run.totalMillis() > 0L);
    }

    @Test
    @DisplayName("O-09 端口调用计数与运行记录中的端口位一致")
    void portCallCountMatchesInvocationLedger() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath();
        DeterministicMainChain engine = chain(ports);
        ChainRun run = engine.run(request());

        assertEquals(ports.invocations().size(), run.portCallCount());
        assertEquals(1L, engine.runs());
        assertEquals(1L, engine.answeredCount());
    }

    @Test
    @DisplayName("O-10 端口返回 null 时仍产出四阶段记录并收敛为端口异常结论")
    void nullPortResultIsNotSilentlyPassed() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath().nullAt(ChainStage.INTENT_CLASSIFY);
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainStage.count(), run.traces().size());
        assertEquals(ChainVerdict.PORT_FAILURE, run.verdict());
        assertEquals(StageOutcome.BACKEND_UNAVAILABLE, run.outcomeOf(ChainStage.INTENT_CLASSIFY));
        assertFalse(ports.invoked(ChainStage.RAG_RETRIEVE));
        assertFalse(ports.invoked(ChainStage.ANSWER_GENERATE));
    }

    @Test
    @DisplayName("O-11 生成阶段耗时优先取端口给出值（不重复计时）")
    void generationLatencyTakenFromPort() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .answer(ChainPorts.AnswerSlice.generated("答案", 42L, false));
        ChainRun run = chain(ports).run(request());

        assertEquals(42L, run.generationMillis());
        assertEquals("答案", run.answer());
    }

    @Test
    @DisplayName("O-12 未达阶段的三条零位（端口位/耗时/计数）由记录类型强制")
    void notReachedRowsAreAllZero() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .retrieval(ChainPorts.RetrievalSlice.empty());
        ChainRun run = chain(ports).run(request());

        StageTrace gen = run.traces().get(ChainStage.ANSWER_GENERATE.index());
        assertFalse(gen.portInvoked());
        assertEquals(0L, gen.latencyMillis());
        assertEquals(0, gen.hitCount());
        assertEquals("RETRIEVE_EMPTY", gen.reasonCode());
    }

    @Test
    @DisplayName("O-13 系统时钟装配可跑通一次全链（冒烟）")
    void systemClockWiringWorks() {
        ChainRun run = DeterministicMainChain.create(ScriptedChainPorts.happyPath()).run(request());
        assertEquals(ChainVerdict.ANSWERED, run.verdict());
        assertTrue(run.totalMillis() >= 0L);
    }

    @Test
    @DisplayName("O-14 空候选与不传候选等价")
    void emptyCandidateEqualsNoCandidate() {
        DeterministicMainChain engine = chain(ScriptedChainPorts.happyPath());
        ChainRequest req = request();
        ChainRun a = engine.run(req);
        ChainRun b = engine.run(req, ChainPorts.IntentCandidate.empty());

        assertEquals(a.verdict(), b.verdict());
        assertEquals(a.stageSequence(), b.stageSequence());
        assertEquals(a.trace(), b.trace());
    }
}
