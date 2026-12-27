package com.zl.d74.recovery;

import com.zl.d74.common.ResultCode;
import com.zl.d74.mainchain.ChainVerdict;
import com.zl.d74.mainchain.StageOutcome;
import com.zl.d74.mainchain.route.RouteOutcome;
import com.zl.d74.recovery.RecoveryFixtures;
import com.zl.d74.recovery.RecoverySourceScan;
import com.zl.d74.resilience.ModelErrorCategory;
import com.zl.d74.statemachine.StateErrorKind;
import com.zl.d74.tool.ToolOutcome;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 跨层一致性与结构禁令单测（X 面）。
 *
 * <p>两个目的：① 前代每个结论枚举都<b>逐一过一遍分类器</b>，登记「翻译几个、留空几个」，
 * 让「恢复层不越权裁决」成为可核对的数字；② 把只能靠人盯的禁令（不引 Spring、不自造
 * 循环、不新增错误码）转成源码扫描判据，改坏了当场红。</p>
 */
@DisplayName("跨层一致与结构禁令（X）")
class RecoveryCrossLayerTest {

    private static int countedNotNull(FailureSignal[] signals) {
        int n = 0;
        for (FailureSignal s : signals) {
            if (s != null) {
                n++;
            }
        }
        return n;
    }

    @Test
    @DisplayName("X-01 节点结论 8 值全覆盖：5 翻译 3 留空")
    void nodeOutcomeTotal() {
        FailureSignal[] out = new FailureSignal[NodeOutcome.values().length];
        int i = 0;
        for (NodeOutcome o : NodeOutcome.values()) {
            out[i++] = FailureClassifier.fromNodeOutcome(FailureSite.EVIDENCE_RETRIEVAL, o, 1);
        }
        assertEquals(8, NodeOutcome.values().length);
        assertEquals(5, countedNotNull(out), "ACCEPTED／DEGRADED／NOT_REACHED 不属故障");
    }

    @Test
    @DisplayName("X-02 主链阶段结论 8 值全覆盖：4 翻译 4 留空")
    void stageOutcomeTotal() {
        FailureSignal[] out = new FailureSignal[StageOutcome.values().length];
        int i = 0;
        for (StageOutcome o : StageOutcome.values()) {
            out[i++] = FailureClassifier.fromStageOutcome(FailureSite.ANSWER_GENERATION, o, 1);
        }
        assertEquals(8, StageOutcome.values().length);
        assertEquals(4, countedNotNull(out));
    }

    @Test
    @DisplayName("X-03 工具结论 7 值全覆盖：6 翻译 1 留空，且未扩枚举")
    void toolOutcomeTotal() {
        FailureSignal[] out = new FailureSignal[ToolOutcome.values().length];
        int i = 0;
        for (ToolOutcome o : ToolOutcome.values()) {
            out[i++] = FailureClassifier.fromToolOutcome(FailureSite.TOOL_QUERY, o, 1);
        }
        assertEquals(7, ToolOutcome.values().length, "线规 §6.3 禁扩 ToolOutcome");
        assertEquals(6, countedNotNull(out), "仅 SUCCESS 不属故障");
    }

    @Test
    @DisplayName("X-04 模型错误 11 值全覆盖：10 翻译 1 留空")
    void modelCategoryTotal() {
        FailureSignal[] out = new FailureSignal[ModelErrorCategory.values().length];
        int i = 0;
        for (ModelErrorCategory c : ModelErrorCategory.values()) {
            out[i++] = FailureClassifier.fromModelErrorCategory(FailureSite.ANSWER_GENERATION, c, 1);
        }
        assertEquals(11, ModelErrorCategory.values().length);
        assertEquals(10, countedNotNull(out));
    }

