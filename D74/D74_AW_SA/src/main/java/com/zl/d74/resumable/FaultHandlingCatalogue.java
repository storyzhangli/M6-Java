package com.zl.d74.resumable;

import com.zl.d74.execution.RecoveryDisposition;
import com.zl.d74.recovery.FailureFamily;
import com.zl.d74.recovery.FailureSite;
import com.zl.d74.recovery.RecoveryAction;
import com.zl.d74.recovery.RetryOwnership;
import com.zl.d74.recovery.TerminationCause;
import com.zl.d74.resumable.RecoverableNode;
import com.zl.d74.resumable.RecoverableNodeCatalog;
import com.zl.d74.workflow.RepeatPolicy;

import java.util.ArrayList;
import java.util.List;

/**
 * 故障处理清单：把散在五个词表里的处置知识收成一份可机检的清单。
 *
 * <p><b>清单不是抄表</b>：本类每一行都由既有枚举与方法现算——故障族取
 * {@link FailureFamily}、发生环节取 {@link FailureSite}、处置动作取 {@link RecoveryAction}
 * （含其在册原因码）、终止原因取 {@link TerminationCause}、持久化处置取
 * {@link RecoveryDisposition}、续投判定取本代 {@link ResumeVerdict}。
 * 因此「文档写了但代码没做」在这份清单里无法隐藏：文档若与导出不符，比对即失配（Q6 的采用理由）。</p>
 *
 * <p><b>段 G 是本代真正新增的组合</b>：写面环节（{@code DRAFT_WRITE}／{@code HUMAN_APPROVAL}）
 * 与「重启后无键可复原」这一事实相遇，构成一条在册规则——
 * <i>写面故障在无落库自证时一律禁自动重放</i>。该规则此前只隐含在 {@code uk_draft_key}
 * 唯一约束里（库侧兜底），本代把它提到清单面，让排障的人看得见而不是等撞约束。</p>
 *
 * <p>记忆简语：五张老表加一张新表，合成一份能对着读的故障清单。</p>
 */
public final class FaultHandlingCatalogue {

    /** 清单分段名（导出顺序固定）。 */
    public static final List<String> SECTIONS = List.of(
            "A 故障族", "B 发生环节", "C 处置动作", "D 终止原因", "E 持久化处置", "F 续投判定", "G 写面衔接规则");

    /** 一行清单（段名＋条目＋属性位＋注记）。 */
    public record Row(String section,
                      String item,
                      String label,
                      String flags,
                      String code,
                      String note) {

        /** 导出行。 */
        public String line() {
            return section + "|" + item + "|" + label + "|" + flags.replace('|', '／') + "|" + code + "|" + note;
        }
    }

    /** 导出表头。 */
    public static String header() {
        return "段|条目|中文名|属性位|在册原因码|处置注记";
    }

