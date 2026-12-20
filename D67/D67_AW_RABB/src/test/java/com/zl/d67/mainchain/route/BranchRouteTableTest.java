package com.zl.d67.mainchain.route;

import com.zl.d67.access.AuthContext;
import com.zl.d67.device.model.ConfidenceLevel;
import com.zl.d67.mainchain.ChainIntent;
import com.zl.d67.mainchain.RuleIntentClassifier;
import com.zl.d67.tool.ToolNames;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 路由表与结论形状单测（D67 当日交付物「路由表」的钉死件）。
 *
 * <p>本代际归属：M6-Java/D67（新测试类不加代际前缀，线规 §4.6）。</p>
 */
@DisplayName("路由表与结论形状（R）")
class BranchRouteTableTest {

    @Test
    @DisplayName("R-01 表行数与在册分支数一致")
    void rowCountMatchesRoster() {
        assertEquals(BusinessBranch.rosterSize(), RouteTable.rows().size());
        assertEquals(8, BusinessBranch.rosterSize(), "在册分支应为 8（四类业务＋备件双轨＋澄清＋越界）");
    }

    @Test
    @DisplayName("R-02 每分支恰有一行，无重复无缺漏")
    void eachBranchHasExactlyOneRow() {
        for (BusinessBranch branch : BusinessBranch.values()) {
            List<RouteTable.Row> hits = new ArrayList<>();
            for (RouteTable.Row row : RouteTable.rows()) {
                if (row.branch() == branch) {
                    hits.add(row);
                }
            }
            assertEquals(1, hits.size(), "分支行数必须恰为 1: " + branch);
            assertSame(branch, RouteTable.rowOf(branch).branch());
        }
    }

    @Test
    @DisplayName("R-03 写面分支恰为 1 且门槛强制 HIGH")
    void writeBranchIsUniqueWithHighGate() {
        List<BusinessBranch> writes = new ArrayList<>();
        for (BusinessBranch branch : BusinessBranch.values()) {
            if (branch.isWriteSide()) {
                writes.add(branch);
            }
        }
        assertEquals(List.of(BusinessBranch.TICKET_DRAFT), writes);
        assertEquals(ConfidenceLevel.HIGH, RouteTable.minConfidenceOf(BusinessBranch.TICKET_DRAFT));
        assertFalse(RouteTable.meetsThreshold(BusinessBranch.TICKET_DRAFT, ConfidenceLevel.MEDIUM),
                "写面不接受 MEDIUM");
        assertFalse(RouteTable.meetsThreshold(BusinessBranch.TICKET_DRAFT, ConfidenceLevel.LOW));
        assertTrue(RouteTable.meetsThreshold(BusinessBranch.TICKET_DRAFT, ConfidenceLevel.HIGH));
    }

    @Test
    @DisplayName("R-04 工具面分支恰为 4 且绑定工具名互不相同、逐一对应在册常量")
    void toolBranchesBindDistinctFrozenToolNames() {
        List<String> bound = new ArrayList<>();
        for (BusinessBranch branch : BusinessBranch.values()) {
            if (branch.target() == RouteTarget.NATIVE_TOOL) {
                assertNotNull(branch.boundToolName(), "工具面分支必须绑定工具名: " + branch);
                bound.add(branch.boundToolName());
            }
        }
        assertEquals(4, bound.size());
        assertEquals(4, Set.copyOf(bound).size(), "四个分支不得绑到同一工具");
        assertTrue(bound.contains(ToolNames.GET_DEVICE_STATUS));
        assertTrue(bound.contains(ToolNames.QUERY_MAINTENANCE_TICKET));
        assertTrue(bound.contains(ToolNames.QUERY_SPARE_PART));
        assertTrue(bound.contains(ToolNames.QUERY_SPARE_STOCK), "备件双轨必须各自在册，禁合并成一支");
    }

    @Test
    @DisplayName("R-05 无工具绑定的分支恰为 3（问答／澄清／越界）")
    void unboundToolBranches() {
        List<BusinessBranch> nulls = new ArrayList<>();
        for (BusinessBranch branch : BusinessBranch.values()) {
            if (branch.boundToolName() == null) {
                nulls.add(branch);
            }
        }
        assertEquals(List.of(BusinessBranch.KNOWLEDGE_QA, BusinessBranch.CLARIFY,
                BusinessBranch.OUT_OF_SCOPE_REJECT), nulls);
    }

