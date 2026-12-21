package com.zl.d68.recovery;

import com.zl.d68.common.ResultCode;
import com.zl.d68.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 恢复策略表自洽单测（当日交付物「恢复策略」的钉死件）。
 *
 * <p>本类只回答一件事：这张表本身是不是完备、闭合、可解释、且终态全部落在前代在册集合里。
 * 行为面（谁在什么时候走到哪一行）在 {@code RecoveryLoopGuardTest} 与
 * {@code RecoveryFaultInjectionTest}，禁把本类的形状结论当成运行结论。</p>
 */
@DisplayName("恢复策略表自洽（P）")
class RecoveryPolicyTableTest {

    private static final List<RecoveryPolicy.Row> ROWS = RecoveryPolicy.rows();

    @Test
    @DisplayName("P-01 表行数＝族×性质全组合，且键唯一")
    void rowsAreUniqueAndCoverFullProduct() {
        assertEquals(FailureFamily.values().length * FailureNature.values().length, ROWS.size());
        assertEquals(24, ROWS.size(), "6 族 × 4 性质应为 24 行");
        assertEquals(RecoveryPolicy.ROW_COUNT, ROWS.size());
        Set<String> keys = new HashSet<>();
        for (RecoveryPolicy.Row r : ROWS) {
            assertTrue(keys.add(r.key()), "重复行键: " + r.key());
        }
    }

    @Test
    @DisplayName("P-02 覆盖度 100%：任意（族,性质）都有唯一一行")
    void coverageIsExhaustive() {
        int hits = 0;
        for (FailureFamily f : FailureFamily.values()) {
            for (FailureNature n : FailureNature.values()) {
                assertNotNull(RecoveryPolicy.rowOf(f, n), "缺行: " + f + "×" + n);
                hits++;
            }
        }
        assertEquals(24, hits);
        assertEquals(1.0, RecoveryPolicy.coverageRatio(), 1e-9);
    }

    @Test
    @DisplayName("P-03 重放行数与归属计数同源（防表与归属各自漂）")
    void replayRowsMatchOwnershipCounts() {
        List<String> replayKeys = new ArrayList<>();
        int recovery = 0;
        int resilience = 0;
        int noReplay = 0;
        for (RecoveryPolicy.Row r : ROWS) {
            if (r.hasReplay()) {
                replayKeys.add(r.key());
            }
            if (r.ownership() == RetryOwnership.RECOVERY_LAYER) {
                recovery++;
            }
            if (r.ownership() == RetryOwnership.RESILIENCE_LAYER) {
                resilience++;
            }
            if (r.ownership() == RetryOwnership.NO_REPLAY) {
                noReplay++;
            }
        }
        assertEquals(List.of("RETRIEVAL_EMPTY/TRANSIENT", "TOOL_FAILURE/TRANSIENT"), replayKeys,
                "本层登记的重放行只有「瞬时检索空」与「瞬时后端失败」两类");
        assertEquals(2, recovery, "本层有权重放的行应恰为上述两行");
        assertEquals(2, resilience, "模型超时族的瞬时与永久两行归韧性层");
        assertEquals(20, noReplay);
        assertEquals(24, recovery + resilience + noReplay, "三档归属合计须等于表行数（无第四档）");
    }

    @Test
    @DisplayName("P-04 模型超时族绝不落在恢复层（重试权唯一）")
    void modelTimeoutNeverOwnedByRecoveryLayer() {
        for (FailureNature n : FailureNature.values()) {
            RecoveryPolicy.Row r = RecoveryPolicy.rowOf(FailureFamily.MODEL_TIMEOUT, n);
            assertNotEquals(RetryOwnership.RECOVERY_LAYER, r.ownership(),
                    "恢复层不得声明对模型超时的重试权: " + n);
            assertFalse(r.hasReplay(), "模型超时不得被本层重放: " + n);
        }
    }

    @Test
    @DisplayName("P-05 业务冲突族零重放（重放等于伪造历史）")
    void businessConflictNeverReplays() {
        for (FailureNature n : FailureNature.values()) {
            RecoveryPolicy.Row r = RecoveryPolicy.rowOf(FailureFamily.BUSINESS_CONFLICT, n);
            assertNull(r.replayAction(), "业务冲突行不得带重放动作: " + n);
            assertEquals(RetryOwnership.NO_REPLAY, r.ownership());
        }
    }

