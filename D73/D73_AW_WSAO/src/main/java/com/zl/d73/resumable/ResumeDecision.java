package com.zl.d73.resumable;

import com.zl.d73.execution.RecoveryDisposition;
import com.zl.d73.execution.RecoveryPlan;
import com.zl.d73.resumable.RecoverableNodeCatalog;
import com.zl.d73.resumable.ResumeAdvisor;
import com.zl.d73.workflow.WorkflowNode;

import java.util.List;

/**
 * 续投决策：{@code (恢复处置, 当前步契约, 现场位)} 三元输入的结论行。
 *
 * <p>本 record 是「幂等回归报告」的行载体——它刻意做成可导出的定宽文本
 * （{@link #line()} ＋ {@link #header()}），与 {@link RecoveryPlan#line()} 同形制。
 * 理由与前代一致：恢复现场的判定要进证据表，若判定只能以内存对象存在，
 * 报告就得由人抄写一遍，抄的那一遍正是漂移发生的地方。</p>
 *
 * <p><b>构造期闸门</b>：① 标识位非空、不含换行、长度受前代同源上限约束（含换行说明有人把
 * 结论正文塞进了标识位）；② {@code version >= 0}；③ 原因码字符域 {@code [A-Z][A-Z0-9_]{0,47}}
 * ——中文禁入位，因为该位要与前代原因码在同一张表里做机器比对；
 * ④ 判定与处置方向必须一致：{@code verdict.autoReplayAllowed()} 为真时，
 * 处置必须也是可续投的（防止「处置说别动、判定说重放」这类自相矛盾的行落进证据）。</p>
 *
 * @param recordId     工作流记录标识（不含业务正文）
 * @param node         当前步节点；可为 {@code null}（表示尚无已达步骤）
 * @param verdict      续投判定
 * @param disposition  恢复层给出的整体处置（原样带入，便于与判定对照）
 * @param reasonCode   判定原因码（大写域，见 {@link ResumeAdvisor} 的词表）
 * @param keyAvailable 判定时所依据的「键是否可得」现场位
 * @param version      记录当前版本
 * @param note         人读注记（为空时取判定自带注记）
 */
public record ResumeDecision(String recordId,
                             WorkflowNode node,
                             ResumeVerdict verdict,
                             RecoveryDisposition disposition,
                             String reasonCode,
                             boolean keyAvailable,
                             long version,
                             String note) {

    /** 标识位宽度上限（与前代 {@code ExecutionRow} 的 64 同源）。 */
    public static final int ID_MAX = 64;

    /** 原因码形态（大写起首，仅大写字母／数字／下划线，总长 ≤48）。 */
    private static final java.util.regex.Pattern REASON =
            java.util.regex.Pattern.compile("[A-Z][A-Z0-9_]{0,47}");

    public ResumeDecision {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("recordId 不可为空");
        }
        if (recordId.length() > ID_MAX || recordId.indexOf('\n') >= 0 || recordId.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("recordId 长度须 ≤" + ID_MAX + " 且不含换行: " + recordId.length());
        }
        if (verdict == null) {
            throw new IllegalArgumentException("verdict 不可为空: " + recordId);
        }
        if (disposition == null) {
            throw new IllegalArgumentException("disposition 不可为空: " + recordId);
        }
        if (reasonCode == null || !REASON.matcher(reasonCode).matches()) {
            throw new IllegalArgumentException("原因码形态非法（须 [A-Z][A-Z0-9_]{0,47}）: " + reasonCode);
        }
        if (version < 0L) {
            throw new IllegalArgumentException("version 不得为负: " + recordId + "=" + version);
        }
        if (verdict.autoReplayAllowed() && !disposition.resumable()) {
            throw new IllegalArgumentException("判定与处置方向矛盾（处置不可续投却允许自动重放）: "
                    + recordId + " verdict=" + verdict + " disposition=" + disposition);
        }
        // 反向不锁：处置可续投却判不可续投是合法的保守覆盖（现场矛盾、缺步两种情形），
        // 因此只禁「处置不可续投却放行自动重放」这一个方向。
        if (note == null || note.isBlank()) {
            note = verdict.actionNote();
        }
    }

    /** 是否允许编排器不经人工直接重入本步。 */
    public boolean autoReplayAllowed() {
        return verdict.autoReplayAllowed();
    }

    /** 是否必须转人工。 */
    public boolean humanRequired() {
        return verdict.humanRequired();
    }

    /** 是否应跳过本步走后继。 */
    public boolean advanceInsteadOfReplay() {
        return verdict.advanceInsteadOfReplay();
    }

    /** 该判定是否要求携带幂等键。 */
    public boolean needsKey() {
        return verdict.keyRequired();
    }

    /** 该步的实际后继（无节点或未达写面时为原样推导，禁自行补终点）。 */
    public List<WorkflowNode> nextNodes() {
        return node == null ? List.of() : RecoverableNodeCatalog.successorsOf(node);
    }

    /** 导出行（列序与 {@link #header()} 一一对应）。 */
    public String line() {
        return recordId
                + "|" + (node == null ? "-" : node.name())
                + "|" + verdict.name()
                + "|" + disposition.name()
                + "|" + reasonCode
                + "|" + (keyAvailable ? "有键" : "无键")
                + "|" + version
                + "|" + (autoReplayAllowed() ? "可自动" : "禁自动")
                + "|" + (humanRequired() ? "需人工" : "免人工");
    }

    /** 导出表头。 */
    public static String header() {
        return "记录|当前步|续投判定|恢复处置|原因码|键位|版本|自动重放|人工位";
    }

    /** 无恢复对象时的导出占位行（原因码复用词表内取值，禁另立一词）。 */
    public static String emptyRow(String recordId) {
        return new ResumeDecision(recordId, null, ResumeVerdict.BLOCKED_NOT_RESUMABLE,
                RecoveryDisposition.ABSENT, "DISP_ABSENT", false, 0L, null).line();
    }
}