    @Test
    @DisplayName("R-06 执行面分布为 1/4/1/1/1，且 NONE 面只配拒绝族")
    void targetDistribution() {
        assertEquals(1, countTarget(RouteTarget.MAIN_CHAIN_RAG));
        assertEquals(4, countTarget(RouteTarget.NATIVE_TOOL));
        assertEquals(1, countTarget(RouteTarget.WORKFLOW));
        assertEquals(1, countTarget(RouteTarget.CLARIFICATION));
        assertEquals(1, countTarget(RouteTarget.NONE));
        assertFalse(RouteTarget.NONE.touchesDataPlane());
        assertFalse(RouteTarget.CLARIFICATION.touchesDataPlane());
        assertTrue(RouteTarget.WORKFLOW.touchesDataPlane());
    }

    private static int countTarget(RouteTarget target) {
        int count = 0;
        for (BusinessBranch branch : BusinessBranch.values()) {
            if (branch.target() == target) {
                count++;
            }
        }
        return count;
    }

    @Test
    @DisplayName("R-07 授权要求分布：需主体 5 支、不需主体 3 支、需设备号 3 支")
    void authRequirementDistribution() {
        int principal = 0;
        int device = 0;
        for (BusinessBranch branch : BusinessBranch.values()) {
            if (branch.auth().requiresPrincipal()) {
                principal++;
            }
            if (branch.auth().requiresDeviceSerial()) {
                device++;
            }
        }
        assertEquals(6, principal, "除澄清与越界外，六个业务分支全部要求主体在场");
        assertEquals(3, device, "DEVICE_STATUS／TICKET_QUERY／TICKET_DRAFT 三支要求设备号");
    }

    @Test
    @DisplayName("R-08 读面门槛为 MEDIUM（LOW 不放行），越界与澄清无门槛语义")
    void readBranchThresholds() {
        for (BusinessBranch branch : List.of(BusinessBranch.KNOWLEDGE_QA, BusinessBranch.DEVICE_STATUS,
                BusinessBranch.TICKET_QUERY, BusinessBranch.SPARE_MANUAL, BusinessBranch.SPARE_STOCK)) {
            assertEquals(ConfidenceLevel.MEDIUM, RouteTable.minConfidenceOf(branch), branch.name());
            assertFalse(RouteTable.meetsThreshold(branch, ConfidenceLevel.LOW), branch.name());
            assertTrue(RouteTable.meetsThreshold(branch, ConfidenceLevel.HIGH), branch.name());
        }
    }

    @Test
    @DisplayName("R-09 分支容错收敛恒不抛且不可识别落澄清")
    void branchFromValueIsTolerant() {
        assertSame(BusinessBranch.DEVICE_STATUS, BusinessBranch.fromValue("device_status"));
        assertSame(BusinessBranch.SPARE_STOCK, BusinessBranch.fromValue(" SPARE_STOCK "));
        assertSame(BusinessBranch.CLARIFY, BusinessBranch.fromValue("MAKE_COFFEE"));
        assertSame(BusinessBranch.CLARIFY, BusinessBranch.fromValue(null));
        assertSame(BusinessBranch.CLARIFY, BusinessBranch.fromValue(""));
    }

    @Test
    @DisplayName("R-10 路由终态封闭 6 值，放行唯一、拒绝族 4 个")
    void outcomeShape() {
        assertEquals(6, RouteOutcome.values().length);
        int executable = 0;
        int refusal = 0;
        for (RouteOutcome outcome : RouteOutcome.values()) {
            if (outcome.executesBusinessSide()) {
                executable++;
            }
            if (outcome.isRefusal()) {
                refusal++;
            }
            assertNotNull(outcome.label());
            assertTrue(outcome.code().startsWith("ROUTE_"), outcome.name());
        }
        assertEquals(1, executable);
        assertEquals(4, refusal);
        assertEquals(1, RouteOutcome.values().length - executable - refusal, "余下恰为澄清一档");
    }

    @Test
    @DisplayName("R-11 selfCheck 通过且逐项数字与表体一致")
    void selfCheckPasses() {
        String report = RouteTable.selfCheck();
        assertTrue(report.startsWith("selfCheck PASS"), report);
        assertTrue(report.contains("rows=8"));
        assertTrue(report.contains("writeRows=1"));
        assertTrue(report.contains("toolRows=4"));
        assertTrue(report.contains("steps=" + RouteTable.DECISION_STEPS));
    }

