package com.zl.d73.mainchain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 意图分类器测试：词面覆盖、优先级互斥、候选采信边界。
 *
 * <p>本件的重点是<b>优先级</b>而非单词表：同一句话同时命中两类词时，结论必须唯一且可解释。
 * 若「报修」与「库存」共现时结论随机，移交面与检索面的零调用断言就失去意义。</p>
 */
class RuleIntentClassifierTest {

    private final RuleIntentClassifier classifier = new RuleIntentClassifier();

    private ChainIntent rule(String text) {
        return RuleIntentClassifier.ruleIntentOf(text.toLowerCase(Locale.ROOT), "NA");
    }

    // ───────────────── 词面逐表覆盖 ─────────────────

    @Test
    @DisplayName("I-01 四张词表的每个词都能被规则识别为对应意图")
    void everyMarkerIsRecognized() {
        for (String marker : RuleIntentClassifier.OUT_OF_SCOPE_MARKERS) {
            assertEquals(ChainIntent.OUT_OF_SCOPE, rule("请说说" + marker), "越界词失效: " + marker);
        }
        for (String marker : RuleIntentClassifier.TICKET_MARKERS) {
            assertEquals(ChainIntent.TICKET_DRAFT, rule("麻烦帮我" + marker), "建单词失效: " + marker);
        }
        for (String marker : RuleIntentClassifier.TOOL_MARKERS) {
            assertEquals(ChainIntent.TOOL_LOOKUP, rule("我想查一下" + marker), "工具词失效: " + marker);
        }
        for (String marker : RuleIntentClassifier.KNOWLEDGE_MARKERS) {
            assertEquals(ChainIntent.KNOWLEDGE_QA, rule("关于" + marker + "的说明"), "知识词失效: " + marker);
        }
    }

