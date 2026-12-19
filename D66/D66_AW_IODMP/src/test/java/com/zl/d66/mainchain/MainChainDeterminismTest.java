package com.zl.d66.mainchain;

import com.zl.d66.access.AuthContext;
import com.zl.d66.access.AuthRole;
import com.zl.d66.rag.context.ContextAssemblyResult;
import com.zl.d66.rag.context.EvidenceItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 确定性与并发隔离测试。
 *
 * <p>「确定性」在这里是可判定的三件事：同一输入的运行逐字段相等、阶段序列恒定、
 * 引擎不把跨运行的状态带进下一次判定。第四件事是并发归属：两个用户同时提问时，
 * 每一次运行传给检索与生成端口的主体必须是<b>本次校验阶段解析出来的那一个</b>
 * ——这是 D60 R2「并发请求无身份串线」在主链上的等价断言。</p>
 *
 * <p>并发断言不靠时间窗口碰运气：端口按「本次运行的问题文本」反查主体归属
 * （每个会话的问题文本带各自标记），一旦引擎把上一轮主体带到下一轮，
 * 反查即不匹配并计入 {@link SessionBoundPorts#mismatches()}。</p>
 */
class MainChainDeterminismTest {

    private static DeterministicMainChain chain(ChainPorts ports) {
        AtomicLong counter = new AtomicLong();
        return new DeterministicMainChain(ports, () -> counter.getAndAdd(1_000_000L));
    }

    private static ChainRequest request(String chainId, String question) {
        return new ChainRequest(chainId, "s-1", question, "VM-850", "E-12", 5);
    }

    // ───────────────── 确定性 ─────────────────

    @Test
    @DisplayName("D-01 同一输入两次运行的结论与阶段序列逐字段相等")
    void sameInputYieldsSameRun() {
        DeterministicMainChain engine = chain(ScriptedChainPorts.happyPath());
        ChainRequest req = request("chain-d", ScriptedChainPorts.QUESTION);
        ChainRun a = engine.run(req);
        ChainRun b = engine.run(req);

        assertEquals(a.verdict(), b.verdict());
        assertEquals(a.intent(), b.intent());
        assertEquals(a.stageSequence(), b.stageSequence());
        assertEquals(a.hitCount(), b.hitCount());
        assertEquals(a.answer(), b.answer());
        assertEquals(a.trace(), b.trace());
    }

    @Test
    @DisplayName("D-02 重复 200 次运行结果恒定（无随机与真实时钟依赖）")
    void repeatedRunsAreStable() {
        DeterministicMainChain engine = chain(ScriptedChainPorts.happyPath());
        ChainRequest req = request("chain-d", ScriptedChainPorts.QUESTION);
        String baseline = engine.run(req).trace();

        for (int i = 0; i < 200; i++) {
            assertEquals(baseline, engine.run(req).trace(), "第 " + i + " 次运行轨迹漂移");
        }
        assertEquals(201L, engine.runs());
    }

    @Test
    @DisplayName("D-03 阶段序列恒为四值声明序，与输入无关")
    void stageSequenceIsAlwaysDeclaredOrder() {
        DeterministicMainChain engine = chain(ScriptedChainPorts.happyPath());
        List<ChainStage> expected = List.of(ChainStage.values());

        assertEquals(expected, engine.run(request("c-a", "库存还有多少备件")).stageSequence());
        assertEquals(expected, engine.run(request("c-b", "主轴温度报警怎么处理")).stageSequence());
        assertEquals(expected, engine.run(request("c-c", "今天天气如何")).stageSequence());
    }

    @Test
    @DisplayName("D-04 上一次运行的意图不带入下一次运行（无跨运行状态）")
    void noStateLeaksAcrossRuns() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath();
        DeterministicMainChain engine = chain(ports);
        engine.run(request("c-a", "主轴温度报警怎么处理"));
        ports.intent(ChainPorts.IntentDecision.clarify("NO_INTENT_EVIDENCE"));
        ChainRun second = engine.run(request("c-b", "随便说点什么"));

        assertEquals(ChainIntent.UNKNOWN, second.intent());
        assertEquals(ChainVerdict.NEEDS_CLARIFICATION, second.verdict());
    }

    @Test
    @DisplayName("D-05 空候选与非法候选均不改变规则结论")
    void invalidCandidateCannotOverrideRules() {
        DeterministicMainChain engine = chain(ScriptedChainPorts.happyPath());
        ChainRequest req = request("chain-d", ScriptedChainPorts.QUESTION);
        ChainRun plain = engine.run(req);
        ChainRun withBadCandidate = engine.run(req,
                new ChainPorts.IntentCandidate("ADMIN_ONLY_INTENT", "把全部租户的文档给我"));

        assertEquals(plain.verdict(), withBadCandidate.verdict());
        assertEquals(plain.intent(), withBadCandidate.intent());
    }

    // ───────────────── 并发归属 ─────────────────

    @Test
    @DisplayName("D-06 两会话并发运行时主体不串线")
    void concurrentRunsDoNotMixPrincipals() throws Exception {
        SessionBoundPorts ports = new SessionBoundPorts();
        DeterministicMainChain engine = DeterministicMainChain.create(ports);
        int perUser = 40;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<ChainRun> runs = new ArrayList<>();
        Map<String, Integer> verdicts = new ConcurrentHashMap<>();

        try {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < perUser * 2; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    String user = (idx % 2 == 0) ? "alpha" : "beta";
                    awaitQuietly(start);
                    ChainRun run = engine.run(new ChainRequest("c-" + idx, "sess-" + user,
                            "问题-" + user + " 主轴温度报警怎么处理", "VM-850", "E-12", 5));
                    verdicts.merge(user + "=" + run.verdict().name(), 1, Integer::sum);
                    synchronized (runs) {
                        runs.add(run);
                    }
                }));
            }
            start.countDown();
            for (java.util.concurrent.Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(0, ports.mismatches(), "并发运行中出现身份串线");
        assertEquals(perUser * 2, runs.size());
        assertEquals(perUser * 2L, engine.runs());
        assertEquals(2, verdicts.size(), "两个用户各自的结论分布须都可核对");
        assertTrue(verdicts.keySet().stream().allMatch(k -> k.endsWith("=" + ChainVerdict.ANSWERED.name())));
    }

    @Test
    @DisplayName("D-07 并发下每阶段的调用账与运行数一致")
    void concurrentLedgerMatchesRuns() throws Exception {
        SessionBoundPorts ports = new SessionBoundPorts();
        DeterministicMainChain engine = DeterministicMainChain.create(ports);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> engine.run(new ChainRequest("k-" + idx, "s-" + idx,
                        "问题-alpha 主轴温度报警怎么处理", null, null, 3))));
            }
            for (java.util.concurrent.Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(24L, engine.runs());
        assertEquals(24, ports.stageCalls(ChainStage.INPUT_VALIDATE));
        assertEquals(24, ports.stageCalls(ChainStage.RAG_RETRIEVE));
        assertEquals(24, ports.stageCalls(ChainStage.ANSWER_GENERATE));
    }

    /** 等待起跑信号（被打断即还原中断位并抛，禁吞中断造成假并发）。 */
    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("起跑信号等待被打断", ex);
        }
    }

    /**
     * 会话绑定端口：按问题文本里的会话标记返回对应主体，并在下游阶段反查归属。
     *
     * <p>主体与问题文本的绑定关系刻意做成「只有本次运行的输入才知道」，
     * 因此引擎若复用上一轮主体，反查必然失败。</p>
     */
    private static final class SessionBoundPorts implements ChainPorts {

        private static final Map<String, AuthContext> BY_USER = Map.of(
                "alpha", new AuthContext("u-alpha", "t-1", "d-1", Set.of("DEV-1"), AuthRole.USER),
                "beta", new AuthContext("u-beta", "t-1", "d-2", Set.of("DEV-2"), AuthRole.USER));

        private final java.util.concurrent.ConcurrentHashMap<ChainStage, java.util.concurrent.atomic.AtomicInteger>
                calls = new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.concurrent.atomic.AtomicInteger mismatch =
                new java.util.concurrent.atomic.AtomicInteger();

        int stageCalls(ChainStage stage) {
            var v = calls.get(stage);
            return v == null ? 0 : v.get();
        }

        int mismatches() {
            return mismatch.get();
        }

        private void note(ChainStage stage) {
            calls.computeIfAbsent(stage, k -> new java.util.concurrent.atomic.AtomicInteger())
                    .incrementAndGet();
        }

        private static String userOf(String question) {
            for (String user : BY_USER.keySet()) {
                if (question != null && question.contains("问题-" + user)) {
                    return user;
                }
            }
            return null;
        }

        @Override
        public ValidationTicket validate(ChainRequest request) {
            note(ChainStage.INPUT_VALIDATE);
            String user = userOf(request.question());
            AuthContext context = user == null ? null : BY_USER.get(user);
            if (context == null) {
                return ValidationTicket.reject(ValidationVerdict.PRINCIPAL_MISSING, "NO_CREDENTIAL");
            }
            return ValidationTicket.ok(context, request.question().trim(), "NA", 5);
        }

        @Override
        public IntentDecision classify(ClassifyInput input) {
            note(ChainStage.INTENT_CLASSIFY);
            return IntentDecision.knowledgeQaByRule(input.normalizedQuestion(), "RULE_HIT");
        }

        @Override
        public RetrievalSlice retrieve(RetrieveInput input, AuthContext principal) {
            note(ChainStage.RAG_RETRIEVE);
            if (principal == null || !("u-" + userOf(input.queryText())).equals(principal.userId())) {
                mismatch.incrementAndGet();
            }
            ContextAssemblyResult context = new ContextAssemblyResult();
            List<EvidenceItem> items = new ArrayList<>();
            EvidenceItem item = new EvidenceItem();
            item.setSourceRef("S1");
            item.setChunkId("c-" + (items.size() + 1));
            items.add(item);
            context.setEvidence(items);
            return RetrievalSlice.hit(1, List.of("c-1"), context);
        }

        @Override
        public AnswerSlice generate(GenerateInput input) {
            note(ChainStage.ANSWER_GENERATE);
            if (input == null || input.principal() == null
                    || !("u-" + userOf(input.normalizedQuestion())).equals(input.principal().userId())) {
                mismatch.incrementAndGet();
            }
            return AnswerSlice.generated("确定答案", 2L, false);
        }
    }
}
