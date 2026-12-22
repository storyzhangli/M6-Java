package com.zl.d69.mainchain;

import com.zl.d69.mainchain.ChainIntent;
import com.zl.d69.mainchain.ChainVerdict;
import com.zl.d69.mainchain.StageContract;
import com.zl.d69.mainchain.StageOutcome;
import com.zl.d69.workflow.DecisionOwner;
import com.zl.d69.workflow.RepeatPolicy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 四阶段契约表（本代交付物「节点契约／时序图」的机读源）。
 *
 * <p>本类是三件交付物的共同上游：时序图（{@link #edges()} ＋ {@link #edgeCondition(ChainStage, ChainStage)}）、
 * 阶段契约（{@link #all()}）、结论对照表（{@link #verdictRows()}）。
 * 文档里的表格、演示输出与时序图必须由本表现生成或与之逐字核对，<b>禁两处各写一套</b>——
 * 否则图改了契约没改，正是本代要防的「文档与实现漂移」（沿 D64 {@code NodeContracts} 同一手法，
 * 由 {@code StageContractTableTest} 机器锁住）。</p>
 *
 * <p>键来源一列本代表达为「无」：主链纯读，不产生需要幂等键的副作用；
 * 建单与裁决所需键来源仍只在 D64 六节点链的 {@code RESOLVE}／{@code APPROVAL} 上声明，
 * 本代不复制、不迁移。</p>
 */
public final class StageContracts {

    /** 输入校验：三重前提（形状／可信身份／必要配置）只能由服务端代码判定。 */
    public static final StageContract INPUT_VALIDATE = new StageContract(
            ChainStage.INPUT_VALIDATE,
            List.of("chainId", "sessionId", "question", "requestedTopK", "serverCredential", "requiredConfig"),
            List.of("normalizedQuestion", "faultCodeNorm", "effectiveTopK", "authContext"),
            List.of(StageOutcome.PASSED),
            List.of(StageOutcome.REJECTED, StageOutcome.BACKEND_UNAVAILABLE),
            RepeatPolicy.IDEMPOTENT_READ,
            DecisionOwner.WORKFLOW_ONLY,
            1,
            null,
            null,
            false);

    /** 意图分类：模型可给候选，本链用 {@link ChainIntent#fromValue} 收敛到封闭五值。 */
    public static final StageContract INTENT_CLASSIFY = new StageContract(
            ChainStage.INTENT_CLASSIFY,
            List.of("normalizedQuestion", "deviceModel", "faultCodeNorm"),
            List.of("intent", "queryText", "reasonCode"),
            List.of(StageOutcome.PASSED, StageOutcome.DEGRADED),
            List.of(StageOutcome.REJECTED),
            RepeatPolicy.IDEMPOTENT_READ,
            DecisionOwner.WORKFLOW_VALIDATED_AGENT,
            1,
            null,
            "suggestedIntent",
            false);

    /** RAG 检索：可见域过滤由服务端下推且先于取数；检索成功但零命中记 EMPTY（空≠失败）。 */
    public static final StageContract RAG_RETRIEVE = new StageContract(
            ChainStage.RAG_RETRIEVE,
            List.of("authContext", "queryText", "effectiveTopK"),
            List.of("hitCount", "evidenceRefs", "evidenceCount"),
            List.of(StageOutcome.PASSED, StageOutcome.EMPTY),
            List.of(StageOutcome.REJECTED, StageOutcome.UNVERIFIED, StageOutcome.BACKEND_UNAVAILABLE),
            RepeatPolicy.REPEATABLE_NON_ANCHORING,
            DecisionOwner.WORKFLOW_VALIDATED_AGENT,
            1,
            null,
            "suggestedQuery",
            false);

    /** 答案生成：唯一允许触达模型的阶段；不具幂等性，故只作非锚位且本链不重放。 */
    public static final StageContract ANSWER_GENERATE = new StageContract(
            ChainStage.ANSWER_GENERATE,
            List.of("authContext", "normalizedQuestion", "evidenceCount"),
            List.of("answerText", "elapsedMillis", "unknownCitationUsed"),
            List.of(StageOutcome.PASSED),
            List.of(StageOutcome.TIMED_OUT, StageOutcome.UNVERIFIED, StageOutcome.BACKEND_UNAVAILABLE),
            RepeatPolicy.REPEATABLE_NON_ANCHORING,
            DecisionOwner.WORKFLOW_VALIDATED_AGENT,
            1,
            null,
            "answerDraft",
            true);

    /** 契约表全序（顺序即执行序，与本类声明顺序、{@code ChainStage.values()} 三处同源）。 */
    public static List<StageContract> all() {
        return List.of(INPUT_VALIDATE, INTENT_CLASSIFY, RAG_RETRIEVE, ANSWER_GENERATE);
    }

    /** 按阶段取契约。 */
    public static StageContract of(ChainStage stage) {
        for (StageContract c : all()) {
            if (c.stage() == stage) {
                return c;
            }
        }
        throw new IllegalArgumentException("契约表缺阶段: " + stage);
    }

    /**
     * 时序图的推进边（{@code from, to}）。
     *
     * <p>刻意<b>不含</b>伪节点（如 END/SINK）与回边：阶段集合恒等于 {@code ChainStage.values()}，
     * 终点由 {@link ChainVerdict} 表达而非图节点表达。一旦引入伪节点，「四阶段」这条需求
     * 就无法再被机器核对（图里 5 个框、枚举 4 个值，文档与实现必然漂移）。</p>
     */
    public static List<String[]> edges() {
        List<String[]> out = new ArrayList<>(ChainStage.count() - 1);
        for (ChainStage s : ChainStage.values()) {
            ChainStage next = s.next();
            if (next != null) {
                out.add(new String[] {s.name(), next.name(), edgeCondition(s, next)});
            }
        }
        return out;
    }

    /** 边条件（与本表同源，禁在文档里另写一套字面）。 */
    public static String edgeCondition(ChainStage from, ChainStage to) {
        if (from == ChainStage.INPUT_VALIDATE && to == ChainStage.INTENT_CLASSIFY) {
            return "三重前提成立（入参形状、可信身份、必要配置）";
        }
        if (from == ChainStage.INTENT_CLASSIFY && to == ChainStage.RAG_RETRIEVE) {
            return "意图收敛为 KNOWLEDGE_QA（分流与澄清不走本边）";
        }
        if (from == ChainStage.RAG_RETRIEVE && to == ChainStage.ANSWER_GENERATE) {
            return "证据命中（合法空集即跳过生成，不走本边）";
        }
        throw new IllegalArgumentException("契约表无该边: " + from + "->" + to);
    }

    /** 阶段 → 其后继（供图校验与引擎推进共用）。 */
    public static Map<ChainStage, List<ChainStage>> successors() {
        Map<ChainStage, List<ChainStage>> m = new LinkedHashMap<>();
        for (ChainStage s : ChainStage.values()) {
            m.put(s, List.of());
        }
        for (String[] e : edges()) {
            ChainStage from = ChainStage.valueOf(e[0]);
            ChainStage to = ChainStage.valueOf(e[1]);
            m.put(from, java.util.stream.Stream.concat(m.get(from).stream(),
                    java.util.stream.Stream.of(to)).toList());
        }
        return m;
    }

    /**
     * Mermaid {@code graph TD} 版时序图行（图形态一：阶段链与短路说明）。
     *
     * <p>节点集恒等于 {@code ChainStage.values()}，边集恒等于 {@link #edges()}，
     * 禁加伪节点（END/SINK）——理由见 {@link #edges()} 注记。本方法与
     * {@link #sequenceDiagram()} 共用同一份边与边条件，两形态不一致即由
     * {@code StageContractTableTest} 判失败。</p>
     */
    public static List<String> graphDiagram() {
        List<String> out = new ArrayList<>();
        out.add("graph TD");
        for (StageContract c : all()) {
            out.add("  " + c.stage().name() + "[\"阶段" + (c.stage().index() + 1) + " "
                    + c.stage().label() + " " + c.stage().name() + "\"]");
        }
        for (String[] e : edges()) {
            out.add("  " + e[0] + " -->|\"" + e[2] + "\"| " + e[1]);
        }
        out.add("  NOTE[\"任一阶段非可推进态即短路：后续阶段记 NOT_REACHED，且端口零调用\"]");
        out.add("  " + ChainStage.first().name() + " -.-> NOTE");
        return out;
    }

    /**
     * Mermaid {@code sequenceDiagram} 版时序图行（R2-② 新增形态：按时间轴展示消息与返回）。
     *
     * <p><b>本形态属线规 §6.11（Mermaid 仅用 {@code graph TD}）的当次授权破例</b>，
     * 授权来自 R2 裁决 ②；破例只限本方法输出的这一段图，不外溢到其他图件。
     * 值得破例的理由：{@code graph TD} 只能表达「谁到谁」，表达不了
     * 「谁把什么交给谁、何时返回」，而本轮需求要的正是节点间的数据流向与时序。</p>
     *
     * <p>消息文本全部取自契约表（输入位、输出位、可接受态、边条件），
     * 与 {@link #graphDiagram()} 同源，禁在此另写字面。</p>
     */
    public static List<String> sequenceDiagram() {
        List<String> out = new ArrayList<>();
        out.add("sequenceDiagram");
        out.add("    autonumber");
        out.add("    participant CALLER as \"调用方\"");
        for (StageContract c : all()) {
            out.add("    participant " + c.stage().name() + " as \"" + (c.stage().index() + 1) + ". "
                    + c.stage().label() + "\"");
        }
        String prev = "CALLER";
        for (StageContract c : all()) {
            String stage = c.stage().name();
            out.add("    " + prev + "->>+" + stage + ": \"入参 " + String.join(", ", c.requiredInputs()) + "\"");
            out.add("    " + stage + "-->>-" + prev + ": \"出参 " + String.join(", ", c.declaredOutputs())
                    + "｜可接受态 " + outcomeNames(c.acceptedOutcomes()) + "\"");
            prev = stage;
        }
        out.add("    Note over " + ChainStage.first().name() + "," + ChainStage.last().name()
                + ": \"短路规则：任一阶段落入非可推进态，后续阶段记 NOT_REACHED 且端口零调用\"");
        out.add("    Note over " + ChainStage.first().name() + "," + ChainStage.last().name()
                + ": \"推进边 " + edges().size() + " 条：" + edgeSummary() + "\"");
        return out;
    }

    /** 结论集转字面串（时序图与契约表共用，禁两处各写一套拼接）。 */
    private static String outcomeNames(List<StageOutcome> outcomes) {
        List<String> names = new ArrayList<>(outcomes.size());
        for (StageOutcome o : outcomes) {
            names.add(o.name());
        }
        return String.join("/", names);
    }

    /** 边摘要（{@code A>B>C}，与 {@link #edges()} 同源）。 */
    private static String edgeSummary() {
        List<String> parts = new ArrayList<>();
        for (String[] e : edges()) {
            parts.add(e[0] + ">" + e[1]);
        }
        return String.join(", ", parts);
    }

    /**
     * 结论对照表行（{@code 结论, 中文, 终止阶段, RagErrorCode 字面, ResultCode 字面, 是否调模型}）。
     *
     * <p>本方法是「文档表 == 代码」的取值源：技术文档与台账里的结论表由本输出逐字核对，
     * 手写表格一旦与枚举漂移就会被 {@code StageContractTableTest} 的表行数与内容断言拦下。</p>
     */
    public static List<String[]> verdictRows() {
        List<String[]> rows = new ArrayList<>(ChainVerdict.values().length);
        for (ChainVerdict v : ChainVerdict.values()) {
            rows.add(new String[] {
                    v.name(),
                    v.label(),
                    v.terminalStage() == null ? "阶段无关" : v.terminalStage().name(),
                    v.ragErrorCodeName() == null ? "-" : v.ragErrorCodeName(),
                    v.resultCodeName(),
                    v.modelNotCalled() ? "否" : "是",
                    v.category().label()});
        }
        return rows;
    }

    /**
     * 表自检（构造期闸门的补充核对）：契约数＝阶段数、顺序＝声明序、每阶段成功态唯一且互斥、
     * 模型调用位只出现一次、边数＝阶段数−1。任一不符即抛，装配失败。
     */
    public static void selfCheck() {
        List<StageContract> table = all();
        if (table.size() != ChainStage.count()) {
            throw new IllegalStateException("契约表与阶段枚举数量不一致: " + table.size());
        }
        int modelStages = 0;
        for (int i = 0; i < table.size(); i++) {
            StageContract c = table.get(i);
            if (c.stage() != ChainStage.values()[i]) {
                throw new IllegalStateException("契约表顺序与执行序不符: 位置" + i + " 为 " + c.stage());
            }
            if (!c.isReadonly()) {
                throw new IllegalStateException("主链阶段出现写副作用声明: " + c.stage());
            }
            if (c.modelCallAllowed()) {
                modelStages++;
            }
            if (!c.stage().isBoundaryCoherent()) {
                throw new IllegalStateException("阶段边界位自相矛盾: " + c.stage());
            }
        }
        if (modelStages != 1) {
            throw new IllegalStateException("模型调用阶段须恰好 1 个，实为 " + modelStages);
        }
        if (edges().size() != ChainStage.count() - 1) {
            throw new IllegalStateException("时序边数须为阶段数减一: " + edges().size());
        }
    }

    private StageContracts() {
    }
}