    @Test
    @DisplayName("P-06 越权与身份族一律终止且收口在册")
    void deniedFamilyAlwaysTerminates() {
        for (FailureNature n : FailureNature.values()) {
            RecoveryPolicy.Row r = RecoveryPolicy.rowOf(FailureFamily.PRINCIPAL_DENIED, n);
            assertEquals(RecoveryAction.TERMINATE, r.terminalAction());
            assertEquals(WorkflowStatus.ACCESS_DENIED, r.terminalStatus());
            assertEquals(ResultCode.APPROVAL_UNAUTHORIZED, r.resultCode());
            assertFalse(r.ownership().mayReplayHere());
        }
    }

    @Test
    @DisplayName("P-07 每行收口状态必为前代终态或挂起态（无新增状态位）")
    void everyTerminalShapeIsRegistered() {
        for (RecoveryPolicy.Row r : ROWS) {
            WorkflowStatus st = r.terminalStatus();
            assertTrue(st.isTerminal() || st == WorkflowStatus.AWAITING_APPROVAL,
                    "收口态不在册: " + r.key() + " -> " + st);
        }
    }

    @Test
    @DisplayName("P-08 转人工行必落 AWAITING_APPROVAL，其余必落终态")
    void suspendHumanMapsToAwaitingApprovalOnly() {
        for (RecoveryPolicy.Row r : ROWS) {
            if (r.terminalAction() == RecoveryAction.SUSPEND_HUMAN) {
                assertEquals(WorkflowStatus.AWAITING_APPROVAL, r.terminalStatus(), r.key());
            } else {
                assertTrue(r.terminalStatus().isTerminal(),
                        "非挂起行必须收在终态: " + r.key());
            }
        }
    }

    @Test
    @DisplayName("P-09 结果码全部属前代 ResultCode，零新增码值")
    void resultCodesArePredecessorOnly() {
        Set<ResultCode> registered = new HashSet<>(List.of(ResultCode.values()));
        Set<ResultCode> used = new HashSet<>();
        for (RecoveryPolicy.Row r : ROWS) {
            assertTrue(registered.contains(r.resultCode()), "未登记结果码: " + r.key());
            used.add(r.resultCode());
        }
        // 兜底码集合精确对账：本层只消费既有码，且集合不得随表漂移
        assertEquals(new HashSet<>(List.of(ResultCode.SUCCESS, ResultCode.PARAM_INVALID,
                ResultCode.AI_CONFIG_ERROR, ResultCode.AI_UNAVAILABLE,
                ResultCode.DATA_SOURCE_UNAVAILABLE, ResultCode.APPROVAL_UNAUTHORIZED,
                ResultCode.TICKET_DRAFT_CONFLICT)), used, "表内兜底码集合漂移");
        assertEquals(7, used.size());
        // 前代已给具体码（如草稿过期 4091）时由信号携带提示码覆盖兜底码，见 RecoveryFaultInjectionTest
        assertFalse(used.contains(ResultCode.TICKET_DRAFT_NOT_FOUND));
        assertFalse(used.contains(ResultCode.APPROVAL_AUDIT_UNAVAILABLE));
    }

    @Test
    @DisplayName("P-10 判定序步数与文本条数一致，且首步为查表")
    void decisionOrderIsSelfConsistent() {
        assertEquals(7, RecoveryPolicy.DECISION_STEPS);
        assertEquals(RecoveryPolicy.DECISION_STEPS, RecoveryPolicy.DECISION_STEP_TEXTS.size());
        assertTrue(RecoveryPolicy.DECISION_STEP_TEXTS.get(0).contains("策略表"), RecoveryPolicy.DECISION_STEP_TEXTS.get(0));
        assertTrue(RecoveryPolicy.DECISION_STEP_TEXTS.get(RecoveryPolicy.DECISION_STEPS - 1)
                .contains("REPLAY_SAME"));
        assertTrue(RecoveryPolicy.DECISION_STEP_TEXTS.get(1).contains("收口"));
        for (String s : RecoveryPolicy.DECISION_STEP_TEXTS) {
            assertTrue(s.contains("步"), "判定序文本未标步号: " + s);
        }
    }

    @Test
    @DisplayName("P-11 导出表行数＝表行＋表头与口径行，且逐行含 8 列")
    void exportShapeMatchesTable() {
        List<String> lines = RecoveryPolicy.tableExport();
        assertEquals(ROWS.size() + 2, lines.size());
        assertTrue(lines.get(0).startsWith("| 故障族"), lines.get(0));
        assertTrue(lines.get(1).startsWith("| ---"), lines.get(1));
        for (int i = 2; i < lines.size(); i++) {
            // 8 列 → 9 个未转义竖线（行首行尾各一）
            int bars = lines.get(i).replaceAll("\\\\\\|", "").length() - lines.get(i).replaceAll("\\|", "").length();
            assertEquals(9, bars, "列数漂移: " + lines.get(i));
        }
    }

