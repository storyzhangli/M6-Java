package com.zl.d70.mainchain.route;

import com.zl.d70.mainchain.RuleIntentClassifier;
import com.zl.d70.mainchain.route.BusinessBranch;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 分支词表（细路由的<b>确定性</b>判定件，零模型调用）。
 *
 * <p>与 D66 {@code RuleIntentClassifier} 的分工：后者判「走哪条链」（5 值），本件判
 * 「链外由哪个业务面回答」（8 值）。两者<b>各自持有业务词表、互不引用</b>（越界位除外，见下），
 * 因为一轴改动不应连带另一轴的定标失效；两轴结论的一致性在 {@code RouteTable#coherenceOf}
 * 处核对，而不是在词表层合并。</p>
 *
 * <p>唯一例外是越界词：本件直接取 {@link RuleIntentClassifier#OUT_OF_SCOPE_MARKERS}，
 * <b>不复制一份</b>。理由是安全边界必须单点定义——两处各写一份越界词表，
 * 迟早会出现「一处加了赌博、另一处没加」的漂移，而越界词的漏判比误判代价高得多。</p>
 *
 * <p><b>优先级（自上而下）是设计结论</b>：
 * 越界 &gt; 工单草稿（写意图）&gt; 设备状态 &gt; 工单查询 &gt; 备件库存 &gt; 备件手册 &gt; 知识问答 &gt; 无命中。
 * 依据逐条：</p>
 * <ol>
 *   <li>越界最前：命中即拒，连澄清都不必问（无关请求没有补充信息的价值）；</li>
 *   <li>写意图先于读意图：把「报修」误判成「查状态」，用户会得到一条状态读数而不是一张工单，
 *       比多走一次移交代价高（沿 D66 同一结论）；</li>
 *   <li>结构化查询先于知识问答：设备读数、工单进度、备件库存不在文档语料里，走 RAG 只会拿到无关文本；</li>
 *   <li>库存先于手册：二者同现时主判落在手册更安全（手册文本永远不能冒充库存事实，C-6/H2 冻结语义），
 *       冲突位仍完整记录并触发澄清；</li>
 *   <li>无命中落 {@link BusinessBranch#CLARIFY}：本件<b>永不</b>猜测，也不借用模型提案兜底
 *       （提案只能经 {@code RouteConfidence} 降级后参与，见该类）。</li>
 * </ol>
 *
 * <p><b>多分支同现不选边</b>：只要命中 ≥2 个不同分支，{@link BranchMatch#conflicted()} 即为真，
 * 由 {@code RouteTable} 统一判为澄清。这不是保守，而是承认「一句话里同时有报修和查状态」
 * 时任何一侧的自动选择都有约一半概率错，而错的代价（写面误建单）不对称。</p>
 */
public final class BranchLexicon {

    /** 设备状态词（只收「查当前状态」的说法，不收「温度」「报警」这类话题词——否则问答会被误分流）。 */
    public static final List<String> DEVICE_STATUS_MARKERS = List.of(
            "设备状态", "运行状态", "当前状态", "实时状态", "现在什么状态", "状态如何",
            "在不在线", "是否在运行", "还在跑吗", "读数", "device status", "current state");

    /** 工单查询词（只读进度面；刻意不含裸「工单」二字，避免与写面词互相吞）。 */
    public static final List<String> TICKET_QUERY_MARKERS = List.of(
            "工单进度", "工单状态", "工单号", "查工单", "查询工单", "维修进度", "处理进度",
            "工单到哪", "有没有工单", "ticket status", "ticket progress");

    /** 备件库存词（T5 事实源）。 */
    public static final List<String> SPARE_STOCK_MARKERS = List.of(
            "库存", "还有多少", "有没有货", "到货", "采购", "库存量", "余量",
            "多少钱", "价格", "stock", "price");

    /** 备件手册摘录词（T4 文本检索，出参永久禁含库存/价格语义）。 */
    public static final List<String> SPARE_MANUAL_MARKERS = List.of(
            "备件清单", "需要什么备件", "换什么件", "备件型号", "备件对照", "备件手册",
            "易损件", "更换流程", "耗材", "spare part", "part list");

    /**
     * 工单草稿词（写面）。取 D66 {@code TICKET_MARKERS} 同集但<b>剔除「派单」</b>：
     * 该词与查询侧说法互相包含，保留会让「派单情况怎么样」被判成写意图。
     */
    public static final List<String> TICKET_DRAFT_MARKERS = List.of(
            "报修", "建单", "创建工单", "提工单", "开工单", "申请维修", "登记故障",
            "生成工单", "工单申请", "维修申请", "create ticket", "raise ticket");

    /**
     * 知识问答词（细轴，与 D66 粗轴词表内容相近但实例独立，见类注释）。
     *
     * <p><b>R2 增补（裁决 W-2）</b>：R1 的样例 S17「台账上写的主轴转速是多少」是 25 条里唯一一条
     * MISS 型误分类——细轴零命中直接落无分支澄清，把该进知识库的读请求挡在门外。根因是本组只收了
     * 「参数设置」这类<b>动作</b>说法，没收「台账／转速／参数值」这类<b>文档实体与量</b>说法。
     * 补词时刻意不写裸「参数」「转速值」之类过宽词面：本组在优先级序最末（第 7 位），
     * 词面越宽，与备件／库存组同现的概率越高，而同现即冲突即澄清，会让读路径大量退化成追问。</p>
     */
    public static final List<String> KNOWLEDGE_MARKERS = List.of(
            "故障", "报警", "错误码", "故障码", "怎么处理", "如何解决", "怎么修", "排查",
            "原因", "方法", "步骤", "手册", "说明书", "保养", "点检", "复位", "校准", "阈值",
            "含义", "是什么", "为什么", "参数设置", "参数值", "台账", "转速", "troubleshoot", "manual");

    /** 优先级序（唯一声明位；{@link #markerCatalog()} 与本表顺序必须一致，由守卫尺钉死）。 */
    private static final List<BusinessBranch> PRIORITY = List.of(
            BusinessBranch.OUT_OF_SCOPE_REJECT,
            BusinessBranch.TICKET_DRAFT,
            BusinessBranch.DEVICE_STATUS,
            BusinessBranch.TICKET_QUERY,
            BusinessBranch.SPARE_STOCK,
            BusinessBranch.SPARE_MANUAL,
            BusinessBranch.KNOWLEDGE_QA,
            BusinessBranch.CLARIFY);

    /** 命中原因码封闭字面（与既有 reasonCode 形状同构，不入任何错误码册）。 */
    public static final String HIT = "BRANCH_LEXICON_HIT";
    public static final String CONFLICT = "BRANCH_LEXICON_CONFLICT";
    public static final String FACT_FAULT_CODE = "BRANCH_FACT_FAULT_CODE";
    public static final String NONE = "BRANCH_LEXICON_NONE";

    /**
     * 在册词表的只读视图（按优先级序）。路由表导出、误分类清单与守卫尺共用本方法，
     * 禁任何消费点另写一份顺序或词表。
     */
    public static Map<BusinessBranch, List<String>> markerCatalog() {
        Map<BusinessBranch, List<String>> catalog = new LinkedHashMap<>();
        for (BusinessBranch branch : PRIORITY) {
            catalog.put(branch, markersOf(branch));
        }
        return catalog;
    }

    /** 单分支词表（越界位委托 D66，不在本类另立）。 */
    public static List<String> markersOf(BusinessBranch branch) {
        return switch (branch) {
            case OUT_OF_SCOPE_REJECT -> RuleIntentClassifier.OUT_OF_SCOPE_MARKERS;
            case TICKET_DRAFT -> TICKET_DRAFT_MARKERS;
            case DEVICE_STATUS -> DEVICE_STATUS_MARKERS;
            case TICKET_QUERY -> TICKET_QUERY_MARKERS;
            case SPARE_STOCK -> SPARE_STOCK_MARKERS;
            case SPARE_MANUAL -> SPARE_MANUAL_MARKERS;
            case KNOWLEDGE_QA -> KNOWLEDGE_MARKERS;
            case CLARIFY -> List.of();
        };
    }

    /** 优先级序下的分支清单（导出用，禁调用方排序）。 */
    public static List<BusinessBranch> priorityOrder() {
        return PRIORITY;
    }

    /**
     * 词面匹配主入口。
     *
     * @param facts 路由事实位（取 {@code question} 与 {@code rawFaultCode}）
     * @return 命中集与原因码（返回对象恒非空，候选集可为空）
     */
    public BranchMatch match(RouteFacts facts) {
        String text = facts.lexiconText();
        List<BusinessBranch> candidates = new ArrayList<>();
        List<String> markers = new ArrayList<>();
        for (BusinessBranch branch : PRIORITY) {
            String hit = firstHit(text, markersOf(branch));
            if (hit != null) {
                candidates.add(branch);
                markers.add(branch.name() + "=" + hit);
            }
        }
        if (!candidates.isEmpty()) {
            String reason = candidates.size() > 1 ? CONFLICT : HIT;
            return new BranchMatch(List.copyOf(candidates), List.copyOf(markers), reason);
        }
        boolean hasFaultCode = facts.rawFaultCode() != null
                || RuleIntentClassifier.FAULT_CODE_PATTERN.matcher(text).find();
        if (hasFaultCode) {
            return new BranchMatch(List.of(BusinessBranch.KNOWLEDGE_QA),
                    List.of(BusinessBranch.KNOWLEDGE_QA.name() + "=FAULT_CODE"), FACT_FAULT_CODE);
        }
        return new BranchMatch(List.of(), List.of(), NONE);
    }

    private static String firstHit(String lowerText, List<String> markers) {
        for (String marker : markers) {
            String needle = marker.toLowerCase(Locale.ROOT);
            if (lowerText.contains(needle)) {
                return needle;
            }
        }
        return null;
    }

    /**
     * 词面命中集。
     *
     * @param candidates 按优先级序的命中分支（可为空集）
     * @param markers    命中证据（形如 {@code BRANCH_NAME=marker}，供误分类清单逐条溯源）
     * @param reasonCode 封闭字面：{@link #HIT}／{@link #CONFLICT}／{@link #FACT_FAULT_CODE}／{@link #NONE}
     */
    public record BranchMatch(List<BusinessBranch> candidates, List<String> markers, String reasonCode) {

        public BranchMatch {
            candidates = List.copyOf(candidates);
            markers = List.copyOf(markers);
        }

        /** 主判分支（无命中为 {@code null}，由调用方按「不可判定」处理，禁在此猜测）。 */
        public BusinessBranch primary() {
            return candidates.isEmpty() ? null : candidates.get(0);
        }

        /** 是否多分支同现（冲突）。 */
        public boolean conflicted() {
            return candidates.size() > 1;
        }

        /** 命中分支名串（演示与清单用；无命中为单字符占位，禁空串以免表格塌陷）。 */
        public String candidateNames() {
            StringBuilder builder = new StringBuilder();
            for (BusinessBranch branch : candidates) {
                if (builder.length() > 0) {
                    builder.append(',');
                }
                builder.append(branch.name());
            }
            return builder.length() == 0 ? "-" : builder.toString();
        }
    }
}
