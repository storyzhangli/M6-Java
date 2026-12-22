package com.zl.d69.recovery;

import com.zl.d69.common.ResultCode;
import com.zl.d69.recovery.FailureSite;
import com.zl.d69.recovery.RecoveryAction;
import com.zl.d69.recovery.RetryOwnership;
import com.zl.d69.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 恢复策略表：（故障族 × 故障性质）→「有预算时怎么办 ／ 没预算时怎么办」。
 *
 * <p>三条硬设计：</p>
 * <ol>
 *   <li><b>24 行穷举，无兜底分支</b>。6 族 × 4 性质全部显式声明；查不到行直接抛
 *       {@link IllegalStateException} 而不是落默认值。默认值会让「新增一族」悄悄获得
 *       一个没人审过的处置，本代表上啰嗦，实质是把审查压力前移。</li>
 *   <li><b>每行两列动作</b>：{@code replayAction}（还允许重放时）与 {@code terminalAction}
 *       （不再允许重放时）。把「重试」与「重试耗尽后的收口」写在一行，才能一眼看出
 *       某族是不是只有终止没有恢复——那正是「可恢复状态」定义的落点。</li>
 *   <li><b>终态三列全部引用前代封闭枚举</b>（{@link WorkflowStatus}、{@link ResultCode}），
 *       本层不新增状态位也不新增错误码（线规 §6.3）。收口态与前代对齐，
 *       调用方无需知道恢复层存在。</li>
 * </ol>
 *
 * <p>判定序（写死在 {@code RecoveryLedger#decide}，本类提供 {@link #DECISION_STEPS} 供对账）：
 * 查表 → 上游已终 → 重试权归属 → 性质可试性 → 写位无键禁试 → 预算耗尽 → 放行重放。
 * 顺序不可换：先判终态与归属，才能让「已终止」优先于「还有预算」；把预算判定放前面，
 * 一个已收敛的实例会因剩余预算为正而再次获得重放。</p>
 *
 * <p>记忆简语：二十四行无兜底，两列动作分试与止；终态全引前代码，判定序不可颠倒。</p>
 */
public final class RecoveryPolicy {

    /** 判定序步数（与 {@link #DECISION_STEPS} 长度、{@code LedgerSourceScan} 实码顺序三方同源）。 */
    public static final int DECISION_STEPS = 7;

    /** 策略行数（6 族 × 4 性质，穷举无缺）。 */
    public static final int ROW_COUNT = 24;

    private static final List<Row> ROWS = build();
    private static final List<Row> FROZEN = Collections.unmodifiableList(ROWS);
    private static final Map<String, Row> INDEX = index(ROWS);

    /**
     * 一行策略。
     *
     * @param family         故障族
     * @param nature         故障性质
     * @param replayAction   仍有预算时的动作；{@code null} 表示该组合<b>永不重放</b>
     * @param terminalAction 不再重放时的收口动作（必为终止类）
     * @param ownership      重试权归属
     * @param terminalStatus 收口落到的前代工作流状态
     * @param resultCode     对外结果码（既有 {@link ResultCode} 值，未新增）
     * @param note           设计理由（导出可见，禁携带正文）
     */
    public record Row(FailureFamily family,
                      FailureNature nature,
                      RecoveryAction replayAction,
                      RecoveryAction terminalAction,
                      RetryOwnership ownership,
                      WorkflowStatus terminalStatus,
                      ResultCode resultCode,
                      String note) {

        public Row {
            Objects.requireNonNull(family, "family");
            Objects.requireNonNull(nature, "nature");
            Objects.requireNonNull(terminalAction, "terminalAction");
            Objects.requireNonNull(ownership, "ownership");
            Objects.requireNonNull(terminalStatus, "terminalStatus");
            Objects.requireNonNull(resultCode, "resultCode");
            if (replayAction != null && !replayAction.isReplay()) {
                throw new IllegalStateException("replayAction 必须是重放类动作: " + replayAction);
            }
            if (terminalAction.isReplay()) {
                throw new IllegalStateException("terminalAction 禁为重放类动作: " + terminalAction);
            }
            if (replayAction != null && !nature.replayCandidate()) {
                throw new IllegalStateException("性质 " + nature + " 禁声明重放动作");
            }
            if (ownership.mayReplayHere() && replayAction == null) {
                throw new IllegalStateException("归属可重放却无重放动作，等于假预算: " + family + "/" + nature);
            }
            if (!ownership.mayReplayHere() && replayAction != null) {
                throw new IllegalStateException("归属禁重放却声明重放动作: " + family + "/" + nature);
            }
            if (terminalAction == RecoveryAction.SUSPEND_HUMAN) {
                if (terminalStatus != WorkflowStatus.AWAITING_APPROVAL) {
                    throw new IllegalStateException("挂起人工必须落 AWAITING_APPROVAL: " + terminalStatus);
                }
            } else if (!terminalStatus.isTerminal()) {
                throw new IllegalStateException("终止类收口须落前代终态: " + family + "/" + nature
                        + "=" + terminalStatus);
            }
            if (note == null || note.isBlank()) {
                throw new IllegalStateException("每行必须写明设计理由: " + family + "/" + nature);
            }
        }

        /** 该组合是否存在重放动作（「可恢复状态」的直接判据）。 */
        public boolean hasReplay() {
            return replayAction != null;
        }

        /** 键位（族＋性质），与 {@link RecoveryPolicy#rowOf} 同源。 */
        public String key() {
            return family.name() + "/" + nature.name();
        }
    }

    private static List<Row> build() {
        List<Row> rows = new ArrayList<>(ROW_COUNT);

        // ── 检索为空：本代唯一「先试再收」的族，且收口是降级而非失败 ──
        rows.add(new Row(FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT,
                RecoveryAction.REPLAY_ALTERNATIVE, RecoveryAction.DEGRADE_ANSWER,
                RetryOwnership.RECOVERY_LAYER, WorkflowStatus.ANSWERED, ResultCode.SUCCESS,
                "空不等于失败：改写检索词再试一次；仍空按 ChainVerdict.NO_EVIDENCE 出受限定回答"));
        rows.add(new Row(FailureFamily.RETRIEVAL_EMPTY, FailureNature.PERMANENT,
                null, RecoveryAction.DEGRADE_ANSWER,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ANSWERED, ResultCode.SUCCESS,
                "检索面自证无果（如索引空库），再打库只是空转"));
        rows.add(new Row(FailureFamily.RETRIEVAL_EMPTY, FailureNature.POLICY,
                null, RecoveryAction.CLARIFY_USER,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ANSWERED, ResultCode.SUCCESS,
                "越权造成的空不得暴露对象存在性，转澄清而非宣告不存在"));
        rows.add(new Row(FailureFamily.RETRIEVAL_EMPTY, FailureNature.USER_INPUT,
                null, RecoveryAction.CLARIFY_USER,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ANSWERED, ResultCode.SUCCESS,
                "缺关键词造成的空应向用户补事实，系统猜词属自造入参"));

        // ── 工具失败：唯一由本层持有重放权的族 ──
        rows.add(new Row(FailureFamily.TOOL_FAILURE, FailureNature.TRANSIENT,
                RecoveryAction.REPLAY_SAME, RecoveryAction.TERMINATE,
                RetryOwnership.RECOVERY_LAYER, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.DATA_SOURCE_UNAVAILABLE,
                "幂等读位允许原位重放一次；写位与无键情形由账本降级为禁重放"));
        rows.add(new Row(FailureFamily.TOOL_FAILURE, FailureNature.PERMANENT,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.DATA_SOURCE_UNAVAILABLE,
                "永久故障重放必同果，只消耗连接与线程"));
        rows.add(new Row(FailureFamily.TOOL_FAILURE, FailureNature.POLICY,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.AI_CONFIG_ERROR,
                "禁用位／未接线属配置面，与路由层 BLOCKED_UNBOUND 同源，禁降级问答面凑答案"));
        rows.add(new Row(FailureFamily.TOOL_FAILURE, FailureNature.USER_INPUT,
                null, RecoveryAction.CLARIFY_USER,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_INPUT, ResultCode.PARAM_INVALID,
                "工具入参形状不足，补参才有意义"));

        // ── 模型超时：重试权在韧性层，本层只判收口 ──
        rows.add(new Row(FailureFamily.MODEL_TIMEOUT, FailureNature.TRANSIENT,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.RESILIENCE_LAYER, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.AI_UNAVAILABLE,
                "ModelResilienceSupport 内已按 maxAttempts 重试，本层再数即变成 2×2"));
        rows.add(new Row(FailureFamily.MODEL_TIMEOUT, FailureNature.PERMANENT,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.RESILIENCE_LAYER, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.AI_UNAVAILABLE,
                "总时限 totalDeadline 由韧性层守，本层不叠加第二套时限"));
        rows.add(new Row(FailureFamily.MODEL_TIMEOUT, FailureNature.POLICY,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.AI_CONFIG_ERROR,
                "模型侧策略或配置拒，不改配置的重试必同果"));
        rows.add(new Row(FailureFamily.MODEL_TIMEOUT, FailureNature.USER_INPUT,
                null, RecoveryAction.CLARIFY_USER,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_INPUT, ResultCode.PARAM_INVALID,
                "超时叠加事实不足时先补事实，避免长 Prompt 反复打模型"));

        // ── 业务冲突：一律不自动重试（与 D65 终态不可逆、D67 W-4 同向）──
        rows.add(new Row(FailureFamily.BUSINESS_CONFLICT, FailureNature.TRANSIENT,
                null, RecoveryAction.SUSPEND_HUMAN,
                RetryOwnership.NO_REPLAY, WorkflowStatus.AWAITING_APPROVAL,
                ResultCode.TICKET_DRAFT_CONFLICT,
                "冲突不自愈于重放，转人工裁决"));
        rows.add(new Row(FailureFamily.BUSINESS_CONFLICT, FailureNature.PERMANENT,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.TICKET_DRAFT_CONFLICT,
                "草稿终态不可逆（D65 H28/H34），重放等于伪造历史"));
        rows.add(new Row(FailureFamily.BUSINESS_CONFLICT, FailureNature.POLICY,
                null, RecoveryAction.SUSPEND_HUMAN,
                RetryOwnership.NO_REPLAY, WorkflowStatus.AWAITING_APPROVAL,
                ResultCode.TICKET_DRAFT_CONFLICT,
                "重复裁决按冲突处理而非重新裁决，与前代审批位口径一致"));
        rows.add(new Row(FailureFamily.BUSINESS_CONFLICT, FailureNature.USER_INPUT,
                null, RecoveryAction.CLARIFY_USER,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ANSWERED, ResultCode.SUCCESS,
                "多分支同现属把握不足，澄清优于猜测（D67 W-4 维持）"));

        // ── 身份或可见域拒绝：fail-closed，不接受任何形式重放 ──
        rows.add(new Row(FailureFamily.PRINCIPAL_DENIED, FailureNature.TRANSIENT,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ACCESS_DENIED,
                ResultCode.APPROVAL_UNAUTHORIZED,
                "身份问题不因重放自愈，且拒绝必须先于任何取数"));
        rows.add(new Row(FailureFamily.PRINCIPAL_DENIED, FailureNature.PERMANENT,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ACCESS_DENIED,
                ResultCode.APPROVAL_UNAUTHORIZED,
                "同上：拒绝位属安全面，重复只增加审计噪声"));
        rows.add(new Row(FailureFamily.PRINCIPAL_DENIED, FailureNature.POLICY,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ACCESS_DENIED,
                ResultCode.APPROVAL_UNAUTHORIZED,
                "可见域错主属同源性校验失败，重放不改域必同果"));
        rows.add(new Row(FailureFamily.PRINCIPAL_DENIED, FailureNature.USER_INPUT,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ACCESS_DENIED,
                ResultCode.APPROVAL_UNAUTHORIZED,
                "缺可信身份不向用户索取凭证——身份只能由服务端产出"));

        // ── 事实或入参不足：可恢复（由用户补），但不可自动重放 ──
        rows.add(new Row(FailureFamily.INPUT_INSUFFICIENT, FailureNature.TRANSIENT,
                null, RecoveryAction.CLARIFY_USER,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ANSWERED, ResultCode.SUCCESS,
                "事实不足只能由用户补，系统自造入参属越权"));
        rows.add(new Row(FailureFamily.INPUT_INSUFFICIENT, FailureNature.PERMANENT,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_INPUT, ResultCode.PARAM_INVALID,
                "入参违规属形状错误，不改形状的重试必同果"));
        rows.add(new Row(FailureFamily.INPUT_INSUFFICIENT, FailureNature.POLICY,
                null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_INPUT, ResultCode.PARAM_INVALID,
                "安全面拒绝属预期结论，进审计计数而非故障告警"));
        rows.add(new Row(FailureFamily.INPUT_INSUFFICIENT, FailureNature.USER_INPUT,
                null, RecoveryAction.CLARIFY_USER,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ANSWERED, ResultCode.SUCCESS,
                "澄清取回缺失事实，与 ChainVerdict.NEEDS_CLARIFICATION 同构"));
        return rows;
    }

    private static Map<String, Row> index(List<Row> rows) {
        Map<String, Row> m = new LinkedHashMap<>();
        for (Row r : rows) {
            if (m.put(r.key(), r) != null) {
                throw new IllegalStateException("策略键重复: " + r.key());
            }
        }
        return Collections.unmodifiableMap(m);
    }

    /** 全部行（声明序，即导出序）。 */
    public static List<Row> rows() {
        return FROZEN;
    }
    /** 覆盖度＝表行数 ÷（族×性质）全组合，恒应为 1.0（漏行即红）。 */
    public static double coverageRatio() {
        return (double) ROWS.size() / (FailureFamily.values().length * FailureNature.values().length);
    }

    /** 取行；缺行即抛（无兜底分支的代价与收益都在这里）。 */
    public static Row rowOf(FailureFamily family, FailureNature nature) {
        Row row = INDEX.get(family.name() + "/" + nature.name());
        if (row == null) {
            throw new IllegalStateException("策略表缺行: " + family + "/" + nature);
        }
        return row;
    }

    /**
     * 本层是否真的可以对该行做重放（含写位结构约束）。
     *
     * <p>写副作用位（{@link FailureSite#DRAFT_WRITE}／{@link FailureSite#HUMAN_APPROVAL}）
     * 即便策略给了 {@code REPLAY_SAME} 也一律禁——重放即重复建单／重复审计，
     * 这是本层唯一一处「行之外」的收窄，且只会更严不会更松。</p>
     */
    public static boolean replayAllowed(Row row, FailureSite site) {
        return row.hasReplay() && row.ownership().mayReplayHere()
                && row.nature().replayCandidate() && !site.hasWriteEffect();
    }

    /** 判定序文本（文档、测试与实码三方对账位；长度须等于 {@link #DECISION_STEPS}）。 */
    public static final List<String> DECISION_STEP_TEXTS = List.of(
            "步 1：按（族,性质）查策略表——缺行即抛，禁默认处置",
            "步 2：该位是否已收口（上游已终态或本账本已终止）→ 终止，原因 UPSTREAM_TERMINAL",
            "步 3：重试权归属是否在本层（韧性层独占／禁重放）→ 收口动作，原因 REPLAY_FORBIDDEN",
            "步 4：性质是否属重放候选（策略拒／缺料）→ 收口动作，原因 REPLAY_FORBIDDEN",
            "步 5：故障位是否带写副作用（无幂等键不得重放）→ 收口动作，原因 REPLAY_FORBIDDEN",
            "步 6：已用尝试数是否达前代契约上限 → 收口动作，原因 BUDGET_EXHAUSTED",
            "步 7：以上全过 → 放行重放动作（REPLAY_SAME／REPLAY_ALTERNATIVE），计数 +1");

    /** 表导出（Markdown 行，供文档与证据件同源注入）。 */
    public static List<String> tableExport() {
        List<String> out = new ArrayList<>(ROWS.size() + 2);
        out.add("| 故障族 | 性质 | 有预算时 | 无预算时 | 重试权 | 收口状态 | 结果码 | 理由 |");
        out.add("| --- | --- | --- | --- | --- | --- | --- | --- |");
        for (Row r : ROWS) {
            out.add("| " + r.family().label() + " " + r.family().name()
                    + " | " + r.nature().label() + " " + r.nature().name()
                    + " | " + (r.replayAction() == null ? "—（永不重放）" : r.replayAction().name())
                    + " | " + r.terminalAction().name()
                    + " | " + r.ownership().name()
                    + " | " + r.terminalStatus().name()
                    + " | " + r.resultCode().name()
                    + " | " + r.note() + " |");
        }
        return out;
    }

    /**
     * 故障分支图（Mermaid，仅 {@code graph TD}）。
     *
     * <p>三层节点：故障组合（24）→ 收口动作（6）→ 前代状态（5）。重放边单独画成
     * 回到「该位第 n+1 次」的自指节点，并在标签里写明「消耗预算」，让「环上必带递减量」
     * 这件事在图上可读而不是靠口头保证。</p>
     */
    public static String diagram() {
        // 节点按首次出现登记（同名节点只声明一次），边随后统一输出，避免同一框重复声明
        LinkedHashMap<String, String> decls = new LinkedHashMap<>();
        List<String> edgeLines = new ArrayList<>();
        for (Row r : ROWS) {
            String fid = "F_" + r.family().name() + "_" + r.nature().name();
            decls.putIfAbsent(fid, r.family().label() + "·" + r.nature().label());
            String aid = "A_" + r.terminalAction().name();
            decls.putIfAbsent(aid, r.terminalAction().label());
            edgeLines.add("  " + fid + " -->|" + r.ownership().label() + "| " + aid);
            String sid = "S_" + r.terminalStatus().name();
            decls.putIfAbsent(sid, r.terminalStatus().name());
            edgeLines.add("  " + aid + " --> " + sid);
            if (r.replayAction() != null) {
                String rid = "A_" + r.replayAction().name();
                decls.putIfAbsent(rid, r.replayAction().label() + "（预算-1）");
                edgeLines.add("  " + fid + " -->|有预算| " + rid);
                edgeLines.add("  " + rid + " -->|重放后再失败| " + fid);
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("graph TD\n");
        for (Map.Entry<String, String> e : decls.entrySet()) {
            sb.append("  ").append(e.getKey()).append("[\"").append(e.getValue()).append("\"]\n");
        }
        for (String edge : edgeLines) {
            sb.append(edge).append('\n');
        }
        return sb.toString();
    }

    /** 族×性质节点 ID（分支层挂载点，供 {@link FailureBranchGraph} 画挂载边，避免两处拼串漂移）。 */
    public static String familyNodeId(Row r) {
        return "F_" + r.family().name() + "_" + r.nature().name();
    }

    /** 图统计：{@code [去重节点数, 边数, 节点声明数, 重复声明数]}，由 {@link #diagram()} 现算。 */
    public static int[] diagramCounts() {
        String[] lines = diagram().split("\n");
        int nodes = 0;
        int edges = 0;
        int dupDecls = 0;
        Set<String> seen = new LinkedHashSet<>();
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("graph")) {
                continue;
            }
            if (t.contains("-->")) {
                edges++;
            }
            int bracket = t.indexOf('[');
            if (bracket > 0) {
                nodes++;
                if (!seen.add(t.substring(0, bracket))) {
                    dupDecls++;
                }
            }
        }
        return new int[] {seen.size(), edges, nodes, dupDecls};
    }

    /**
     * 自检（返回单行结论，探针与测试同源）。
     *
     * <p>核五件事：行数＝24 且键唯一；族×性质全覆盖无缺无重；重放列与前代
     * {@code RepeatPolicy} 语义不矛盾（有重放动作的行必属读位可试性质）；
     * 模型超时族绝不落 {@link RetryOwnership#RECOVERY_LAYER}；收口态全部落在前代
     * {@code WorkflowStatus} 的终态或 {@code AWAITING_APPROVAL}。</p>
     */
    public static String selfCheck() {
        if (ROWS.size() != ROW_COUNT) {
            return "FAIL rows=" + ROWS.size();
        }
        Set<String> keys = INDEX.keySet();
        if (keys.size() != ROW_COUNT) {
            return "FAIL keys=" + keys.size();
        }
        int coverage = 0;
        for (FailureFamily f : FailureFamily.values()) {
            for (FailureNature n : FailureNature.values()) {
                Row r = rowOf(f, n);
                coverage++;
                if (r.replayAction() != null && !n.replayCandidate()) {
                    return "FAIL replay-on-noncandidate " + r.key();
                }
                if (r.terminalStatus() != WorkflowStatus.AWAITING_APPROVAL
                        && !r.terminalStatus().isTerminal()) {
                    return "FAIL non-terminal-status " + r.key();
                }
            }
        }
        for (Row r : ROWS) {
            if (r.family() == FailureFamily.MODEL_TIMEOUT
                    && r.ownership() == RetryOwnership.RECOVERY_LAYER) {
                return "FAIL model-timeout-owned-by-recovery-layer " + r.key();
            }
            if (r.family() == FailureFamily.BUSINESS_CONFLICT && r.hasReplay()) {
                return "FAIL conflict-has-replay " + r.key();
            }
        }
        if (DECISION_STEP_TEXTS.size() != DECISION_STEPS) {
            return "FAIL decision-steps " + DECISION_STEP_TEXTS.size() + "/" + DECISION_STEPS;
        }
        long replayRows = ROWS.stream().filter(Row::hasReplay).count();
        long ownRows = ROWS.stream().filter(r -> r.ownership() == RetryOwnership.RECOVERY_LAYER).count();
        if (replayRows != ownRows) {
            return "FAIL replay-vs-ownership mismatch " + replayRows + "/" + ownRows;
        }
        return "PASS rows=" + ROWS.size() + " coverage=" + coverage
                + " replayRows=" + replayRows + " steps=" + DECISION_STEP_TEXTS.size()
                + " families=" + FailureFamily.values().length
                + " natures=" + FailureNature.values().length;
    }

    private RecoveryPolicy() {
    }
}