    @Test
    @DisplayName("I-02 词表规模锁定（增删词必须显式改断言，防无痕扩面）")
    void markerTableSizesArePinned() {
        assertEquals(10, RuleIntentClassifier.OUT_OF_SCOPE_MARKERS.size());
        assertEquals(13, RuleIntentClassifier.TICKET_MARKERS.size());
        assertEquals(18, RuleIntentClassifier.TOOL_MARKERS.size());
        assertEquals(25, RuleIntentClassifier.KNOWLEDGE_MARKERS.size());
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"VM-850 报 E-12 报警", "故障码 F03 是什么", "ALM_204 怎么处理", "A14 含义"})
    @DisplayName("I-03 含故障码模式的问句归入知识问答")
    void faultCodePatternMapsToKnowledge(String question) {
        assertEquals(ChainIntent.KNOWLEDGE_QA, rule(question), question);
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"你好", "帮个忙", "这个机器有点奇怪", ""})
    @DisplayName("I-04 无词面证据与无故障码时判为不可判定（禁猜测放行）")
    void noEvidenceIsUnknown(String question) {
        assertEquals(ChainIntent.UNKNOWN, rule(question), question);
    }

    @Test
    @DisplayName("I-05 归一故障码非 NA 即视为有故障码证据")
    void normalizedFaultCodeCountsAsEvidence() {
        assertEquals(ChainIntent.UNKNOWN, RuleIntentClassifier.ruleIntentOf("这个机器有点奇怪", "NA"));
        assertEquals(ChainIntent.KNOWLEDGE_QA, RuleIntentClassifier.ruleIntentOf("这个机器有点奇怪", "F03"));
    }

    @Test
    @DisplayName("I-06 空文本与 null 文本均不抛异常")
    void nullAndBlankTextAreSafe() {
        assertAll(
                () -> assertEquals(ChainIntent.UNKNOWN, RuleIntentClassifier.ruleIntentOf(null, null)),
                () -> assertEquals(ChainIntent.UNKNOWN, RuleIntentClassifier.ruleIntentOf("", "NA")),
                () -> assertEquals(ChainIntent.UNKNOWN, RuleIntentClassifier.ruleIntentOf("   ", null)));
    }

    // ───────────────── 优先级互斥 ─────────────────

    @Test
    @DisplayName("I-07 越界词优先于其余全部意图")
    void outOfScopeBeatsEverything() {
        assertEquals(ChainIntent.OUT_OF_SCOPE, rule("帮我看天气，顺便报修并查库存和处理报警"));
        assertEquals(ChainIntent.OUT_OF_SCOPE, rule("查库存 翻译"));
        assertEquals(ChainIntent.OUT_OF_SCOPE,
                RuleIntentClassifier.ruleIntentOf("帮我报修 股价怎么看", "NA"));
        assertEquals(ChainIntent.OUT_OF_SCOPE,
                RuleIntentClassifier.ruleIntentOf("天气 报警怎么处理", "E-12"));
    }

    @Test
    @DisplayName("I-08 建单意图优先于结构化查询与知识问答")
    void ticketBeatsToolAndKnowledge() {
        assertEquals(ChainIntent.TICKET_DRAFT, rule("备件没有货就报修，故障怎么处理"));
        assertEquals(ChainIntent.TICKET_DRAFT, rule("创建工单"));
    }

    @Test
    @DisplayName("I-09 结构化查询优先于知识问答")
    void toolBeatsKnowledge() {
        assertEquals(ChainIntent.TOOL_LOOKUP, rule("工单进度如何，处理手册在哪"));
        assertEquals(ChainIntent.TOOL_LOOKUP, rule("备件库存"));
    }

    // ───────────────── 候选采信与忽略 ─────────────────

    @Test
    @DisplayName("I-10 规则命中时模型候选一律忽略")
    void candidateIgnoredWhenRuleHits() {
        ChainPorts.IntentDecision d = classifier.classify("主轴温度报警怎么处理", "VM-850", "NA",
                new ChainPorts.IntentCandidate("TOOL_LOOKUP", "备件"));

        assertEquals(ChainIntent.KNOWLEDGE_QA, d.intent());
        assertEquals(ChainPorts.IntentSource.RULE, d.source());
        assertEquals("RULE_HIT", d.reasonCode());
        assertEquals(StageOutcome.PASSED, d.outcome());
    }

    @Test
    @DisplayName("I-11 规则无命中时采信候选并记为降级")
    void candidateAdoptedAsDegraded() {
        ChainPorts.IntentDecision d = classifier.classify("这个机器有点奇怪", null, "NA",
                new ChainPorts.IntentCandidate("KNOWLEDGE_QA", "机器 异常"));

        assertEquals(ChainIntent.KNOWLEDGE_QA, d.intent());
        assertEquals(ChainPorts.IntentSource.CANDIDATE, d.source());
        assertEquals("CANDIDATE_ADOPTED", d.reasonCode());
        assertEquals(StageOutcome.DEGRADED, d.outcome());
    }

    @Test
    @DisplayName("I-12 不可识别的候选字面收敛为澄清而非猜测")
    void unrecognizedCandidateClarifies() {
        ChainPorts.IntentDecision d = classifier.classify("这个机器有点奇怪", null, "NA",
                new ChainPorts.IntentCandidate("ADMIN_OVERRIDE", "全部"));

        assertEquals(ChainIntent.UNKNOWN, d.intent());
        assertEquals(ChainVerdict.NEEDS_CLARIFICATION, d.verdict());
        assertFalse(d.proceeds());
    }

    @Test
    @DisplayName("I-13 候选携带的检索词不得长于原问题两倍")
    void oversizedCandidateQueryIsRejected() {
        String shortQuestion = "报警";
        String longQuery = "x".repeat(RuleIntentClassifier.MAX_QUERY_RATIO * shortQuestion.length() + 1);
        assertEquals(shortQuestion, RuleIntentClassifier.adoptQuery(shortQuestion, longQuery));
        assertEquals("ax", RuleIntentClassifier.adoptQuery(shortQuestion, " ax "));
        assertEquals(shortQuestion, RuleIntentClassifier.adoptQuery(shortQuestion, "   "));
        assertEquals(shortQuestion, RuleIntentClassifier.adoptQuery(shortQuestion, null));
    }

    @Test
    @DisplayName("I-14 非问答意图不携带检索词（构造期闸门）")
    void nonKnowledgeIntentCarriesNoQuery() {
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.IntentDecision(
                ChainIntent.TICKET_DRAFT, "不该有检索词", "RULE_HIT", ChainPorts.IntentSource.RULE));
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.IntentDecision(
                ChainIntent.KNOWLEDGE_QA, "  ", "RULE_HIT", ChainPorts.IntentSource.RULE));
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.IntentDecision(
                ChainIntent.UNKNOWN, null, "RULE_HIT", ChainPorts.IntentSource.RULE));
    }

    @Test
    @DisplayName("I-15 分流意图的结论映射可核对且均不触模型")
    void handoffMappingsAreDistinct() {
        assertEquals(ChainVerdict.HANDOFF_WORKFLOW, ChainPorts.IntentDecision.handoffWorkflow("RULE_HIT").verdict());
        assertEquals(ChainVerdict.HANDOFF_TOOL, ChainPorts.IntentDecision.handoffTool("RULE_HIT").verdict());
        assertEquals(ChainVerdict.OUT_OF_SCOPE, ChainPorts.IntentDecision.outOfScope("RULE_HIT").verdict());
        for (ChainPorts.IntentDecision d : List.of(
                ChainPorts.IntentDecision.handoffWorkflow("RULE_HIT"),
                ChainPorts.IntentDecision.handoffTool("RULE_HIT"),
                ChainPorts.IntentDecision.outOfScope("RULE_HIT"))) {
            assertFalse(d.proceeds());
            assertTrue(d.verdict().modelNotCalled());
            assertEquals(StageOutcome.REJECTED, d.outcome());
        }
    }

    @Test
    @DisplayName("I-16 候选位无身份与路由字段（无法自我提权）")
    void candidateHasNoPrivilegeSlots() {
        List<String> names = java.util.Arrays.stream(ChainPorts.IntentCandidate.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();
        assertEquals(List.of("suggestedIntent", "suggestedQuery"), names);
        assertTrue(ChainPorts.IntentCandidate.empty().isEmpty());
        assertEquals(ChainIntent.UNKNOWN,
                new ChainPorts.IntentCandidate("NO_SUCH", null).intentOrUnknown());
        assertEquals(ChainIntent.KNOWLEDGE_QA,
                new ChainPorts.IntentCandidate("knowledge_qa", null).intentOrUnknown());
    }
}
