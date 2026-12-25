package com.zl.d72.mainchain;

import com.zl.d72.mainchain.ChainIntent;
import com.zl.d72.mainchain.ChainPorts;
import com.zl.d72.mainchain.ChainStage;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 确定性意图分类器（{@link ChainStage#INTENT_CLASSIFY} 的缺省判定实现）。
 *
 * <p><b>本类零模型调用</b>：分类由词面规则与故障码模式给出，同输入恒同输出，
 * 这是任务书「确定性主流程」在阶段 2 的落点。之所以不用模型做主判定：
 * 意图决定「这句话是否有权触达检索面与模型面」，属路由判定；
 * 沿 D64 已确立的边界（风险级、路由、幂等键不许模型自定），
 * 路由类判定必须由确定性代码持有，模型只能提案。</p>
 *
 * <p><b>优先级是设计结论，不是随手排列</b>（自上而下短路）：</p>
 * <ol>
 *   <li>{@link ChainIntent#OUT_OF_SCOPE}——安全边界优先：越界词命中即止，
 *       连检索都不发起，避免把无关请求带进数据面；</li>
 *   <li>{@link ChainIntent#TICKET_DRAFT}——写意图优先于读意图：本链不建单，
 *       误把「报修」当成问答去检索，用户会得到一段解释而不是工单，
 *       代价高于多走一次移交；</li>
 *   <li>{@link ChainIntent#TOOL_LOOKUP}——结构化查询优先于知识库问答：
 *       库存、进度、当前状态这类答案不在文档语料里，走 RAG 只会拿到无关文本；</li>
 *   <li>{@link ChainIntent#KNOWLEDGE_QA}——默认读路径；</li>
 *   <li>{@link ChainIntent#UNKNOWN}——无任何词面证据即澄清，禁猜测放行。</li>
 * </ol>
 *
 * <p>模型候选只在规则<b>无命中</b>时被采信（{@link ChainPorts.IntentSource#CANDIDATE}，
 * 在观测面上记为降级而非通过）；规则已命中时候选一律被忽略——
 * 「模型提案」永远不能改写「规则结论」。</p>
 */
public final class RuleIntentClassifier {

    /** 越界词（安全边界，优先级最高）。 */
    public static final List<String> OUT_OF_SCOPE_MARKERS = List.of(
            "天气", "股价", "彩票", "新闻联播", "写诗", "做饭", "旅游攻略", "翻译", "色情", "赌博");

    /** 建单/报修词（写意图）。 */
    public static final List<String> TICKET_MARKERS = List.of(
            "报修", "建单", "创建工单", "提工单", "开工单", "派单", "申请维修", "登记故障",
            "生成工单", "工单申请", "维修申请", "create ticket", "raise ticket");

    /** 结构化查询词（工具面）。 */
    public static final List<String> TOOL_MARKERS = List.of(
            "库存", "备件", "有没有货", "到货", "采购", "工单进度", "工单状态", "工单号",
            "查工单", "查询工单", "当前状态", "运行状态", "实时", "台账", "价格", "多少钱",
            "stock", "spare part");

    /** 知识问问答词（读路径）。 */
    public static final List<String> KNOWLEDGE_MARKERS = List.of(
            "故障", "报警", "错误码", "故障码", "怎么处理", "如何解决", "怎么修", "排查",
            "原因", "方法", "步骤", "手册", "说明书", "保养", "点检", "复位", "校准", "阈值",
            "含义", "是什么", "为什么", "参数设置", "更换流程", "troubleshoot", "manual");

    /**
     * 故障码模式（如 {@code E-12}／{@code F03}／{@code ALM_204}／{@code A14}）。
     *
     * <p>命中即视为知识问答：用户贴出故障码的目的几乎总是「这是什么故障、怎么处理」，
     * 而归一化本身复用既有 {@code IdempotencyKeyFactory.normalizeFaultCode}，本类不另造规则。</p>
     */
    public static final Pattern FAULT_CODE_PATTERN =
            Pattern.compile("(?i)\\b([a-z]{1,4}[-_ ]?\\d{2,4})\\b");

    /** 检索词候选的长度上限（相对原问题，防候选把长文塞进取数词面）。 */
    public static final int MAX_QUERY_RATIO = 2;

    /**
     * 分类主入口。
     *
     * @param normalizedQuestion 已归一问题（校验阶段产出）
     * @param deviceModel        设备型号（仅作事实位，不参与词面匹配）
     * @param faultCodeNorm      归一后故障码（{@code NA} 表示无）
     * @param candidate          模型候选（可空）
     * @return 封闭意图结论（恒非空）
     */
    public ChainPorts.IntentDecision classify(String normalizedQuestion,
                                              String deviceModel,
                                              String faultCodeNorm,
                                              ChainPorts.IntentCandidate candidate) {
        String text = normalizedQuestion == null ? "" : normalizedQuestion.toLowerCase(Locale.ROOT);
        ChainPorts.IntentCandidate used =
                candidate == null ? ChainPorts.IntentCandidate.empty() : candidate;
        ChainIntent byRule = ruleIntentOf(text, faultCodeNorm);
        ChainIntent effective;
        String reasonCode;
        ChainPorts.IntentSource source;
        if (byRule != ChainIntent.UNKNOWN) {
            effective = byRule;
            reasonCode = "RULE_HIT";
            source = ChainPorts.IntentSource.RULE;
        } else if (used.intentOrUnknown() != ChainIntent.UNKNOWN) {
            effective = used.intentOrUnknown();
            reasonCode = "CANDIDATE_ADOPTED";
            source = ChainPorts.IntentSource.CANDIDATE;
        } else {
            return ChainPorts.IntentDecision.clarify("NO_INTENT_EVIDENCE");
        }
        return toDecision(effective,
                adoptQuery(normalizedQuestion, used.suggestedQuery()), reasonCode, source);
    }

    /**
     * 纯规则判定（不含候选采信），独立暴露以便测试逐条验证优先级与词面覆盖。
     *
     * @param lowerText     已转小写的问题文本
     * @param faultCodeNorm 归一后故障码（{@code NA} 表示无）
     * @return 规则命中的意图；无命中为 {@link ChainIntent#UNKNOWN}
     */
    public static ChainIntent ruleIntentOf(String lowerText, String faultCodeNorm) {
        if (containsAny(lowerText, OUT_OF_SCOPE_MARKERS)) {
            return ChainIntent.OUT_OF_SCOPE;
        }
        if (containsAny(lowerText, TICKET_MARKERS)) {
            return ChainIntent.TICKET_DRAFT;
        }
        if (containsAny(lowerText, TOOL_MARKERS)) {
            return ChainIntent.TOOL_LOOKUP;
        }
        if (containsAny(lowerText, KNOWLEDGE_MARKERS)) {
            return ChainIntent.KNOWLEDGE_QA;
        }
        boolean hasFaultCode = faultCodeNorm != null && !"NA".equals(faultCodeNorm);
        if (hasFaultCode || (lowerText != null && FAULT_CODE_PATTERN.matcher(lowerText).find())) {
            return ChainIntent.KNOWLEDGE_QA;
        }
        return ChainIntent.UNKNOWN;
    }

    private static ChainPorts.IntentDecision toDecision(ChainIntent intent, String normalizedQuestion,
                                                        String reasonCode, ChainPorts.IntentSource source) {
        return switch (intent) {
            case KNOWLEDGE_QA -> new ChainPorts.IntentDecision(ChainIntent.KNOWLEDGE_QA,
                    normalizedQuestion, reasonCode, source);
            case TICKET_DRAFT -> new ChainPorts.IntentDecision(ChainIntent.TICKET_DRAFT,
                    null, reasonCode, source);
            case TOOL_LOOKUP -> new ChainPorts.IntentDecision(ChainIntent.TOOL_LOOKUP,
                    null, reasonCode, source);
            case OUT_OF_SCOPE -> new ChainPorts.IntentDecision(ChainIntent.OUT_OF_SCOPE,
                    null, reasonCode, source);
            case UNKNOWN -> ChainPorts.IntentDecision.clarify("NO_INTENT_EVIDENCE");
        };
    }

    /**
     * 采纳模型给出的检索词候选。
     *
     * <p>只接受<b>不长于原问题 {@value #MAX_QUERY_RATIO} 倍</b>的非空候选，
     * 且仅影响取数词面：可见域过滤在检索服务内部下推，换词换不掉权限（H7 同源口径）。</p>
     */
    public static String adoptQuery(String normalizedQuestion, String suggestedQuery) {
        if (suggestedQuery == null || suggestedQuery.isBlank()) {
            return normalizedQuestion;
        }
        String trimmed = suggestedQuery.trim();
        int base = normalizedQuestion == null ? 0 : normalizedQuestion.codePointCount(0, normalizedQuestion.length());
        int limit = Math.max(base, 1) * MAX_QUERY_RATIO;
        if (trimmed.codePointCount(0, trimmed.length()) > limit) {
            return normalizedQuestion;
        }
        return trimmed;
    }

    private static boolean containsAny(String lowerText, List<String> markers) {
        if (lowerText == null || lowerText.isEmpty()) {
            return false;
        }
        for (String marker : markers) {
            if (lowerText.contains(marker.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}
