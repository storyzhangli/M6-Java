package com.zl.d72.resumable;

import com.zl.d72.execution.RecoveryDisposition;
import com.zl.d72.workflow.WorkflowNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 幂等回归矩阵：本代交付物「幂等回归报告」的用例源。
 *
 * <p><b>它锁的是什么</b>：五类故障（重启、重复事件、数据库超时、审批回写、工具重复响应）
 * 在真实链路上应当落到哪个判定／哪个原因码／哪个存储结论。用例的<b>期望值是手写的</b>，
 * 而实际结论由 {@code RecoveryFaultRegressionTest} 驱动真链路现算——
 * 只有这样才能形成回归网：若期望值也是现算的，矩阵就退化成把实现抄一遍，改错也不会红。</p>
 *
 * <p><b>三个作用面（{@link RegressionSurface}）</b>：同一句「幂等成立」在不同层有不同的机器证据——
 * 存储层看结论类型（APPLIED／DUPLICATE／冲突），恢复层看处置值，判定层看续投判定＋原因码。
 * 因此每行必须声明它作用在哪个面，测试按面分派驱动方式；混用会让一行用例既验不到存储也验不到判定。</p>
 *
 * <p><b>{@code invariant} 列的意义</b>：报告要能回答「这条用例挂了会怎样」。
 * 五个不变式（不重复建单／不越人工／不丢留痕／不复活陈旧／不掩盖故障）是本代判定「是否值得为它跑回归」的口径。</p>
 *
 * <p>记忆简语：五类故障一张表，期望手写实跑对得上。</p>
 */
public final class IdempotencyRegressionMatrix {

    /** 故障驱动类型（与需求「测试与质量」五项逐字对齐）。 */
    public enum RegressionDriver {
        /** 重启：进程消失后凭持久行续投。 */
        RESTART("重启"),
        /** 重复事件：同一事件标识被投递两次。 */
        DUPLICATE_EVENT("重复事件"),
        /** 数据库超时：后端读写在时限内无结果。 */
        DB_TIMEOUT("数据库超时"),
        /** 审批回写：人工裁决结果回写执行记录。 */
        APPROVAL_WRITEBACK("审批回写"),
        /** 工具重复响应：同一工具调用返回两次回执。 */
        TOOL_REPEAT("工具重复响应");

        private final String label;

        RegressionDriver(String label) {
            this.label = label;
        }

        /** 中文名。 */
        public String label() {
            return label;
        }
    }

    /** 结论作用面。 */
    public enum RegressionSurface {
        /** 存储／状态机面：期望值为结论类型名。 */
        MACHINE("存储面"),
        /** 网关面：期望值为执行行不可用原因码。 */
        GATEWAY("网关面"),
        /** 判定面：期望值为「续投判定:原因码」。 */
        ADVISOR("判定面");

        private final String label;

        RegressionSurface(String label) {
            this.label = label;
        }

        /** 中文名。 */
        public String label() {
            return label;
        }
    }

    /** 一条回归用例。 */
    public record Case(String caseId,
                       RegressionDriver driver,
                       RegressionSurface surface,
                       String title,
                       WorkflowNode step,
                       ResumeContext probe,
                       RecoveryDisposition disposition,
                       String expected,
                       String invariant) {

        /** 判定面的期望串（其余面原样返回期望值）。 */
        public String expectedText() {
            return expected;
        }

        /** 导出行。 */
        public String line() {
            return caseId + "|" + driver.label() + "|" + surface.label() + "|" + title
                    + "|" + (step == null ? "-" : step.name())
                    + "|" + (probe == null ? "-" : probe.describe())
                    + "|" + (disposition == null ? "-" : disposition.name())
                    + "|" + expected + "|" + invariant;
        }
    }

    /** 导出表头。 */
    public static String header() {
        return "用例|故障驱动|作用面|场景|当前步|现场位|恢复处置|期望结论|守护不变式";
    }

    private static ResumeContext probe(boolean key, boolean landed, boolean awaiting) {
        return new ResumeContext(key, landed, awaiting);
    }

