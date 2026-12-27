package com.zl.d74.flow;

import com.zl.d74.approval.TicketApprovalService;
// D74 修复：同包空壳件 ApprovalSuspensionProbe.java 会遮蔽通配 import 的按需查找（javac 报「文件不包含类」），
// 故此处用单类型 import 显式指向 approval.flow 侧的真桥（骨架 G-14 已把空壳钉为在册事实）。
// 与 ApprovalFlowEndToEndTest L5 的 S-1 修复同法：单类型导入优先于同包按需查找，通配形（*）不享有该优先级。
import com.zl.d74.approval.flow.ApprovalSuspensionProbe;
import com.zl.d74.approval.flow.*;
import com.zl.d74.common.ResultCode;
import com.zl.d74.flow.ApprovalFlowFixtures;
import com.zl.d74.statemachine.ExecutionRecord;
import com.zl.d74.workflow.WorkflowRun;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 挂起登记与幂等单测（S 面）。
 *
 * <p>对应需求「工单草稿进入人工审批后<b>暂停</b>」：暂停不是一句日志，而是
 * 「链态＋状态机记录＋挂起登记＋审计行」四件同时成立，且重复登记不会造出第二个待办。</p>
 */
@DisplayName("挂起登记与幂等（S）")
class ApprovalSuspendTest {

    @Test
    @DisplayName("S-01 挂起成功：链态、平面态、账行、在册位四件同时成立")
    void suspendHappy() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        ApprovalFlowResult r = h.suspend();

