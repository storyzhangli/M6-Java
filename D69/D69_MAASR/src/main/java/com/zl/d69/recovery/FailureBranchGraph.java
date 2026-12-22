package com.zl.d69.recovery;

import com.zl.d69.recovery.FailureSite;
import com.zl.d69.recovery.RecoveryAction;
import com.zl.d69.recovery.RecoveryPolicy;
import com.zl.d69.workflow.NodeContracts;
import com.zl.d69.workflow.WorkflowNode;
import com.zl.d69.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 故障分支图：把「正常主链」与「四类故障的分支与收口」画在同一张 {@code graph TD} 上。
 *
 * <p>主链边<b>不手抄</b>——直接取前代 {@code NodeContracts.edges()}，节点中文名取
 * {@code WorkflowNode.label()}；故障分支边全部由 {@link RecoveryPolicy#rows()} 现算。
 * 因此本图与前代契约天然同源：改了节点顺序或策略行，图随之变，不会留下一张漂亮但过时的图。</p>
 *
 * <p>{@link #selfCheck()} 做四件结构性核对：图闭合（每条边两端都已声明）、无孤立收口动作、
 * 重放边数等于策略表中 {@code replayAction != null} 的行数、终态节点全部落在前代
 * {@code WorkflowStatus} 的终态集或待人工态。这四条是「故障分支图」可信度的最低要求。</p>
 *
 * <p>记忆简语：主链抄契约，分支抄策略；闭合自校验，图不会过期。</p>
 */
public final class FailureBranchGraph {

    /** 故障位 → 前代工作流节点（图的挂载点，与 {@link FailureClassifier#siteOf} 反向一致）。 */
    public static Map<FailureSite, WorkflowNode> siteToNode() {
        Map<FailureSite, WorkflowNode> m = new EnumMap<>(FailureSite.class);
        m.put(FailureSite.EVIDENCE_RETRIEVAL, WorkflowNode.EVIDENCE);
        m.put(FailureSite.CLASSIFICATION, WorkflowNode.CLASSIFY);
        m.put(FailureSite.INPUT_VALIDATION, WorkflowNode.AUTHZ);
        m.put(FailureSite.ANSWER_GENERATION, WorkflowNode.RESOLVE);
        m.put(FailureSite.TOOL_QUERY, WorkflowNode.EVIDENCE);
        m.put(FailureSite.DRAFT_WRITE, WorkflowNode.RESOLVE);
        m.put(FailureSite.HUMAN_APPROVAL, WorkflowNode.APPROVAL);
        return Collections.unmodifiableMap(m);
    }

    /** 主链段（前代节点与边同源）。 */
    public static String mainFlow() {
        StringBuilder sb = new StringBuilder();
        for (WorkflowNode node : WorkflowNode.values()) {
            sb.append("  N_").append(node.name()).append("[\"").append(node.label()).append("\"]\n");
        }
        for (String[] edge : NodeContracts.edges()) {
            sb.append("  N_").append(edge[0]).append(" --> N_").append(edge[1]).append("\n");
        }
        return sb.toString();
    }

    /** 判定层挂载节点 ID（策略层入口，与主链之间隔着故障位层）。 */
    public static final String HUB = "H_BRANCH";

    /** 挂载层：主链节点 → 故障位 → 判定层 → 族×性质节点（全部由前代位表与策略表现算）。 */
    public static String mountLayer() {
        Map<FailureSite, RecoveryBudget> budgets = RecoveryLedger.contractBudgets();
        StringBuilder sb = new StringBuilder();
        sb.append("  ").append(HUB).append("[\"故障族×性质 判定层（")
                .append(RecoveryPolicy.rows().size()).append(" 行，对全部故障位开放）\"]\n");
        for (FailureSite site : FailureSite.values()) {
            sb.append("  P_").append(site.name()).append("[\"故障位：").append(site.label())
                    .append("（预算 ").append(budgets.get(site).maxAttempts())
                    .append(site.hasWriteEffect() ? "，写副作用禁无键重放" : "，无写副作用")
                    .append("）\"]\n");
            sb.append("  N_").append(siteToNode().get(site).name()).append(" --> P_").append(site.name()).append("\n");
            sb.append("  P_").append(site.name()).append(" --> ").append(HUB).append("\n");
        }
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            sb.append("  ").append(HUB).append(" --> ").append(RecoveryPolicy.familyNodeId(r)).append("\n");
        }
        return sb.toString();
    }

    /** 完整图（主链层＋故障位层＋判定层＋收口层，四层同源）。 */
    public static String diagram() {
        return "graph TD\n" + mainFlow() + mountLayer()
                + RecoveryPolicy.diagram().substring("graph TD\n".length());
    }

    /** 声明位节点集合（含故障位与策略动作、状态节点）。 */
    public static List<String> nodeIds(String diagramText) {
        List<String> out = new ArrayList<>();
        for (String line : diagramText.split("\n")) {
            String t = line.trim();
            int bracket = t.indexOf('[');
            if (bracket > 0 && !t.contains("-->")) {
                out.add(t.substring(0, bracket));
            }
        }
        return out;
    }

    /** 边列表（{@code from|to}）。 */
    public static List<String> edgePairs(String diagramText) {
        List<String> out = new ArrayList<>();
        for (String line : diagramText.split("\n")) {
            String t = line.trim();
            int arrow = t.indexOf("-->");
            if (arrow > 0) {
                String from = t.substring(0, arrow).trim();
                String rest = t.substring(arrow + 3).trim();
                int bar = rest.indexOf('|');
                String to = bar >= 0 ? rest.substring(rest.lastIndexOf('|') + 1).trim() : rest;
                out.add(from + "|" + to);
            }
        }
        return out;
    }

    /** 分支表（Markdown，与策略表同源，供文档注入）。 */
    public static List<String> branchTable() {
        return RecoveryPolicy.tableExport();
    }

    /** 故障位规格表（预算出处与前代契约对齐，可直接核对「上限从哪来」）。 */
    public static List<String> siteTable() {
        List<String> out = new ArrayList<>();
        out.add("| 故障位 | 中文 | 挂载节点 | 写副作用 | 预算 | 出处 |");
        out.add("| --- | --- | --- | --- | --- | --- |");
        Map<FailureSite, RecoveryBudget> budgets = RecoveryLedger.contractBudgets();
        for (FailureSite site : FailureSite.values()) {
            RecoveryBudget budget = budgets.get(site);
            out.add("| " + site.name() + " | " + site.label()
                    + " | " + siteToNode().get(site).name()
                    + " | " + (site.hasWriteEffect() ? "是（禁无键重放）" : "否")
                    + " | " + budget.maxAttempts() + " | " + budget.source() + " |");
        }
        return out;
    }

    /** 自检（单行结论，探针与测试同源）。 */
    public static String selfCheck() {
        String diagram = diagram();
        if (!diagram.startsWith("graph TD")) {
            return "FAIL not-graph-td";
        }
        Set<String> nodes = new LinkedHashSet<>(nodeIds(diagram));
        List<String> edges = edgePairs(diagram);
        for (String edge : edges) {
            String[] parts = edge.split("\\|");
            if (!nodes.contains(parts[0]) || !nodes.contains(parts[1])) {
                return "FAIL dangling-edge " + edge;
            }
        }
        long replayRows = RecoveryPolicy.rows().stream().filter(RecoveryPolicy.Row::hasReplay).count();
        // 每条重放行在图上应恰有一进一出两条边：族位 → 重放动作（有预算）、重放动作 → 族位（再失败）
        Set<String> replayNodes = new LinkedHashSet<>();
        for (RecoveryPolicy.Row r : RecoveryPolicy.rows()) {
            if (r.replayAction() != null) {
                replayNodes.add("A_" + r.replayAction().name());
            }
        }
        long replayIn = edges.stream().filter(e -> replayNodes.contains(e.substring(e.indexOf('|') + 1))).count();
        long replayOut = edges.stream().filter(e -> replayNodes.contains(e.substring(0, e.indexOf('|')))).count();
        if (replayRows != replayIn || replayRows != replayOut) {
            return "FAIL replay-edges rows=" + replayRows + " in=" + replayIn + " out=" + replayOut;
        }
        Set<String> legalStatuses = new LinkedHashSet<>();
        for (WorkflowStatus s : WorkflowStatus.values()) {
            if (s.isTerminal() || s == WorkflowStatus.AWAITING_APPROVAL) {
                legalStatuses.add("S_" + s.name());
            }
        }
        for (String node : nodes) {
            if (node.startsWith("S_") && !legalStatuses.contains(node)) {
                return "FAIL illegal-status-node " + node;
            }
        }
        for (RecoveryAction action : RecoveryAction.values()) {
            if (!nodes.contains("A_" + action.name())) {
                return "FAIL unreachable-action " + action.name();
            }
        }
        int mounts = 0;
        int hubOut = 0;
        for (String edge : edges) {
            String to = edge.substring(edge.indexOf('|') + 1);
            if (to.startsWith("P_")) {
                mounts++;
            }
            if (edge.startsWith(HUB + "|")) {
                hubOut++;
            }
        }
        if (mounts != FailureSite.values().length) {
            return "FAIL mounts " + mounts + "/" + FailureSite.values().length;
        }
        if (hubOut != RecoveryPolicy.rows().size()) {
            return "FAIL hub-edges " + hubOut + "/" + RecoveryPolicy.rows().size();
        }
        Set<String> reached = reachableFrom(diagram(), "N_" + WorkflowNode.AUTHZ.name());
        for (String node : nodes) {
            if (!reached.contains(node)) {
                return "FAIL orphan-node " + node;
            }
        }
        return "PASS nodes=" + nodes.size() + " edges=" + edges.size()
                + " mainEdges=" + NodeContracts.edges().size()
                + " branchRows=" + RecoveryPolicy.rows().size()
                + " replayRows=" + replayRows + " replayIn=" + replayIn + " replayOut=" + replayOut
                + " mounts=" + mounts + " hubEdges=" + hubOut + " reachable=" + reached.size()
                + " sites=" + FailureSite.values().length;
    }

    /** 从起点沿边可达的节点集（用于图连通性自检）。 */
    public static Set<String> reachableFrom(String diagramText, String from) {
        Map<String, List<String>> adj = new java.util.HashMap<>();
        for (String edge : edgePairs(diagramText)) {
            String[] parts = edge.split("\\|");
            adj.computeIfAbsent(parts[0], k -> new ArrayList<>()).add(parts[1]);
        }
        Set<String> seen = new LinkedHashSet<>();
        List<String> queue = new ArrayList<>();
        queue.add(from);
        seen.add(from);
        for (int i = 0; i < queue.size(); i++) {
            for (String next : adj.getOrDefault(queue.get(i), List.of())) {
                if (seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return seen;
    }

    private FailureBranchGraph() {
    }
}