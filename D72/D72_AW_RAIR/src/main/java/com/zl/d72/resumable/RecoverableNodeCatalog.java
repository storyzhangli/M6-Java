package com.zl.d72.resumable;

import com.zl.d72.workflow.NodeContract;
import com.zl.d72.workflow.NodeContracts;
import com.zl.d72.workflow.RepeatPolicy;
import com.zl.d72.workflow.WorkflowNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 可恢复节点目录：本代交付物「完善可恢复节点」的机读源。
 *
 * <p><b>派生而非声明</b>：目录内容全部由 {@link NodeContracts#all()} 经
 * {@link RecoverableNode#of(NodeContract)} 现算，类内<b>不含</b>任何一条节点属性的字面声明。
 * 这不是写法偏好，而是本代主题的落点：D64 已把六节点契约立为唯一事实源，若恢复层另建一份
 * 「哪些节点可重放」的表，那么改了契约忘改恢复表时，编译与既有测试都不会报警，
 * 直到某次重启真的建出第二条工单草稿才暴露——那已经是业务事故，不是测试失败。</p>
 *
 * <p><b>{@link #selfCheck()} 的存在理由</b>：派生关系本身也需要尺。若有人在 {@code NodeContracts}
 * 里把 RESOLVE 改成 {@code IDEMPOTENT_READ}，派生仍然成功、目录仍然自洽，但业务事实已错。
 * 因此本类把「跨代钉住的三条业务事实」写成核对项：写面节点必须恰为 RESOLVE 与 APPROVAL、
 * APPROVAL 必须仍归人判定、读面节点必须仍为三个。任一被改，核对即报违例（不抛，
 * 以便导出件把违例原样列出来给人看）。</p>
 *
 * <p>记忆简语：表只从契约来，核对替契约把关。</p>
 */
public final class RecoverableNodeCatalog {

    /** 派生结果（不可变，类加载即定）。 */
    private static final List<RecoverableNode> ALL = derive();

    private static List<RecoverableNode> derive() {
        List<RecoverableNode> out = new ArrayList<>(NodeContracts.all().size());
        for (NodeContract c : NodeContracts.all()) {
            out.add(RecoverableNode.of(c));
        }
        return List.copyOf(out);
    }

    /** 目录全量（顺序即 {@code NodeContracts.all()} 顺序，亦即执行序）。 */
    public static List<RecoverableNode> all() {
        return ALL;
    }

    /** 按节点取目录项。 */
    public static RecoverableNode of(WorkflowNode node) {
        if (node == null) {
            throw new IllegalArgumentException("node 不可为空");
        }
        for (RecoverableNode n : ALL) {
            if (n.node() == node) {
                return n;
            }
        }
        throw new IllegalArgumentException("目录缺节点: " + node);
    }

    /** 目录规模（应恒等于 {@code WorkflowNode.values().length}）。 */
    public static int size() {
        return ALL.size();
    }

    /** 带写副作用的节点数（跨代钉为 2：RESOLVE ＋ APPROVAL）。 */
    public static long writeEffectCount() {
        return ALL.stream().filter(RecoverableNode::writeEffect).count();
    }

    /** 声明了幂等键来源的节点数（须与 {@link #writeEffectCount()} 相等）。 */
    /** 纯读面节点数（跨代钉为 3，与「可自动重放」不是同一口径）。 */
    public static long idempotentReadCount() {
        return ALL.stream().filter(n -> n.repeatPolicy() == RepeatPolicy.IDEMPOTENT_READ).count();
    }

    public static long keySourceCount() {
        return ALL.stream().filter(RecoverableNode::keySourceDeclared).count();
    }

    /** 允许自动重放的节点数（跨代钉为 5：除单次效应的 APPROVAL 外全部）。 */
    public static long autoReplayCount() {
        return ALL.stream().filter(n -> n.replayVerdict().autoReplayAllowed()).count();
    }

    /** 某节点的后继（与 {@code NodeContracts#successors()} 同源；终点为空表）。 */
    public static List<WorkflowNode> successorsOf(WorkflowNode node) {
        Map<WorkflowNode, List<WorkflowNode>> map = NodeContracts.successors();
        List<WorkflowNode> got = map.get(node);
        return got == null ? List.of() : got;
    }

    /**
     * 自洽核对，返回违例清单（空表＝通过）。
     *
     * <p>刻意返回而不抛：导出件需要把违例当数据打印出来，抛异常只会让报告在故障时反而无内容。</p>
     */
    public static List<String> selfCheck() {
        List<String> bad = new ArrayList<>();
        if (ALL.size() != WorkflowNode.values().length) {
            bad.add("目录未覆盖全部节点: 目录=" + ALL.size() + " 枚举=" + WorkflowNode.values().length);
        }
        List<NodeContract> src = NodeContracts.all();
        for (int i = 0; i < Math.min(ALL.size(), src.size()); i++) {
            if (ALL.get(i).node() != src.get(i).node()) {
                bad.add("目录顺序与契约表不同源: 下标" + i);
            }
        }
        for (RecoverableNode n : ALL) {
            if (n.writeEffect() != n.keySourceDeclared()) {
                bad.add("写面与键源不同向: " + n.node());
            }
            if (n.replayVerdict() != RecoverableNode.defaultVerdictFor(n.repeatPolicy())) {
                bad.add("续投判定与策略不匹配: " + n.node());
            }
        }
        if (writeEffectCount() != 2L) {
            bad.add("写面节点数须恰为 2（RESOLVE＋APPROVAL），实得=" + writeEffectCount());
        }
        if (autoReplayCount() != 5L) {
            bad.add("可自动重放的节点数须为 5（除单次效应节点外），实得=" + autoReplayCount());
        }
        if (idempotentReadCount() != 3L) {
            bad.add("纯读面（IDEMPOTENT_READ）节点数须为 3，实得=" + idempotentReadCount());
        }
        RecoverableNode resolve = ALL.stream().filter(n -> n.node() == WorkflowNode.RESOLVE).findFirst().orElse(null);
        if (resolve == null || resolve.repeatPolicy() != RepeatPolicy.KEY_GUARDED_WRITE) {
            bad.add("RESOLVE 必须仍是键控写面");
        }
        RecoverableNode approval = ALL.stream().filter(n -> n.node() == WorkflowNode.APPROVAL).findFirst().orElse(null);
        if (approval == null || approval.repeatPolicy() != RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT) {
            bad.add("APPROVAL 必须仍是单次效应节点");
        }
        if (approval != null && !approval.line().contains("HUMAN_ONLY")) {
            bad.add("APPROVAL 判定权已离开「人」，与本代边界不符");
        }
        return List.copyOf(bad);
    }

    /** 导出表头（列序与 {@link RecoverableNode#line()} 同源）。 */
    public static String header() {
        return RecoverableNode.header() + "|后继";
    }

    /** 目录全量导出行（含后继位，供「可恢复节点目录」证据件直接使用）。 */
    public static List<String> exportRows() {
        List<String> rows = new ArrayList<>(ALL.size());
        for (RecoverableNode n : ALL) {
            rows.add(n.line() + "|" + successorsOf(n.node()).stream().map(Enum::name).toList());
        }
        return List.copyOf(rows);
    }

    /** Markdown 表格形态（文档与导出件共用同一函数，禁两处各写）。 */
    public static String exportMarkdown() {
        StringBuilder sb = new StringBuilder();
        String[] cols = header().split("\\|");
        sb.append("| ").append(String.join(" | ", cols)).append(" |\n");
        sb.append("|").append("---|".repeat(cols.length)).append("\n");
        for (String row : exportRows()) {
            sb.append("| ").append(String.join(" | ", row.split("\\|"))).append(" |\n");
        }
        List<String> bad = selfCheck();
        sb.append("\n自洽核对：").append(bad.isEmpty() ? "PASS（违例 0 项）" : "FAIL（违例 " + bad.size() + " 项）").append("\n");
        for (String b : bad) {
            sb.append("- 违例：").append(b).append("\n");
        }
        return sb.toString();
    }

    private RecoverableNodeCatalog() {
    }
}