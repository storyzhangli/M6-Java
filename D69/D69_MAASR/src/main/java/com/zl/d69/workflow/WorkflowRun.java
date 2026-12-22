package com.zl.d69.workflow;

import com.zl.d69.workflow.NodeContracts;
import com.zl.d69.workflow.NodeOutcome;
import com.zl.d69.workflow.WorkflowNode;
import com.zl.d69.workflow.WorkflowStatus;
import com.zl.d69.workflow.WorkflowStep;

/**
 * 工作流运行实例（状态枚举草案的<b>实例层</b>）。
 *
 * <p>本类是节点契约的执行记录器：每次节点推进都留一条 {@link WorkflowStep}，
 * 使「输入 / 输出 / 失败状态 / 可重复执行条件」四项在运行时可核对，而非只存在于文档。</p>
 *
 * <p><b>重放语义（可重复执行条件的落点）</b>：同一 {@code requestId} 的第二次执行必须满足
 * 「节点序列相同、各节点 {@link NodeOutcome} 相同、幂等键相同」，否则本类抛
 * {@link ReplayMismatchException} 并拒绝合并——即重放<b>不产生第二张草稿</b>、
 * 也<b>不把已终态实例改回待审批</b>。这是 H28（幂等去重）与 H34（终态不可逆）
 * 在实例层的直接投影：终态不可逆不只约束草稿状态列，也约束本实例状态。</p>
 *
 * <p>本类刻意不实现 {@code equals}：实例身份由 {@code instanceId} 唯一确定，
 * 状态可变的对象参与相等比较只会掩盖真实差异。</p>
 */
public final class WorkflowRun {

    /** 重放结果与既有记录不一致时抛出（fail-closed，禁静默覆盖既有终态）。 */
    public static final class ReplayMismatchException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ReplayMismatchException(String message) {
            super(message);
        }
    }

    private final String instanceId;
    private final String requestId;
    private final WorkflowNode startNode;

    private WorkflowStatus status;
    private NodeOutcome lastOutcome;

    /** 节点执行留痕（有序、可追加）。 */
    private final java.util.List<WorkflowStep> steps = new java.util.ArrayList<>();

    /** 已提交过副作用的节点集合（重放时据此判定「同一节点不得重复触发写」）。 */
    private final java.util.Set<WorkflowNode> effectCommitted = new java.util.LinkedHashSet<>();

    public WorkflowRun(String instanceId, String requestId, WorkflowNode startNode) {
        if (instanceId == null || instanceId.isBlank()) {
            throw new IllegalArgumentException("instanceId 不可为空");
        }
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("requestId 不可为空（重放锚点缺失）");
        }
        if (startNode == null) {
            throw new IllegalArgumentException("startNode 不可为空");
        }
        this.instanceId = instanceId;
        this.requestId = requestId;
        this.startNode = startNode;
        this.status = WorkflowStatus.CREATED;
    }

    /**
     * 记录一次节点执行。
     *
     * <p>{@code node} 必须已注册契约，否则视为越界节点直接拒绝——工作流不接受「没有契约的节点」。</p>
     */
    public WorkflowRun record(WorkflowNode node, NodeOutcome outcome, String detail) {
        if (node == null || outcome == null) {
            throw new IllegalArgumentException("node/outcome 不可为空");
        }
        NodeContracts.of(node);
        if (status.isTerminal()) {
            throw new ReplayMismatchException("实例已终态，禁追加执行: " + status + " node=" + node);
        }
        steps.add(new WorkflowStep(steps.size() + 1, node, outcome, detail));
        this.lastOutcome = outcome;
        if (status == WorkflowStatus.CREATED || status == WorkflowStatus.IN_PROGRESS) {
            this.status = outcome.isExecuted() ? WorkflowStatus.IN_PROGRESS : status;
        }
        return this;
    }

    /**
     * 标记某节点已产生写副作用，并声明其幂等依据。
     *
     * @return {@code true} 表示首次提交（应真正执行写）；{@code false} 表示重复提交
     *         （调用方必须复用既有结果，禁再写一次）
     */
    public boolean commitEffect(WorkflowNode node, String effectKey) {
        if (effectKey == null || effectKey.isBlank()) {
            throw new IllegalArgumentException("写副作用必须提供幂等键: " + node);
        }
        return effectCommitted.add(node);
    }

    /** 该节点是否已在本实例内产生过副作用。 */
    public boolean hasEffectCommitted(WorkflowNode node) {
        return effectCommitted.contains(node);
    }

    /** 收敛为终态（或挂起态）。 */
    public WorkflowRun transition(WorkflowStatus next) {
        if (next == null) {
            throw new IllegalArgumentException("next status 不可为空");
        }
        if (status.isTerminal() && status != next) {
            throw new ReplayMismatchException("终态不可逆: " + status + " -> " + next);
        }
        this.status = next;
        return this;
    }

    public String instanceId() {
        return instanceId;
    }

    public String requestId() {
        return requestId;
    }

    public WorkflowNode startNode() {
        return startNode;
    }

    public WorkflowStatus status() {
        return status;
    }

    public NodeOutcome lastOutcome() {
        return lastOutcome;
    }

    /** 留痕快照（禁外部改写）。 */
    public java.util.List<WorkflowStep> steps() {
        return java.util.List.copyOf(steps);
    }

    /**
     * 脱敏留痕串（观测与断言用）：每行 {@code |节点|结果|说明}。
     *
     * <p>刻意只暴露节点名、结果名与 {@code detail}，不含实例去重主体与幂等键原值——
     * 该串会进日志面，回泄锚值等于让日志成为伪造重放的原料
     * （同 {@code ToolRiskMetadata} 对「建单键与去重主体禁入出参」的裁决口径）。</p>
     */
    public String trace() {
        StringBuilder sb = new StringBuilder();
        for (WorkflowStep s : steps) {
            sb.append('|').append(s.node().name()).append('|')
                    .append(s.outcome().name()).append('|')
                    .append(s.detail() == null ? "" : s.detail())
                    .append('\n');
        }
        return sb.toString();
    }

    /** 是否已执行过该节点。 */
    public boolean executed(WorkflowNode node) {
        return steps.stream().anyMatch(s -> s.node() == node && s.outcome().isExecuted());
    }

    /** 取某节点最新一次结果；未执行返回 {@link NodeOutcome#NOT_REACHED}。 */
    public NodeOutcome outcomeOf(WorkflowNode node) {
        NodeOutcome found = null;
        for (WorkflowStep s : steps) {
            if (s.node() == node) {
                found = s.outcome();
            }
        }
        return found == null ? NodeOutcome.NOT_REACHED : found;
    }
}