        assertEquals(ApprovalFlowOutcome.SUSPENDED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowResult.ApprovalFlowPhase.SUSPEND, r.phase(), r.traceLine());
        assertTrue(r.effective(), "挂起成功必须记为生效: " + r.traceLine());
        assertTrue(r.accepted(), r.traceLine());
        assertEquals(ResultCode.SUCCESS, r.resultCode(), "生效结论复用既有 200");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.chain(), "链必须停在待办位");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, h.plane(), "状态机平面必须同步到待办位");
        assertTrue(r.planesAligned(), "两平面同源才叫暂停成功");
        assertEquals(1, h.liveCount(), "在册挂起应为 1");
        assertEquals(List.of(ApprovalAuditTrail.ACTION_SUSPEND), h.actions(),
                "挂起段只应留下一条 SUSPEND 审计行");
        ApprovalAuditTrail.Entry row = h.rows().get(0);
        assertEquals(TicketApprovalService.RESULT_ALLOWED, row.result(), "成功行 result=ALLOWED");
        assertNull(row.reasonCode(), "成功行不留原因码");
        assertEquals(ApprovalFlowFixtures.INSTANCE, h.suspension().instanceId());
    }

    @Test
    @DisplayName("S-02 挂起段零端口：暂停本身不碰库面，也不碰其余四个端口方法")
    void suspendCallsNoPort() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        assertEquals(0, h.ports.invocations.size(),
                "挂起段不得调用任何端口方法，实为 " + h.ports.invocations);
        assertTrue(h.portsOnlyApproval(), "端口只允许被裁决调用");
        assertEquals(0, h.ports.approvalCallCount(), "挂起段裁决端口零调用");
        assertTrue(h.ledger.selfCheck().isEmpty(), "挂起后三平面必须已对齐");
        assertEquals(0, h.ledger.divergenceCount());
    }

    @Test
    @DisplayName("S-03 重复挂起落幂等：同标识、不增在册位、不增账行、平面只一次 SUSPEND")
    void duplicateSuspendIsIdempotent() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        String first = h.suspensionId;
        ApprovalFlowResult again = h.ledger.suspend(h.run, ApprovalFlowFixtures.DRAFT,
                ApprovalFlowFixtures.SESSION, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 5L);

        assertEquals(ApprovalFlowOutcome.ALREADY_SUSPENDED, again.outcome(), again.traceLine());
        assertFalse(again.effective(), "幂等命中不得记为第二次生效");
        assertEquals(ResultCode.SUCCESS, again.resultCode(), "幂等不是失败，仍复用 200");
        assertEquals(first, again.suspensionId(), "挂起标识必须由锚点派生，禁二次生成");
        assertEquals(1, h.liveCount(), "重复挂起不得增加在册位");
        assertEquals(1, h.rows().size(), "重复挂起不得追加审计行");
        assertEquals(2, h.machine.appliedCount(), "生效写入＝登记 v0 ＋一次 SUSPEND，重复挂起不再追加");
        assertEquals(0, h.ports.invocations.size(), "幂等命中同样零端口");
    }

    @Test
    @DisplayName("S-04 计数表零命中也列全：SUSPEND 与 SUSPEND_DUPLICATE 各 1")
    void duplicateCounterRecorded() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        h.ledger.suspend(h.run, ApprovalFlowFixtures.DRAFT, ApprovalFlowFixtures.SESSION,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 9L);
        assertEquals(1, h.ledger.counters().get("SUSPEND"), "首次挂起计数 1");
        assertEquals(1, h.ledger.counters().get("SUSPEND_DUPLICATE"));
        assertEquals(1, h.ledger.counters().get("LIVE_SUSPENSIONS"));
        assertEquals(1, h.ledger.counters().get("AUDIT_ROWS"));
        assertEquals(0, h.ledger.counters().get("APPROVED"), "零命中也必须出现在计数表里");
        assertEquals(17, h.ledger.counters().size(), "计数位共 17 项，少一项即口径漏了");
    }

    @Test
    @DisplayName("S-05 草稿锚不同则挂起独立：两个锚两个标识，各记各账")
    void differentDraftIsSeparate() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        ApprovalFlowResult other = h.ledger.suspend(h.run, "TD-D74FLOW0002",
                ApprovalFlowFixtures.SESSION, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 3L);
        assertEquals(ApprovalFlowOutcome.SUSPENDED, other.outcome(), other.traceLine());
        assertNotEquals(h.suspensionId, other.suspensionId(), "不同草稿锚必须派生不同挂起标识");
        assertEquals(2, h.liveCount());
        assertEquals(2, h.trail.size(), "各锚各记一行");
        assertEquals(1, h.trail.ofDraft(ApprovalFlowFixtures.DRAFT).size());
        assertEquals(1, h.trail.ofDraft("TD-D74FLOW0002").size());
        // 平面记录 SR- 由链实例派生（一笔链只有一条平面记录），故第二笔锚共用同一条：
        // 生效写入仍＝登记 v0＋SUSPEND＝2；两笔锚的差异体现在挂起标识与审计行上。
        assertEquals(2, h.machine.appliedCount(), "同实例共用平面记录，不因换草稿锚重复推平面");
        assertEquals(h.suspension().recordId(),
                h.suspensionOf(other.suspensionId()).recordId(), "同链实例＝同平面记录");
        assertNotEquals(h.suspension().suspensionId(), other.suspensionId());
    }

    @Test
    @DisplayName("S-06 链未挂起在待办位：拒登记，且零账行零端口零在册")
    void chainNotAwaitingIsRejected() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        WorkflowRun idle = ApprovalFlowFixtures.inProgressRun("D74W-FLOW-IDLE");
        ApprovalFlowResult r = h.ledger.suspend(idle, ApprovalFlowFixtures.DRAFT,
                ApprovalFlowFixtures.SESSION, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0);

        assertEquals(ApprovalFlowOutcome.SUSPEND_REJECTED_STATE, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_SOURCE_STATE_INVALID, r.reasonCode(), r.traceLine());
        assertFalse(r.effective());
        assertEquals(ResultCode.TICKET_DRAFT_CONFLICT, r.resultCode(), "冲突类落既有 4090");
        assertEquals(4090, r.codeValue());
        assertEquals(0, h.trail.size(), "拒绝位在第 4，账上不留任何行");
        assertEquals(0, h.ports.invocations.size(), "拒绝位零端口调用");
        assertEquals(0, h.liveCount(), "被拒的挂起不得占在册位");
        assertNull(r.suspensionId(), "未登记成功不得发标识");
    }

    @Test
    @DisplayName("S-07 链已终态：同样拒登记（终态不可再挂人）")
    void terminalChainIsRejected() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        WorkflowRun done = ApprovalFlowFixtures.terminalRun("D74W-FLOW-DONE");
        ApprovalFlowResult r = h.ledger.suspend(done, ApprovalFlowFixtures.DRAFT,
                ApprovalFlowFixtures.SESSION, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0);
        assertEquals(ApprovalFlowOutcome.SUSPEND_REJECTED_STATE, r.outcome(), r.traceLine());
        assertEquals(WorkflowStatus.ANSWERED, r.chainStatus());
        assertEquals(0, h.liveCount());
        assertEquals(0, h.trail.size());
    }

    @Test
    @DisplayName("S-08 操作者缺失：UNAUTHORIZED 且零端口零账行（无主体可记，禁伪造主体）")
    void suspendWithoutOperator() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        ApprovalFlowResult r = h.ledger.suspend(h.run, ApprovalFlowFixtures.DRAFT,
                ApprovalFlowFixtures.SESSION, null, ApprovalFlowFixtures.T0);

        assertEquals(ApprovalFlowOutcome.UNAUTHORIZED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_CONTEXT_MISSING, r.reasonCode());
        assertEquals(ResultCode.APPROVAL_UNAUTHORIZED, r.resultCode(), "越权类落既有 4031");
        assertFalse(r.effective());
        assertEquals(0, h.trail.size());
        assertEquals(0, h.ports.invocations.size());
        assertEquals(0, h.liveCount());
        assertEquals(1, h.ledger.counters().get("UNAUTHORIZED"));
    }

    @Test
    @DisplayName("S-09 入参纪律：草稿锚空、时钟非正、链为空皆直接拒绝")
    void suspendRejectsBadInput() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        assertThrows(IllegalArgumentException.class, () -> h.ledger.suspend(h.run, "  ",
                ApprovalFlowFixtures.SESSION, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0), "空草稿锚必须拒");
        assertThrows(IllegalArgumentException.class, () -> h.ledger.suspend(h.run,
                ApprovalFlowFixtures.DRAFT, ApprovalFlowFixtures.SESSION,
                ApprovalFlowFixtures.admin(), 0L), "非正时钟必须拒（禁回落系统时钟）");
        assertThrows(NullPointerException.class, () -> h.ledger.suspend(null,
                ApprovalFlowFixtures.DRAFT, ApprovalFlowFixtures.SESSION,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0), "空链必须拒");
        assertEquals(0, h.liveCount(), "三次拒绝都不留在册位");
        assertEquals(0, h.trail.size());
    }

    @Test
    @DisplayName("S-10 挂起绑定三锚：链实例、状态机记录、草稿与会话，缺一不可")
    void suspensionBindsAllAnchors() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        ApprovalSuspension s = h.suspension();
        assertNotNull(s);
        assertEquals(ApprovalFlowFixtures.INSTANCE, s.instanceId());
        assertEquals(ApprovalFlowFixtures.DRAFT, s.draftId());
        assertEquals(ApprovalFlowFixtures.SESSION, s.sessionId());
        assertEquals("U-ADMIN-D74FLOW", s.operatorUserId());
        assertEquals("ADMIN", s.operatorRole());
        assertEquals(ApprovalFlowFixtures.T0, s.suspendedAtEpochSecond());
        assertEquals(ApprovalFlowFixtures.TTL_YML, s.ttlSeconds(), "时限来自装配而非硬编码");
        assertEquals(ApprovalFlowLedger.AUDIT_ROWS_PER_CYCLE, s.reservedAuditRows());
        ExecutionRecord record = h.machine.current(s.recordId()).orElseThrow();
        assertEquals("FLOW|" + ApprovalFlowFixtures.INSTANCE, record.runId(),
                "记录必须挂在本代编排件的运行锚下，禁与引擎 runId 混用");
        assertSame(h.run, ApprovalSuspensionProbe.runRef(s), "挂起必须直接绑定链实例，禁靠标识反查");
        assertEquals(ApprovalSuspension.STATE_SUSPENDED, s.state());
        assertFalse(s.decided());
        assertFalse(s.awaitingResume(), "正常挂起无欠账");
        assertFalse(s.closed(), "未裁决不得称闭合");
        assertTrue(s.aligned(WorkflowStatus.AWAITING_APPROVAL, WorkflowStatus.AWAITING_APPROVAL));
    }

    @Test
    @DisplayName("S-11 账满即拒新挂起：不留半成品在册位，原因码为 AUDIT_OVERFLOW")
    void trailFullRefusesSuspend() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        for (int i = 0; i < ApprovalAuditTrail.MAX_ENTRIES; i++) {
            h.trail.append(new ApprovalAuditTrail.AuditIntent("TD-D74FILLER" + i, null,
                    ApprovalAuditTrail.ACTION_SUSPEND, WorkflowStatus.AWAITING_APPROVAL.name(),
                    WorkflowStatus.AWAITING_APPROVAL.name(),
                    TicketApprovalService.RESULT_ALLOWED, null, ApprovalFlowFixtures.admin(),
                    ApprovalFlowFixtures.T0 + i));
        }
        assertEquals(ApprovalAuditTrail.MAX_ENTRIES, h.trail.size());
        ApprovalFlowResult r = h.ledger.suspend(h.run, ApprovalFlowFixtures.DRAFT,
                ApprovalFlowFixtures.SESSION, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0);

        assertEquals(ApprovalFlowOutcome.ADVANCE_FAILED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFlowReason.REASON_AUDIT_OVERFLOW, r.reasonCode());
        assertEquals(0, h.ports.invocations.size(), "容量不足必须在调端口之前拦下");
        assertEquals(0, h.liveCount(), "被拒挂起须从在册位回滚");
        assertTrue(r.note().startsWith("TRAIL="), "注记须带账容量现场: " + r.note());
        assertEquals(1, h.ledger.counters().get("ADVANCE_FAILED"));
    }

    @Test
    @DisplayName("S-12 挂起审计行如实记「未发生流转」：from 与 to 同为待办位")
    void suspendRowRecordsNoTransition() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.suspended();
        ApprovalAuditTrail.Entry row = h.rows().get(0);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL.name(), row.fromStatus());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL.name(), row.toStatus(),
                "链进入本件前已在待办位，若记成 IN_PROGRESS->AWAITING_APPROVAL 即为伪造流转");
        assertEquals("AA-", row.auditId().substring(0, 3), "审计标识前缀固定");
        assertEquals(1L, row.seq(), "序号自 1 起，与库面自增主键同为物理序");
        assertEquals(ApprovalAuditTrail.DDL_COLUMNS.size() + 1, row.toRow().size(),
                "导出行＝库列加 seq");
    }
}
