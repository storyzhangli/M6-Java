package com.zl.d69.statemachine;

import com.zl.d69.statemachine.StateEvent;
import com.zl.d69.statemachine.StateEventKind;
import com.zl.d69.statemachine.TransitionRow;
import com.zl.d69.statemachine.WorkflowStateMachine;
import com.zl.d69.workflow.NodeOutcome;
import com.zl.d69.workflow.WorkflowNode;
import com.zl.d69.workflow.WorkflowStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 工作流<b>迁移表</b>（唯一权威表；14 行，与 {@code WorkflowStatus.nextStates()} 的合法边集双向等价）。
 *
 * <p><b>为什么要一张独立的表</b>：迁入件 {@code WorkflowStatus} 已给出「谁能到谁」的后继集，
 * 但一个后继可能有多种成因（例如 {@code AWAITING_APPROVAL -> ABORTED_BACKEND} 与
 * {@code AWAITING_APPROVAL -> APPROVED} 都是合法边，靠什么区分？靠事件）。本表把
 * {@code (起点, 事件) -> 终点} 定为一一映射，并在静态块里<b>自校与后继集的双向覆盖</b>：
 * 表少一行＝有合法边无法表达；表多一行＝写出了枚举不承认的边。两种情况都在类加载期抛
 * {@link IllegalStateException}，不留到运行时踩。</p>
 *
 * <p><b>自校的另一半是入参约束</b>：每行携带允许的节点集／结果集／是否要求失败类别／
 * 是否要求草稿关联位（见 {@link TransitionRow}），使「状态与证据不一致」的记录无法产生。</p>
 *
 * <p>本表是<b>唯一</b>决定目标态的地方——{@link StateEvent} 不携带目标态，
 * {@link WorkflowStateMachine} 只查本表。这样「合法转换」是数据结构，不是散落在各方法里的 if。</p>
 */
public final class TransitionTable {

    /** 合法边总数（＝Σ nextStates().size()；静态自校的输出位）。 */
    public static final int EDGE_COUNT = 14;

    /**
     * 装载顺序说明：{@code ROWS}（含自校）先于 {@code FROZEN} 赋值，而自校<b>只能读入参 rows</b>。
     * 曾因在 {@code validate} 里调用 {@code rowsOf()}（读 {@code FROZEN}）触发静态初始化期 NPE，
     * 类一旦被毒化，此后所有访问都变 {@code NoClassDefFoundError}——故此处显式断开该依赖。
     */
    private static final List<TransitionRow> ROWS = build();
    private static final List<TransitionRow> FROZEN = Collections.unmodifiableList(ROWS);

    private TransitionTable() {
    }

    /** 全表（不可变视图，顺序＝书写顺序＝状态表导出顺序）。 */
    public static List<TransitionRow> rows() {
        return FROZEN;
    }

    /** 按 {@code (起点, 事件)} 查行；表外即空（调用方须判空并拒收）。 */
    public static Optional<TransitionRow> find(WorkflowStatus from, StateEventKind kind) {
        if (from == null || kind == null) {
            return Optional.empty();
        }
        for (TransitionRow row : FROZEN) {
            if (row.from() == from && row.kind() == kind) {
                return Optional.of(row);
            }
        }
        return Optional.empty();
    }

    /** {@code (起点, 事件)} 是否表内合法。 */
    public static boolean isLegal(WorkflowStatus from, StateEventKind kind) {
        return find(from, kind).isPresent();
    }

    /** 某起点的全部出边（终态返回空集）。 */
    public static List<TransitionRow> outgoingFrom(WorkflowStatus from) {
        List<TransitionRow> list = new ArrayList<>(4);
        for (TransitionRow row : FROZEN) {
            if (row.from() == from) {
                list.add(row);
            }
        }
        return Collections.unmodifiableList(list);
    }