    @Test
    @DisplayName("X-05 状态机错误 11 值全覆盖且提示码逐值等于前代字面")
    void stateErrorKindTotalWithCodes() {
        assertEquals(11, StateErrorKind.values().length);
        for (StateErrorKind kind : StateErrorKind.values()) {
            FailureSignal s = FailureClassifier.fromStateErrorKind(FailureSite.DRAFT_WRITE, kind, 1);
            assertNotNull(s, "状态机错误漏映射: " + kind);
            assertEquals(ResultCode.valueOf(kind.resultCodeName()), s.hintedCode(), kind.name());
        }
    }

    @Test
    @DisplayName("X-06 路由结论 6 值全覆盖：4 翻译 2 留空")
    void routeOutcomeTotal() {
        FailureSignal[] out = new FailureSignal[RouteOutcome.values().length];
        int i = 0;
        for (RouteOutcome o : RouteOutcome.values()) {
            out[i++] = FailureClassifier.fromRouteOutcome(FailureSite.CLASSIFICATION, o, 1);
        }
        assertEquals(6, RouteOutcome.values().length);
        assertEquals(4, countedNotNull(out));
    }

    @Test
    @DisplayName("X-07 链结论 19 值全覆盖：9 翻译 10 留空（未登记位不接管）")
    void chainVerdictTotal() {
        FailureSignal[] out = new FailureSignal[ChainVerdict.values().length];
        int i = 0;
        for (ChainVerdict v : ChainVerdict.values()) {
            out[i++] = FailureClassifier.fromChainVerdict(FailureSite.EVIDENCE_RETRIEVAL, v, 1);
        }
        assertEquals(19, ChainVerdict.values().length);
        assertEquals(9, countedNotNull(out));
    }

