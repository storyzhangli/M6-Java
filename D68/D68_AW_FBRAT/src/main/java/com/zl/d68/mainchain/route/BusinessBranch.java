package com.zl.d68.mainchain.route;

import com.zl.d68.mainchain.ChainIntent;
import com.zl.d68.mainchain.route.BranchAuthRequirement;
import com.zl.d68.mainchain.route.RouteTarget;
import com.zl.d68.tool.ToolNames;

/**
 * 业务分支封闭集——「路由与业务分支」的<b>细路由轴</b>（在册 8 值）。
 *
 * <p><b>本集是第三根轴，不是既有两轴的替代品</b>：</p>
 * <ul>
 *   <li>{@link ChainIntent}（D66，5 值）回答「这句话走哪条链」——粗路由，只有
 *       {@code TOOL_LOOKUP} 一个值覆盖全部结构化查询；</li>
 *   <li>{@code com.zl.d68.device.model.TicketCategory}（7 值）回答「这台设备的故障属于哪一类」——故障轴；</li>
 *   <li>本集回答「这句话该由哪个业务面回答」——细路由轴，把 {@code TOOL_LOOKUP} 拆成
 *       设备状态／工单查询／备件手册／备件库存四个可独立授权、独立定标的分支。</li>
 * </ul>
 *
 * <p><b>为什么不在 D66 的 {@code ChainIntent} 上直接加值</b>：{@code ChainIntent} 是 D66 已发布的
 * 链契约（{@code StageContracts} 阶段 2 的产出域、结论表 19 行的映射源、MCP/文档多处引用），
 * 往它塞细分支会让「是否进检索」这一布尔语义变成四值判断，且 D66 的 ③ 枚举合并议题至今待裁。
 * 本代的做法是<b>加分层、不动既有层</b>，两轴一致性由 {@code RouteTable#coherence} 交叉核对。</p>
 *
 * <p>取值纪律：工具名一律取 {@link ToolNames} 常量（守卫尺 G-31 钉死本包禁出现工具名字面量）；
 * 备件两轨（{@link #SPARE_MANUAL}／{@link #SPARE_STOCK}）刻意分立且互不替代——
 * T4 出参永久禁含库存/价格语义（C-6/H2），T5 才是库存事实源（H13 双轨物理分离）。
 * 把二者合成一个「备件分支」是历史上最常见的越权写法：一旦合成，
 * 手册摘录就能冒充库存答复。</p>
 */
public enum BusinessBranch {

    /** 知识问答：故障处置、参数含义、手册条款——唯一走主链检索与生成的分支。 */
    KNOWLEDGE_QA("知识问答", RouteTarget.MAIN_CHAIN_RAG, null,
            BranchAuthRequirement.TENANT_SCOPED, ChainIntent.KNOWLEDGE_QA, false, null),

    /** 设备状态（T1）：当前运行态、告警投影——需要设备在调用方可见域。 */
    DEVICE_STATUS("设备状态", RouteTarget.NATIVE_TOOL, ToolNames.GET_DEVICE_STATUS,
            BranchAuthRequirement.DEVICE_VISIBLE, ChainIntent.TOOL_LOOKUP, false, "设备编号"),

    /** 工单查询（T3）：既有工单的进度与状态只读投影——设备号或工单号至少给一个。 */
    TICKET_QUERY("工单查询", RouteTarget.NATIVE_TOOL, ToolNames.QUERY_MAINTENANCE_TICKET,
            BranchAuthRequirement.DEVICE_VISIBLE, ChainIntent.TOOL_LOOKUP, false, "设备编号或工单号"),

    /** 备件手册摘录（T4）：「要换什么件」的文本检索，<b>非库存、非价格</b>。 */
    SPARE_MANUAL("备件手册摘录", RouteTarget.NATIVE_TOOL, ToolNames.QUERY_SPARE_PART,
            BranchAuthRequirement.TENANT_SCOPED, ChainIntent.TOOL_LOOKUP, false, "备件名称或型号"),