    /** 某事件类涉及的全部行（状态表导出与文档「一事件多起点」核对用）。 */
    public static List<TransitionRow> rowsOf(StateEventKind kind) {
        List<TransitionRow> list = new ArrayList<>(4);
        for (TransitionRow row : FROZEN) {
            if (row.kind() == kind) {
                list.add(row);
            }
        }
        return Collections.unmodifiableList(list);
    }

    // ---------- 表体 ----------

    private static List<TransitionRow> build() {
        List<TransitionRow> rows = new ArrayList<>(EDGE_COUNT);

        // 起点 CREATED：6 条出边（读自 WorkflowStatus.nextStates() 的 CREATED 分支）
        rows.add(new TransitionRow(WorkflowStatus.CREATED, StateEventKind.BEGIN,
                WorkflowStatus.IN_PROGRESS,
                EnumSet.of(WorkflowNode.AUTHZ, WorkflowNode.CLASSIFY, WorkflowNode.EVIDENCE,
                        WorkflowNode.RISK, WorkflowNode.RESOLVE),
                false,
                EnumSet.of(NodeOutcome.ACCEPTED, NodeOutcome.EMPTY, NodeOutcome.DEGRADED,
                        NodeOutcome.SUSPENDED),
                false, true,
                "开始节点遍历。APPROVAL 不在允许集内：审批位只能由人侧裁决事件推进，"
                        + "引擎自行进入审批等于把签字权交给被审批对象。"));
        rows.add(new TransitionRow(WorkflowStatus.CREATED, StateEventKind.ANSWER,
                WorkflowStatus.ANSWERED,
                EnumSet.of(WorkflowNode.RESOLVE), false,
                EnumSet.of(NodeOutcome.ACCEPTED, NodeOutcome.EMPTY), false, true,
                "未记录中间步骤直接给出回答（低风险短路径），结果位只接受已产出结论的两值。"));
        rows.add(new TransitionRow(WorkflowStatus.CREATED, StateEventKind.SUSPEND,
                WorkflowStatus.AWAITING_APPROVAL,
                EnumSet.of(WorkflowNode.RESOLVE), false,
                EnumSet.of(NodeOutcome.SUSPENDED), false, true,
                "补偿路径：草稿已落但推进过程未被记录。挂起必须带草稿关联位。"));
        rows.add(new TransitionRow(WorkflowStatus.CREATED, StateEventKind.DENY,
                WorkflowStatus.ACCESS_DENIED,
                EnumSet.of(WorkflowNode.AUTHZ, WorkflowNode.RISK), false,
                EnumSet.of(NodeOutcome.REJECTED_BY_POLICY), false, true,
                "链首即拒（无可信身份／可见域错主／风险位由非可信来源定级）。"));
        rows.add(new TransitionRow(WorkflowStatus.CREATED, StateEventKind.ABORT_INPUT,
                WorkflowStatus.ABORTED_INPUT,
                EnumSet.allOf(WorkflowNode.class), true,
                EnumSet.of(NodeOutcome.INPUT_REJECTED), false, true,
                "入参违规，未触达后端。"));
        rows.add(new TransitionRow(WorkflowStatus.CREATED, StateEventKind.ABORT_BACKEND,
                WorkflowStatus.ABORTED_BACKEND,
                EnumSet.allOf(WorkflowNode.class), true,
                EnumSet.of(NodeOutcome.BACKEND_UNAVAILABLE), false, true,
                "后端不可用，且尚无节点被记录推进。"));

        // 起点 IN_PROGRESS：5 条出边（无 BEGIN：已推进过再 BEGIN 属越表）
        rows.add(new TransitionRow(WorkflowStatus.IN_PROGRESS, StateEventKind.ANSWER,
                WorkflowStatus.ANSWERED,
                EnumSet.of(WorkflowNode.RESOLVE), false,
                EnumSet.of(NodeOutcome.ACCEPTED, NodeOutcome.EMPTY), false, true,
                "推进后给出回答结单（低风险分支的常规终点）。"));
        rows.add(new TransitionRow(WorkflowStatus.IN_PROGRESS, StateEventKind.SUSPEND,
                WorkflowStatus.AWAITING_APPROVAL,
                EnumSet.of(WorkflowNode.RESOLVE), false,
                EnumSet.of(NodeOutcome.SUSPENDED), false, true,
                "高风险：草稿已落，转人工。步果必须是 SUSPENDED——ACCEPTED 意味着职责已终结，"
                        + "与挂起自相矛盾。"));
        rows.add(new TransitionRow(WorkflowStatus.IN_PROGRESS, StateEventKind.DENY,
                WorkflowStatus.ACCESS_DENIED,
                EnumSet.of(WorkflowNode.AUTHZ, WorkflowNode.RISK), false,
                EnumSet.of(NodeOutcome.REJECTED_BY_POLICY), false, true,
                "推进过程中判定不成立（多见于 RISK 位：草稿路由前最后一道权限闸）。"));
        rows.add(new TransitionRow(WorkflowStatus.IN_PROGRESS, StateEventKind.ABORT_INPUT,
                WorkflowStatus.ABORTED_INPUT,
                EnumSet.allOf(WorkflowNode.class), true,
                EnumSet.of(NodeOutcome.INPUT_REJECTED), false, true,
                "推进中发现入参违反节点契约，禁重试同一入参。"));
        rows.add(new TransitionRow(WorkflowStatus.IN_PROGRESS, StateEventKind.ABORT_BACKEND,
                WorkflowStatus.ABORTED_BACKEND,
                EnumSet.allOf(WorkflowNode.class), true,
                EnumSet.of(NodeOutcome.BACKEND_UNAVAILABLE), false, true,
                "依赖故障中止（检索库／建单服务／身份源）。"));

        // 起点 AWAITING_APPROVAL：3 条出边（无 ANSWER／DENY／ABORT_INPUT：待办只能被人裁决或故障中止）
        rows.add(new TransitionRow(WorkflowStatus.AWAITING_APPROVAL, StateEventKind.GRANT,
                WorkflowStatus.APPROVED,
                EnumSet.of(WorkflowNode.APPROVAL), false,
                EnumSet.of(NodeOutcome.ACCEPTED), false, true,
                "人工准许。事件类即决定终点，故「准许」与「驳回」不可能由同一个入参字段控制——"
                        + "这是审批动作不可被模型伪造的结构保证。"));
        rows.add(new TransitionRow(WorkflowStatus.AWAITING_APPROVAL, StateEventKind.REFUSE,
                WorkflowStatus.REJECTED_BY_APPROVER,
                EnumSet.of(WorkflowNode.APPROVAL), false,
                EnumSet.of(NodeOutcome.REJECTED_BY_POLICY), false, true,
                "人工驳回。驳回理由是业务结论而非故障，故本行不要求失败类别（见 "
                        + "StateEventKind.requiresErrorSummary）。"));
        rows.add(new TransitionRow(WorkflowStatus.AWAITING_APPROVAL, StateEventKind.ABORT_BACKEND,
                WorkflowStatus.ABORTED_BACKEND,
                EnumSet.of(WorkflowNode.APPROVAL), false,
                EnumSet.of(NodeOutcome.BACKEND_UNAVAILABLE), false, true,
                "待办期间裁决面／审计面故障：本链中止，草稿留在原位由新请求重开。"));

        return validate(rows);
    }