    @Test
    @DisplayName("X-08 收口态集合只含前代终态与挂起态")
    void terminalStatusesRegistered() {
        Set<WorkflowStatus> legal = EnumSet.noneOf(WorkflowStatus.class);
        for (WorkflowStatus s : WorkflowStatus.values()) {
            if (s.isTerminal() || s == WorkflowStatus.AWAITING_APPROVAL) {
                legal.add(s);
            }
        }
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            assertTrue(legal.contains(r.terminalStatus()), r.key());
        }
        assertEquals(7, legal.size(), "前代 9 态中 6 终态＋1 挂起态");
    }

    @Test
    @DisplayName("X-09 恢复层零 Web／零 SQL／零 HTTP 依赖（纯内核）")
    void noFrameworkDependency() {
        String code = RecoverySourceScan.allCodeBodies();
        for (String ban : List.of("org.springframework", "javax.sql", "java.sql",
                "org.apache.ibatis", "com.fasterxml.jackson", "jakarta.servlet")) {
            assertFalse(code.contains(ban), "恢复层引入框架依赖: " + ban);
        }
        assertEquals(16, RecoverySourceScan.fileNames(RecoverySourceScan.recoveryRoot()).size(),
                "恢复包主源码件数（新增件须同步登记）");
    }

    @Test
    @DisplayName("X-10 结构性禁无限循环：无裸循环、无睡眠、无自递归")
    void noLoopConstructs() {
        String code = RecoverySourceScan.allCodeBodies();
        assertFalse(code.matches("(?s).*while\\s*\\(\\s*true\\s*\\).*"), "出现 while(true)");
        assertFalse(code.matches("(?s).*for\\s*\\(\\s*;\\s*;.*"), "出现 for(;;)");
        assertFalse(code.contains("Thread.sleep"), "恢复层不得自行退避睡眠（退避属韧性层）");
        for (String foreign : List.of("RetryTemplate", "@Retryable", "spring-retry", "RetryPolicy",
                "resilience4j", "Failsafe", "backoff", "jitter")) {
            assertFalse(code.contains(foreign), "本层复制或引入第二套重试机制: " + foreign);
        }
        // 负例：证明尺真的能抓到（用一段含禁词的文本走同一判据）
        String negative = "void x() { while (true) { } }";
        assertTrue(negative.matches("(?s).*while\\s*\\(\\s*true\\s*\\).*"));
    }

    @Test
    @DisplayName("X-11 不新增错误码：包内无 ResultCode 定义且只引用既有名")
    void noNewErrorCodes() {
        String code = RecoverySourceScan.allCodeBodies();
        assertFalse(code.contains("enum ResultCode"), "恢复层不得定义错误码");
        assertTrue(code.contains("com.zl.d74.common.ResultCode"), "结果码必须引用前代件");
        for (RecoveryAction a : RecoveryAction.values()) {
            assertTrue(a.code().startsWith("RECOVERY_"), "动作码命名域不符: " + a);
        }
    }

    @Test
    @DisplayName("X-12 前代契约现读：改契约本层随之变，且本层不复制常量")
    void contractReadLiveNotCopied() {
        assertEquals(2, com.zl.d74.workflow.NodeContracts.EVIDENCE.maxAttempts());
        assertEquals(2, RecoveryLedger.contractBudgets().get(FailureSite.EVIDENCE_RETRIEVAL).maxAttempts());
        assertEquals(new com.zl.d74.resilience.ModelResilienceProperties().getMaxAttempts(),
                RecoveryLedger.contractBudgets().get(FailureSite.EVIDENCE_RETRIEVAL).maxAttempts(),
                "韧性层 maxAttempts 与证据位预算同为 2——正因如此本层不得对模型超时二次重放（否则 2×2）");
        String code = RecoverySourceScan.allCodeBodies();
        assertFalse(code.contains("maxAttempts = 2"), "禁把契约值抄成硬编码常量");
    }

    @Test
    @DisplayName("X-13 恢复层不改前代件：包内不出现前代类定义")
    void predecessorFilesUntouchedByThisPackage() {
        for (String name : RecoverySourceScan.fileNames(RecoverySourceScan.recoveryRoot())) {
            String body = RecoverySourceScan.codeBody(
                    RecoverySourceScan.read(RecoverySourceScan.recoveryRoot(), name));
            assertTrue(Set.of("Failure", "Recovery", "Retry", "Termination").stream()
                    .anyMatch(name::startsWith),
                    "恢复包件命名须落在本代前缀: " + name);
            assertFalse(body.contains("class NodeContract"), "不得在前代件里塞逻辑: " + name);
        }
    }

    @Test
    @DisplayName("X-14 位到节点映射完整且值域限于前代 6 节点")
    void siteToNodeWithinPredecessorNodes() {
        Set<String> nodes = new HashSet<>();
        for (com.zl.d74.workflow.WorkflowNode n : com.zl.d74.workflow.WorkflowNode.values()) {
            nodes.add(n.name());
        }
        assertEquals(6, nodes.size());
        for (FailureSite site : FailureSite.values()) {
            assertTrue(nodes.contains(FailureBranchGraph.siteToNode().get(site).name()), site.name());
        }
        assertEquals(FailureSite.values().length, FailureBranchGraph.siteToNode().size());
    }

    @Test
    @DisplayName("X-15 工具面与状态机面对同一故障给出同族同性质（同请求同结果）")
    void sameFaultSameShapeAcrossLayers() {
        FailureSignal byTool = FailureClassifier.fromToolOutcome(FailureSite.TOOL_QUERY,
                ToolOutcome.BACKEND_FAIL, 1);
        FailureSignal byState = FailureClassifier.fromStateErrorKind(FailureSite.TOOL_QUERY,
                StateErrorKind.EVIDENCE_SOURCE_DOWN, 1);
        assertEquals(byTool.family(), byState.family());
        assertEquals(byTool.nature(), byState.nature());
        RecoveryDecision d1 = RecoveryFixtures.ledger().decide(byTool);
        RecoveryDecision d2 = RecoveryFixtures.ledger().decide(byState);
        assertEquals(d1.terminalStatus(), d2.terminalStatus(), "同一故障在两层的收口态必须一致");
        assertEquals(d1.action(), d2.action());
        // 码可不同：状态机侧自带 DATA_SOURCE_UNAVAILABLE 提示，与工具侧兜底码同值
        assertEquals(d1.resultCode(), d2.resultCode());
    }
}