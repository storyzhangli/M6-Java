package com.zl.d70.mainchain.route;

import com.zl.d70.device.model.ConfidenceLevel;
import com.zl.d70.mainchain.ChainIntent;
import com.zl.d70.mainchain.route.BranchLexicon;
import com.zl.d70.mainchain.route.BusinessBranch;
import com.zl.d70.mainchain.route.RouteFacts;
import com.zl.d70.mainchain.route.RouteTarget;

/**
 * 把握度收敛件（把「两轴是否互证、入参是否齐、结论来自规则还是模型」折成定性等级）。
 *
 * <p><b>为什么只有三档、且不给分数</b>：既有 {@link ConfidenceLevel} 的类注释已经写明
 * 「仅用于表达当前判断的把握程度，<b>不是概率、不输出百分比</b>，避免把定性判断伪装成精确数值」。
 * 本件严格沿用，不新造 0-1 置信度、不做词频加权、不接受模型自报的 confidence 字段
 * （模型说「我有 0.95 把握」在类型层面就无处可进——{@code AgentProposal} 只有三个文本位）。</p>
 *
 * <p>收敛规则（自上而下，先命中先出，{@link #reasonCodeOf} 与 {@link #resolve} 同源）：</p>
 * <ol>
 *   <li>细轴无命中 → {@code LOW}（连分支都没有，谈不上把握）；</li>
 *   <li>越界命中 → {@code HIGH}（越界词是硬边界，不需要设备事实背书）；</li>
 *   <li>多分支冲突 → {@code LOW}（一句话两件事，自动选边就是猜）；</li>
 *   <li>粗轴结论来自<b>模型提案被采信</b>（阶段 2 原因码 {@link #REASON_CANDIDATE_ADOPTED}）
 *       → 上限 {@code MEDIUM}。这不是对模型的不信任表演，而是 D64 已确立的边界：
 *       路由判定权在确定性代码，模型只能提案，因此提案永远不能给出「高把握」的通行证；</li>
 *   <li>两轴不一致（如细轴判备件、粗轴判知识问答）→ {@code MEDIUM}；</li>
 *   <li>关键入参缺失（如走 T1 却没有设备号）→ {@code MEDIUM}（分支明确、事实不足，
 *       处置动作是澄清而非拒绝）；</li>
 *   <li>规则命中、单分支、两轴一致、入参齐 → {@code HIGH}。</li>
 * </ol>
 *
 * <p>写面额外门槛不在此处实现，而在 {@code RouteTable} 的行判定里——
 * {@code TICKET_DRAFT} 只接受 {@code HIGH}，其余把握度一律澄清。
 * 分开写的理由：把握度是<b>事实判断</b>，写面许可是<b>策略判断</b>，
 * 混在一起会导致「调整写面策略」时改动定标口径。</p>
 */
public final class RouteConfidence {

    /** D66 阶段 2 的规则命中原因码（本件只读比对，不生产）。 */
    public static final String REASON_RULE_HIT = "RULE_HIT";

    /** D66 阶段 2 的模型提案采信原因码（命中即封顶 {@code MEDIUM}）。 */
    public static final String REASON_CANDIDATE_ADOPTED = "CANDIDATE_ADOPTED";

    /**
     * 收敛主入口。
     *
     * @param coarseIntent    粗轴结论（来自 {@code ChainRun#intent()}）
     * @param match           细轴词面命中集
     * @param facts           路由事实位
     * @param stage2ReasonCode 主链阶段 2 的原因码（判定结论来自规则还是提案；可空视为规则命中）
     * @return 定性把握度
     */
    public ConfidenceLevel resolve(ChainIntent coarseIntent,
                                   BranchLexicon.BranchMatch match,
                                   RouteFacts facts,
                                   String stage2ReasonCode) {
        BusinessBranch primary = match.primary();
        if (primary == null) {
            return ConfidenceLevel.LOW;
        }
        if (primary == BusinessBranch.OUT_OF_SCOPE_REJECT) {
            return ConfidenceLevel.HIGH;
        }
        if (match.conflicted()) {
            return ConfidenceLevel.LOW;
        }
        if (REASON_CANDIDATE_ADOPTED.equals(stage2ReasonCode)) {
            return ConfidenceLevel.MEDIUM;
        }
        if (!coherent(coarseIntent, primary)) {
            return ConfidenceLevel.MEDIUM;
        }
        if (!facts.satisfies(primary)) {
            return ConfidenceLevel.MEDIUM;
        }
        return ConfidenceLevel.HIGH;
    }

    /**
     * 两轴一致性判据：细轴分支声明的期望粗轴是否等于实际粗轴。
     *
     * <p>粗轴为 {@code TOOL_LOOKUP} 时，四个结构化子分支都视为一致（{@code TOOL_LOOKUP} 本就是它们的并集）；
     * 粗轴 {@code UNKNOWN} 但细轴命中，属「规则补上了粗轴没抓到的意图」，视为不一致但<b>不否定</b>细轴——
     * 细轴词表更新，本代允许它领先一步，代价只是把握度降一档。</p>
     */
    public static boolean coherent(ChainIntent coarseIntent, BusinessBranch branch) {
        if (coarseIntent == null || branch == null) {
            return false;
        }
        ChainIntent expected = branch.coarseIntent();
        if (coarseIntent == ChainIntent.TOOL_LOOKUP && branch.target() == RouteTarget.NATIVE_TOOL) {
            return true;
        }
        return coarseIntent == expected;
    }

    /** 把握度取值依据的字面码（进演示件与误分类清单，逐条可溯源）。 */
    public String reasonCodeOf(ChainIntent coarseIntent,
                               BranchLexicon.BranchMatch match,
                               RouteFacts facts,
                               String stage2ReasonCode) {
        BusinessBranch primary = match.primary();
        if (primary == null) {
            return "CONF_NO_BRANCH_HIT";
        }
        if (primary == BusinessBranch.OUT_OF_SCOPE_REJECT) {
            return "CONF_OUT_OF_SCOPE_MARK";
        }
        if (match.conflicted()) {
            return "CONF_BRANCH_CONFLICT";
        }
        if (REASON_CANDIDATE_ADOPTED.equals(stage2ReasonCode)) {
            return "CONF_PROPOSAL_BOUNDED";
        }
        if (!coherent(coarseIntent, primary)) {
            return "CONF_AXIS_INCOHERENT";
        }
        if (!facts.satisfies(primary)) {
            return "CONF_FACT_MISSING";
        }
        return "CONF_RULE_COHERENT";
    }
}
