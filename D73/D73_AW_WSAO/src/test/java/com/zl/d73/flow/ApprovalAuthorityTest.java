package com.zl.d73.flow;

import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.approval.flow.ApprovalAuditTrail;
import com.zl.d73.approval.flow.ApprovalFlowOutcome;
import com.zl.d73.approval.flow.ApprovalFlowReason;
import com.zl.d73.approval.flow.ApprovalFlowResult;
import com.zl.d73.common.ResultCode;
import com.zl.d73.flow.ApprovalFlowFixtures;
import com.zl.d73.flow.ApprovalFlowSourceScan;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 越权拦截单测（Q 面）：对应验收项「无权限批准」。
 *
 * <p>判据不只看返回码，还看<b>副作用面</b>：越权必须做到「端口零调用、状态机零事件、
 * 链态零位移」，同时账上留下一行可归责的 DENIED 记录——拦下但查不到人，
 * 与没拦下同样不可接受。</p>
 */
@DisplayName("越权拦截与归责留痕（Q）")
class ApprovalAuthorityTest {

    @Test
    @DisplayName("Q-01 普通用户裁决：UNAUTHORIZED，端口零调用，状态机零事件")
    void userCannotDecide() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        ApprovalFlowResult r = h.decide(TicketApprovalService.ApprovalAction.APPROVE,
                ApprovalFlowFixtures.user(), ApprovalFlowFixtures.T0 + 45L, "我是操作员");

        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_ADMIN_REQUIRED, r.reasonCode());
        assertEquals(ResultCode.APPROVAL_UNAUTHORIZED, r.resultCode());
        assertFalse(r.effective());
        assertEquals(0, h.ports.invocations.size(), "越权必须在端口之前拦下");
        assertEquals(2, h.machine.appliedCount(), "越权必须在端口之前拦下，状态机不推");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain());
        assertFalse(h.suspension().decided());
        assertEquals(1, h.ledger.counters().get("UNAUTHORIZED"));
    }

    @Test
    @DisplayName("Q-02 主体缺失：同样拦下， DENIED 行复用库面 ANONYMOUS／NONE 哨兵")
    void anonymousActorIsDeniedWithSentinels() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        ApprovalFlowResult r = h.decide(TicketApprovalService.ApprovalAction.REJECT, null,
                ApprovalFlowFixtures.T0 + 45L, null);

        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(), r.traceLine());
        ApprovalAuditTrail.Entry row = h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_REJECT);
        assertNotNull(row, "被拒也要留痕");
        assertEquals(TicketApprovalService.ACTOR_ANONYMOUS, row.actorUserId());
        assertEquals(TicketApprovalService.ROLE_NONE, row.actorRole());
        assertEquals(TicketApprovalService.RESULT_DENIED, row.result(), "拒绝行 result 恒为 DENIED");
        assertNull(row.tenantId(), "无主体即无租户锚，禁伪造");
    }

    @Test
    @DisplayName("Q-03 角色是 ADMIN 但无用户名：仍拦下（禁「角色够就放行」）")
    void adminRoleWithoutUserId() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        ApprovalFlowResult r = h.decide(TicketApprovalService.ApprovalAction.APPROVE,
                ApprovalFlowFixtures.adminWithoutUserId(), ApprovalFlowFixtures.T0 + 10L, "空名管理员");
        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(), r.traceLine());
        assertEquals(0, h.ports.approvalCallCount());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain());
        ApprovalAuditTrail.Entry row = h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_APPROVE);
        assertEquals(TicketApprovalService.ACTOR_ANONYMOUS, row.actorUserId(),
                "空白用户名按库面同法归一为 ANONYMOUS");
    }

    @Test
    @DisplayName("Q-04 库面二次防线：内存位过了但端口 DENIED，同样归 UNAUTHORIZED 且不推平面")
    void backendDeniesEvenIfLocalRolePasses() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ports.verdicts.add(new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.DENIED,
                TicketApprovalService.REASON_ADMIN_REQUIRED, null));
        ApprovalFlowResult r = h.approve("服务端另有判据");

        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(), r.traceLine());
        assertEquals(1, h.ports.approvalCallCount(), "这条路径确实过了内存位、到了端口");
        assertEquals(2, h.machine.appliedCount(), "端口拒绝后不得推状态机");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain());
        assertFalse(h.suspension().decided());
        assertEquals(2, h.rows().size(), "SUSPEND＋被拒 APPROVE 行");
        assertEquals(TicketApprovalService.RESULT_DENIED,
                h.rows().get(1).result());
    }

    @Test
    @DisplayName("Q-05 越权不消耗时限：拦下后合法管理员仍可批成")
    void denialDoesNotBurnTheSuspension() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.decide(TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.user(),
                ApprovalFlowFixtures.T0 + 10L, "先试一把");
        ApprovalFlowResult later = h.decide(TicketApprovalService.ApprovalAction.APPROVE,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 20L, "管理员来批");

        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, later.outcome(), later.traceLine());
        assertEquals(WorkflowStatus.APPROVED, h.chain());
        assertEquals(1, h.ledger.counters().get("UNAUTHORIZED"));
        assertEquals(1, h.ledger.counters().get("APPROVED"));
        assertFalse(h.suspension().expiredAt(ApprovalFlowFixtures.T0 + 20L));
    }

    @Test
    @DisplayName("Q-06 拒绝行记当前态而非目标态（未发生流转不可写成流转）")
    void deniedRowKeepsCurrentStatus() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.decide(TicketApprovalService.ApprovalAction.REJECT, ApprovalFlowFixtures.user(),
                ApprovalFlowFixtures.T0 + 5L, null);
        ApprovalAuditTrail.Entry row = h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_REJECT);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL.name(), row.fromStatus());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL.name(), row.toStatus(),
                "被拒时目标态写原态，与库面 to_status 注记同法");
        assertNotEquals(WorkflowStatus.REJECTED_BY_APPROVER.name(), row.toStatus());
    }

    @Test
    @DisplayName("Q-07 挂起人与裁决人分开记账（禁互相顶名）")
    void operatorAndDeciderAreSeparate() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.decide(TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.user(),
                ApprovalFlowFixtures.T0 + 5L, null);
        ApprovalAuditTrail.Entry suspend = h.trail.ofAction(ApprovalAuditTrail.ACTION_SUSPEND).get(0);
        ApprovalAuditTrail.Entry denied = h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_APPROVE);
        assertEquals("U-ADMIN-D73FLOW", suspend.actorUserId(), "挂起人＝登记时的操作者");
        assertEquals("U-USER-D73FLOW", denied.actorUserId(), "拒绝行＝第二次动作的发起者");
        assertNotEquals(suspend.actorUserId(), denied.actorUserId());
        assertEquals("ADMIN", suspend.actorRole());
        assertEquals("USER", denied.actorRole());
        assertEquals("T-ONE", suspend.tenantId(), "租户锚随主体走");
    }

    @Test
    @DisplayName("Q-08 恢复段同样要管理员：非 admin 恢复零副作用（端口、账、平面都不动）")
    void resumeRequiresAdmin() {
        // 端口 BACKEND_FAIL ＝「裁决没生效」，不构成欠账；欠账只能由「已生效但平面推不动」产生。
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.breakWrites(true);
        h.approve("先失败一次制造欠账");
        assertTrue(h.suspension().awaitingResume());
        int rows = h.trail.size();
        ApprovalFlowResult r = h.resume(ApprovalFlowFixtures.user(), ApprovalFlowFixtures.T0 + 70L);

        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(), r.traceLine());
        assertEquals(rows, h.trail.size(), "恢复段的越权不留新行（无裁决动作可归责）");
        assertEquals(1, h.ports.approvalCallCount(), "越权恢复不得追加端口调用");
        assertTrue(h.suspension().awaitingResume(), "欠账仍在，等管理员来恢复");
        assertEquals(2, h.machine.appliedCount(), "越权恢复不推状态机");
    }

    @Test
    @DisplayName("Q-09 重试续办要管理员：非 admin 时续办桩零调用")
    void retryFollowUpRequiresAdmin() {
        ApprovalFlowFixtures.ScriptedFollowUp fu = new ApprovalFlowFixtures.ScriptedFollowUp();
        fu.succeed("FT-D73FLOW-OK");
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness(fu);
        h.suspend();
        h.approve("放行");
        int calls = h.followUp.callCount();
        ApprovalFlowResult r = h.ledger.retryFollowUp(h.suspensionId, ApprovalFlowFixtures.user(),
                ApprovalFlowFixtures.T0 + 80L);

        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(), r.traceLine());
        assertEquals(calls, h.followUp.callCount(), "越权不得触发任何业务动作");
    }

    @Test
    @DisplayName("Q-10 哨兵字面全部复用库面常量，本代不自造第二套")
    void sentinelsComeFromExistingService() {
        assertEquals("ANONYMOUS", TicketApprovalService.ACTOR_ANONYMOUS);
        assertEquals("NONE", TicketApprovalService.ROLE_NONE);
        assertEquals("ABSENT", TicketApprovalService.STATUS_ABSENT);
        assertEquals(4031, ApprovalFlowOutcome.UNAUTHORIZED.resultCode().getCode(),
                "码值仍取自既有 ResultCode 枚举，本代不得新增码位");
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.decide(TicketApprovalService.ApprovalAction.APPROVE, null, ApprovalFlowFixtures.T0 + 1L, null);
        assertTrue(h.trail.headerExport().contains("actor_role"), "导出列名与建表一致");
        assertEquals(ApprovalAuditTrail.DDL_COLUMNS.size(),
                ApprovalFlowSourceScan.ddlBusinessColumns().size(),
                "列集合须与建表文件逐一对上");
    }
}
