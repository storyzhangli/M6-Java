package com.zl.d74.flow;

import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.approval.flow.*;
import com.zl.d74.common.ResultCode;
import com.zl.d74.flow.ApprovalFlowFixtures;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 人工裁决单测（D 面）：对应需求「<b>批准继续，驳回结束并保留理由</b>」。
 *
 * <p>三个必验点：① 批准与驳回都真的把三平面一起推到终态（不是只改链）；
 * ② 理由被留下但只以三数摘要形态留下（原文出栈即失）；
 * ③ 端口拒绝时平面一步都不推——「没批成」和「批了但没推进」必须可区分。</p>
 */
@DisplayName("人工裁决：批准继续与驳回结束（D）")
class ApprovalDecisionTest {

    private static final String REASON_TEXT = "设备已过保，需整机更换；用户已投诉两次，先放行";

    @Test
    @DisplayName("D-01 批准继续：链与平面同到 APPROVED，账行序 SUSPEND→APPROVE→RESUME→FOLLOW_UP")
    void approveClosesTheLoop() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        ApprovalFlowResult r = h.approve("放行");

        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowResult.ApprovalFlowPhase.FOLLOW_UP, r.phase(),
                "批准后必须走完续办段才返回: " + r.traceLine());
        assertTrue(r.effective(), r.traceLine());
        assertEquals(ResultCode.SUCCESS, r.resultCode());
        assertEquals(WorkflowStatus.APPROVED, h.chain());
        assertEquals(WorkflowStatus.APPROVED, h.plane());
        assertEquals(ApprovalSuspension.STATE_APPROVED_CLOSED, h.suspension().state());
        assertEquals(List.of(ApprovalAuditTrail.ACTION_SUSPEND, ApprovalAuditTrail.ACTION_APPROVE,
                ApprovalAuditTrail.ACTION_RESUME, ApprovalAuditTrail.ACTION_FOLLOW_UP),
                h.actions(), "四行序即审批状态流的落账形态");
        assertEquals(3, h.machine.appliedCount(), "生效写入＝登记 v0＋SUSPEND＋GRANT");
        assertEquals(1, h.ledger.counters().get("APPROVED"));
        assertEquals(0, h.ledger.counters().get("REJECTED"));
        assertTrue(h.ledger.selfCheck().isEmpty(), "闭环后不得有分叉: " + h.ledger.selfCheck());
    }

    @Test
    @DisplayName("D-02 驳回结束：链与平面同到 REJECTED_BY_APPROVER，且不留续办行")
    void rejectEndsWithoutFollowUp() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        ApprovalFlowResult r = h.reject(REASON_TEXT);

        assertEquals(ApprovalFlowOutcome.CLOSED_REJECTED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowResult.ApprovalFlowPhase.ADVANCE, r.phase(), r.traceLine());
        assertTrue(r.effective());
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, h.chain());
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, h.plane());
        assertEquals(ApprovalSuspension.STATE_REJECTED_CLOSED, h.suspension().state());
        assertEquals(List.of(ApprovalAuditTrail.ACTION_SUSPEND, ApprovalAuditTrail.ACTION_REJECT,
                ApprovalAuditTrail.ACTION_RESUME), h.actions(), "驳回即终结，禁进续办段");
        assertEquals(0, h.followUp.callCount(), "驳回不得触发续办动作位");
        assertEquals(1, h.ports.approvalCallCount(), "裁决端口只调一次");
        assertEquals(3, h.machine.appliedCount(), "生效写入＝登记 v0＋SUSPEND＋REFUSE");
        assertTrue(r.note().contains("REASON="), "驳回注记须带理由摘要: " + r.note());
    }

    @Test
    @DisplayName("D-03 驳回不进续办段：续办桩零调用，端口入参 action=REJECT")
    void rejectNeverTouchesFollowUp() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness(new ApprovalFlowFixtures.ScriptedFollowUp());
        h.suspend();
        h.reject(REASON_TEXT);

        assertEquals(0, h.followUp.callCount(), "驳回不得触发任何后续动作");
        assertEquals(0, h.ledger.counters().get("FOLLOW_UP_EXECUTED"));
        WorkflowPorts.ApprovalCommand command = h.ports.approvalCalls.get(0);
        assertEquals(TicketApprovalService.ApprovalAction.REJECT, command.action());
        assertEquals(ApprovalFlowFixtures.DRAFT, command.draftId(), "裁决锚必须是被挂起的草稿");
        assertEquals("U-ADMIN-D74FLOW", command.actor().userId());
        assertEquals(ApprovalFlowFixtures.T0 + 60L, command.epochSecond(), "端口时钟与注入时钟同源");
    }

    @Test
    @DisplayName("D-04 理由保留但不留原文：三数摘要入挂起，全账搜不到原句")
    void reasonIsDigestOnly() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.reject(REASON_TEXT);
        ApprovalSuspension s = h.suspension();
        ApprovalReasonDigest digest = s.reasonDigest();

        assertEquals(REASON_TEXT.length(), digest.rawLength());
        assertEquals(REASON_TEXT.codePointCount(0, REASON_TEXT.length()), digest.codePoints());
        assertTrue(digest.hasText(), "理由必须被留下");
        assertTrue(digest.digest().startsWith("rd-"), digest.digest());
        assertEquals(15, digest.digest().length(), "摘要位＝\"rd-\"＋12 位十六进制，定长");
        assertTrue(digest.digest().length() <= ApprovalReasonDigest.DIGEST_MAX_LENGTH,
                "摘要位不得超上限（上限为落列预留位）");
        for (int i = 1; i < REASON_TEXT.length(); i++) {
            String slice = REASON_TEXT.substring(0, i);
            if (slice.length() >= 4) {
                assertFalse(digest.digest().contains(slice), "摘要内不得出现原文片段: " + slice);
            }
        }
        assertFalse(h.trail.tableExport().contains("整机更换"), "审计账导出不得含理由原文");
        assertFalse(h.ledger.ledgerLines().toString().contains("整机更换"),
                "台账行不得含理由原文");
        assertFalse(s.stateLine().contains("投诉"), "状态行不得含理由原文");
        assertTrue(s.stateLine().contains("rd-"), "但必须能看出留了理由: " + s.stateLine());
        // 驳回是「操作成功、业务未通过」，对外码位仍是 200；4090 属于冲突类结论。
        assertEquals(200, ApprovalFlowOutcome.CLOSED_REJECTED.codeValue());
        assertEquals(4090, ApprovalFlowOutcome.DUPLICATE_DECISION.codeValue());
        assertEquals(4090, ApprovalFlowOutcome.SUSPEND_REJECTED_STATE.codeValue());
        assertEquals(4031, ApprovalFlowOutcome.UNAUTHORIZED.codeValue());
        assertEquals(4091, ApprovalFlowOutcome.EXPIRED.codeValue());
        assertEquals(4040, ApprovalFlowOutcome.NOT_SUSPENDED.codeValue());
        assertEquals(5000, ApprovalFlowOutcome.ADVANCE_FAILED.codeValue());
    }

    @Test
    @DisplayName("D-05 理由缺位：空串与 null 皆落 EMPTY，不伪造长度")
    void blankReasonIsEmpty() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.reject("   ");
        ApprovalReasonDigest digest = h.suspension().reasonDigest();
        assertEquals(ApprovalReasonDigest.EMPTY, digest);
        assertFalse(digest.hasText());
        assertEquals(0, digest.rawLength());
        assertEquals(0, digest.codePoints());
        assertEquals(ApprovalReasonDigest.NO_DIGEST, digest.digest());
        assertTrue(digest.describe().contains("len=0"), digest.describe());

        ApprovalFlowFixtures.Harness second = ApprovalFlowFixtures.suspended();
        second.decide(TicketApprovalService.ApprovalAction.REJECT, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 30L, null);
        assertFalse(second.suspension().reasonDigest().hasText(), "null 理由同样不伪造");
    }

    @Test
    @DisplayName("D-06 链上留步骤位：批准记 APPROVAL=ACCEPTED，驳回记 REJECTED_BY_POLICY，均带摘要")
    void chainStepRecordedOnce() {
        ApprovalFlowFixtures.Harness approved = ApprovalFlowFixtures.suspended();
        approved.approve("放行");
        int before = approved.run.steps().size();
        assertEquals(NodeOutcome.ACCEPTED,
                approved.run.steps().get(before - 1).outcome(), "末步必须是审批段");
        assertEquals(WorkflowNode.APPROVAL, approved.run.steps().get(before - 1).node());
        String detail = approved.run.steps().get(before - 1).detail();
        assertTrue(detail.contains("digest=") && detail.contains("rd-"), detail);
        assertFalse(detail.contains("放行"), "链留痕只留摘要位，不留理由原文: " + detail);
        assertEquals(NodeOutcome.ACCEPTED, approved.run.outcomeOf(WorkflowNode.APPROVAL));

        ApprovalFlowFixtures.Harness rejected = ApprovalFlowFixtures.suspended();
        rejected.reject(REASON_TEXT);
        assertEquals(NodeOutcome.REJECTED_BY_POLICY, rejected.run.outcomeOf(WorkflowNode.APPROVAL));
        assertEquals(1, approvalSteps(rejected.run), "同一挂起只允许一条审批步骤（重复推进判据位）");
    }

    private static int approvalSteps(com.zl.d74.workflow.WorkflowRun run) {
        int n = 0;
        for (com.zl.d74.workflow.WorkflowStep step : run.steps()) {
            if (step.node() == WorkflowNode.APPROVAL) {
                n++;
            }
        }
        return n;
    }

    @Test
    @DisplayName("D-07 目标态与迁移表同源：APPROVE→APPROVED，REJECT→REJECTED_BY_APPROVER")
    void targetsComeFromTable() {
        assertEquals(WorkflowStatus.APPROVED,
                ApprovalFlowLedger.targetOf(TicketApprovalService.ApprovalAction.APPROVE));
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER,
                ApprovalFlowLedger.targetOf(TicketApprovalService.ApprovalAction.REJECT));
        for (TicketApprovalService.ApprovalAction action
                : TicketApprovalService.ApprovalAction.values()) {
            assertTrue(WorkflowStatus.AWAITING_APPROVAL.nextStates()
                            .contains(ApprovalFlowLedger.targetOf(action)),
                    action + " 的目标态不在挂起态出边集合内，说明编排与表已分叉");
        }
        assertEquals(ApprovalAuditTrail.ACTION_APPROVE,
                ApprovalFlowLedger.decisionActionOf(TicketApprovalService.ApprovalAction.APPROVE));
        assertEquals(ApprovalAuditTrail.ACTION_REJECT,
                ApprovalFlowLedger.decisionActionOf(TicketApprovalService.ApprovalAction.REJECT));
        assertEquals(2, TicketApprovalService.ApprovalAction.values().length,
                "裁决动作仍是封闭二值，本代不得新增");
    }

    @Test
    @DisplayName("D-08 审计行的 from/to 与真实流转一致（重复提交不得被记成第二次流转）")
    void auditRowsMatchRealTransition() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.approve("放行");
        ApprovalAuditTrail.Entry resume = h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_RESUME);
        assertNotNull(resume);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL.name(), resume.fromStatus());
        assertEquals(WorkflowStatus.APPROVED.name(), resume.toStatus());
        assertEquals(TicketApprovalService.RESULT_ALLOWED, resume.result());
        assertNull(resume.reasonCode());
        ApprovalAuditTrail.Entry decide = h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_APPROVE);
        assertEquals(WorkflowStatus.APPROVED.name(), decide.toStatus(),
                "裁决行记目标态，与库面同法（库面 from_status 恒为待办位）");
        assertEquals(1, h.trail.actionCounts().get(ApprovalAuditTrail.ACTION_SUSPEND),
                "一笔挂起只允许一行 SUSPEND");
        assertEquals(1, h.trail.actionCounts().get(ApprovalAuditTrail.ACTION_APPROVE));
        assertEquals(4, h.rows().size(), "SUSPEND＋APPROVE＋RESUME＋FOLLOW_UP");
    }

    @Test
    @DisplayName("D-09 端口 DENIED：越权拦下，平面一步不推，链仍停在待办位")
    void portDeniedDoesNotAdvance() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ports.fallback = new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.DENIED,
                ApprovalFlowFixtures.inherited("admin"), null);
        ApprovalFlowResult r = h.approve("放行");

        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_ADMIN_REQUIRED, r.reasonCode());
        assertEquals(ResultCode.APPROVAL_UNAUTHORIZED, r.resultCode());
        assertFalse(r.effective());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain(), "端口拒绝后链必须原样待办");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.plane(), "平面同样不推");
        assertEquals(2, h.machine.appliedCount(), "生效写入只有登记 v0＋SUSPEND，无 GRANT");
        assertFalse(h.trail.hasAllowed(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_APPROVE), "被拒必须留 DENIED 行而非 ALLOWED 行");
        assertTrue(h.trail.ofAction(ApprovalAuditTrail.ACTION_APPROVE).stream()
                .anyMatch(e -> TicketApprovalService.RESULT_DENIED.equals(e.result())),
                "拒绝凭证本身要在账上");
        assertEquals(2, h.rows().size(), "SUSPEND＋被拒的 APPROVE 行");
        assertFalse(h.suspension().decided(), "端口拒绝＝没有裁决");
    }

    @Test
    @DisplayName("D-10 端口 BACKEND_FAIL：落 ADVANCE_FAILED，可再裁一次（未被误记为已裁决）")
    void portBackendFailLeavesDecideOpen() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ports.fallback = new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.BACKEND_FAIL,
                ResultCode.APPROVAL_AUDIT_UNAVAILABLE.name(), null);
        ApprovalFlowResult first = h.approve("放行");

        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, first.outcome(), first.traceLine());
        assertEquals(ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE, first.reasonCode());
        assertEquals(ResultCode.SYSTEM_ERROR, first.resultCode(),
                "推进失败不得借用 APPROVAL_AUDIT_UNAVAILABLE（该码文案已声明裁决作废）");
        assertFalse(h.suspension().decided());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain());

        h.ports.fallback = new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.ALLOWED,
                "SUCCESS", "AA-SCRIPT-0002");
        ApprovalFlowResult second = h.approve("放行");
        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, second.outcome(), second.traceLine());
        assertEquals(WorkflowStatus.APPROVED, h.chain(), "库面恢复后同笔挂起可继续走完");
        assertEquals(2, h.ports.approvalCallCount());
    }

    @Test
    @DisplayName("D-11 端口抛审计不可用异常：同 ADVANCE_FAILED，注记点明回滚语义")
    void portAuditUnavailable() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ports.thrower = new TicketApprovalService.ApprovalAuditUnavailableException(
                new IllegalStateException("synthetic audit outage"));
        ApprovalFlowResult r = h.reject(REASON_TEXT);

        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE, r.reasonCode());
        assertTrue(r.note().contains("AUDIT_UNAVAILABLE_ROLLED_BACK"), r.note());
        assertFalse(h.suspension().decided());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain());
        assertEquals(2, h.machine.appliedCount(), "异常路径不得推状态机（停在登记 v0＋SUSPEND）");
        h.ports.thrower = null;
        assertTrue(h.reject(REASON_TEXT).effective(), "异常桩撤掉后即可正常收尾");
    }

    @Test
    @DisplayName("D-12 入参纪律：空标识、空动作、非正时钟直接抛，不产生任何副作用")
    void decideRejectsBadInput() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        assertThrows(IllegalArgumentException.class,
                () -> h.ledger.decide("  ", TicketApprovalService.ApprovalAction.APPROVE,
                        ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0, "x"));
        assertThrows(IllegalArgumentException.class,
                () -> h.ledger.decide(h.suspensionId, null, ApprovalFlowFixtures.admin(),
                        ApprovalFlowFixtures.T0, "x"));
        assertThrows(IllegalArgumentException.class,
                () -> h.ledger.decide(h.suspensionId, TicketApprovalService.ApprovalAction.APPROVE,
                        ApprovalFlowFixtures.admin(), -1L, "x"));
        assertEquals(1, h.rows().size(), "三次抛错都不追加账行");
        assertEquals(0, h.ports.approvalCallCount());
        assertFalse(h.suspension().decided());
    }

    @Test
    @DisplayName("D-13 不存在的挂起标识：NOT_SUSPENDED 且零端口零账行（禁凭空造待办）")
    void decideOnUnknownSuspension() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        ApprovalFlowResult r = h.ledger.decide("AS-000000000000000000000000000000ff",
                TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0, "x");

        assertEquals(ApprovalFlowOutcome.NOT_SUSPENDED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_SUSPENSION_NOT_FOUND, r.reasonCode());
        assertEquals(ResultCode.TICKET_DRAFT_NOT_FOUND, r.resultCode());
        assertNull(r.chainStatus(), "无锚时不冒充任何平面态");
        assertNull(r.planeStatus());
        assertEquals(0, h.ports.invocations.size());
        assertEquals(0, h.trail.size());
        assertEquals(1, h.ledger.counters().get("SUSPENSION_NOT_FOUND"));
    }
}