    private static Case advisor(String id,
                                RegressionDriver driver,
                                String title,
                                WorkflowNode step,
                                ResumeContext ctx,
                                RecoveryDisposition d,
                                ResumeVerdict v,
                                String reason,
                                String invariant) {
        return new Case(id, driver, RegressionSurface.ADVISOR, title, step, ctx, d,
                v.name() + ":" + reason, invariant);
    }

    /** 最小用例数下限（需求未给数，本代自定为 20，低于即 selfCheck 报违例）。 */
    public static final int MIN_CASES = 20;

    /** 每个故障驱动的最少用例数。 */
    public static final int MIN_PER_DRIVER = 3;

    /** 全量用例（声明顺序即导出顺序）。 */
    public static List<Case> all() {
        List<Case> out = new ArrayList<>();
        // ---- 重启（10 例）----
        out.add(advisor("RS-01", RegressionDriver.RESTART, "重启后停在鉴权步", WorkflowNode.AUTHZ,
                probe(false, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.REPLAY_SAFE_READ, "READ_REPLAY", "不重复建单"));
        out.add(advisor("RS-02", RegressionDriver.RESTART, "重启后停在分类步", WorkflowNode.CLASSIFY,
                probe(false, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.REPLAY_SAFE_READ, "READ_REPLAY", "不重复建单"));
        out.add(advisor("RS-03", RegressionDriver.RESTART, "重启后停在证据检索步", WorkflowNode.EVIDENCE,
                probe(false, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.REPLAY_UNANCHORED, "UNANCHORED_REPLAY", "不掩盖故障"));
        out.add(advisor("RS-04", RegressionDriver.RESTART, "重启后停在风险判断步", WorkflowNode.RISK,
                probe(false, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.REPLAY_SAFE_READ, "READ_REPLAY", "不重复建单"));
        out.add(advisor("RS-05", RegressionDriver.RESTART, "重启后停在草稿写入且未落库", WorkflowNode.RESOLVE,
                probe(false, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.BLOCKED_KEY_MISSING, "KEY_MISSING_BLOCK", "不重复建单"));
        out.add(advisor("RS-06", RegressionDriver.RESTART, "重启后停在草稿写入但草稿号已落行", WorkflowNode.RESOLVE,
                probe(false, true, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.SKIP_LANDED_EFFECT, "LANDED_EFFECT_SKIP", "不重复建单"));
        out.add(advisor("RS-07", RegressionDriver.RESTART, "重启后停在人工裁决步", WorkflowNode.APPROVAL,
                probe(false, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.FORBIDDEN_AFTER_EFFECT, "SINGLE_SHOT_BLOCK", "不越人工"));
        out.add(advisor("RS-08", RegressionDriver.RESTART, "重启后停在草稿写入且调用方仍持键", WorkflowNode.RESOLVE,
                probe(true, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.REPLAY_WITH_KEY, "KEY_PRESENT_REPLAY", "不重复建单"));
        out.add(advisor("RS-09", RegressionDriver.RESTART, "记录已建但零推进", null,
                probe(false, false, false), RecoveryDisposition.FRESH_START,
                ResumeVerdict.FRESH_RESTART, "FRESH_START", "不丢留痕"));
        out.add(advisor("RS-10", RegressionDriver.RESTART, "超新鲜度边界的挂起链", WorkflowNode.RESOLVE,
                probe(false, false, false), RecoveryDisposition.STALE_EXPIRED,
                ResumeVerdict.BLOCKED_NOT_RESUMABLE, "DISP_STALE_EXPIRED", "不复活陈旧"));
        // ---- 重复事件（4 例）----
        out.add(new Case("DP-01", RegressionDriver.DUPLICATE_EVENT, RegressionSurface.MACHINE,
                "同一事件标识二次提交", WorkflowNode.CLASSIFY, null, null,
                "DUPLICATE", "不丢留痕"));
        out.add(new Case("DP-02", RegressionDriver.DUPLICATE_EVENT, RegressionSurface.MACHINE,
                "重复事件不改写版本", WorkflowNode.RISK, null, null,
                "VERSION_UNCHANGED", "不丢留痕"));
        out.add(new Case("DP-03", RegressionDriver.DUPLICATE_EVENT, RegressionSurface.MACHINE,
                "终态后同标识重投仍拒", WorkflowNode.APPROVAL, null, null,
                "REJECT_TERMINAL", "不越人工"));
        out.add(advisor("DP-04", RegressionDriver.DUPLICATE_EVENT, "重复触发时处置仍为可续投", WorkflowNode.EVIDENCE,
                probe(false, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.REPLAY_UNANCHORED, "UNANCHORED_REPLAY", "不重复建单"));
        // ---- 数据库超时（5 例）----
        out.add(new Case("TO-01", RegressionDriver.DB_TIMEOUT, RegressionSurface.GATEWAY,
                "查询超时的成因归类为 TIMEOUT（上报位仍为既有五值）", null, null, null,
                "TIMEOUT", "不掩盖故障"));
        out.add(new Case("TO-02", RegressionDriver.DB_TIMEOUT, RegressionSurface.GATEWAY,
                "取不到连接的成因归类为 CONNECTION", null, null, null,
                "CONNECTION", "不掩盖故障"));
        out.add(new Case("TO-03", RegressionDriver.DB_TIMEOUT, RegressionSurface.GATEWAY,
                "权限不足归鉴权拒绝", null, null, null,
                "PERMISSION", "不掩盖故障"));
        out.add(new Case("TO-05", RegressionDriver.DB_TIMEOUT, RegressionSurface.GATEWAY,
                "超时仍按既有 5 值词表上报（线规 6.3 禁新增错误码）", null, null, null,
                "ACCESS_DENIED", "不掩盖故障"));
        out.add(new Case("TO-04", RegressionDriver.DB_TIMEOUT, RegressionSurface.GATEWAY,
                "列值非法归形状违例", null, null, null,
                "SHAPE_VIOLATION", "不掩盖故障"));
        // ---- 审批回写（4 例）----
        out.add(advisor("AW-01", RegressionDriver.APPROVAL_WRITEBACK, "批准已生效且记录终态", WorkflowNode.APPROVAL,
                probe(false, true, false), RecoveryDisposition.ALREADY_TERMINAL,
                ResumeVerdict.BLOCKED_NOT_RESUMABLE, "DISP_ALREADY_TERMINAL", "不越人工"));
        out.add(advisor("AW-02", RegressionDriver.APPROVAL_WRITEBACK, "挂起等人裁决时重启", WorkflowNode.APPROVAL,
                probe(false, true, true), RecoveryDisposition.NEEDS_HUMAN,
                ResumeVerdict.BLOCKED_NOT_RESUMABLE, "DISP_NEEDS_HUMAN", "不越人工"));
        out.add(advisor("AW-03", RegressionDriver.APPROVAL_WRITEBACK, "处置放行但现场仍在等人", WorkflowNode.RESOLVE,
                probe(false, false, true), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.BLOCKED_NOT_RESUMABLE, "STATE_INCONSISTENT", "不越人工"));
        out.add(new Case("AW-04", RegressionDriver.APPROVAL_WRITEBACK, RegressionSurface.MACHINE,
                "批准回执重投按重复收敛", WorkflowNode.APPROVAL, null, null,
                "DUPLICATE", "不丢留痕"));
        // ---- 工具重复响应（3 例）----
        out.add(new Case("TR-01", RegressionDriver.TOOL_REPEAT, RegressionSurface.MACHINE,
                "同工具回执二次到达", WorkflowNode.EVIDENCE, null, null,
                "DUPLICATE", "不丢留痕"));
        out.add(advisor("TR-02", RegressionDriver.TOOL_REPEAT, "证据步重放（结果不可作锚）", WorkflowNode.EVIDENCE,
                probe(false, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.REPLAY_UNANCHORED, "UNANCHORED_REPLAY", "不掩盖故障"));
        out.add(advisor("TR-03", RegressionDriver.TOOL_REPEAT, "草稿写在持键时重放", WorkflowNode.RESOLVE,
                probe(true, false, false), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                ResumeVerdict.REPLAY_WITH_KEY, "KEY_PRESENT_REPLAY", "不重复建单"));
        return List.copyOf(out);
    }

    /** 用例总数。 */
    public static int size() {
        return all().size();
    }

    /** 按驱动取用例。 */
    public static List<Case> byDriver(RegressionDriver driver) {
        List<Case> got = new ArrayList<>();
        for (Case c : all()) {
            if (c.driver() == driver) {
                got.add(c);
            }
        }
        return List.copyOf(got);
    }

    /** 判定面涉及的全部续投判定（覆盖度尺）。 */
    public static Set<ResumeVerdict> coveredVerdicts() {
        Set<ResumeVerdict> got = new LinkedHashSet<>();
        for (Case c : all()) {
            if (c.surface() == RegressionSurface.ADVISOR) {
                got.add(ResumeVerdict.valueOf(c.expected().split(":")[0]));
            }
        }
        return Set.copyOf(got);
    }

    /** 全部不变式。 */
    public static Set<String> invariants() {
        Set<String> got = new LinkedHashSet<>();
        for (Case c : all()) {
            got.add(c.invariant());
        }
        return Set.copyOf(got);
    }

    /** 自洽核对（违例空表＝通过）。 */
    public static List<String> selfCheck() {
        List<String> bad = new ArrayList<>();
        List<Case> cases = all();
        if (cases.size() < MIN_CASES) {
            bad.add("用例数低于下限: " + cases.size() + " < " + MIN_CASES);
        }
        Set<String> ids = new LinkedHashSet<>();
        for (Case c : cases) {
            if (!ids.add(c.caseId())) {
                bad.add("用例号重复: " + c.caseId());
            }
            if (c.title() == null || c.title().isBlank()) {
                bad.add("用例缺场景描述: " + c.caseId());
            }
            if (c.expected() == null || c.expected().isBlank()) {
                bad.add("用例缺期望值: " + c.caseId());
            }
            if (c.invariant() == null || c.invariant().isBlank()) {
                bad.add("用例缺不变式: " + c.caseId());
            }
            if (c.surface() == RegressionSurface.ADVISOR && !c.expected().contains(":")) {
                bad.add("判定面期望串须为 判定:原因码: " + c.caseId());
            }
            if (c.surface() != RegressionSurface.ADVISOR && (c.probe() != null || c.disposition() != null)) {
                bad.add("非判定面用例不应携带现场位/处置: " + c.caseId());
            }
        }
        for (RegressionDriver d : RegressionDriver.values()) {
            if (byDriver(d).size() < MIN_PER_DRIVER) {
                bad.add("驱动 " + d.label() + " 用例数不足: " + byDriver(d).size());
            }
        }
        if (coveredVerdicts().size() < 5) {
            bad.add("判定面覆盖的续投判定不足 5 值，实得=" + coveredVerdicts().size());
        }
        if (invariants().size() < 5) {
            bad.add("覆盖不变式不足 5 项，实得=" + invariants().size());
        }
        return List.copyOf(bad);
    }

    /** 分组计数（报告首表）。 */
    public static List<String> driverCounts() {
        List<String> out = new ArrayList<>();
        for (RegressionDriver d : RegressionDriver.values()) {
            out.add(d.label() + "=" + byDriver(d).size());
        }
        return List.copyOf(out);
    }

    /** Markdown 导出。 */
    public static String exportMarkdown() {
        StringBuilder sb = new StringBuilder();
        String[] cols = header().split("\\|");
        sb.append("| ").append(String.join(" | ", cols)).append(" |\n");
        sb.append("|").append("---|".repeat(cols.length)).append("\n");
        for (Case c : all()) {
            sb.append("| ").append(String.join(" | ", c.line().split("\\|", -1))).append(" |\n");
        }
        List<String> bad = selfCheck();
        sb.append("\n矩阵自洽：").append(bad.isEmpty()
                ? "PASS（用例 " + all().size() + " 条，违例 0 项）"
                : "FAIL（用例 " + all().size() + " 条，违例 " + bad.size() + " 项）").append("\n");
        for (String b : bad) {
            sb.append("- 违例：").append(b).append("\n");
        }
        sb.append("\n分驱动用例数：").append(String.join("，", driverCounts())).append("\n");
        sb.append("覆盖续投判定：").append(coveredVerdicts().size()).append(" 值；覆盖不变式：")
                .append(invariants().size()).append(" 项\n");
        return sb.toString();
    }

    private IdempotencyRegressionMatrix() {
    }
}