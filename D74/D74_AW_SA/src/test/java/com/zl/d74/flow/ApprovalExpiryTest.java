package com.zl.d74.flow;

import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.approval.flow.ApprovalAuditTrail;
import com.zl.d74.approval.flow.ApprovalFlowOutcome;
import com.zl.d74.approval.flow.ApprovalFlowReason;
import com.zl.d74.approval.flow.ApprovalFlowResult;
import com.zl.d74.common.ResultCode;
import com.zl.d74.flow.ApprovalFlowFixtures;
import com.zl.d74.tool.draft.TicketDraftStatus;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 审批过期单测（E 面）：对应验收项「审批过期」。
 *
 * <p>过期判据<b>只有一处</b>：直接调 {@link TicketDraftStatus#expiredAt} ——与库面同一方法、
 * 同一状态位，故本代的「过期」不可能与草稿表的过期口径分家。边界语义随库面为
 * <b>闭区间取真</b>（{@code 经过秒数 >= ttl} 即过期），本面把边界钉死。</p>
 */
@DisplayName("审批时限与过期拦下（E）")
class ApprovalExpiryTest {

    @Test
    @DisplayName("E-01 时限内最后一秒仍可裁决：TTL−1 不过期")
    void lastSecondInsideTtl() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessWithTtl(600L);
        h.suspend();
        assertFalse(h.suspension().expiredAt(ApprovalFlowFixtures.T0 + 599L));
        assertTrue(h.approve("卡点放行").effective());
        assertEquals(WorkflowStatus.APPROVED, h.chain());
        assertEquals(1, h.ports.approvalCallCount());
    }

    @Test
    @DisplayName("E-02 边界即过期：TTL 整点落 EXPIRED（闭区间取真，与库面同法）")
    void boundaryIsExpired() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessWithTtl(600L);
        h.suspend();
        assertTrue(h.suspension().expiredAt(ApprovalFlowFixtures.T0 + 600L),
                "经过秒数等于时限即判过期，禁本代自创开区间");
        ApprovalFlowResult r = h.decide(TicketApprovalService.ApprovalAction.APPROVE,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 600L, "踩线批准");

        assertEquals(ApprovalFlowOutcome.EXPIRED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_DRAFT_EXPIRED, r.reasonCode());
        assertEquals(ResultCode.TICKET_DRAFT_EXPIRED, r.resultCode());
        assertEquals(4091, r.codeValue());
    }

    @Test
    @DisplayName("E-03 过期拦在端口之前：库面即使会给 ALLOWED 也不会被调用")
    void expiryShortCircuitsPort() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessWithTtl(60L);
        h.suspend();
        h.ports.fallback = new WorkflowPorts.ApprovalResult(WorkflowPorts.ApprovalVerdict.ALLOWED,
                "SUCCESS", "AA-MUST-NOT-BE-CALLED");
        ApprovalFlowResult r = h.decide(TicketApprovalService.ApprovalAction.REJECT,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 61L, null);

        assertEquals(ApprovalFlowOutcome.EXPIRED, r.outcome(), r.traceLine());
        assertEquals(0, h.ports.invocations.size(), "过期必须在端口之前拦下");
        assertEquals(2, h.machine.appliedCount(), "过期不推状态机（登记 v0＋SUSPEND 之后无新写入）");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.plane());
        assertFalse(h.suspension().decided());
    }

    @Test
    @DisplayName("E-04 判据与库面同源：同参直调结果逐一相等（含默认 86400）")
    void expiryPredicateSharesSource() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        long[] probes = {ApprovalFlowFixtures.T0, ApprovalFlowFixtures.T0 + 1L,
                ApprovalFlowFixtures.T0 + ApprovalFlowFixtures.TTL_YML - 1L,
                ApprovalFlowFixtures.T0 + ApprovalFlowFixtures.TTL_YML,
                ApprovalFlowFixtures.T0 + ApprovalFlowFixtures.TTL_YML + 1L};
        for (long now : probes) {
            boolean mine = h.suspension().expiredAt(now);
            boolean theirs = TicketDraftStatus.PENDING_APPROVAL.expiredAt(
                    Instant.ofEpochSecond(ApprovalFlowFixtures.T0),
                    ApprovalFlowFixtures.TTL_YML, Instant.ofEpochSecond(now));
            assertEquals(theirs, mine, "now=" + now + " 处与库面判据不一致");
        }
        assertEquals(TicketDraftStatus.PENDING_APPROVAL.expiredAt(
                        Instant.ofEpochSecond(ApprovalFlowFixtures.T0), 86_400L,
                        Instant.ofEpochSecond(ApprovalFlowFixtures.T0 + 86_400L)),
                h.suspension().expiredAt(ApprovalFlowFixtures.T0 + ApprovalFlowFixtures.TTL_YML));
    }

    @Test
    @DisplayName("E-05 过期留 DENIED 行且记当前态，原因码用库面继承字面")
    void expiryLeavesDeniedRow() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessWithTtl(30L);
        h.suspend();
        h.decide(TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 31L, "过期后补批");
        ApprovalAuditTrail.Entry row = h.trail.lastOf(ApprovalFlowFixtures.DRAFT,
                ApprovalAuditTrail.ACTION_APPROVE);
        assertEquals(TicketApprovalService.RESULT_DENIED, row.result());
        assertEquals(TicketApprovalService.REASON_DRAFT_EXPIRED, row.reasonCode(),
                "继承位必须逐字等于库面常量，禁自拼字符串");
        assertEquals(ApprovalFlowReason.REASON_DRAFT_EXPIRED, row.reasonCode());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL.name(), row.fromStatus());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL.name(), row.toStatus());
        assertEquals(1, h.ledger.counters().get("EXPIRED"));
        assertTrue(h.trail.tableExport().contains(row.reasonCode()));
    }

    @Test
    @DisplayName("E-06 过期不自动出册：挂起仍在册，恢复段无事可做（清理另属运维动作）")
    void expiredStaysRegistered() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessWithTtl(30L);
        h.suspend();
        h.decide(TicketApprovalService.ApprovalAction.REJECT, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 99L, null);
        assertEquals(1, h.liveCount(), "过期不等于删除登记");
        ApprovalFlowResult r = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 100L);
        assertEquals(ApprovalFlowOutcome.NOTHING_TO_RESUME, r.outcome(), r.traceLine());
        assertEquals(0, h.suspension().resumeAttempts(), "无欠账即无推进失败计数");
    }

    @Test
    @DisplayName("E-07 时限来自装配：ttl 短与默认长同时钟下结论相反")
    void ttlComesFromAssembly() {
        ApprovalFlowFixtures.Harness shortTtl = ApprovalFlowFixtures.harnessWithTtl(120L);
        shortTtl.suspend();
        ApprovalFlowFixtures.Harness longTtl = ApprovalFlowFixtures.suspended();
        assertEquals(120L, shortTtl.ledger.ttlSeconds());
        assertEquals(ApprovalFlowFixtures.TTL_YML, longTtl.ledger.ttlSeconds());
        assertEquals(longTtl.ledger.resumeTtlSeconds(), ApprovalFlowFixtures.TTL_YML);
        assertTrue(shortTtl.suspension().expiredAt(ApprovalFlowFixtures.T0 + 300L));
        assertFalse(longTtl.suspension().expiredAt(ApprovalFlowFixtures.T0 + 300L));
        assertEquals(ApprovalFlowOutcome.EXPIRED,
                shortTtl.decide(TicketApprovalService.ApprovalAction.APPROVE,
                        ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 300L, null).outcome());
        assertTrue(longTtl.approve("同一时刻另一笔仍可批").effective());
    }

    @Test
    @DisplayName("E-08 判定序证据：非管理员＋已过期时先落越权（权限位在时限位之前）")
    void authorityPrecedesExpiry() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessWithTtl(10L);
        h.suspend();
        ApprovalFlowResult r = h.decide(TicketApprovalService.ApprovalAction.APPROVE,
                ApprovalFlowFixtures.user(), ApprovalFlowFixtures.T0 + 999L, null);
        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(),
                "若此处落 EXPIRED 说明判定序被改动");
        assertEquals(ApprovalFlowReason.REASON_ADMIN_REQUIRED, r.reasonCode());
        assertEquals(0, h.ledger.counters().get("EXPIRED"));
    }

    @Test
    @DisplayName("E-09 时钟纪律：过期判定不接受非正时钟，也不接受 null")
    void expiryRejectsBadClock() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        assertThrows(IllegalArgumentException.class, () -> h.suspension().expiredAt(0L));
        assertThrows(IllegalArgumentException.class, () -> h.suspension().expiredAt(-5L));
        assertThrows(IllegalArgumentException.class, () -> h.ledger.decide(h.suspensionId,
                TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.admin(), 0L, "x"));
        assertEquals(1, h.rows().size(), "三次非法时钟调用都不留新账行");
    }

    @Test
    @DisplayName("E-10 非待办态永不过期：本代固定按 PENDING_APPROVAL 位判，故链态一改即失配")
    void expiredOnlyAppliesToPendingApproval() {
        assertTrue(TicketDraftStatus.PENDING_APPROVAL.expiredAt(
                Instant.ofEpochSecond(1L), 1L, Instant.ofEpochSecond(10L)));
        assertFalse(TicketDraftStatus.APPROVED.expiredAt(
                Instant.ofEpochSecond(1L), 1L, Instant.ofEpochSecond(10L)),
                "库面对终态一律不判过期，本代据此把挂起绑定在待办位上");
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessWithTtl(600L);
        h.suspend();
        assertTrue(h.approve("放行").effective(), "TTL−60 内批准应成立（边界为闭区间取真）");
        assertEquals(WorkflowStatus.APPROVED, h.chain());
        assertEquals(ApprovalFlowOutcome.DUPLICATE_DECISION,
                h.decide(TicketApprovalService.ApprovalAction.REJECT, ApprovalFlowFixtures.admin(),
                        ApprovalFlowFixtures.T0 + 10_000L, "过期后想翻案").outcome(),
                "已裁决项先落重复判定，时限位不再参与结论（判定序：decided 早于 expired）");
        assertEquals(0, h.ledger.counters().get("EXPIRED"));
        assertTrue(h.suspension().closed());
    }
}