    /** 清单全量行。 */
    public static List<Row> rows() {
        List<Row> out = new ArrayList<>();
        for (FailureFamily f : FailureFamily.values()) {
            out.add(new Row("A 故障族", f.name(), f.label(),
                    "运维故障=" + f.isOperationalFailure() + "|用户可自愈=" + f.isUserRecoverable(),
                    "-",
                    f.isUserRecoverable() ? "可先走用户侧补料分支，不计入重试预算耗尽" : "须由服务端处置，禁把故障推给用户"));
        }
        for (FailureSite s : FailureSite.values()) {
            out.add(new Row("B 发生环节", s.name(), s.label(),
                    "写面=" + s.hasWriteEffect() + "|可盲重放=" + s.allowsBlindReplay(),
                    "-",
                    s.hasWriteEffect() ? "写面环节：先查落库自证，再谈重放" : "读面环节：可重放，结果不作锚"));
        }
        for (RecoveryAction a : RecoveryAction.values()) {
            out.add(new Row("C 处置动作", a.name(), a.label(),
                    "消耗次数=" + a.consumesAttempt() + "|终止运行=" + a.terminatesRun()
                            + "|需人工=" + a.needsHuman() + "|需用户=" + a.needsUser(),
                    a.code(), a.isReplay() ? "重放类：受 RetryOwnership 与步限双重护栏约束" : "收敛类：不再消耗重放预算"));
        }
        for (TerminationCause t : TerminationCause.values()) {
            out.add(new Row("D 终止原因", t.name(), t.label(),
                    "循环护栏=" + t.isLoopGuard(), t.code(),
                    t.isLoopGuard() ? "护栏命中即终止，禁继续重试（无限循环的在册排除证据）" : "业务性终止，保留理由供复核"));
        }
        for (RecoveryDisposition d : RecoveryDisposition.values()) {
            out.add(new Row("E 持久化处置", d.name(), "-",
                    "可续投=" + d.resumable() + "|需关注=" + d.needsAttention(), "-", d.actionNote()));
        }
        for (ResumeVerdict v : ResumeVerdict.values()) {
            out.add(new Row("F 续投判定", v.name(), "-",
                    "自动重放=" + v.autoReplayAllowed() + "|须带键=" + v.keyRequired()
                            + "|需人工=" + v.humanRequired() + "|跳步=" + v.advanceInsteadOfReplay(),
                    "-", v.actionNote()));
        }
        for (RecoverableNode n : RecoverableNodeCatalog.all()) {
            if (!n.writeEffect()) {
                continue;
            }
            RepeatPolicy p = n.repeatPolicy();
            RetryOwnership ownership = p == RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT
                    ? RetryOwnership.NO_REPLAY : RetryOwnership.RECOVERY_LAYER;
            out.add(new Row("G 写面衔接规则", n.node().name(), "写面节点",
                    "策略=" + p.name() + "|归属=" + ownership.name() + "|键源声明=" + n.keySourceDeclared(),
                    "-",
                    "无落库自证时一律判 " + ResumeVerdict.FORBIDDEN_AFTER_EFFECT.name()
                            + "／" + ResumeVerdict.BLOCKED_KEY_MISSING.name() + "，禁自动重放；"
                            + "有自证时判 " + ResumeVerdict.SKIP_LANDED_EFFECT.name() + " 走后继"));
        }
        return List.copyOf(out);
    }

    /** 清单条数。 */
    public static int size() {
        return rows().size();
    }

    /** 按段取条目。 */
    public static List<String> items(String section) {
        List<String> got = new ArrayList<>();
        for (Row r : rows()) {
            if (r.section().equals(section)) {
                got.add(r.item());
            }
        }
        return List.copyOf(got);
    }

    /** 自洽核对（返回违例；空表＝通过）。 */
    public static List<String> selfCheck() {
        List<String> bad = new ArrayList<>();
        if (items("A 故障族").size() != FailureFamily.values().length) {
            bad.add("段 A 条数与故障族词表不符");
        }
        if (items("B 发生环节").size() != FailureSite.values().length) {
            bad.add("段 B 条数与发生环节词表不符");
        }
        if (items("C 处置动作").size() != RecoveryAction.values().length) {
            bad.add("段 C 条数与处置动作词表不符");
        }
        if (items("D 终止原因").size() != TerminationCause.values().length) {
            bad.add("段 D 条数与终止原因词表不符");
        }
        if (items("E 持久化处置").size() != RecoveryDisposition.vocabularySize()) {
            bad.add("段 E 条数与恢复处置词表不符");
        }
        if (items("F 续投判定").size() != ResumeVerdict.vocabularySize()) {
            bad.add("段 F 条数与续投判定词表不符");
        }
        if (items("G 写面衔接规则").size() != RecoverableNodeCatalog.writeEffectCount()) {
            bad.add("段 G 条数与写面节点数不符");
        }
        long codes = rows().stream().filter(r -> !"-".equals(r.code())).count();
        if (codes != RecoveryAction.values().length + TerminationCause.values().length) {
            bad.add("在册原因码行数异常：实得 " + codes);
        }
        bad.addAll(RecoverableNodeCatalog.selfCheck());
        return List.copyOf(bad);
    }

    /** Markdown 导出。 */
    public static String exportMarkdown() {
        StringBuilder sb = new StringBuilder();
        String[] cols = header().split("\\|");
        sb.append("| ").append(String.join(" | ", cols)).append(" |\n");
        sb.append("|").append("---|".repeat(cols.length)).append("\n");
        for (Row r : rows()) {
            sb.append("| ").append(String.join(" | ", r.line().split("\\|"))).append(" |\n");
        }
        List<String> bad = selfCheck();
        sb.append("\n清单核对：").append(bad.isEmpty()
                ? "PASS（条目 " + rows().size() + " 行，违例 0 项）"
                : "FAIL（条目 " + rows().size() + " 行，违例 " + bad.size() + " 项）").append("\n");
        for (String b : bad) {
            sb.append("- 违例：").append(b).append("\n");
        }
        return sb.toString();
    }

    private FaultHandlingCatalogue() {
    }
}