    @Test
    @DisplayName("P-12 自算一致性判定输出 PASS 且带真数")
    void selfCheckPasses() {
        String sc = RecoveryPolicy.selfCheck();
        assertTrue(sc.startsWith("PASS"), "表自洽失败: " + sc);
        assertTrue(sc.contains("rows=24"));
        assertTrue(sc.contains("replayRows=2"));
        assertTrue(sc.contains("steps=7"));
    }

    @Test
    @DisplayName("P-13 表构造期禁非法形状（六类假预算／假收口／缺说明）")
    void rowConstructorRejectsIllegalShapes() {
        // C1 重放位放了非重放类动作
        assertThrows(IllegalStateException.class, () -> new RecoveryPolicy.Row(
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, RecoveryAction.CLARIFY_USER,
                RecoveryAction.TERMINATE, RetryOwnership.RECOVERY_LAYER, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.SYSTEM_ERROR, "c1"));
        // C2 收口位放了重放类动作（等于永远收不了口）
        assertThrows(IllegalStateException.class, () -> new RecoveryPolicy.Row(
                FailureFamily.TOOL_FAILURE, FailureNature.PERMANENT, null, RecoveryAction.REPLAY_SAME,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_BACKEND, ResultCode.SYSTEM_ERROR, "c2"));
        // C3 永久性质却声明重放
        assertThrows(IllegalStateException.class, () -> new RecoveryPolicy.Row(
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.PERMANENT, RecoveryAction.REPLAY_SAME,
                RecoveryAction.TERMINATE, RetryOwnership.RECOVERY_LAYER, WorkflowStatus.ABORTED_BACKEND,
                ResultCode.SYSTEM_ERROR, "c3"));
        // C4 归属声明可重放却无重放动作（假预算）
        assertThrows(IllegalStateException.class, () -> new RecoveryPolicy.Row(
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.TRANSIENT, null, RecoveryAction.DEGRADE_ANSWER,
                RetryOwnership.RECOVERY_LAYER, WorkflowStatus.ANSWERED, ResultCode.SUCCESS, "c4"));
        // C5 缺说明
        assertThrows(IllegalStateException.class, () -> new RecoveryPolicy.Row(
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.PERMANENT, null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_BACKEND, ResultCode.SYSTEM_ERROR, "   "));
        // C6 转人工却不落挂起态
        assertThrows(IllegalStateException.class, () -> new RecoveryPolicy.Row(
                FailureFamily.BUSINESS_CONFLICT, FailureNature.PERMANENT, null, RecoveryAction.SUSPEND_HUMAN,
                RetryOwnership.NO_REPLAY, WorkflowStatus.ABORTED_INPUT, ResultCode.PARAM_INVALID, "c6"));
    }

    @Test
    @DisplayName("P-14 收口态既非终态也非挂起态时被拒（零新增状态位）")
    void unregisteredTerminalStatusRejected() {
        assertThrows(IllegalStateException.class, () -> new RecoveryPolicy.Row(
                FailureFamily.RETRIEVAL_EMPTY, FailureNature.PERMANENT, null, RecoveryAction.TERMINATE,
                RetryOwnership.NO_REPLAY, WorkflowStatus.IN_PROGRESS, ResultCode.SYSTEM_ERROR, "x"));
    }

    @Test
    @DisplayName("P-15 两次导出内容全等（结论不依赖时钟与遍历序）")
    void exportIsDeterministic() {
        assertEquals(RecoveryPolicy.tableExport(), RecoveryPolicy.tableExport());
        assertEquals(RecoveryPolicy.diagram(), RecoveryPolicy.diagram());
        assertArrayEquals(RecoveryPolicy.diagramCounts(), RecoveryPolicy.diagramCounts());
    }

    @Test
    @DisplayName("P-16 每行说明互不相同（可审计，不是模板话）")
    void notesAreDistinct() {
        Set<String> notes = new HashSet<>();
        for (RecoveryPolicy.Row r : ROWS) {
            assertTrue(notes.add(r.note()), "说明重复，行未做区分: " + r.key());
        }
        assertEquals(24, notes.size());
    }

    @Test
    @DisplayName("P-17 表对外只读：改不动内部行序")
    void tableIsImmutable() {
        assertThrows(UnsupportedOperationException.class, () -> RecoveryPolicy.rows().clear());
        assertThrows(UnsupportedOperationException.class, () -> RecoveryPolicy.rows().add(null));
        assertThrows(UnsupportedOperationException.class, () -> RecoveryPolicy.DECISION_STEP_TEXTS.add("x"));
    }
}