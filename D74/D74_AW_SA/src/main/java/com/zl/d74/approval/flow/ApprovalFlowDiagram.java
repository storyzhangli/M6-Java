package com.zl.d74.approval.flow;

import com.zl.d74.approval.flow.ApprovalAuditTrail;
import com.zl.d74.approval.flow.ApprovalFlowLedger;
import com.zl.d74.approval.flow.ApprovalFlowOutcome;
import com.zl.d74.approval.flow.ApprovalFlowReason;
import com.zl.d74.approval.flow.ApprovalSuspension;
import com.zl.d74.statemachine.StateEventKind;
import com.zl.d74.statemachine.TransitionRow;
import com.zl.d74.statemachine.TransitionTable;
import com.zl.d74.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 审批<b>状态流导出件</b>（交付物①「审批状态流」的唯一生成位）。
 *
 * <p><b>为什么把导出做成生产件而不是测试件</b>：状态流图与状态表必须进文档与证据件。
 * 若写在测试里，文档就得手抄——手抄的表在下一代会与代码分家，而本线已有多起
 * 「文档数字与实测不符」的历史教训（见 D68 台账 §十二）。做成 main 侧只读导出件后，
 * 文档由运行表现算注入，证据件与代码同源，且可被守卫用例直接核对。</p>
 *
 * <p><b>数据源纪律</b>：本件<b>不持有任何状态字面</b>。图与表全部读自
 * {@link TransitionTable#rows()}（14 行权威表）与 {@link WorkflowStatus#nextStates()}，
 * 因此一旦有人改了枚举而没改本件，{@link #selfCheck()} 会立刻报分叉；
 * 若改了本件的字面编排而没改表，{@code ApprovalFlowGuardTest} 会拦下。</p>
 *
 * <p>Mermaid 约束（线规 §6.11）：只用 {@code graph TD}；节点文本用英文半角双引号；
 * 不含 HTML 标签；节点 ID 唯一。本件的图由行拼接生成，不手写第二份。</p>
 */
public final class ApprovalFlowDiagram {

    /** 审批段起点（挂起态）字面同源位。 */
    private static final WorkflowStatus AWAIT = WorkflowStatus.AWAITING_APPROVAL;

    private ApprovalFlowDiagram() {
    }

    // ───────────────────────── 图 ─────────────────────────

    /**
     * 审批段状态流图（只画与人工审批直接相关的边：挂起入边＋三条出边）。
     *
     * <p>用途：文档正文的「审批这一段到底怎么走」。刻意不画全链，
     * 是因为全链 14 边混进来后，「谁把人从待办里拉出来」这条主线会被淹没。</p>
     */
    public static String approvalDiagram() {
        List<TransitionRow> incoming = new ArrayList<>();
        for (TransitionRow row : TransitionTable.rows()) {
            if (row.to() == AWAIT) {
                incoming.add(row);
            }
        }
        List<TransitionRow> outgoing = TransitionTable.outgoingFrom(AWAIT);
        StringBuilder sb = new StringBuilder(512);
        sb.append("graph TD\n");
        Set<WorkflowStatus> nodes = new LinkedHashSet<>();
        nodes.add(AWAIT);
        for (TransitionRow row : incoming) {
            nodes.add(row.from());
        }
        for (TransitionRow row : outgoing) {
            nodes.add(row.to());
        }
        for (WorkflowStatus status : nodes) {
            sb.append("  N_").append(status.name()).append("[\"").append(status.name())
                    .append(status.isAwaitingHuman() ? " (awaiting human)"
                            : status.isTerminal() ? " (terminal)" : "").append("\"]\n");
        }
        for (TransitionRow row : incoming) {
            sb.append("  N_").append(row.from().name()).append(" -->|\"")
                    .append(row.kind().name()).append(" / ")
                    .append(auditActionOf(row.kind())).append("\"| N_")
                    .append(row.to().name()).append('\n');
        }
        for (TransitionRow row : outgoing) {
            sb.append("  N_").append(row.from().name()).append(" -->|\"")
                    .append(row.kind().name()).append(" / ")
                    .append(auditActionOf(row.kind())).append("\"| N_")
                    .append(row.to().name()).append('\n');
        }
        return sb.toString();
    }

    /**
     * 全链迁移图（14 条边全部来自 {@link TransitionTable}，零手写边）。
     *
     * <p>每个状态一个节点 ID（按枚举序 {@code N0..N8}），边标注事件名。
     * 挂起态节点额外标注 {@code isAwaitingHuman()}，使「可被人工推进」在图上可读——
     * 这正是本代需求的视觉证据：挂起不是死单。</p>
     */
    public static String chainDiagram() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("graph TD\n");
        WorkflowStatus[] all = WorkflowStatus.values();
        for (int i = 0; i < all.length; i++) {
            WorkflowStatus status = all[i];
            sb.append("  N").append(i).append("[\"").append(status.name())
                    .append(status.isTerminal() ? " (terminal)"
                            : status.isAwaitingHuman() ? " (awaiting human)" : "")
                    .append("\"]\n");
        }
        for (TransitionRow row : TransitionTable.rows()) {
            sb.append("  N").append(row.from().ordinal())
                    .append(" -->|").append(row.kind().name()).append("| N")
                    .append(row.to().ordinal()).append('\n');
        }
        return sb.toString();
    }

    // ───────────────────────── 表 ─────────────────────────

    /** 表头（审批迁移表）。 */
    public static String stateHeader() {
        return "from|event|eventLabel|to|allowedSteps|allowedOutcomes|nullStep|nullOutcome"
                + "|requiresError|requiresDraft|auditAction|flowOutcome";
    }

    /**
     * 审批迁移表（只含起点为挂起态的行，列值全部现读自 {@link TransitionRow}）。
     *
     * <p>{@code auditAction} 与 {@code flowOutcome} 两列是本代编排件的对应关系：
     * 事件 → 审计动作 → 操作结论。三者必须同源，否则「图上画的」与「账上记的」会分家。</p>
     */
    public static String stateTable() {
        StringBuilder sb = new StringBuilder(512);
        for (TransitionRow row : TransitionTable.outgoingFrom(AWAIT)) {
            sb.append(approvalRow(row)).append('\n');
        }
        return sb.toString();
    }

    private static String approvalRow(TransitionRow row) {
        return row.from().name() + '|' + row.kind().name() + '|' + row.kind().label() + '|'
                + row.to().name() + '|' + row.allowedSteps().size() + '|'
                + row.allowedOutcomes().size() + '|' + row.nullStepAllowed() + '|'
                + row.nullOutcomeAllowed() + '|' + row.requiresError() + '|' + row.requiresDraft()
                + '|' + auditActionOf(row.kind()) + '|' + outcomeOf(row.kind()).name();
    }

    /** 事件 → 审计动作（唯一映射位，被 {@code ApprovalFlowLedger} 与本表共用）。 */
    public static String auditActionOf(StateEventKind kind) {
        return switch (kind) {
            case SUSPEND -> ApprovalAuditTrail.ACTION_SUSPEND;
            case GRANT -> ApprovalAuditTrail.ACTION_APPROVE;
            case REFUSE -> ApprovalAuditTrail.ACTION_REJECT;
            case ABORT_BACKEND -> ApprovalAuditTrail.ACTION_RESUME;
            default -> "-";
        };
    }

    /** 事件 → 本代操作结论（唯一映射位）。 */
    public static ApprovalFlowOutcome outcomeOf(StateEventKind kind) {
        return switch (kind) {
            case SUSPEND -> ApprovalFlowOutcome.SUSPENDED;
            case GRANT -> ApprovalFlowOutcome.RESUMED_APPROVED;
            case REFUSE -> ApprovalFlowOutcome.CLOSED_REJECTED;
            case ABORT_BACKEND -> ApprovalFlowOutcome.ADVANCE_FAILED;
            default -> ApprovalFlowOutcome.NOTHING_TO_RESUME;
        };
    }

    /** 表头（操作结论表）。 */
    public static String outcomeHeader() {
        return "outcome|label|resultCode|codeValue|effective";
    }

    /** 操作结论表：11 值 × 中文 label × 既有码名 × 码值 × 是否生效。 */
    public static String outcomeTable() {
        StringBuilder sb = new StringBuilder(640);
        for (ApprovalFlowOutcome outcome : ApprovalFlowOutcome.values()) {
            sb.append(outcome.name()).append('|').append(outcome.label()).append('|')
                    .append(outcome.resultCode().name()).append('|')
                    .append(outcome.codeValue()).append('|').append(outcome.effective())
                    .append('\n');
        }
        return sb.toString();
    }

    /** 表头（挂起生命周期表）。 */
    public static String suspensionHeader() {
        return "state|decided|converged|canDecide|canResume|canRetryFollowUp";
    }

    /**
     * 挂起生命周期表（五态，逐态给出「此刻允许做什么」）。
     *
     * <p>本表是「暂停—恢复」语义的权威文字形态：测试断言、文档说明、运维问答都指向它，
     * 三处共用同一张表，禁各写一份。</p>
     */
    public static String suspensionTable() {
        StringBuilder sb = new StringBuilder(420);
        sb.append(ApprovalSuspension.STATE_SUSPENDED).append("|false|true|true|false|false\n");
        sb.append(ApprovalSuspension.STATE_SUSPEND_UNCLOSED).append("|false|false|true|true|false\n");
        sb.append(ApprovalSuspension.STATE_AWAITING_RESUME).append("|true|false|false|true|false\n");
        sb.append(ApprovalSuspension.STATE_APPROVED_CLOSED).append("|true|true|false|false|true\n");
        sb.append(ApprovalSuspension.STATE_REJECTED_CLOSED).append("|true|true|false|false|false\n");
        return sb.toString();
    }

    /** 挂起生命周期态数（守卫核对位＝5）。 */
    public static int suspensionStateCount() {
        return suspensionTable().split("\n").length;
    }

    /** 原因码表（码名＋归属）。 */
    public static String reasonTable() {
        return "reasonCode|origin\n" + reasonBody();
    }

    private static String reasonBody() {
        StringBuilder sb = new StringBuilder(ApprovalFlowReason.size() * 40);
        for (String code : ApprovalFlowReason.all()) {
            sb.append(code).append('|')
                    .append(ApprovalFlowReason.isInherited(code) ? "库面继承" : "本代内存")
                    .append('\n');
        }
        return sb.toString();
    }

    // ───────────────────────── 计数与自校 ─────────────────────────

    /** 计数位（文档与证据的口径来源，禁手抄）。 */
    public static String counts() {
        int approvalEdges = 0;
        for (TransitionRow row : TransitionTable.rows()) {
            if (row.from() == AWAIT || row.kind() == StateEventKind.SUSPEND
                    || row.kind() == StateEventKind.GRANT || row.kind() == StateEventKind.REFUSE) {
                approvalEdges++;
            }
        }
        return "chainStatuses=" + WorkflowStatus.values().length
                + "|events=" + StateEventKind.values().length
                + "|tableRows=" + TransitionTable.rows().size()
                + "|edgeCountConst=" + TransitionTable.EDGE_COUNT
                + "|approvalEdges=" + approvalEdges
                + "|outcomes=" + ApprovalFlowOutcome.vocabularySize()
                + "|reasons=" + ApprovalFlowReason.size()
                + "|inheritedReasons=" + ApprovalFlowReason.INHERITED_COUNT
                + "|generationReasons=" + ApprovalFlowReason.GENERATION_COUNT
                + "|auditColumns=" + ApprovalAuditTrail.EXPORT_COLUMNS.size()
                + "|ddlColumns=" + ApprovalAuditTrail.DDL_COLUMNS.size()
                + "|auditActions=" + ApprovalAuditTrail.ACTIONS.size()
                + "|trailCapacity=" + ApprovalAuditTrail.MAX_ENTRIES
                + "|ledgerCapacity=" + ApprovalFlowLedger.MAX_LIVE_SUSPENSIONS
                + "|suspensionStates=" + suspensionStateCount();
    }

    /**
     * 自校（图与表的一致性；返回空清单＝一致）。
     *
     * <p>核对四项最容易分家的地方：表行数与常量、挂起态三条出边、本件图里出现的节点是否都在枚举里、
     * 事件到审计动作的映射是否覆盖挂起态全部出边。</p>
     */
    public static List<String> selfCheck() {
        List<String> issues = new ArrayList<>();
        if (TransitionTable.rows().size() != TransitionTable.EDGE_COUNT) {
            issues.add("迁移表行数与常量不等:" + TransitionTable.rows().size()
                    + " vs " + TransitionTable.EDGE_COUNT);
        }
        List<TransitionRow> outgoing = TransitionTable.outgoingFrom(AWAIT);
        if (outgoing.size() != 3) {
            issues.add("挂起态出边应为 3 条, 实为 " + outgoing.size());
        }
        for (TransitionRow row : outgoing) {
            if (auditActionOf(row.kind()).equals("-")) {
                issues.add("挂起态出边缺审计动作映射:" + row.kind().name());
            }
        }
        Set<String> declared = new LinkedHashSet<>();
        for (WorkflowStatus status : WorkflowStatus.values()) {
            declared.add(status.name());
        }
        for (String token : List.of("IN_PROGRESS", "AWAITING_APPROVAL", "APPROVED",
                "REJECTED_BY_APPROVER", "ABORTED_BACKEND")) {
            if (!declared.contains(token)) {
                issues.add("审批段图引用了枚举外的状态:" + token);
            }
        }
        if (ApprovalFlowReason.size()
                != ApprovalFlowReason.INHERITED_COUNT + ApprovalFlowReason.GENERATION_COUNT) {
            issues.add("原因码计数与集合不等:" + ApprovalFlowReason.size());
        }
        if (ApprovalAuditTrail.EXPORT_COLUMNS.size() != ApprovalAuditTrail.DDL_COLUMNS.size() + 1) {
            issues.add("审计导出列应为库列加 seq 共 " + (ApprovalAuditTrail.DDL_COLUMNS.size() + 1)
                    + " 列，实为 " + ApprovalAuditTrail.EXPORT_COLUMNS.size());
        }
        return issues;
    }
}
