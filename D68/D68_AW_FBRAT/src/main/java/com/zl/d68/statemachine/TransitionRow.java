package com.zl.d68.statemachine;

import com.zl.d68.statemachine.StateEventKind;
import com.zl.d68.workflow.NodeOutcome;
import com.zl.d68.workflow.WorkflowNode;
import com.zl.d68.workflow.WorkflowStatus;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * 迁移表的一行：{@code (from, kind) -> to} 加该行的<b>入参约束</b>。
 *
 * <p>约束不是装饰。若只登记目标态，则「挂起却没草稿」「拒绝却没原因」这类<b>状态与证据不一致</b>
 * 的记录照样能落库，事后无法判断这条链究竟停在哪一步、为什么停——这比报错更难查。
 * 因此每行同时锁定：允许的节点集、是否允许省略节点位、允许的结果集、是否允许省略结果位、
 * 节点位是否要求单调不回退。</p>
 *
 * <p>本类不可变且 {@code equals/hashCode} 以 {@code (from, kind, to)} 为准，
 * 集合位取<b>无序集</b>语义（同一行的允许集不因书写顺序产生两个不同的行）。</p>
 */
public final class TransitionRow {

    private final WorkflowStatus from;
    private final StateEventKind kind;
    private final WorkflowStatus to;
    private final Set<WorkflowNode> allowedSteps;
    private final boolean nullStepAllowed;
    private final Set<NodeOutcome> allowedOutcomes;
    private final boolean nullOutcomeAllowed;
    private final boolean stepMonotonic;
    private final String note;

    TransitionRow(WorkflowStatus from,
                  StateEventKind kind,
                  WorkflowStatus to,
                  Set<WorkflowNode> allowedSteps,
                  boolean nullStepAllowed,
                  Set<NodeOutcome> allowedOutcomes,
                  boolean nullOutcomeAllowed,
                  boolean stepMonotonic,
                  String note) {
        this.from = Objects.requireNonNull(from, "from");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.to = Objects.requireNonNull(to, "to");
        this.allowedSteps = Collections.unmodifiableSet(EnumSet.copyOf(
                allowedSteps.isEmpty() ? EnumSet.allOf(WorkflowNode.class) : allowedSteps));
        this.nullStepAllowed = nullStepAllowed;
        this.allowedOutcomes = Collections.unmodifiableSet(EnumSet.copyOf(
                allowedOutcomes.isEmpty() ? EnumSet.allOf(NodeOutcome.class) : allowedOutcomes));
        this.nullOutcomeAllowed = nullOutcomeAllowed;
        this.stepMonotonic = stepMonotonic;
        this.note = Objects.requireNonNull(note, "note");
    }

    /** 起点链态。 */
    public WorkflowStatus from() {
        return from;
    }

    /** 事件类。 */
    public StateEventKind kind() {
        return kind;
    }

    /** 终点链态（本行唯一合法目标，禁由入参指定）。 */
    public WorkflowStatus to() {
        return to;
    }

    /** 允许出现在本行的节点集（同源读自 {@code WorkflowNode}，禁另写字面）。 */
    public Set<WorkflowNode> allowedSteps() {
        return allowedSteps;
    }

    /** 是否允许事件省略节点位（省略＝不更新记录的当前步骤）。 */
    public boolean nullStepAllowed() {
        return nullStepAllowed;
    }

    /** 允许出现在本行的节点结果集。 */
    public Set<NodeOutcome> allowedOutcomes() {
        return allowedOutcomes;
    }

    /** 是否允许事件省略结果位。 */
    public boolean nullOutcomeAllowed() {
        return nullOutcomeAllowed;
    }

    /** 是否要求节点位序号不回退（防止把已推进的记录写回前一步）。 */
    public boolean stepMonotonic() {
        return stepMonotonic;
    }

    /** 本行的设计依据（一句话，导出状态表时同源输出）。 */
    public String note() {
        return note;
    }

    /** 本行是否要求事件携带失败类别（读自 {@link StateEventKind#requiresErrorSummary()}）。 */
    public boolean requiresError() {
        return kind.requiresErrorSummary();
    }

    /** 本行是否要求工单草稿关联位（读自 {@link StateEventKind#requiresDraftCorrelation()}）。 */
    public boolean requiresDraft() {
        return kind.requiresDraftCorrelation();
    }

    /** 本行终点是否终态（与 {@code to.isTerminal()} 同值，供自校与导出）。 */
    public boolean leadsToTerminal() {
        return to.isTerminal();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof TransitionRow other)) {
            return false;
        }
        return from == other.from && kind == other.kind && to == other.to;
    }

    @Override
    public int hashCode() {
        return Objects.hash(from, kind, to);
    }

    @Override
    public String toString() {
        return from.name() + " -[" + kind.name() + "]-> " + to.name();
    }
}
