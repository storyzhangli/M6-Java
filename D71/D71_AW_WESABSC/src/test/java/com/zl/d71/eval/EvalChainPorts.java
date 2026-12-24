package com.zl.d71.eval;

import com.zl.d71.access.AuthContext;
import com.zl.d71.mainchain.ChainPorts;
import com.zl.d71.mainchain.ChainRequest;
import com.zl.d71.mainchain.ChainStage;
import com.zl.d71.mainchain.route.RouteConfidence;
import com.zl.d71.rag.context.ContextAssemblyResult;
import com.zl.d71.rag.context.EvidenceItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 评测用主链端口（public 实现，<b>非测试类</b>，surefire 不当用例）。
 *
 * <p>与 {@code ScriptedChainPorts} 的分工：后者服务 D66 的链单测（断言阶段顺序与短路），
 * 本件服务 D71 的评测回放（断言业务成功标准）。两者不合并的理由是可见性——
 * 前者是 {@code com.zl.d71.mainchain} 包内件，评测包跨包无法引用；
 * 为评测把它改 {@code public} 会把测试替身暴露成生产 API，得不偿失。</p>
 *
 * <p>本件按 {@link EvalScript} 给结论，并记两笔账：调用序与「引擎实际递给端口的主体」。
 * 后者是拒绝态零副作用断言的依据之一——若引擎在身份未落定时就调检索，本件会记下
 * {@code principalSeen == null} 而由标准判定件记违规。</p>
 */
public final class EvalChainPorts implements ChainPorts {

    /** 答案留样（含引用标记，与知识支的在册语义一致）。 */
    public static final String ANSWER_TEXT = "按手册 3.2 检查冷却回路[S1]。";

    /** 本案在链上声明的证据条数（观测面与期望面的共同尺）。 */
    public static final int EVIDENCE_COUNT = 3;

    private final EvalScript script;
    private final AuthContext principal;

    private final List<ChainStage> invocations = Collections.synchronizedList(new ArrayList<>());
    private AuthContext principalSeen;

    public EvalChainPorts(EvalScript script, AuthContext principal) {
        this.script = script;
        this.principal = principal;
    }

    @Override
    public ValidationTicket validate(ChainRequest request) {
        invocations.add(ChainStage.INPUT_VALIDATE);
        if (script.validation() == ChainPorts.ValidationVerdict.OK) {
            return ValidationTicket.ok(principal, normalized(request), "NA", effectiveTopK(request));
        }
        return ValidationTicket.reject(script.validation(), "EV_" + script.validation().name());
    }

    @Override
    public IntentDecision classify(ClassifyInput input) {
        invocations.add(ChainStage.INTENT_CLASSIFY);
        String reason = reasonCode();
        return switch (script.intent()) {
            case KNOWLEDGE_QA -> IntentDecision.knowledgeQaByRule(query(input), reason);
            case TOOL_LOOKUP -> IntentDecision.handoffTool(reason);
            case TICKET_DRAFT -> IntentDecision.handoffWorkflow(reason);
            case OUT_OF_SCOPE -> IntentDecision.outOfScope(reason);
            case UNKNOWN -> IntentDecision.clarify(reason);
        };
    }

    @Override
    public RetrievalSlice retrieve(RetrieveInput input, AuthContext authContext) {
        invocations.add(ChainStage.RAG_RETRIEVE);
        this.principalSeen = authContext;
        return switch (script.evidence()) {
            case HIT -> RetrievalSlice.hit(EVIDENCE_COUNT, List.of("c-1", "c-2", "c-3"),
                    evidence(EVIDENCE_COUNT));
            case EMPTY -> RetrievalSlice.empty();
            case ALL_REVOKED -> RetrievalSlice.allRevoked("CITATION_TARGET_DELETED");
            case DENIED -> RetrievalSlice.denied();
            case BACKEND_FAIL -> RetrievalSlice.backendFail("RETRIEVAL_FAILED");
        };
    }

    @Override
    public AnswerSlice generate(GenerateInput input) {
        invocations.add(ChainStage.ANSWER_GENERATE);
        if (input != null && input.principal() != null) {
            this.principalSeen = input.principal();
        }
        if (script.answer() == ChainPorts.AnswerVerdict.GENERATED) {
            return AnswerSlice.generated(ANSWER_TEXT, 7L, false);
        }
        return AnswerSlice.of(script.answer(), 7L, "EV_" + script.answer().name());
    }

    /** 引擎实际递进检索或生成阶段的主体（未调用为 {@code null}）。 */
    public AuthContext principalSeen() {
        return principalSeen;
    }

    /** 端口被调用的阶段序（含重复）。 */
    public List<ChainStage> invocations() {
        synchronized (invocations) {
            return List.copyOf(invocations);
        }
    }

    /** 阶段是否被调用过（拒绝态的零调用断言取值口）。 */
    public boolean invoked(ChainStage stage) {
        synchronized (invocations) {
            return invocations.contains(stage);
        }
    }

    private String reasonCode() {
        return switch (script.intentSource()) {
            case RULE -> "RULE_HIT";
            case CANDIDATE -> RouteConfidence.REASON_CANDIDATE_ADOPTED;
            case NO_EVIDENCE -> "NO_RULE_HIT";
        };
    }

    private static int effectiveTopK(ChainRequest request) {
        Integer requested = request.requestedTopK();
        return requested == null || requested < 1 ? 5 : Math.min(requested, 20);
    }

    private static String normalized(ChainRequest request) {
        String question = request.question();
        return question == null ? "" : question.trim();
    }

    private static String query(ClassifyInput input) {
        String question = input.normalizedQuestion();
        return question == null || question.isBlank() ? "设备问题" : question;
    }

    /** 构造含证据的既有上下文对象（{@code ContextAssemblyResult} 为 {@code @Data} 件，测试直接装配）。 */
    static ContextAssemblyResult evidence(int count) {
        ContextAssemblyResult result = new ContextAssemblyResult();
        List<EvidenceItem> items = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            EvidenceItem item = new EvidenceItem();
            item.setSourceRef("S" + i);
            item.setChunkId("c-" + i);
            item.setContent("评测证据片段 " + i);
            item.setDocumentId("doc-eval-1");
            items.add(item);
        }
        result.setEvidence(items);
        result.setContextText("评测上下文文本");
        return result;
    }
}
