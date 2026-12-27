package com.zl.d74.flow;

import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.approval.flow.*;
import com.zl.d74.common.ResultCode;
import com.zl.d74.flow.ApprovalFlowFixtures;
import com.zl.d74.statemachine.StateEventKind;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 恢复失败与可重入单测（R 面）：对应验收项「恢复失败」。
 *
 * <p>故障经<b>存储端口桩</b>注入（{@code FlakyStore} 让 {@code compareAndSwap} 返 false，
 * 等价后端写失败／并发抢先），不改生产代码也不改断言迁就实现。三种结局必须可区分：</p>
 * <ul>
 *   <li><b>可恢复</b>：欠账留在 {@code AWAITING_RESUME}，恢复段重推即闭合，且<b>不再调裁决端口</b>；</li>
 *   <li><b>不可恢复</b>：平面被他方推到终态后与目标态冲突，反复恢复仍只 {@code ADVANCE_FAILED}，
 *       但分叉必须被 {@code selfCheck()} 显式报出（禁静默）；</li>
 *   <li><b>挂起段本身失败</b>：登记仍在册（{@code SUSPEND_UNCLOSED}），恢复段补推挂起事件。</li>
 * </ul>
 */
@DisplayName("恢复失败与可重入（R）")
class ApprovalResumeFailureTest {

    private static final String REASON = "过保整机更换，先拒";

