package com.zl.d68.recovery;

import com.zl.d68.workflow.NodeContracts;
import com.zl.d68.workflow.WorkflowNode;
import com.zl.d68.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 故障分支图单测（G 面）——当日交付物「故障分支图」的成件判据。
 *
 * <p>图是<b>算出来的</b>，不是手画的：本类一半断言核图的闭合性（无悬挂边、无重复声明、
 * 节点全部可达），另一半核图与策略表／位表／前代契约的同源关系，画图与写表脱节即红。</p>
 */
@DisplayName("故障分支图（G）")
class RecoveryBranchGraphTest {

    private static final String DIAGRAM = FailureBranchGraph.diagram();

    @Test
    @DisplayName("G-01 图自检为 PASS 且带真数")
    void selfCheckPasses() {
        String sc = FailureBranchGraph.selfCheck();
        assertTrue(sc.startsWith("PASS"), sc);
        assertTrue(sc.contains("replayRows=2"), sc);
        assertTrue(sc.contains("mainEdges=" + NodeContracts.edges().size()), sc);
        assertTrue(sc.contains("sites=7"), sc);
        assertTrue(sc.contains("mounts=7"), sc);
        assertTrue(sc.contains("hubEdges=24"), sc);
    }

    @Test
    @DisplayName("G-02 仅用 graph TD，且不含 HTML 标签（线规 §6.11）")
    void graphSyntaxRestricted() {
        assertTrue(DIAGRAM.startsWith("graph TD\n"), DIAGRAM.substring(0, 20));
        for (String tag : List.of("<br", "<div", "<span", "subgraph", "classDef", "style ")) {
            assertFalse(DIAGRAM.contains(tag), "出现不支持的 Mermaid 语法: " + tag);
        }
        assertTrue(DIAGRAM.indexOf("graph TD", 1) < 0, "图头重复");
    }

    @Test
    @DisplayName("G-03 主链六节点中文同名源，五条顺序边齐备")
    void mainFlowMatchesPredecessorNodes() {
        String flow = FailureBranchGraph.mainFlow();
        for (WorkflowNode node : WorkflowNode.values()) {
            assertTrue(flow.contains(node.label()), "主链图缺节点中文名: " + node);
        }
        List<String> edges = FailureBranchGraph.edgePairs(flow);
        assertEquals(NodeContracts.edges().size(), edges.size());
        assertEquals(6, FailureBranchGraph.nodeIds(flow).size());
        assertTrue(edges.contains("N_AUTHZ|N_CLASSIFY"), edges.toString());
        assertTrue(edges.contains("N_RESOLVE|N_APPROVAL"), edges.toString());
    }

    @Test
    @DisplayName("G-04 节点声明零重复（同名框只声明一次）")
    void noDuplicateNodeDeclarations() {
        int[] counts = RecoveryPolicy.diagramCounts();
        assertEquals(0, counts[3], "存在重复声明的节点: " + java.util.Arrays.toString(counts));
        assertEquals(counts[2], counts[0]);
        assertTrue(counts[0] > 0 && counts[1] > 0);
    }

    @Test
    @DisplayName("G-05 边两端节点均已声明（无悬挂边）")
    void noDanglingEdges() {
        Set<String> nodes = new HashSet<>(FailureBranchGraph.nodeIds(DIAGRAM));
        List<String> edges = FailureBranchGraph.edgePairs(DIAGRAM);
        assertFalse(edges.isEmpty());
        for (String edge : edges) {
            String[] parts = edge.split("\\|");
            assertEquals(2, parts.length, edge);
            assertTrue(nodes.contains(parts[0]), "未知起点: " + parts[0]);
            assertTrue(nodes.contains(parts[1]), "未知终点: " + parts[1]);
        }
    }

    @Test
    @DisplayName("G-06 六个恢复动作全部可达（无死动作）")
    void everyActionReachable() {
        Set<String> nodes = new HashSet<>(FailureBranchGraph.nodeIds(DIAGRAM));
        for (RecoveryAction action : RecoveryAction.values()) {
            assertTrue(nodes.contains("A_" + action.name()), "动作未入图: " + action);
        }
        assertEquals(6, RecoveryAction.values().length);
    }

    @Test
    @DisplayName("G-07 图内状态节点只落前代终态与挂起态")
    void statusNodesRegistered() {
        for (String node : FailureBranchGraph.nodeIds(DIAGRAM)) {
            if (!node.startsWith("S_")) {
                continue;
            }
            WorkflowStatus status = WorkflowStatus.valueOf(node.substring(2));
            assertTrue(status.isTerminal() || status == WorkflowStatus.AWAITING_APPROVAL, node);
        }
    }

