package com.zl.d73.mainchain.route;

import com.zl.d73.mainchain.route.BusinessBranch;
import com.zl.d73.mainchain.route.RouteOutcome;

/**
 * 执行面封闭集——路由判定「交给谁去做」的<b>唯一表达位</b>。
 *
 * <p>本集与 {@link BusinessBranch} 的关系是「一类分支共用一个面」：设备状态／工单查询／备件两轨
 * 四个分支都落在 {@link #NATIVE_TOOL}，区别在分支绑定的工具名（{@code ToolNames} 常量），
 * 不在执行面。<b>为什么要分两层</b>：授权、超时、审计的判定粒度是「面」——原生工具面共用
 * D45 冻结的 {@code ToolContext} 七键与 deadline 体系，工作流面另有 D64 的节点契约与幂等位；
 * 若把这些都塞进分支枚举，等于让每个分支自定一套治理面（同一规则多处读点，就是两套结论可以分家的开始，
 * 参见 {@code PermissionScope#deviceVisible} 的 R2 P0-2 归位教训）。</p>
 *
 * <p><b>禁与既有分层合并计数</b>（线规 §6.3）：本集不是 {@code ToolOutcome}（工具终态）、
 * 不是 {@code ChainStage}（主链阶段）、不是 {@code WorkflowNode}（工作流节点），
 * 也<b>不是</b> HTTP 状态或业务码。它只回答一个问题：本次请求的<b>业务能力归属在哪一侧</b>。</p>
 *
 * <p>{@link #NONE} 的存在是有意为之：越界拒答必须有「无执行面」这个显式落点，
 * 否则实现会被迫挑一个最接近的面（通常是问答面）来承载拒绝，
 * 那就是「拒绝路径仍然触达数据面」的起点——本线安全口径明确禁止。</p>
 */
public enum RouteTarget {

    /** 主链问答面：检索＋生成，由 {@code DeterministicMainChain} 持有（D66 确定性主流程）。 */
    MAIN_CHAIN_RAG("主链问答面", true),

    /** 原生工具面：T1/T3/T4/T5 结构化只读查询，共用 D45 受控 {@code ToolContext} 与 deadline 体系。 */
    NATIVE_TOOL("原生工具面", true),

    /** 工作流面：D64 六节点设备问题处置流程（本线唯一写面的持有者）。 */
    WORKFLOW("工作流面", true),

    /** 澄清面：只产追问，不触达任何业务数据源（既有 {@code ClarificationService} 范式）。 */
    CLARIFICATION("澄清追问面", false),

    /** 无执行面：拒答与阻断类结论的显式落点，任何数据面调用都为 0。 */
    NONE("无执行面", false);

    private final String label;
    private final boolean dataPlane;

    RouteTarget(String label, boolean dataPlane) {
        this.label = label;
        this.dataPlane = dataPlane;
    }

    /** 中文面名（路由表与文档同源取值位）。 */
    public String label() {
        return label;
    }

    /**
     * 该面是否会触达业务数据（检索、库表、会话投影）。
     *
     * <p>守卫用途：{@link RouteOutcome#isRefusal()} 为真时，目标面必须满足
     * {@code !dataPlane()} 或压根不被调用——本线把「拒绝零副作用」从口号落成可断言的计数位。</p>
     */
    public boolean touchesDataPlane() {
        return dataPlane;
    }
}