    @Test
    @DisplayName("R-12 路由图形态合规：仅 graph TD、节点行与边数与判定序一致、无 HTML")
    void routeDiagramShape() {
        List<String> lines = List.of(RouteTable.routeDiagram().split("\n"));
        assertEquals("graph TD", lines.get(0));
        int nodeRows = 0;
        int edges = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.contains("-->")) {
                edges++;
            } else if (trimmed.matches("^[A-Z][A-Z0-9_]*[\\[{].*")) {
                nodeRows++;
            }
            assertFalse(trimmed.contains("<br"), "禁 HTML 标签（线规 §6.11）");
            if (trimmed.contains("\"")) {
                assertEquals(0, trimmed.chars().filter(c -> c == '"').count() % 2, "引号须成对: " + trimmed);
            }
        }
        assertEquals(10, nodeRows, "根 1＋判定 1＋终态 6＋执行面 3");
        assertEquals(9, edges, "判定边 6＋派发边 3（ROUTER 为根节点，无入边）");
        assertTrue(RouteTable.routeDiagram().contains("BLOCKED_CHAIN_PRECONDITION"));
        assertTrue(RouteTable.routeDiagram().contains("NATIVE_TOOL"));
    }

    @Test
    @DisplayName("R-13 表体与词表导出行数与在册数一致（文档同源件不得手抄）")
    void exportRowCounts() {
        assertEquals(2 + BusinessBranch.rosterSize(), RouteTable.tableExport().split("\n").length);
        assertEquals(2 + BranchLexicon.priorityOrder().size(), RouteTable.lexiconExport().split("\n").length);
        assertTrue(RouteTable.tableExport().contains("| `TICKET_DRAFT` | 工单草稿 |"));
        assertTrue(RouteTable.lexiconExport().contains("无词表，兜底分支"));
    }

    @Test
    @DisplayName("R-14 判定序声明数与图边数、代码分支数三者一致")
    void decisionStepsAligned() {
        assertEquals(RouteTable.DECISION_STEPS, RouteTable.decisionSteps().size());
        List<String> steps = RouteTable.decisionSteps();
        assertTrue(steps.get(0).contains("BLOCKED_CHAIN_PRECONDITION"));
        assertTrue(steps.get(1).contains("DENIED_OUT_OF_SCOPE"));
        assertTrue(steps.get(2).contains("DENIED_UNAUTHORIZED"));
        assertTrue(steps.get(3).contains("BLOCKED_UNBOUND"));
        assertTrue(steps.get(4).contains("CLARIFY_REQUIRED"));
        assertTrue(steps.get(5).contains("DISPATCHED"));
    }

    @Test
    @DisplayName("R-15 越界词表与 D66 同一实例（单点定义，禁各写一份）")
    void outOfScopeMarkersAreSameSource() {
        assertSame(RuleIntentClassifier.OUT_OF_SCOPE_MARKERS,
                BranchLexicon.markersOf(BusinessBranch.OUT_OF_SCOPE_REJECT));
        assertNotSame(RuleIntentClassifier.TOOL_MARKERS,
                BranchLexicon.markersOf(BusinessBranch.TICKET_QUERY), "细轴词表须独立实例");
    }

    @Test
    @DisplayName("R-16 词表目录顺序即优先级顺序，且每支都有词表（澄清除外）")
    void catalogOrderIsPriority() {
        List<BusinessBranch> catalogKeys = new ArrayList<>(BranchLexicon.markerCatalog().keySet());
        assertEquals(BranchLexicon.priorityOrder(), catalogKeys);
        for (BusinessBranch branch : BusinessBranch.values()) {
            if (branch == BusinessBranch.CLARIFY) {
                assertTrue(BranchLexicon.markersOf(branch).isEmpty());
            } else {
                assertFalse(BranchLexicon.markersOf(branch).isEmpty(), branch.name());
            }
        }
    }

    @Test
    @DisplayName("R-17 每条澄清问句非空、只问一件事且不含凭据样式文本")
    void clarifyQuestionsAreSafe() {
        RouteFacts facts = new RouteFacts("工单进度到哪了", null, null, null, null, null, "s-1");
        BranchLexicon.BranchMatch match = new BranchLexicon().match(facts);
        for (String reason : List.of("ROUTE_CLARIFY_NO_BRANCH", "ROUTE_CLARIFY_BRANCH_CONFLICT",
                "ROUTE_CLARIFY_FACT_MISSING", "ROUTE_CLARIFY_WRITE_GATE", "ROUTE_CLARIFY_CONFIDENCE_LOW")) {
            String question = RouteTable.clarifyQuestionOf(BusinessBranch.TICKET_QUERY, facts, match, reason);
            assertFalse(question.isBlank(), reason);
            assertTrue(question.contains("？") || question.endsWith("。"), reason);
            assertFalse(question.contains("Bearer"), reason);
            assertFalse(question.contains("password"), reason);
        }
        assertTrue(RouteTable.clarifyQuestionOf(BusinessBranch.DEVICE_STATUS, facts, match,
                "ROUTE_CLARIFY_FACT_MISSING").contains("设备编号"));
    }

    @Test
    @DisplayName("R-18 冲突问句必须列出全部冲突分支中文名（用户能看到被搁置了什么）")
    void conflictQuestionListsBothBranches() {
        RouteFacts facts = new RouteFacts("报修 DEV-1 并查它的运行状态", "DEV-1", null, null, null, null, "s-18");
        BranchLexicon.BranchMatch match = new BranchLexicon().match(facts);
        assertTrue(match.conflicted(), match.candidateNames());
        String question = RouteTable.clarifyQuestionOf(match.primary(), facts, match,
                "ROUTE_CLARIFY_BRANCH_CONFLICT");
        assertTrue(question.contains(BusinessBranch.TICKET_DRAFT.label()), question);
        assertTrue(question.contains(BusinessBranch.DEVICE_STATUS.label()), question);
    }

    @Test
    @DisplayName("R-19 澄清归因唯一：同一样例只落一个原因码，且按判定序取先")
    void clarifyReasonIsSingleAndOrdered() {
        RouteFacts conflict = new RouteFacts("报修 DEV-1 并查它的运行状态", "DEV-1", null, null, null, null, "s");
        BranchLexicon.BranchMatch match = new BranchLexicon().match(conflict);
        assertEquals("ROUTE_CLARIFY_BRANCH_CONFLICT",
                RouteTable.clarifyReasonOf(match.primary(), conflict, match, ConfidenceLevel.LOW));
        RouteFacts factGap = new RouteFacts("工单进度到哪了", null, null, null, null, null, "s");
        BranchLexicon.BranchMatch gapMatch = new BranchLexicon().match(factGap);
        assertEquals("ROUTE_CLARIFY_FACT_MISSING", RouteTable.clarifyReasonOf(gapMatch.primary(), factGap,
                gapMatch, ConfidenceLevel.MEDIUM));
        RouteFacts writeGap = new RouteFacts("帮我建单", null, null, null, null, null, "s");
        BranchLexicon.BranchMatch writeMatch = new BranchLexicon().match(writeGap);
        assertEquals("ROUTE_CLARIFY_FACT_MISSING", RouteTable.clarifyReasonOf(writeMatch.primary(), writeGap,
                writeMatch, ConfidenceLevel.MEDIUM), "缺设备号先于写面门槛被看见");
        assertEquals("ROUTE_CLARIFY_WRITE_GATE", RouteTable.clarifyReasonOf(writeMatch.primary(),
                new RouteFacts("帮我建单", "DEV-1", null, null, null, null, "s"), writeMatch, ConfidenceLevel.MEDIUM));
        assertEquals("ROUTE_CLARIFY_NO_BRANCH", RouteTable.clarifyReasonOf(null, factGap, gapMatch, ConfidenceLevel.LOW));
    }

    @Test
    @DisplayName("R-20 两轴一致性判据逐条：TOOL_LOOKUP 覆盖四个工具面分支，其余须严格相等")
    void crossAxisCoherence() {
        assertTrue(RouteConfidence.coherent(ChainIntent.TOOL_LOOKUP, BusinessBranch.DEVICE_STATUS));
        assertTrue(RouteConfidence.coherent(ChainIntent.TOOL_LOOKUP, BusinessBranch.SPARE_STOCK));
        assertTrue(RouteConfidence.coherent(ChainIntent.KNOWLEDGE_QA, BusinessBranch.KNOWLEDGE_QA));
        assertFalse(RouteConfidence.coherent(ChainIntent.KNOWLEDGE_QA, BusinessBranch.DEVICE_STATUS));
        assertFalse(RouteConfidence.coherent(ChainIntent.UNKNOWN, BusinessBranch.DEVICE_STATUS));
        assertFalse(RouteConfidence.coherent(null, BusinessBranch.DEVICE_STATUS));
        assertFalse(RouteConfidence.coherent(ChainIntent.TOOL_LOOKUP, BusinessBranch.TICKET_DRAFT),
                "建单属工作流面，不被 TOOL_LOOKUP 覆盖");
    }

    @Test
    @DisplayName("R-21 结论构造不变量：错绑工具名、放行指向无数据面、拒绝携带问句一律拒造")
    void decisionInvariants() {
        RouteFacts facts = new RouteFacts("DEV-1 现在什么状态", "DEV-1", null, null, null, null, "s");
        RouteDecision ok = RouteDecision.dispatch(facts, BusinessBranch.DEVICE_STATUS,
                ConfidenceLevel.HIGH, ChainIntent.TOOL_LOOKUP, "ROUTE_DISPATCH_DEVICE_STATUS");
        assertEquals(RouteTarget.NATIVE_TOOL, ok.target());
        assertEquals(ToolNames.GET_DEVICE_STATUS, ok.toolName());
        assertTrue(ok.executesBusinessSide());

        assertThrows(IllegalArgumentException.class, () -> new RouteDecision(BusinessBranch.DEVICE_STATUS,
                RouteTarget.NATIVE_TOOL, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                ChainIntent.TOOL_LOOKUP, ToolNames.QUERY_SPARE_STOCK, "X", List.of(), null),
                "工具名与分支绑定不符必须拒造");
        assertThrows(IllegalArgumentException.class, () -> new RouteDecision(BusinessBranch.DEVICE_STATUS,
                RouteTarget.NONE, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                ChainIntent.TOOL_LOOKUP, ToolNames.GET_DEVICE_STATUS, "X", List.of(), null),
                "放行不得指向无数据面");
        assertThrows(IllegalArgumentException.class, () -> new RouteDecision(BusinessBranch.DEVICE_STATUS,
                RouteTarget.NATIVE_TOOL, RouteOutcome.DISPATCHED, ConfidenceLevel.HIGH,
                ChainIntent.TOOL_LOOKUP, ToolNames.GET_DEVICE_STATUS, "X",
                List.of(BusinessBranch.KNOWLEDGE_QA), null), "冲突集非空禁放行");
        assertThrows(IllegalArgumentException.class, () -> new RouteDecision(BusinessBranch.DEVICE_STATUS,
                RouteTarget.CLARIFICATION, RouteOutcome.CLARIFY_REQUIRED, ConfidenceLevel.MEDIUM,
                ChainIntent.TOOL_LOOKUP, ToolNames.GET_DEVICE_STATUS, "lower_case", List.of(), "问？"),
                "原因码须为封闭字面形状");
        assertThrows(IllegalArgumentException.class, () -> new RouteDecision(BusinessBranch.DEVICE_STATUS,
                RouteTarget.CLARIFICATION, RouteOutcome.CLARIFY_REQUIRED, ConfidenceLevel.MEDIUM,
                ChainIntent.TOOL_LOOKUP, ToolNames.GET_DEVICE_STATUS, "ROUTE_X", List.of(), null),
                "澄清结论必须给出追问文本");
    }

    @Test
    @DisplayName("R-22 报告构造不变量：拒绝却有执行、只读分支声称写库一律拒造")
    void reportInvariants() {
        RouteDecision refused = RouteDecision.refusal(RouteOutcome.DENIED_UNAUTHORIZED,
                BusinessBranch.DEVICE_STATUS, ConfidenceLevel.HIGH, ChainIntent.TOOL_LOOKUP,
                BranchAuthorizer.REASON_DEVICE_NOT_VISIBLE);
        RouteExecutionReport report = RouteExecutionReport.notExecuted(refused);
        assertFalse(report.executed());
        assertFalse(report.sideEffectWritten());
        assertFalse(report.summary().contains("Bearer"), "摘要禁含凭据");
        assertTrue(report.summary().contains("零调用"), report.summary());

        assertThrows(IllegalArgumentException.class, () -> new RouteExecutionReport(
                BusinessBranch.DEVICE_STATUS, RouteTarget.NATIVE_TOOL, RouteOutcome.DISPATCHED,
                ToolNames.GET_DEVICE_STATUS, "SUCCESS", true, true, "只读分支声称写库", 1L),
                "只读分支不得声称落了业务写");
        assertThrows(IllegalArgumentException.class, () -> new RouteExecutionReport(
                BusinessBranch.TICKET_DRAFT, RouteTarget.WORKFLOW, RouteOutcome.DISPATCHED,
                ToolNames.CREATE_TICKET_DRAFT, "SUCCESS", false, true, "未执行却声称写", 1L),
                "未执行却声称写属自相矛盾报告");
        assertThrows(IllegalArgumentException.class, () -> new RouteExecutionReport(
                BusinessBranch.TICKET_DRAFT, RouteTarget.WORKFLOW, RouteOutcome.DISPATCHED,
                ToolNames.CREATE_TICKET_DRAFT, "SUCCESS", true, true, "ok", -1L), "耗时禁为负");
    }

    @Test
    @DisplayName("R-23 调用载体不变量：放行态缺身份/权限域即不可构造，错主组合同样拒造")
    void callCarriersFailClosed() {
        RouteDecision dispatch = RouteDecision.dispatch(
                new RouteFacts("DEV-1 现在什么状态", "DEV-1", null, null, null, null, "s"),
                BusinessBranch.DEVICE_STATUS, ConfidenceLevel.HIGH, ChainIntent.TOOL_LOOKUP,
                "ROUTE_DISPATCH_DEVICE_STATUS");
        assertThrows(IllegalArgumentException.class, () -> new RouteCall(dispatch,
                new RouteFacts("x", "DEV-1", null, null, null, null, "s"), null, BranchTestPrincipals.userScope()));
        assertThrows(IllegalArgumentException.class, () -> new RouteCall(dispatch,
                new RouteFacts("x", "DEV-1", null, null, null, null, "s"), BranchTestPrincipals.user(), null));
        AuthContext auth = BranchTestPrincipals.user();
        assertThrows(IllegalArgumentException.class, () -> new RouteCall(dispatch,
                new RouteFacts("x", "DEV-1", null, null, null, null, "s"),
                auth, BranchTestPrincipals.otherScope()), "A 身份＋B 权限域须在构造期就被拒");
        RouteCall good = RouteCall.ofDispatch(dispatch,
                new RouteFacts("x", "DEV-1", null, null, null, null, "s"), auth, BranchTestPrincipals.userScope());
        assertTrue(good.line().contains("u-1"));
    }

    @Test
    @DisplayName("R-24 行导出格式稳定（清单与文档按此列序解析）")
    void rowLineShape() {
        String line = RouteTable.rowOf(BusinessBranch.TICKET_DRAFT).line();
        assertEquals("TICKET_DRAFT|WORKFLOW|create_ticket_draft|WRITE_APPROVAL|HIGH|W", line);
        assertEquals("KNOWLEDGE_QA|MAIN_CHAIN_RAG|-|TENANT_SCOPED|MEDIUM|R",
                RouteTable.rowOf(BusinessBranch.KNOWLEDGE_QA).line());
        assertTrue(RouteTable.rowOf(BusinessBranch.CLARIFY).line().contains("CLARIFICATION"));
    }

    @Test
    @DisplayName("R-25 决策导出行与分支/终态/面/把握四段一一对应，无空位塌陷")
    void decisionLineShape() {
        RouteDecision decision = RouteDecision.dispatch(
                new RouteFacts("主轴温度报警怎么处理", null, "VM-850", null, null, null, "s"),
                BusinessBranch.KNOWLEDGE_QA, ConfidenceLevel.HIGH, ChainIntent.KNOWLEDGE_QA,
                "ROUTE_DISPATCH_KNOWLEDGE_QA");
        String[] parts = decision.line().split("\\|");
        assertEquals(8, parts.length, decision.line());
        for (String part : parts) {
            assertFalse(part.isEmpty(), "导出行禁空位: " + decision.line());
        }
        assertEquals("KNOWLEDGE_QA", parts[0]);
        assertEquals("MAIN_CHAIN_RAG", parts[2]);
    }
}
