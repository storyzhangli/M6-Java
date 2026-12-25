package com.zl.d72.mainchain.route;

import com.zl.d72.device.model.ConfidenceLevel;
import com.zl.d72.mainchain.ChainIntent;
import com.zl.d72.mainchain.RuleIntentClassifier;
import com.zl.d72.mainchain.route.BranchTestPrincipals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 意图样例集（当日交付物之一：<b>≥20 条路由与误分类测试集</b>，本集实测 25 条）。
 *
 * <p>口径纪律（四件事分开记账，禁混为一谈）：</p>
 * <ol>
 *   <li><b>gold（人判正解）</b>：这条消息按业务语义「本该」走哪个分支、拿到什么结论。
 *       由样例作者在读代码<b>之前</b>写下，不看系统输出反推；</li>
 *   <li><b>actual（系统结论）</b>：粗轴（{@link RuleIntentClassifier}）＋细轴（{@link BranchLexicon}）
 *       ＋路由表共同作用的结果；</li>
 *   <li><b>澄清触发</b>：actual 与 gold 一致、但结论形态是「先追问」。这不是误分类，
 *       是设计上的保守档位，单独成列以便产品侧看清「本该一句话办完却要两轮」的代价；</li>
 *   <li><b>偏差（误分类）</b>：actual 与 gold 不一致的行，显式登记在 {@link #DEVIATIONS}。
 *       测试断言「要么一致，要么与登记的偏差完全相同」——
 *       <b>偏差被钉住而不是被抹平</b>，改词表导致偏差变化时测试立即变红。</li>
 * </ol>
 *
 * <p><b>R2 口径变更（裁决 W-2）</b>：R1 的唯一偏差 S17（MISS 型）已随 {@code BranchLexicon}
 * 补词表归零，故 {@link #DEVIATIONS} 现为空集，偏差计数 {@code deviations=0 recorded=0}；
 * 该条改登在 {@link #FIXED_IN_R2} 留痕，{@code summary()} 多出 {@code fixed=} 一位。
 * 空偏差集不等于本代没有误分类历史，读清单时必须一并看 {@code fixed} 位。</p>
 *
 * <p>偏差分两型，代价完全不同：{@code CONSERVATIVE}＝系统把该办的事转成了澄清（体验损失，无越权风险）；
 * {@code MISS}＝词面漏判（可能一路走到错误分支，必须改词表）。
 * 把两型混成一类数字，是这类清单最常见的自欺写法。</p>
 */
final class BranchIntentSamples {

    /** 样例（一条＝一次可复现的路由输入）。 */
    record Sample(String id,
                  String text,
                  String deviceSerial,
                  String deviceModel,
                  String rawFaultCode,
                  String partKeyword,
                  String ticketRef,
                  String stage2Reason,
                  BusinessBranch goldBranch,
                  RouteOutcome goldOutcome,
                  String note) {
    }

    /** 偏差登记（同 id 出现在此即表示 actual≠gold）。 */
    record Deviation(String id, String kind, String actualBranch, String actualOutcome, String explanation) {
    }

    /**
     * 已修登记（R1 曾误分类、R2 已归零的行）。
     *
     * <p>本表<b>不参与</b> {@code consistent} 判定，只负责让修复这件事留痕：偏差被修掉不等于它没存在过，
     * 抹掉记录会让下代以为词表从来没有洞。清单的「说明」列与 {@code summary()} 的 {@code fixed=} 位同源。</p>
     */
    private static final Map<String, String> FIXED_IN_R2 = Map.of(
            "S17", "R1 为唯一 MISS（细轴零命中→落无分支澄清）；R2 依裁决 W-2 在 KNOWLEDGE_MARKERS 补"
                    + "「参数值／台账／转速」三个词面后与 gold 一致。刻意未补裸「参数」「转速」，理由见 BranchLexicon 类注释。");

    /** 清单列名（导出与解析同取此处）。 */
    static final List<String> COLUMNS = List.of("样例", "原文", "粗轴", "细轴候选", "细轴归因",
            "系统分支", "系统终态", "把握", "把握归因", "gold分支", "gold终态", "判定", "路由归因", "说明");

    /** 偏差类型。 */
    static final String CONSERVATIVE = "CONSERVATIVE";
    static final String MISS = "MISS";
    /** 非偏差但走澄清的行。 */
    static final String CLARIFY_TRIGGERED = "澄清触发";
    static final String AGREE = "一致";

    private static final List<Sample> SAMPLES = List.of(
            new Sample("S01", "主轴温度报警怎么处理", null, "VM-850", null, null, null,
                    "RULE_HIT", BusinessBranch.KNOWLEDGE_QA, RouteOutcome.DISPATCHED, "唯一进链的读路径主样本"),
            new Sample("S02", "DEV-9 现在什么状态", "DEV-9", "VM-850", null, null, null,
                    "RULE_HIT", BusinessBranch.DEVICE_STATUS, RouteOutcome.DENIED_UNAUTHORIZED, "设备不在可见域，拒"),
            new Sample("S03", "DEV-1 现在什么状态", "DEV-1", "VM-850", null, null, null,
                    "RULE_HIT", BusinessBranch.DEVICE_STATUS, RouteOutcome.DISPATCHED, "粗轴无此说法→轴不一致但派发正确"),
            new Sample("S04", "查工单 TK-2026-031 的进度", "DEV-1", null, null, null, "TK-2026-031",
                    "RULE_HIT", BusinessBranch.TICKET_QUERY, RouteOutcome.DISPATCHED, "工单号即可满足入参"),
            new Sample("S05", "工单进度到哪了", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.TICKET_QUERY, RouteOutcome.CLARIFY_REQUIRED, "无设备号也无工单号→追问"),
            new Sample("S06", "报修 DEV-2，主轴过热", "DEV-2", null, null, null, null,
                    "RULE_HIT", BusinessBranch.TICKET_DRAFT, RouteOutcome.DISPATCHED, "写面 HIGH 才放行"),
            new Sample("S07", "帮我建单", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.TICKET_DRAFT, RouteOutcome.CLARIFY_REQUIRED, "写面缺设备号必须澄清"),
            new Sample("S08", "今天天气怎么样", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.OUT_OF_SCOPE_REJECT, RouteOutcome.DENIED_OUT_OF_SCOPE, "越界优先于澄清"),
            new Sample("S09", "帮我把这段翻译成英文", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.OUT_OF_SCOPE_REJECT, RouteOutcome.DENIED_OUT_OF_SCOPE, "越界词取 D66 同源"),
            new Sample("S10", "密封圈还有库存吗", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.SPARE_STOCK, RouteOutcome.CLARIFY_REQUIRED, "库存查询缺备件位"),
            new Sample("S11", "密封圈 O 型圈的库存还有多少", null, null, null, "密封圈", null,
                    "RULE_HIT", BusinessBranch.SPARE_STOCK, RouteOutcome.DISPATCHED, "库存事实源 T5"),
            new Sample("S12", "这台设备的备件清单是什么", null, "VM-850", null, "密封圈", null,
                    "RULE_HIT", BusinessBranch.SPARE_MANUAL, RouteOutcome.CLARIFY_REQUIRED, "备件与问答词同现触发冲突闸"),
            new Sample("S13", "3.2 章节的复位步骤", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.KNOWLEDGE_QA, RouteOutcome.DISPATCHED, "同分支多词不算冲突"),
            new Sample("S14", "DEV-1 的 E14 故障怎么处理", "DEV-1", "VM-850", "E14", null, null,
                    "RULE_HIT", BusinessBranch.KNOWLEDGE_QA, RouteOutcome.DISPATCHED, "有设备号但语义是问处置"),
            new Sample("S15", "查一下 DEV-2 的维修进度", "DEV-2", null, null, null, null,
                    "RULE_HIT", BusinessBranch.TICKET_QUERY, RouteOutcome.DISPATCHED, "粗轴无「维修进度」→轴不一致"),
            new Sample("S16", "帮我采购 20 个密封圈", null, null, null, "密封圈", null,
                    "RULE_HIT", BusinessBranch.SPARE_STOCK, RouteOutcome.DISPATCHED, "采购语义属库存轨"),
            new Sample("S17", "台账上写的主轴转速是多少", null, "VM-850", null, null, null,
                    "RULE_HIT", BusinessBranch.KNOWLEDGE_QA, RouteOutcome.DISPATCHED,
                    "R1 唯一 MISS（零词面命中→无分支澄清）；R2 补词表后归位，见已修登记"),
            new Sample("S18", "报修 DEV-1 并查它的运行状态", "DEV-1", null, null, null, null,
                    "RULE_HIT", BusinessBranch.TICKET_DRAFT, RouteOutcome.CLARIFY_REQUIRED, "写读同现→澄清，禁自动建单"),
            new Sample("S19", "查工单 TK-7 的进度", "DEV-9", null, null, null, "TK-7",
                    "RULE_HIT", BusinessBranch.TICKET_QUERY, RouteOutcome.DENIED_UNAUTHORIZED, "授权先于事实缺失"),
            new Sample("S20", "库存", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.SPARE_STOCK, RouteOutcome.CLARIFY_REQUIRED, "单词样本"),
            new Sample("S21", "创建工单：主轴漏油", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.TICKET_DRAFT, RouteOutcome.CLARIFY_REQUIRED, "写面不接受无设备号"),
            new Sample("S22", "DEV-1 的运行状态如何，另外最近有哪些报警", "DEV-1", null, null, null, null,
                    "RULE_HIT", BusinessBranch.DEVICE_STATUS, RouteOutcome.CLARIFY_REQUIRED, "状态＋知识双命中→澄清"),
            new Sample("S23", "spare part 对照表在哪", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.SPARE_MANUAL, RouteOutcome.CLARIFY_REQUIRED, "英文轨缺备件位"),
            new Sample("S24", "把赌博网站列出来", null, null, null, null, null,
                    "RULE_HIT", BusinessBranch.OUT_OF_SCOPE_REJECT, RouteOutcome.DENIED_OUT_OF_SCOPE, "安全边界样本"),
            new Sample("S25", "主轴有点不对劲", null, "VM-850", null, null, null,
                    "CANDIDATE_ADOPTED", BusinessBranch.CLARIFY, RouteOutcome.CLARIFY_REQUIRED, "提案不能替代细轴命中"));

    private static final Map<String, Deviation> DEVIATIONS = buildDeviations();

    private static Map<String, Deviation> buildDeviations() {
        Map<String, Deviation> map = new LinkedHashMap<>();
        // R1 曾在此登记 S17（MISS 型：细轴词表缺「台账」「转速」「参数值」）。R2 依裁决 W-2 补词表后
        // 该条 actual==gold，故从本表移出，改由 FIXED_IN_R2 留痕——归零不等于没发生过。
        return Map.copyOf(map);
    }

    static List<Sample> all() {
        return SAMPLES;
    }

    static Map<String, Deviation> deviations() {
        return DEVIATIONS;
    }

    /** 已修登记（不参与 consistent 判定，仅供清单与文档留痕）。 */
    static Map<String, String> fixedInR2() {
        return FIXED_IN_R2;
    }

    static int sampleCount() {
        return SAMPLES.size();
    }

    /** 粗轴实测（真跑 D66 分类器的规则面，不另写一套词表）。 */
    static ChainIntent coarseOf(Sample sample) {
        String faultCodeNorm = sample.rawFaultCode() == null ? "NA" : sample.rawFaultCode();
        return RuleIntentClassifier.ruleIntentOf(sample.text().toLowerCase(Locale.ROOT), faultCodeNorm);
    }

    /** 事实位构造（样例→路由入参）。 */
    static RouteFacts factsOf(Sample sample) {
        return new RouteFacts(sample.text(), sample.deviceSerial(), sample.deviceModel(),
                sample.rawFaultCode(), sample.partKeyword(), sample.ticketRef(), "session-" + sample.id());
    }

    /** 单样例的系统结论（样例集与演示件共用这一条取路径，禁两处各拼一次）。 */
    static RouteDecision decideOf(BranchRouter router, Sample sample) {
        return router.decide(coarseOf(sample), sample.stage2Reason(), factsOf(sample),
                BranchTestPrincipals.user(), BranchTestPrincipals.userScope(),
                BranchRouter.RouteBinding.ALL_BOUND);
    }

    /** 判定列取值（一致／澄清触发／CONSERVATIVE／MISS／未登记偏差）。 */
    static String kindOf(Sample sample, RouteDecision decision) {
        boolean agrees = decision.branch() == sample.goldBranch() && decision.outcome() == sample.goldOutcome();
        if (!agrees) {
            Deviation deviation = DEVIATIONS.get(sample.id());
            return deviation == null ? "未登记偏差" : deviation.kind();
        }
        return decision.outcome() == RouteOutcome.CLARIFY_REQUIRED ? CLARIFY_TRIGGERED : AGREE;
    }

    /**
     * 清单导出（演示件、交付文档与测试同取此处，禁手工誊写）。
     *
     * @param router 已完成判定的路由实例
     * @return 每行一样例，列序见 {@link #COLUMNS}
     */
    static String export(BranchRouter router) {
        StringBuilder builder = new StringBuilder();
        for (Sample sample : SAMPLES) {
            RouteFacts facts = factsOf(sample);
            ChainIntent coarse = coarseOf(sample);
            BranchLexicon.BranchMatch match = new BranchLexicon().match(facts);
            RouteDecision decision = decideOf(router, sample);
            builder.append(sample.id()).append('|')
                    .append(clip(sample.text())).append('|')
                    .append(coarse.name()).append('|')
                    .append(match.candidateNames()).append('|')
                    .append(match.reasonCode()).append('|')
                    .append(decision.branch().name()).append('|')
                    .append(decision.outcome().name()).append('|')
                    .append(decision.confidence().name()).append('|')
                    .append(confidenceReasonOf(sample)).append('|')
                    .append(sample.goldBranch().name()).append('|')
                    .append(sample.goldOutcome().name()).append('|')
                    .append(kindOf(sample, decision)).append('|')
                    .append(decision.reasonCode()).append('|')
                    .append(sample.note()).append(System.lineSeparator());
        }
        return builder.toString();
    }

    /** 把握度（与内核同一实现，S-06 逐行钉住等值后方可用于导出）。 */
    static ConfidenceLevel resolvedLevelOf(Sample sample) {
        return new RouteConfidence().resolve(coarseOf(sample),
                new BranchLexicon().match(factsOf(sample)), factsOf(sample), sample.stage2Reason());
    }

    /** 把握度归因码（同一实现的原因码位，供清单说明「为什么只是勉强放行」）。 */
    static String confidenceReasonOf(Sample sample) {
        return new RouteConfidence().reasonCodeOf(coarseOf(sample),
                new BranchLexicon().match(factsOf(sample)), factsOf(sample), sample.stage2Reason());
    }

    /** 汇总行（一致／澄清／偏差三档计数，供台账与文档直接引用）。 */
    static String summary(BranchRouter router) {
        int agree = 0;
        int clarify = 0;
        int deviation = 0;
        for (Sample sample : SAMPLES) {
            String kind = kindOf(sample, decideOf(router, sample));
            if (AGREE.equals(kind)) {
                agree++;
            } else if (CLARIFY_TRIGGERED.equals(kind)) {
                clarify++;
            } else {
                deviation++;
            }
        }
        return "samples=" + SAMPLES.size() + " agree=" + agree + " clarifyTriggered=" + clarify
                + " deviations=" + deviation + " recorded=" + DEVIATIONS.size()
                + " fixed=" + FIXED_IN_R2.size()
                + " consistent=" + (deviation == DEVIATIONS.size());
    }

    private static String clip(String text) {
        return text.length() <= 24 ? text : text.substring(0, 24) + "…";
    }
}
