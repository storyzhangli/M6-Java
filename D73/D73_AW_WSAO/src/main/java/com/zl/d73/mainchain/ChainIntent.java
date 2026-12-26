package com.zl.d73.mainchain;

import com.zl.d73.mainchain.ChainStage;
import com.zl.d73.mainchain.StageOutcome;

/**
 * 主链意图封闭集（{@link ChainStage#INTENT_CLASSIFY} 的产出域）。
 *
 * <p><b>本集不是工单类别</b>。工单类别是既有 {@code com.zl.d73.device.model.TicketCategory}
 * （7 值：ELECTRICAL/MECHANICAL/COOLING/CONTROL/SENSOR/SAFETY/UNKNOWN），回答的是
 * 「这台设备的故障属于哪一类」；本集回答的是「这句话该走哪条链」——即路由意图。
 * 二者不可合一：把路由意图塞进工单类别，会让「查备件」这类非故障请求被迫落
 * {@code UNKNOWN} 工单，既污染工单口径，也无法表达「应移交工具面」这一结论。</p>
 *
 * <p>本代只复用 {@code TicketCategory} 的收敛<b>范式</b>（容错 {@code fromValue} 恒不抛，
 * 见既有实现），不新增工单类别值，也不改其定义。</p>
 *
 * <p>取值边界：只有 {@link #KNOWLEDGE_QA} 会进入 {@link ChainStage#RAG_RETRIEVE}
 * 与 {@link ChainStage#ANSWER_GENERATE}；其余意图在阶段 2 即收敛出结论并让阶段 3、4 记
 * {@link StageOutcome#NOT_REACHED}——「移交」与「拒答」都是本链的合法终点，
 * 但都必须留下可核对的零调用证据（本线安全口径：拒绝路径不得产生业务副作用）。</p>
 */
public enum ChainIntent {

    /** 知识问答：故障现象、处置方法、参数含义等可从知识库取证据回答的请求（唯一进 RAG 的意图）。 */
    KNOWLEDGE_QA("知识问答", true),

    /** 建单/报修意图：需要写副作用与人工裁决，移交 D64 六节点工作流（本链不建单）。 */
    TICKET_DRAFT("建单报修", false),

    /** 工具查询意图：设备状态、工单进度、备件与库存等结构化查询，移交原生工具／MCP 门面。 */
    TOOL_LOOKUP("工具查询", false),

    /** 越界意图：与设备知识域无关，或命中拒答面（本链不检索、不生成）。 */
    OUT_OF_SCOPE("越界请求", false),

    /** 不可判定：证据不足以收敛到上述任一值（须澄清，禁猜测放行）。 */
    UNKNOWN("意图不明", false);

    private final String label;
    private final boolean proceedsToRetrieval;

    ChainIntent(String label, boolean proceedsToRetrieval) {
        this.label = label;
        this.proceedsToRetrieval = proceedsToRetrieval;
    }

    /** 中文意图名（文档与时序导出同源取值位）。 */
    public String label() {
        return label;
    }

    /** 是否继续进入检索与生成阶段。 */
    public boolean proceedsToRetrieval() {
        return proceedsToRetrieval;
    }

    /** 是否需要移交链外能力（建单走工作流、结构化查询走工具面）。 */
    public boolean requiresHandoff() {
        return this == TICKET_DRAFT || this == TOOL_LOOKUP;
    }

    /**
     * 容错收敛：把外部候选字符串（可能来自模型）收敛到封闭集，不可识别即 {@link #UNKNOWN}。
     *
     * <p>与既有 {@code TicketCategory.fromValue} 同构：<b>恒不抛</b>。本链的判定权在工作流侧，
     * 模型给什么字面都不该让链路炸掉，只该被收敛成兜底值并被守卫看见。</p>
     */
    public static ChainIntent fromValue(String value) {
        if (value == null) {
            return UNKNOWN;
        }
        String normalized = value.trim().toUpperCase();
        for (ChainIntent intent : values()) {
            if (intent.name().equals(normalized)) {
                return intent;
            }
        }
        return UNKNOWN;
    }
}