    // ---------- 类加载期自校 ----------

    /**
     * 自校：行数、边合法性、双向覆盖、键唯一、终态无出边、事件全覆盖、约束可用。
     *
     * <p>任何一条不成立即抛 {@link IllegalStateException}——宁可启动失败，也不要一张与枚举
     * 分家的表在线上行进。</p>
     */
    private static List<TransitionRow> validate(List<TransitionRow> rows) {
        if (rows.size() != EDGE_COUNT) {
            throw new IllegalStateException("迁移表行数应为 " + EDGE_COUNT + "，实为 " + rows.size());
        }
        Set<String> byKey = new HashSet<>();
        Set<String> byEdge = new HashSet<>();
        for (TransitionRow row : rows) {
            String key = row.from().name() + "|" + row.kind().name();
            if (!byKey.add(key)) {
                throw new IllegalStateException("同一 (起点,事件) 出现两行：" + key);
            }
            if (!byEdge.add(row.from().name() + "|" + row.to().name())) {
                throw new IllegalStateException("同一 (起点,终点) 被两个事件占据："
                        + row.from().name() + "->" + row.to().name());
            }
            if (!row.from().nextStates().contains(row.to())) {
                throw new IllegalStateException("表内边不被枚举承认：" + row);
            }
            if (row.from().isTerminal()) {
                throw new IllegalStateException("终态不应有出边：" + row);
            }
            if (row.leadsToTerminal() != row.to().isTerminal()) {
                throw new IllegalStateException("行的终态位与目标态不一致：" + row);
            }
            if (row.note() == null || row.note().isBlank()) {
                throw new IllegalStateException("行缺少设计依据：" + row);
            }
            if (row.note().contains("  ")) {
                throw new IllegalStateException("行依据含连续空白（拼接换行未清理）：" + row);
            }
            if (!row.nullStepAllowed() && row.allowedSteps().isEmpty()) {
                throw new IllegalStateException("既不允许省略节点位，允许集又为空：" + row);
            }
            if (!row.nullOutcomeAllowed() && row.allowedOutcomes().isEmpty()) {
                throw new IllegalStateException("既不允许省略结果位，允许集又为空：" + row);
            }
        }
        // 反向覆盖：枚举承认的每一条边，表内必须有且仅有一行
        int edgeSum = 0;
        for (WorkflowStatus status : WorkflowStatus.values()) {
            Set<WorkflowStatus> next = status.nextStates();
            edgeSum += next.size();
            for (WorkflowStatus target : next) {
                boolean covered = false;
                for (TransitionRow row : rows) {
                    if (row.from() == status && row.to() == target) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    throw new IllegalStateException("枚举合法边未被表覆盖："
                            + status.name() + "->" + target.name());
                }
            }
        }
        if (edgeSum != EDGE_COUNT) {
            throw new IllegalStateException("WorkflowStatus 合法边总数为 " + edgeSum
                    + "，与本类常量 " + EDGE_COUNT + " 不一致（枚举被改而本代未同步）");
        }
        for (StateEventKind kind : StateEventKind.values()) {
            int hits = 0;
            for (TransitionRow row : rows) {
                if (row.kind() == kind) {
                    hits++;
                }
            }
            if (hits == 0) {
                throw new IllegalStateException("事件类无任何行：" + kind.name());
            }
        }
        return rows;
    }

