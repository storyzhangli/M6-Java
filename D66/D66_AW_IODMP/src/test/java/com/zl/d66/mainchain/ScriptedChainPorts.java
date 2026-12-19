package com.zl.d66.mainchain;

import com.zl.d66.access.AccessDeniedException;
import com.zl.d66.access.AuthContext;
import com.zl.d66.access.AuthRole;
import com.zl.d66.rag.context.ContextAssemblyResult;
import com.zl.d66.rag.context.EvidenceItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 可脚本化的主链端口（测试支撑件，<b>非测试类</b>，不带 Test 后缀，surefire 不当用例）。
 *
 * <p>本件是「顺序、短路、零调用」三类断言的<b>唯一计数源</b>：它在每次被调用时把阶段名追加进
 * {@link #invocations()}，并把引擎传来的主体记进 {@link #principalSeenAt}。
 * 因此「拒绝时检索与模型均未执行」这类命题不是靠结论枚举反推，而是直接读端口自己的调用账
 * （沿本线教训：只断言返回值的测试无法证明副作用没发生）。</p>
 *
 * <p>{@code throwAt}／{@code denyAt}／{@code nullAt} 三个开关用来构造端口的三种违约形态：
 * 未受控异常、授权异常、返回 {@code null}。引擎对三者的处置不同
 * （异常收敛、授权落拒绝类结论、{@code null} 落 {@link ChainVerdict#PORT_FAILURE}），
 * 必须分别可测。</p>
 */
final class ScriptedChainPorts implements ChainPorts {

    /** 主体甲（租户 t-1／部门 d-1）。 */
    static final AuthContext PRINCIPAL_U1 =
            new AuthContext("u-1", "t-1", "d-1", Set.of("DEV-1"), AuthRole.USER);

    /** 主体乙（同租户不同用户，用于并发归属核对）。 */
    static final AuthContext PRINCIPAL_U2 =
            new AuthContext("u-2", "t-1", "d-2", Set.of("DEV-2"), AuthRole.USER);

    /** 固定问题（含知识词「报警／怎么处理」，规则可稳定命中）。 */
    static final String QUESTION = "主轴温度报警怎么处理";

    /** 固定答案文本。 */
    static final String ANSWER = "按手册 3.2 检查冷却回路[S1]。";

    private final List<ChainStage> invocations = Collections.synchronizedList(new ArrayList<>());
    private final Map<ChainStage, AuthContext> principals = new ConcurrentHashMap<>();

    private ValidationTicket validationTicket =
            ValidationTicket.ok(PRINCIPAL_U1, QUESTION, "NA", 5);
    private IntentDecision intentDecision =
            IntentDecision.knowledgeQaByRule(QUESTION, "RULE_HIT");
    private RetrievalSlice retrievalSlice = RetrievalSlice.hit(3, List.of("c-1", "c-2", "c-3"), evidence(3));
    private AnswerSlice answerSlice = AnswerSlice.generated(ANSWER, 7L, false);

    private ChainStage throwAt;
    private ChainStage denyAt;
    private ChainStage nullAt;

    /** 直通全链的端口（校验通过、意图为问答、检索命中 3 条、生成成功）。 */
    static ScriptedChainPorts happyPath() {
        return new ScriptedChainPorts();
    }

    ScriptedChainPorts validation(ValidationTicket ticket) {
        this.validationTicket = ticket;
        return this;
    }

    ScriptedChainPorts intent(IntentDecision decision) {
        this.intentDecision = decision;
        return this;
    }

    ScriptedChainPorts retrieval(RetrievalSlice slice) {
        this.retrievalSlice = slice;
        return this;
    }

    ScriptedChainPorts answer(AnswerSlice slice) {
        this.answerSlice = slice;
        return this;
    }

    /** 指定阶段抛未受控异常。 */
    ScriptedChainPorts throwAt(ChainStage stage) {
        this.throwAt = stage;
        return this;
    }

    /** 指定阶段抛既有授权异常。 */
    ScriptedChainPorts denyAt(ChainStage stage) {
        this.denyAt = stage;
        return this;
    }

    /** 指定阶段返回 {@code null}。 */
    ScriptedChainPorts nullAt(ChainStage stage) {
        this.nullAt = stage;
        return this;
    }

    /** 调用账（按实际发生序）。 */
    List<ChainStage> invocations() {
        synchronized (invocations) {
            return List.copyOf(invocations);
        }
    }

    /** 某阶段被调用次数。 */
    int times(ChainStage stage) {
        synchronized (invocations) {
            int n = 0;
            for (ChainStage s : invocations) {
                if (s == stage) {
                    n++;
                }
            }
            return n;
        }
    }

    /** 引擎在某阶段实际传给端口的主体（未调用则为 {@code null}）。 */
    AuthContext principalSeenAt(ChainStage stage) {
        return principals.get(stage);
    }

    /** 某阶段是否被调用过。 */
    boolean invoked(ChainStage stage) {
        return times(stage) > 0;
    }

    @Override
    public ValidationTicket validate(ChainRequest request) {
        gate(ChainStage.INPUT_VALIDATE);
        return gateValue(ChainStage.INPUT_VALIDATE, validationTicket);
    }

    @Override
    public IntentDecision classify(ClassifyInput input) {
        gate(ChainStage.INTENT_CLASSIFY);
        return gateValue(ChainStage.INTENT_CLASSIFY, intentDecision);
    }

    @Override
    public RetrievalSlice retrieve(RetrieveInput input, AuthContext principal) {
        gate(ChainStage.RAG_RETRIEVE);
        if (principal != null) {
            principals.put(ChainStage.RAG_RETRIEVE, principal);
        }
        return gateValue(ChainStage.RAG_RETRIEVE, retrievalSlice);
    }

    @Override
    public AnswerSlice generate(GenerateInput input) {
        gate(ChainStage.ANSWER_GENERATE);
        if (input != null && input.principal() != null) {
            principals.put(ChainStage.ANSWER_GENERATE, input.principal());
        }
        return gateValue(ChainStage.ANSWER_GENERATE, answerSlice);
    }

    private void gate(ChainStage stage) {
        invocations.add(stage);
        if (stage == throwAt) {
            throw new IllegalStateException("scripted-uncontrolled-failure-" + stage.name());
        }
        if (stage == denyAt) {
            throw new AccessDeniedException(AccessDeniedException.Reason.CONTEXT_MISSING);
        }
    }

    private <T> T gateValue(ChainStage stage, T value) {
        return stage == nullAt ? null : value;
    }

    /**
     * 构造含证据的既有上下文对象（{@code ContextAssemblyResult} 为 Lombok {@code @Data} 件，
     * 测试直接装配，不为此在生产码里开测试专用构造）。
     */
    static ContextAssemblyResult evidence(int count) {
        ContextAssemblyResult result = new ContextAssemblyResult();
        List<EvidenceItem> items = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            EvidenceItem item = new EvidenceItem();
            item.setSourceRef("S" + i);
            item.setChunkId("c-" + i);
            item.setContent("证据片段 " + i);
            item.setDocumentId("doc-1");
            items.add(item);
        }
        result.setEvidence(items);
        result.setContextText("上下文文本");
        return result;
    }

    /** 便捷装配：阶段调用序（期望值即声明序，供顺序断言复用）。 */
    static List<ChainStage> declaredOrder() {
        return List.of(ChainStage.values());
    }

    /** 便捷装配：按阶段的结论映射（断言辅助，避免测试里散落 switch）。 */
    Map<ChainStage, StageOutcome> outcomesOf(ChainRun run) {
        Map<ChainStage, StageOutcome> m = new EnumMap<>(ChainStage.class);
        for (ChainStage s : ChainStage.values()) {
            m.put(s, run.outcomeOf(s));
        }
        return m;
    }
}