    @Test
    @DisplayName("G-08 分支表与策略表逐行同源")
    void branchTableSameSource() {
        assertEquals(RecoveryPolicy.tableExport(), FailureBranchGraph.branchTable());
        assertEquals(26, FailureBranchGraph.branchTable().size(), "24 行＋表头＋分隔行");
    }

    @Test
    @DisplayName("G-09 位表七位齐备，写位两位且预算列等于账本现读值")
    void siteTableAligned() {
        List<String> rows = FailureBranchGraph.siteTable();
        assertEquals(FailureSite.values().length + 2, rows.size());
        int write = 0;
        for (FailureSite site : FailureSite.values()) {
            String line = rows.stream().filter(r -> r.startsWith("| " + site.name() + " ")).findFirst()
                    .orElseThrow(() -> new AssertionError("位表缺行: " + site));
            assertEquals(RecoveryLedger.contractBudgets().get(site).maxAttempts(),
                    Integer.parseInt(line.split("\\|")[5].trim()), site.name());
            if (line.contains("是（禁无键重放）")) {
                write++;
            }
        }
        assertEquals(2, write, "写副作用位应恰为草稿写入与人工裁决");
    }

    @Test
    @DisplayName("G-10 重放边一进一出成对，且条数等于表内重放行数")
    void replayEdgesPaired() {
        List<String> edges = FailureBranchGraph.edgePairs(DIAGRAM);
        Set<String> replayNodes = new HashSet<>();
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            if (r.replayAction() != null) {
                replayNodes.add("A_" + r.replayAction().name());
            }
        }
        long in = edges.stream().filter(e -> replayNodes.contains(e.substring(e.indexOf('|') + 1))).count();
        long out = edges.stream().filter(e -> replayNodes.contains(e.substring(0, e.indexOf('|')))).count();
        long replayRows = RecoveryPolicy.rows().stream().filter(RecoveryPolicy.Row::hasReplay).count();
        assertEquals(replayRows, in);
        assertEquals(replayRows, out);
        // 每条重放边的终点必须回到同族的故障位（环上带递减量）
        for (String edge : edges) {
            String head = edge.substring(0, edge.indexOf('|'));
            if (!replayNodes.contains(head)) {
                continue;
            }
            String from = edge.substring(0, edge.indexOf('|'));
            String to = edge.substring(edge.indexOf('|') + 1);
            assertTrue(edges.contains(to + "|" + from), "重放环缺少回程边: " + edge);
        }
    }

    @Test
    @DisplayName("G-11 空文本与纯注释行不产生节点或边（尺的健壮性）")
    void scanHelpersRobust() {
        assertEquals(List.of(), FailureBranchGraph.nodeIds("graph TD\n"));
        assertEquals(List.of(), FailureBranchGraph.edgePairs("A[\"x\"]\n"));
        assertEquals(List.of("A|B"), FailureBranchGraph.edgePairs("  A -->|标签| B  \n"));
        assertEquals(List.of("A"), FailureBranchGraph.nodeIds("  A[\"甲\"]\n"));
    }

    @Test
    @DisplayName("G-13 四层挂载闭合：主链可到达每个族节点与每个收口态")
    void fourLayersConnected() {
        java.util.Set<String> reached = FailureBranchGraph.reachableFrom(DIAGRAM, "N_AUTHZ");
        assertEquals(new HashSet<>(FailureBranchGraph.nodeIds(DIAGRAM)).size(), reached.size(),
                "存在主链不可达节点: " + new java.util.TreeSet<>(
                        new HashSet<>(FailureBranchGraph.nodeIds(DIAGRAM))).stream()
                        .filter(n -> !reached.contains(n)).toList());
        for (FailureSite site : FailureSite.values()) {
            assertTrue(reached.contains("P_" + site.name()), site.name());
        }
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            assertTrue(reached.contains(RecoveryPolicy.familyNodeId(r)), r.key());
        }
        long hubOut = FailureBranchGraph.edgePairs(DIAGRAM).stream()
                .filter(e -> e.startsWith(FailureBranchGraph.HUB + "|")).count();
        assertEquals(RecoveryPolicy.rows().size(), hubOut);
        long mounts = FailureBranchGraph.edgePairs(DIAGRAM).stream()
                .filter(e -> e.substring(e.indexOf('|') + 1).startsWith("P_")).count();
        assertEquals(FailureSite.values().length, mounts);
    }

    @Test
    @DisplayName("G-12 两次成图文本全等（文档注入可重复）")
    void diagramDeterministic() {
        assertEquals(FailureBranchGraph.diagram(), FailureBranchGraph.diagram());
        assertEquals(FailureBranchGraph.mainFlow(), FailureBranchGraph.mainFlow());
        assertEquals(FailureBranchGraph.siteTable(), FailureBranchGraph.siteTable());
    }
}