    /** 备件库存（T5）：数量/单位/新鲜度的事实源，与 T4 物理分离。 */
    SPARE_STOCK("备件库存", RouteTarget.NATIVE_TOOL, ToolNames.QUERY_SPARE_STOCK,
            BranchAuthRequirement.TENANT_SCOPED, ChainIntent.TOOL_LOOKUP, false, "备件编码"),

    /** 工单草稿（写面）：路由层只移交工作流，本层绝不落笔建单。 */
    TICKET_DRAFT("工单草稿", RouteTarget.WORKFLOW, ToolNames.CREATE_TICKET_DRAFT,
            BranchAuthRequirement.WRITE_APPROVAL, ChainIntent.TICKET_DRAFT, true, "设备编号与故障现象"),

    /** 澄清追问：粗轴不可判定或细轴把握不足时的落点，不触达数据面。 */
    CLARIFY("澄清追问", RouteTarget.CLARIFICATION, null,
            BranchAuthRequirement.NONE, ChainIntent.UNKNOWN, false, null),

    /** 越界拒答：与设备知识域无关或命中安全边界，落 {@link RouteTarget#NONE}。 */
    OUT_OF_SCOPE_REJECT("越界拒答", RouteTarget.NONE, null,
            BranchAuthRequirement.NONE, ChainIntent.OUT_OF_SCOPE, false, null);

    private final String label;
    private final RouteTarget target;
    private final String toolName;
    private final BranchAuthRequirement auth;
    private final ChainIntent coarseIntent;
    private final boolean sideEffect;
    private final String factHint;

    BusinessBranch(String label, RouteTarget target, String toolName, BranchAuthRequirement auth,
                   ChainIntent coarseIntent, boolean sideEffect, String factHint) {
        this.label = label;
        this.target = target;
        this.toolName = toolName;
        this.auth = auth;
        this.coarseIntent = coarseIntent;
        this.sideEffect = sideEffect;
        this.factHint = factHint;
    }

    /** 中文分支名（路由表与误分类清单同源取值位）。 */
    public String label() {
        return label;
    }

    /** 该分支的执行面。 */
    public RouteTarget target() {
        return target;
    }

    /** 绑定的在册工具名；问答／澄清／越界三支无工具名（返回 {@code null}，禁自造）。 */
    public String boundToolName() {
        return toolName;
    }

    /** 授权要求。 */
    public BranchAuthRequirement auth() {
        return auth;
    }

    /** 期望的粗轴取值（用于两轴一致性核对，不是「必须相等」）。 */
    public ChainIntent coarseIntent() {
        return coarseIntent;
    }

    /** 是否业务写面（本集内唯一为真的是 {@link #TICKET_DRAFT}，且写动作在工作流侧发生）。 */
    public boolean isWriteSide() {
        return sideEffect;
    }

    /** 是否终态分支（澄清与越界不再向后推进）。 */
    public boolean isTerminalWithoutData() {
        return !target.touchesDataPlane();
    }

    /** 关键入参的中文提示位（缺失即转澄清，禁猜测放行）；无入参要求返回 {@code null}。 */
    public String factHint() {
        return factHint;
    }

    /** 在册分支数（文档与守卫尺同源取值，禁各处手写数字）。 */
    public static int rosterSize() {
        return values().length;
    }

    /**
     * 容错收敛：外部字面（可能来自模型提案）收敛到在册分支，不可识别即 {@link #CLARIFY}。
     *
     * <p>与既有 {@code ChainIntent.fromValue}／{@code TicketCategory.fromValue} 同构：<b>恒不抛</b>。
     * 兜底选 {@link #CLARIFY} 而非 {@code null} 或「最接近的分支」，理由是：模型给出不存在的分支名
     * 本身就是「把握不足」的证据，此时唯一安全动作是追问，不是猜。</p>
     */
    public static BusinessBranch fromValue(String value) {
        if (value == null) {
            return CLARIFY;
        }
        String normalized = value.trim().toUpperCase(java.util.Locale.ROOT);
        for (BusinessBranch branch : values()) {
            if (branch.name().equals(normalized)) {
                return branch;
            }
        }
        return CLARIFY;
    }
}
