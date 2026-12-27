package com.zl.d74.flow;

import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.approval.flow.*;
import com.zl.d74.common.ResultCode;
import com.zl.d74.flow.ApprovalFlowFixtures;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 重复裁决单测（P 面）：对应验收项「重复批准」。
 *
 * <p>本面的核心不是「返回个错误码」，而是<b>库面终态不可逆</b>这一取舍的可验证性：
 * 第二次裁决既不能再调端口（否则库面必然落 {@code ALREADY_DECIDED}，凭空多一笔拒绝账），
 * 也不能把已生效的结论翻成另一个终态（否则一笔审批出现两个终点）。</p>
 */
@DisplayName("重复裁决与终态不可逆（P）")
class ApprovalDuplicateDecisionTest {

    @Test
    @DisplayName("P-01 批准后再批准：DUPLICATE_DECISION，端口零再调用，链原样不动")
    void approveTwice() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        assertTrue(h.approve("首次放行").effective());
        int portCalls = h.ports.approvalCallCount();
        ApprovalFlowResult again = h.decide(TicketApprovalService.ApprovalAction.APPROVE,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 120L, "又来一次");

        assertEquals(ApprovalFlowOutcome.DUPLICATE_DECISION, again.outcome(), again.traceLine());
        assertEquals(ApprovalFlowReason.REASON_ALREADY_DECIDED, again.reasonCode());
        assertEquals(ResultCode.TICKET_DRAFT_CONFLICT, again.resultCode());
        assertFalse(again.effective(), "重复裁决不是第二次生效");
        assertEquals(portCalls, h.ports.approvalCallCount(),
                "生效瞬间已记裁决位，重入禁再调端口（库面终态不可逆）");
        assertEquals(WorkflowStatus.APPROVED, h.chain());
        assertEquals(WorkflowStatus.APPROVED, h.plane());
        assertEquals(ApprovalSuspension.STATE_APPROVED_CLOSED, h.suspension().state());
        assertEquals(3, h.machine.appliedCount(), "生效写入＝登记 v0＋SUSPEND＋GRANT，无第二次 GRANT");
    }

    @Test
    @DisplayName("P-02 批准后再驳回：仍判重复，禁把 APPROVED 改写成 REJECTED_BY_APPROVER")
    void approveThenReject() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.approve("放行");
        ApprovalFlowResult flip = h.reject("改主意了");

        assertEquals(ApprovalFlowOutcome.DUPLICATE_DECISION, flip.outcome(), flip.traceLine());
        assertEquals(WorkflowStatus.APPROVED, h.chain(), "一笔审批只允许一个终态");
        assertEquals(WorkflowStatus.APPROVED, h.plane());
        assertEquals(TicketApprovalService.ApprovalAction.APPROVE, h.suspension().decisionAction(),
                "已生效动作不得被后到的相反动作覆盖");
        assertNull(h.suspension().lastFailureReason(), "拒绝是业务结论，不是推进故障");
    }

    @Test
    @DisplayName("P-03 驳回后再批准：仍判重复，终态留在 REJECTED_BY_APPROVER")
    void rejectThenApprove() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        assertTrue(h.reject(REASON).effective());
        ApprovalFlowResult again = h.approve("又想批");

        assertEquals(ApprovalFlowOutcome.DUPLICATE_DECISION, again.outcome(), again.traceLine());
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, h.chain());
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, h.plane());
        assertEquals(0, h.followUp.callCount(), "驳回后的伪批准不得触发续办");
    }

    private static final String REASON = "过保整机更换";

    @Test
    @DisplayName("P-04 重复裁决留下的 DENIED 行可回溯到第二人（谁在什么时候又点了）")
    void duplicateLeavesDeniedRow() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.approve("放行");
        int before = h.trail.size();
        h.decide(TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.user(),
                ApprovalFlowFixtures.T0 + 300L, "普通用户想补批");

        ApprovalAuditTrail.Entry last = h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_APPROVE);
        assertEquals(TicketApprovalService.RESULT_DENIED, last.result());
        assertEquals(ApprovalFlowReason.REASON_ALREADY_DECIDED, last.reasonCode());
        assertEquals(WorkflowStatus.APPROVED.name(), last.fromStatus(), "重复行记当前态而非目标态");
        assertEquals(WorkflowStatus.APPROVED.name(), last.toStatus());
        assertEquals("U-USER-D74FLOW", last.actorUserId(), "记的是第二次操作者，不是首次裁决人");
        assertEquals("USER", last.actorRole());
        assertEquals(before + 1, h.trail.size(), "重复裁决留一行，不多不少");
        assertEquals(1, h.ledger.counters().get("DUPLICATE_DECISION"));
    }

    @Test
    @DisplayName("P-05 库面已裁决但本代无内存位：端口 CONFLICT 回读码名，仍判重复")
    void portConflictReadsAsDuplicate() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ports.verdicts.add(new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.CONFLICT,
                TicketApprovalService.REASON_ALREADY_DECIDED, null));
        ApprovalFlowResult r = h.approve("并发对手先批了");

        assertEquals(ApprovalFlowOutcome.DUPLICATE_DECISION, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_ALREADY_DECIDED, r.reasonCode());
        assertFalse(h.suspension().decided(), "本代未生效，内存位不得置位");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain(), "库面已有终态时本代不再推平面");
        assertEquals(2, h.machine.appliedCount(), "端口拒绝后状态机不推（仍为登记 v0＋SUSPEND）");
        assertTrue(r.note().contains("CODE=" + TicketApprovalService.REASON_ALREADY_DECIDED), r.note());
    }

    @Test
    @DisplayName("P-06 端口 CONFLICT 且码名为过期：判 EXPIRED 而非重复（折叠码必须回读）")
    void portConflictExpiredIsNotDuplicate() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ports.verdicts.add(new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.CONFLICT,
                ResultCode.TICKET_DRAFT_EXPIRED.name(), null));
        ApprovalFlowResult r = h.approve("同 verdict 不同码名");

        assertEquals(ApprovalFlowOutcome.EXPIRED, r.outcome(),
                "只读 verdict 会把过期误判成重复，验收项「审批过期」即在此失守");
        assertEquals(ResultCode.TICKET_DRAFT_EXPIRED, r.resultCode());
        assertEquals(0, h.ledger.counters().get("DUPLICATE_DECISION"));
        assertEquals(1, h.ledger.counters().get("EXPIRED"));
    }

    @Test
    @DisplayName("P-07 端口 CONFLICT 且码名不存在：判 NOT_SUSPENDED（草稿被清理不能算重复）")
    void portConflictMissingDraft() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ports.verdicts.add(new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.CONFLICT,
                ResultCode.TICKET_DRAFT_NOT_FOUND.name(), null));
        ApprovalFlowResult r = h.reject("草稿已被清理");

        assertEquals(ApprovalFlowOutcome.NOT_SUSPENDED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_DRAFT_NOT_FOUND, r.reasonCode());
        assertEquals(ResultCode.TICKET_DRAFT_NOT_FOUND, r.resultCode());
        assertEquals(1, h.ledger.counters().get("SUSPENSION_NOT_FOUND"));
    }

    @Test
    @DisplayName("P-08 重复挂起与重复裁决两个计数互不污染")
    void twoDuplicateCountersStaySeparate() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ledger.suspend(h.run, ApprovalFlowFixtures.DRAFT, ApprovalFlowFixtures.SESSION,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 1L);
        h.approve("放行");
        h.approve("再批");

        assertEquals(1, h.ledger.counters().get("SUSPEND_DUPLICATE"));
        assertEquals(1, h.ledger.counters().get("DUPLICATE_DECISION"));
        assertEquals(1, h.ledger.counters().get("APPROVED"), "批准数不因重复裁决虚高");
        assertEquals(1, h.ledger.counters().get("PORT_CALL"), "端口只真调一次");
    }

    @Test
    @DisplayName("P-09 闭合后 resume 无事可做：NOTHING_TO_RESUME，不追加账行也不调端口")
    void resumeAfterCloseIsNoop() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.approve("放行");
        int rows = h.trail.size();
        int portCalls = h.ports.approvalCallCount();
        ApprovalFlowResult r = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 600L);

        assertEquals(ApprovalFlowOutcome.NOTHING_TO_RESUME, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowResult.ApprovalFlowPhase.RESUME, r.phase());
        assertFalse(r.effective());
        assertEquals(rows, h.trail.size(), "无事可做不留痕（否则审计里出现凭空一行）");
        assertEquals(portCalls, h.ports.approvalCallCount());
        assertTrue(r.note().startsWith("NOTHING_PENDING:"), r.note());
        assertEquals(1, h.ledger.counters().get("RESUME_ATTEMPT"));
        assertEquals(0, h.ledger.counters().get("RESUME_CONVERGED"));
    }

    @Test
    @DisplayName("P-10 终态三连击（再裁＋再恢复＋再续办）：三平面与状态字串全程不变")
    void closedSuspensionIsStableUnderRepeatedOps() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.reject(REASON);
        String stateBefore = h.suspension().state();
        String lineBefore = h.suspension().stateLine();
        int rows = h.trail.size();
        int events = h.machine.appliedCount();

        h.decide(TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 900L, "翻案");
        h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 901L);
        h.ledger.retryFollowUp(h.suspensionId, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 902L);

        assertEquals(stateBefore, h.suspension().state(), "终态不得被后续任何操作改写");
        assertEquals(lineBefore, h.suspension().stateLine(), "状态行整体不变（含欠账位与摘要位）");
        assertEquals(0, h.suspension().resumeAttempts(), "闭合项的恢复尝试不产生推进失败计数");
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, h.chain());
        assertEquals(events, h.machine.appliedCount(), "不得追加任何状态机事件");
        assertEquals(rows + 1, h.trail.size(), "只有那次重复裁决留一行 DENIED");
        assertEquals(0, h.followUp.callCount(), "驳回终态永不进续办");
        assertTrue(h.ledger.selfCheck().isEmpty(), h.ledger.selfCheck().toString());
    }
}