    @Test
    @DisplayName("R-01 平面写失败：裁决已生效但推进未闭合，落 AWAITING_RESUME 且端口已调一次")
    void advanceFailureLeavesAwaitingResume() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        assertTrue(h.suspend().effective());
        h.breakWrites(true);
        ApprovalFlowResult r = h.approve("放行");

        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowResult.ApprovalFlowPhase.ADVANCE, r.phase(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE, r.reasonCode());
        assertEquals(ResultCode.SYSTEM_ERROR, r.resultCode());
        assertTrue(h.suspension().decided(), "库面裁决已成立，不得因推进失败而假装没批");
        assertTrue(h.suspension().awaitingResume(), "必须留下欠账位");
        assertEquals(ApprovalSuspension.STATE_AWAITING_RESUME, h.suspension().state());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain(), "链停在待办位等恢复");
        assertEquals(1, h.ports.approvalCallCount());
        assertEquals(ApprovalFlowReason.REASON_PLANE_BACKEND_UNAVAILABLE,
                h.suspension().lastFailureReason(), "失败原因必须可归责");
        assertFalse(h.suspension().converged());
    }

    @Test
    @DisplayName("R-02 后端恢复后可闭合，且全程只调一次裁决端口（取舍①的可执行形态）")
    void resumeConvergesAfterBackendRecovers() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.breakWrites(true);
        h.approve("放行");
        assertEquals(1, h.ledger.counters().get("ADVANCE_FAILED"));
        h.breakWrites(false);

        ApprovalFlowResult r = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 40L);
        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowResult.ApprovalFlowPhase.FOLLOW_UP, r.phase(), r.traceLine());
        assertEquals(WorkflowStatus.APPROVED, h.chain());
        assertEquals(WorkflowStatus.APPROVED, h.plane());
        assertEquals(ApprovalSuspension.STATE_APPROVED_CLOSED, h.suspension().state());
        assertEquals(1, h.ports.approvalCallCount(), "恢复段禁再调裁决端口（库面终态不可逆）");
        assertEquals(1, h.ledger.counters().get("RESUME_CONVERGED"));
        assertEquals(WorkflowStatus.APPROVED.name(), h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_RESUME).toStatus(), "恢复成功必须补一行 ALLOWED");
        assertTrue(h.ledger.selfCheck().isEmpty(), h.ledger.selfCheck().toString());
    }

    @Test
    @DisplayName("R-03 反复失败可归责：三次失败三行 DENIED，欠账位与终态都不漂移")
    void repeatedFailureIsObservable() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.breakWrites(true);
        ApprovalFlowResult first = h.reject(REASON);
        ApprovalFlowResult second = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 20L);
        ApprovalFlowResult third = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 30L);

        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, first.outcome(), first.traceLine());
        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, second.outcome(), second.traceLine());
        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, third.outcome(), third.traceLine());
        assertEquals(3, h.ledger.counters().get("ADVANCE_FAILED"));
        assertEquals(3, h.suspension().resumeAttempts(), "每次失败都要计数，否则运维看不到趋势");
        assertEquals(ApprovalSuspension.STATE_AWAITING_RESUME, h.suspension().state());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.plane());
        assertEquals(2, h.machine.appliedCount(), "失败不追加事件（仍为登记 v0＋SUSPEND）");
        assertEquals(1, h.ports.approvalCallCount(), "失败重入也不重调端口");
        long deniedResume = h.trail.ofAction(ApprovalAuditTrail.ACTION_RESUME).stream()
                .filter(e -> TicketApprovalService.RESULT_DENIED.equals(e.result())).count();
        assertEquals(3, deniedResume, "每次推进失败都留一行可归责的 RESUME/DENIED");
        assertTrue(h.ledger.ledgerLines().toString().contains(ApprovalSuspension.STATE_AWAITING_RESUME),
                "台账行必须看得到欠账");
        assertEquals(0, h.ledger.divergenceCount(),
                "本代对账比对的是三平面互斥；「已裁决但平面未动」由 state／resumeAttempts／DENIED 行表征");
        assertTrue(h.suspension().stateLine().contains(ApprovalSuspension.STATE_AWAITING_RESUME),
                h.suspension().stateLine());
    }

    @Test
    @DisplayName("R-04 不可恢复型分叉：平面被他方推到 APPROVED 后再驳回，只报表冲突且不静默")
    void unrecoverableDivergenceIsReported() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.pushPlane(StateEventKind.GRANT, NodeOutcome.ACCEPTED, ApprovalFlowFixtures.T0 + 5L);
        assertEquals(WorkflowStatus.APPROVED, h.plane(), "他方已把平面推到终态");

        ApprovalFlowResult r = h.reject(REASON);
        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_PLANE_REJECTED_BY_TABLE, r.reasonCode());
        assertTrue(r.note().startsWith("TABLE"), r.note());
        ApprovalFlowResult again = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 7L);
        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, again.outcome(),
                "平面已终态不可回退，反复恢复也不得伪造成功");
        assertTrue(h.ledger.divergenceCount() >= 1, "分叉必须被对账报出，禁静默");
        assertTrue(h.ledger.selfCheck().toString().contains("平面分叉"), h.ledger.selfCheck().toString());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain(), "链侧不得被单方面改写成他方结论");
        assertTrue(r.note().contains("TABLE_EDGE_ABSENT"), r.note());
    }

    @Test
    @DisplayName("R-05 平面已被他方推到目标态：不再提交事件，只补链层并闭合")
    void planeAlreadyAtTargetSkipsEvent() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.pushPlane(StateEventKind.GRANT, NodeOutcome.ACCEPTED, ApprovalFlowFixtures.T0 + 5L);
        int events = h.machine.appliedCount();

        ApprovalFlowResult r = h.approve("放行");
        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, r.outcome(), r.traceLine());
        assertTrue(r.note().contains("PLANE_ALREADY_AT_TARGET"), r.note());
        assertEquals(events, h.machine.appliedCount(), "平面已到位时不得再提交事件");
        assertEquals(WorkflowStatus.APPROVED, h.chain(), "链侧仍须补齐，否则两平面分叉");
        assertEquals(ApprovalSuspension.STATE_APPROVED_CLOSED, h.suspension().state());
        assertTrue(h.ledger.selfCheck().isEmpty(), h.ledger.selfCheck().toString());

        ApprovalFlowResult again = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 7L);
        assertEquals(ApprovalFlowOutcome.NOTHING_TO_RESUME, again.outcome(), again.traceLine());
        assertEquals(events, h.machine.appliedCount(), "闭合后的恢复不产生新事件");
    }

    @Test
    @DisplayName("R-06 挂起段平面失败：登记保留为 SUSPEND_UNCLOSED，恢复段补推挂起事件")
    void suspendPlaneFailureIsRecoverable() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.breakWrites(true);
        ApprovalFlowResult r = h.suspend();

        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowResult.ApprovalFlowPhase.SUSPEND, r.phase(), r.traceLine());
        assertEquals(1, h.liveCount(), "挂起欠账必须留在册，否则这笔待办永久失踪");
        assertEquals(ApprovalSuspension.STATE_SUSPEND_UNCLOSED, h.suspension().state());
        assertFalse(h.suspension().decided());
        assertEquals(WorkflowStatus.CREATED, h.plane(), "挂起事件未生效");
        assertEquals(0, h.ports.invocations.size(), "挂起段本就不调端口");
        assertEquals(TicketApprovalService.RESULT_DENIED,
                h.trail.lastOf(ApprovalFlowFixtures.DRAFT, ApprovalAuditTrail.ACTION_RESUME).result());

        h.breakWrites(false);
        ApprovalFlowResult fixed = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 15L);
        assertEquals(ApprovalFlowOutcome.SUSPENDED, fixed.outcome(), fixed.traceLine());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.plane());
        assertEquals(ApprovalSuspension.STATE_SUSPENDED, h.suspension().state());
        assertEquals(1, h.trail.ofAction(ApprovalAuditTrail.ACTION_SUSPEND).size(),
                "补推成功才记 SUSPEND/ALLOWED 行；失败那行的动作位是 RESUME/DENIED");
        assertEquals(2, h.machine.appliedCount(), "生效写入＝登记 v0＋一次 SUSPEND（重试不重复落事件）");
    }

    @Test
    @DisplayName("R-07 挂起段失败恢复后仍可走完整闭环（欠账不影响后续裁决）")
    void decisionStillWorksAfterSuspendRecovery() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.breakWrites(true);
        h.suspend();
        h.breakWrites(false);
        h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 20L);
        ApprovalFlowResult decided = h.reject(REASON);

        assertEquals(ApprovalFlowOutcome.CLOSED_REJECTED, decided.outcome(), decided.traceLine());
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, h.chain());
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, h.plane());
        assertEquals(3, h.machine.appliedCount(), "生效写入＝登记 v0＋SUSPEND＋REFUSE");
        assertTrue(h.ledger.selfCheck().isEmpty(), h.ledger.selfCheck().toString());
    }

    @Test
    @DisplayName("R-08 续办桩抛异常：裁决与推进不回滚，续办段单独记 DENIED")
    void followUpFailureDoesNotRollBackApproval() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        h.suspend();
        h.followUp.thrower = new IllegalStateException("synthetic follow-up outage");
        ApprovalFlowResult r = h.approve("放行");

        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_FOLLOW_UP_UNAVAILABLE, r.reasonCode());
        assertEquals(ApprovalFollowUpPort.FollowUpVerdict.FAILED, r.followUp(), r.traceLine());
        assertEquals(WorkflowStatus.APPROVED, h.chain(), "续办失败绝不撤销已生效的批准");
        assertEquals(ApprovalSuspension.STATE_APPROVED_CLOSED, h.suspension().state());
        assertEquals(1, h.ledger.counters().get("FOLLOW_UP_FAILED"));
        assertEquals(TicketApprovalService.RESULT_DENIED,
                h.trail.lastOf(ApprovalFlowFixtures.DRAFT, ApprovalAuditTrail.ACTION_FOLLOW_UP).result());
        assertEquals(ApprovalFlowReason.REASON_FOLLOW_UP_UNAVAILABLE,
                h.trail.lastOf(ApprovalFlowFixtures.DRAFT, ApprovalAuditTrail.ACTION_FOLLOW_UP).reasonCode());
    }

    @Test
    @DisplayName("R-09 续办失败后可重试成功：引用位回填，批准计数不虚高")
    void followUpRetryIsSupported() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        h.suspend();
        h.followUp.fail("downstream busy");
        h.approve("放行");
        assertEquals(ApprovalFollowUpPort.FollowUpVerdict.FAILED, h.suspension().followUpVerdict());
        assertEquals(1, h.ledger.counters().get("APPROVED"));
        assertEquals(1, h.ledger.counters().get("FOLLOW_UP_FAILED"));

        h.followUp.thrower = null;
        h.followUp.succeed("FT-D74FLOW-RETRY");
        ApprovalFlowResult retry = h.ledger.retryFollowUp(h.suspensionId,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 90L);

        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, retry.outcome(), retry.traceLine());
        assertEquals(ApprovalFollowUpPort.FollowUpVerdict.EXECUTED, retry.followUp(), retry.traceLine());
        assertEquals("FT-D74FLOW-RETRY", h.suspension().followUpReference());
        assertNull(retry.reasonCode(), "补成后不再带失败原因码");
        assertEquals(1, h.ledger.counters().get("APPROVED"), "重试不得让批准数翻倍");
        assertEquals(1, h.ledger.counters().get("FOLLOW_UP_EXECUTED"));
        assertEquals(2, h.followUp.callCount());
    }

    @Test
    @DisplayName("R-10 续办重试前置：未批准、驳回终态、非法入参皆拒，且不触碰动作位")
    void followUpRetryGuards() {
        ApprovalFlowFixtures.Harness pending = ApprovalFlowFixtures.harness();
        pending.suspend();
        ApprovalFlowResult notYet = pending.ledger.retryFollowUp(pending.suspensionId,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 5L);
        assertEquals(ApprovalFlowOutcome.NOTHING_TO_RESUME, notYet.outcome(), notYet.traceLine());
        assertEquals(0, pending.followUp.callCount(), "前置不满足时不得调用动作位");

        ApprovalFlowFixtures.Harness rejected = ApprovalFlowFixtures.suspended();
        rejected.reject(REASON);
        ApprovalFlowResult wrongEnd = rejected.ledger.retryFollowUp(rejected.suspensionId,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 5L);
        assertEquals(ApprovalFlowOutcome.NOTHING_TO_RESUME, wrongEnd.outcome(), wrongEnd.traceLine());
        assertEquals(0, rejected.followUp.callCount(), "驳回终态永无续办");

        ApprovalFlowFixtures.Harness approved = ApprovalFlowFixtures.harness();
        approved.suspend();
        approved.approve("放行");
        assertThrows(IllegalArgumentException.class,
                () -> approved.ledger.retryFollowUp("  ", ApprovalFlowFixtures.admin(),
                        ApprovalFlowFixtures.T0 + 5L));
        assertThrows(IllegalArgumentException.class,
                () -> approved.ledger.retryFollowUp("AS-000000000000000000000000000000fe",
                        ApprovalFlowFixtures.admin(), 0L));
        assertEquals(1, approved.followUp.callCount(), "两次非法入参都不触发新动作");
    }

    @Test
    @DisplayName("R-11 有界性：反复恢复 20 次不产生第二终态、不放大事件、账行线性增长")
    void resumeLoopIsBounded() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.pushPlane(StateEventKind.GRANT, NodeOutcome.ACCEPTED, ApprovalFlowFixtures.T0 + 2L);
        ApprovalFlowResult decided = h.reject(REASON);
        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, decided.outcome(), decided.traceLine());
        int events = h.machine.appliedCount();
        int rows = h.trail.size();

        for (int i = 0; i < 20; i++) {
            ApprovalFlowResult r = h.resume(ApprovalFlowFixtures.admin(),
                    ApprovalFlowFixtures.T0 + 100L + i);
            assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, r.outcome(),
                    "第 " + i + " 次: " + r.traceLine());
            assertTrue(h.trail.size() <= rows + 21, "账行随失败次数线性增长，不得指数放大");
        }
        assertEquals(events, h.machine.appliedCount(), "20 次恢复零新增事件（无循环放大）");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain());
        assertEquals(WorkflowStatus.APPROVED, h.plane());
        assertEquals(21, h.suspension().resumeAttempts(), "1 次裁决内失败＋20 次恢复失败，逐次计数");
        assertEquals(1, h.ports.approvalCallCount(), "恢复段永不重调裁决端口");
        assertEquals(1, h.liveCount());
        assertEquals(21, h.ledger.counters().get("ADVANCE_FAILED"));
        assertEquals(20, h.ledger.counters().get("RESUME_ATTEMPT"));
    }

    @Test
    @DisplayName("R-12 端口抛非受检异常时同样落欠账语义之外的「未裁决」：可重裁不可误记生效")
    void portThrowLeavesDecideOpen() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.ports.thrower = new IllegalStateException("synthetic port outage");
        ApprovalFlowResult r = h.approve("端口炸了");

        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, r.outcome(), r.traceLine());
        assertTrue(r.note().startsWith("PORT_THROW="), r.note());
        assertFalse(h.suspension().decided(), "端口未成立＝根本没有裁决，不得置生效位");
        assertFalse(h.suspension().awaitingResume(), "没裁决就不该有推进欠账，否则恢复段会被误唤醒");
        assertEquals(ApprovalSuspension.STATE_SUSPENDED, h.suspension().state());
        h.ports.thrower = null;
        h.ports.fallback = new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.ALLOWED,
                "SUCCESS", "AA-SCRIPT-0009");
        assertTrue(h.approve("恢复后再批").effective(), "端口恢复后同笔挂起可继续走完闭环");
        assertEquals(2, h.ports.approvalCallCount());
    }
}