    /** 表的小写文本形态（供守卫用例与文档核对，不含任何 Prompt 内容）。 */
    public static String describe() {
        StringBuilder sb = new StringBuilder(FROZEN.size() * 48);
        for (TransitionRow row : FROZEN) {
            sb.append(row.from().name()).append(" -[").append(row.kind().name()).append("]-> ")
                    .append(row.to().name())
                    .append(" | steps=").append(names(row.allowedSteps()))
                    .append(" | nullStep=").append(row.nullStepAllowed())
                    .append(" | outcomes=").append(lowerNames(row.allowedOutcomes()))
                    .append(" | nullOutcome=").append(row.nullOutcomeAllowed())
                    .append(" | monotonic=").append(row.stepMonotonic())
                    .append(" | error=").append(row.requiresError())
                    .append(" | draft=").append(row.requiresDraft())
                    .append('\n');
        }
        return sb.toString();
    }

    private static String names(Set<WorkflowNode> nodes) {
        List<String> list = new ArrayList<>(nodes.size());
        for (WorkflowNode node : nodes) {
            list.add(node.name());
        }
        return String.join(",", list);
    }

    private static String lowerNames(Set<NodeOutcome> outcomes) {
        List<String> list = new ArrayList<>(outcomes.size());
        for (NodeOutcome outcome : outcomes) {
            list.add(outcome.name().toLowerCase(Locale.ROOT));
        }
        return String.join(",", list);
    }
}
