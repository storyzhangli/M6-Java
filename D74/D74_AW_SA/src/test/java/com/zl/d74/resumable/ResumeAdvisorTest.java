package com.zl.d74.resumable;

import com.zl.d74.execution.RecoveryDisposition;
import com.zl.d74.execution.RecoveryPlan;
import com.zl.d74.resumable.ResumableFixtures;
import com.zl.d74.workflow.DecisionOwner;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 续投判定矩阵（用例号 {@code V-xx}，V = verdict）。
 *
 * <p><b>重点是判序而不是判值</b>：五条判序里任何一条被调换，本件的某条用例必红。
 * 最容易被无意调换的是「效应位先于键位」与「人工位最先」——调换后编译照过、
 * 大部分用例照绿，只有特定现场（草稿已落且仍持旧键）才暴露重复建单，
 * 因此这里专门设了 V-06 与 V-08 两条顺序用例。</p>
 */
@DisplayName("续投判定矩阵（V 组）")
class ResumeAdvisorTest {

    @Test
    @DisplayName("V-01 原因码词表尺：15 值且逐值可达")
    void reasonCodeVocabulary() {
        assertEquals(15, ResumeAdvisor.reasonCodeCount());
        assertEquals(15, ResumeAdvisor.REASON_CODES.stream().distinct().count(), "原因码不得重名");
        for (String code : ResumeAdvisor.REASON_CODES) {
            assertTrue(code.matches("[A-Z][A-Z0-9_]{0,47}"), "原因码字符域违例: " + code);
        }
    }

    @Test
    @DisplayName("V-02 读面三步重启均可无键重放")
    void readNodesReplay() {
        for (WorkflowNode node : List.of(WorkflowNode.AUTHZ, WorkflowNode.CLASSIFY, WorkflowNode.RISK)) {
            ResumeDecision d = ResumeAdvisor.advise(resumable(node), ResumeContext.cold());
            assertEquals(ResumeVerdict.REPLAY_SAFE_READ, d.verdict(), node + " 应判读面重放");
            assertEquals("READ_REPLAY", d.reasonCode());
            assertTrue(d.autoReplayAllowed());
            assertFalse(d.needsKey(), "读面重放不得要求幂等键");
        }
    }

    @Test
    @DisplayName("V-03 证据检索步可重放但结果禁作锚")
    void evidenceNodeReplayIsUnanchored() {
        ResumeDecision d = ResumeAdvisor.advise(resumable(WorkflowNode.EVIDENCE), ResumeContext.cold());
        assertEquals(ResumeVerdict.REPLAY_UNANCHORED, d.verdict());
        assertEquals("UNANCHORED_REPLAY", d.reasonCode());
        assertTrue(d.autoReplayAllowed());
        assertFalse(d.needsKey());
    }

    @Test
    @DisplayName("V-04 草稿写缺键必拒自动重放（重启后无键可复原的在册后果）")
    void writeNodeWithoutKeyIsBlocked() {
        ResumeDecision d = ResumeAdvisor.advise(resumable(WorkflowNode.RESOLVE), ResumeContext.cold());
        assertEquals(ResumeVerdict.BLOCKED_KEY_MISSING, d.verdict());
        assertEquals("KEY_MISSING_BLOCK", d.reasonCode());
        assertFalse(d.autoReplayAllowed());
        assertTrue(d.humanRequired());
        assertTrue(d.needsKey());
    }

    @Test
    @DisplayName("V-05 草稿写持键时可带键重放")
    void writeNodeWithKeyReplays() {
        ResumeDecision d = ResumeAdvisor.advise(resumable(WorkflowNode.RESOLVE),
                new ResumeContext(true, false, false));
        assertEquals(ResumeVerdict.REPLAY_WITH_KEY, d.verdict());
        assertEquals("KEY_PRESENT_REPLAY", d.reasonCode());
        assertTrue(d.autoReplayAllowed());
        assertTrue(d.needsKey());
    }

    @Test
    @DisplayName("V-06 判序钉住：效应已落时优先跳过，不再问键（防重复建单）")
    void landedEffectBeatsKeyCheck() {
        // 同一现场同时满足「已落库」与「仍持键」，正确结论是跳过而非再写一次。
        ResumeDecision d = ResumeAdvisor.advise(resumable(WorkflowNode.RESOLVE),
                new ResumeContext(true, true, false));
        assertEquals(ResumeVerdict.SKIP_LANDED_EFFECT, d.verdict(),
                "效应位已落却仍走键位分支，等于把已成功的外部效应重放第二遍");
        assertEquals("LANDED_EFFECT_SKIP", d.reasonCode());
        assertFalse(d.autoReplayAllowed());
        assertTrue(d.advanceInsteadOfReplay());
        assertEquals(List.of(WorkflowNode.APPROVAL), d.nextNodes(), "跳步的后继必须取自契约图");
    }

