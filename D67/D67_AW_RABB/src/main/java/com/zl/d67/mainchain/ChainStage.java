package com.zl.d67.mainchain;

import com.zl.d67.mainchain.ChainIntent;
import com.zl.d67.mainchain.StageOutcome;

/**
 * 确定性主流程的阶段标识（需求：输入校验 → 意图分类 → RAG 检索 → 答案生成）。
 *
 * <p><b>值序即执行序</b>：{@code values()} 必须恒为
 * {@code INPUT_VALIDATE → INTENT_CLASSIFY → RAG_RETRIEVE → ANSWER_GENERATE}，且 {@code length == 4}。
 * ordinal 参与引擎推进、时序导出与守卫断言，禁重排、禁插值——沿本仓
 * {@code WorkflowNode}（六节点）与 {@code TicketDraftStatus} 的既有口径：
 * 序数一旦入册，重排就等于改契约。本枚举与 {@code WorkflowNode} 是<b>两条不同的链</b>：
 * 六节点链承载「鉴权→分类→证据→风险→回答/建单→审批」的设备问题处置（含写副作用与人工裁决），
 * 本四阶段链承载「校验→意图→检索→生成」的对话问答主干（纯读、无写副作用、无审批位），
 * 二者节点集合与失败语义不同构，故分枚举登记、互不复用值。</p>
 *
 * <p>两个布尔位是边界设计的结构表达（与 {@code WorkflowNode} 同构，但取值独立声明）：</p>
 * <ul>
 *   <li>{@code agentForbidden}——该阶段的<b>判定</b>禁止由模型作出，只能由确定性代码裁决；</li>
 *   <li>{@code agentMayPropose}——该阶段允许模型提交<b>候选内容</b>（意图候选、检索词、答案草稿），
 *       候选须经本链收敛后才能影响状态。</li>
 * </ul>
 *
 * <p>不变式：二位互斥（{@link #isBoundaryCoherent()}）。若同真，则「禁止模型判定」与
 * 「允许模型判定」并存，守卫失去可判定性。</p>
 */
public enum ChainStage {

    /**
     * 输入校验。含三件前提：入参形状（长度/空白/字符域）、<b>服务端可信身份</b>、
     * <b>必要配置</b>。任一缺失即本阶段拒绝，后续阶段 {@link StageOutcome#NOT_REACHED}，
     * 且检索面与模型面零调用（fail-closed，沿 D60 R2「缺可信身份或必要配置不进业务面」的裁决）。
     */
    INPUT_VALIDATE("输入校验", true, false),

    /** 意图分类。模型可给意图候选，最终值由本链收敛到 {@link ChainIntent} 封闭集；不可判定即 UNKNOWN。 */
    INTENT_CLASSIFY("意图分类", false, true),

    /** RAG 检索。模型可改写检索词，但可见域过滤由服务端下推且先于取数；本阶段零模型调用。 */
    RAG_RETRIEVE("RAG 检索", false, true),

    /**
     * 答案生成。本阶段的模型参与是<b>内容生产</b>，不是判定：
     * 「能不能答」由前两阶段与检索产出决定，模型只在被允许答时产出文本。
     */
    ANSWER_GENERATE("答案生成", false, true);

    private final String label;
    private final boolean agentForbidden;
    private final boolean agentMayPropose;

    ChainStage(String label, boolean agentForbidden, boolean agentMayPropose) {
        this.label = label;
        this.agentForbidden = agentForbidden;
        this.agentMayPropose = agentMayPropose;
    }

    /** 中文阶段名（时序图与文档的同源取值位，禁在文档里另写字面）。 */
    public String label() {
        return label;
    }

    /** 该阶段判定是否禁止模型参与。 */
    public boolean agentForbidden() {
        return agentForbidden;
    }

    /** 该阶段是否允许模型提交候选内容。 */
    public boolean agentMayPropose() {
        return agentMayPropose;
    }

    /** 边界位自洽性：禁判定与允许提案不得同真。 */
    public boolean isBoundaryCoherent() {
        return !(agentForbidden && agentMayPropose);
    }

    /** 链首阶段（引擎自此起步）。 */
    public static ChainStage first() {
        return values()[0];
    }

    /** 链末阶段。 */
    public static ChainStage last() {
        return values()[values().length - 1];
    }

    /** 阶段总数（守卫与文档同源取值位）。 */
    public static int count() {
        return values().length;
    }

    /** 声明序号（0 起，等于 ordinal，显式方法防调用方直接用 ordinal 拼语义）。 */
    public int index() {
        return ordinal();
    }

    /**
     * 后继阶段；末阶段返回 {@code null}（本链无环、无回边，故不引入 {@code Optional} 噪声）。
     *
     * <p>本方法就是「固定顺序」的唯一权威表达：引擎推进、契约表边集、时序图三处共用，
     * 任何一处想改顺序都必须改这里，改不动则由 {@code StageContractTableTest} 拦下。</p>
     */
    public ChainStage next() {
        return ordinal() + 1 < values().length ? values()[ordinal() + 1] : null;
    }

    /** 本阶段是否必须在 {@code other} 之前执行（同阶段为假：顺序是严格偏序）。 */
    public boolean precedes(ChainStage other) {
        return other != null && ordinal() < other.ordinal();
    }
}