    @Test
    @DisplayName("V-07 审批步无自证即禁重放，且判定权属人")
    void approvalNodeNeverAutoReplays() {
        ResumeDecision d = ResumeAdvisor.advise(resumable(WorkflowNode.APPROVAL), ResumeContext.cold());
        assertEquals(ResumeVerdict.FORBIDDEN_AFTER_EFFECT, d.verdict());
        assertEquals("SINGLE_SHOT_BLOCK", d.reasonCode());
        assertTrue(d.humanRequired());
        assertEquals(DecisionOwner.HUMAN_ONLY, RecoverableNodeCatalog.of(d.node()).owner(),
                "审批步的判定权必须仍归人，否则恢复层有权替人放行");
        assertFalse(d.advanceInsteadOfReplay(), "无自证时不得跳步，只能停下");
    }

    @Test
    @DisplayName("V-08 判序钉住：现场仍在等人时，处置再宽松也判不可续投")
    void humanAwaitingBeatsDisposition() {
        ResumeDecision d = ResumeAdvisor.advise(resumable(WorkflowNode.RESOLVE),
                new ResumeContext(true, false, true));
        assertEquals(ResumeVerdict.BLOCKED_NOT_RESUMABLE, d.verdict());
        assertEquals("STATE_INCONSISTENT", d.reasonCode(),
                "处置与现场矛盾时取保守侧，否则重启会悄悄越过人的裁决");
        assertFalse(d.autoReplayAllowed());
    }

    @Test
    @DisplayName("V-09 六个不可续投处置各有专属原因码")
    void nonResumableDispositionsMapOneToOne() {
        int mapped = 0;
        for (RecoveryDisposition d : RecoveryDisposition.values()) {
            if (d.resumable()) {
                continue;
            }
            mapped++;
            ResumeDecision got = ResumeAdvisor.advise(
                    ResumableFixtures.plan("REC-V09", d, 2L, WorkflowStatus.IN_PROGRESS,
                            WorkflowNode.CLASSIFY, 10L, 3L),
                    ResumeContext.cold());
            assertEquals(ResumeVerdict.BLOCKED_NOT_RESUMABLE, got.verdict(), d.name());
            assertEquals("DISP_" + d.name(), got.reasonCode(), d.name());
        }
        assertEquals(6, mapped, "本代基线：八个处置中六个不可续投");
    }

    @Test
    @DisplayName("V-10 边界：全新提交、缺步、空入参三种走向")
    void boundaryBranches() {
        ResumeDecision fresh = ResumeAdvisor.advise(
                ResumableFixtures.plan("REC-V10A", RecoveryDisposition.FRESH_START, 0L,
                        WorkflowStatus.CREATED, null, 5L, 1L),
                ResumeContext.cold());
        assertEquals(ResumeVerdict.FRESH_RESTART, fresh.verdict());
        assertEquals("FRESH_START", fresh.reasonCode());
        assertEquals(List.of(), fresh.nextNodes(), "无当前步时不得凭空补后继");

        ResumeDecision missing = ResumeAdvisor.advise(
                ResumableFixtures.plan("REC-V10B", RecoveryDisposition.RESUMABLE_FROM_VERSION, 3L,
                        WorkflowStatus.IN_PROGRESS, null, 5L, 4L),
                ResumeContext.cold());
        assertEquals("STEP_MISSING", missing.reasonCode());

        assertThrows(IllegalArgumentException.class, () -> ResumeAdvisor.advise(null, ResumeContext.cold()));
        assertThrows(IllegalArgumentException.class, () -> ResumeAdvisor.advise(
                ResumableFixtures.plan("REC-V10C", RecoveryDisposition.ABSENT, 0L,
                        WorkflowStatus.CREATED, null, 0L, 0L), null));
    }

    @Test
    @DisplayName("V-11 决策行与表头列数一致，且原因码全部落在词表内")
    void exportShapeIsConsistent() {
        List<ResumeDecision> all = List.of(
                ResumeAdvisor.advise(resumable(WorkflowNode.AUTHZ), ResumeContext.cold()),
                ResumeAdvisor.advise(resumable(WorkflowNode.RESOLVE), ResumeContext.cold()),
                ResumeAdvisor.advise(resumable(WorkflowNode.APPROVAL), ResumeContext.cold()));
        int cols = ResumeDecision.header().split("\\|", -1).length;
        for (ResumeDecision d : all) {
            assertEquals(cols, d.line().split("\\|", -1).length, "列数错位: " + d.line());
            assertTrue(ResumeAdvisor.REASON_CODES.contains(d.reasonCode()),
                    "判定产生了词表外原因码: " + d.reasonCode());
        }
        assertEquals(3, ResumeAdvisor.exportRows(all).size());
        assertTrue(ResumeDecision.emptyRow("REC-V11").startsWith("REC-V11|"));
    }

    private static RecoveryPlan resumable(WorkflowNode node) {
        return ResumableFixtures.plan("REC-V-" + node.name(), RecoveryDisposition.RESUMABLE_FROM_VERSION,
                3L, WorkflowStatus.IN_PROGRESS, node, 30L, 4L);
    }

}