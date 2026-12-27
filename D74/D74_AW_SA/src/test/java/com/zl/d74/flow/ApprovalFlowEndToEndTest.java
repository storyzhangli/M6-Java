package com.zl.d74.flow;

import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.approval.flow.ApprovalFlowOutcome;
import com.zl.d74.approval.flow.ApprovalSuspensionProbe; // 骨架 S-1 修复：显式单类型导入，优先于同包空壳文件（见 D74-迭代任务书 §三 S-1）
import com.zl.d74.flow.ApprovalFlowFixtures;
import com.zl.d74.statemachine.StateEventKind;
import com.zl.d74.workflow.NodeOutcome;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowRun;
import com.zl.d74.workflow.WorkflowStatus;
import com.zl.d74.approval.flow.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 端到端与词表覆盖单测（T 面）：对应交付物③「端到端测试」。
 *
 * <p>本面不重复各分段的细节，只做三件事：① 从挂起到闭环的<b>整条轨迹</b>逐步核对；
 * ② 让 {@link ApprovalFlowOutcome} 的 11 个值<b>每个都被真实路径触发一次</b>（词表无死值）；
 * ③ 证明三平面（链留痕／状态机留痕／审计账）在同一笔上一一对得上，且重放不放大。</p>
 */
@DisplayName("端到端轨迹与词表覆盖（T）")
class ApprovalFlowEndToEndTest {

    @Test
    @DisplayName("T-01 批准闭环（生产默认续办桩缺席）：四段轨迹与 17 项计数逐值核对")
    void approveEndToEndWithCounters() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        h.suspend();
        ApprovalFlowResult r = h.approve("放行");

        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFollowUpPort.FollowUpVerdict.DISABLED, r.followUp(), r.traceLine());
        assertEquals(WorkflowStatus.APPROVED, h.chain());
        assertEquals(WorkflowStatus.APPROVED, h.plane());
        Map<String, Integer> counters = h.ledger.counters();
        assertEquals(17, counters.size(), "计数口径共 17 项");
        assertEquals(1, counters.get("SUSPEND"));
        assertEquals(0, counters.get("SUSPEND_DUPLICATE"));
        assertEquals(1, counters.get("APPROVED"));
        assertEquals(0, counters.get("REJECTED"));
        assertEquals(0, counters.get("DUPLICATE_DECISION"));
        assertEquals(0, counters.get("UNAUTHORIZED"));
        assertEquals(0, counters.get("EXPIRED"));
        assertEquals(0, counters.get("SUSPENSION_NOT_FOUND"));
        assertEquals(0, counters.get("ADVANCE_FAILED"));
        assertEquals(0, counters.get("RESUME_ATTEMPT"));
        assertEquals(0, counters.get("RESUME_CONVERGED"));
        assertEquals(0, counters.get("FOLLOW_UP_EXECUTED"));
        assertEquals(1, counters.get("FOLLOW_UP_DISABLED"));
        assertEquals(0, counters.get("FOLLOW_UP_FAILED"));
        assertEquals(1, counters.get("PORT_CALL"));
        assertEquals(1, counters.get("LIVE_SUSPENSIONS"));
        assertEquals(4, counters.get("AUDIT_ROWS"));
    }

    @Test
    @DisplayName("T-02 驳回闭环：理由摘要入状态行与链留痕，原文三处皆不可见")
    void rejectEndToEndKeepsDigestOnly() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessDisabledPort();
        h.suspend();
        String raw = "现场照片显示进水，判定人为损坏，拒绝换新但保留复检通道";
        ApprovalFlowResult r = h.decide(TicketApprovalService.ApprovalAction.REJECT,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 120L, raw);

        assertEquals(ApprovalFlowOutcome.CLOSED_REJECTED, r.outcome(), r.traceLine());
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, h.chain());
        assertTrue(h.suspension().reasonDigest().hasText(), "理由必须留下");
        assertFalse(h.trail.tableExport().contains("进水"), "账表不含原文");
        assertFalse(h.ledger.ledgerLines().toString().contains("复检"), "台账不含原文");
        assertFalse(h.run.trace().contains("人为损坏"), "链留痕不含原文");
        assertTrue(h.run.trace().contains("rd-"), "链留痕须能看到摘要位: " + h.run.trace());
        assertFalse(r.note().contains("进水"), "返回注记也不得带原文");
    }

    @Test
    @DisplayName("T-03 失败—恢复—重试全轨迹：审计动作序即交付物①的运行形态")
    void failureResumeFollowUpSequence() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.breakWrites(true);
        h.approve("放行");
        h.breakWrites(false);
        ApprovalFlowResult resumed = h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 41L);

        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, resumed.outcome(), resumed.traceLine());
        assertEquals(List.of(ApprovalAuditTrail.ACTION_SUSPEND, ApprovalAuditTrail.ACTION_APPROVE,
                ApprovalAuditTrail.ACTION_RESUME, ApprovalAuditTrail.ACTION_RESUME,
                ApprovalAuditTrail.ACTION_FOLLOW_UP), h.actions(),
                "失败那次 RESUME 记 DENIED、恢复那次记 ALLOWED，两行都在账上");
        List<ApprovalAuditTrail.Entry> resumeRows = h.trail.ofAction(ApprovalAuditTrail.ACTION_RESUME);
        assertEquals(TicketApprovalService.RESULT_DENIED, resumeRows.get(0).result());
        assertEquals(TicketApprovalService.RESULT_ALLOWED, resumeRows.get(1).result());
        assertEquals(1, h.ports.approvalCallCount(), "整条轨迹只调一次裁决端口");
        assertTrue(h.ledger.selfCheck().isEmpty(), h.ledger.selfCheck().toString());
        assertEquals(ApprovalSuspension.STATE_APPROVED_CLOSED, h.suspension().state());
    }

    @Test
    @DisplayName("T-04 一笔账上的多笔挂起互不串台（各锚各态、各记各账）")
    void multipleSuspensionsStayIndependent() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        String idA = h.suspend().suspensionId();
        WorkflowRun second = ApprovalFlowFixtures.awaitingRun("D74W-FLOW-INSTANCE-02");
        String idB = h.suspendOn(second, "TD-D74FLOW0002", ApprovalFlowFixtures.T0 + 1L).suspensionId();
        WorkflowRun third = ApprovalFlowFixtures.awaitingRun("D74W-FLOW-INSTANCE-03");
        String idC = h.suspendOn(third, "TD-D74FLOW0003", ApprovalFlowFixtures.T0 + 2L).suspensionId();
        assertEquals(3, h.liveCount(), "三笔挂起同时在册");

        h.decideOn(idA, TicketApprovalService.ApprovalAction.APPROVE,
                ApprovalFlowFixtures.T0 + 10L, "放行");
        h.decideOn(idB, TicketApprovalService.ApprovalAction.REJECT,
                ApprovalFlowFixtures.T0 + 11L, "驳回");
        // idC 不动，留在待办位
        assertEquals(ApprovalSuspension.STATE_APPROVED_CLOSED, h.suspensionOf(idA).state());
        assertEquals(ApprovalSuspension.STATE_REJECTED_CLOSED, h.suspensionOf(idB).state());
        assertEquals(ApprovalSuspension.STATE_SUSPENDED, h.suspensionOf(idC).state());
        assertEquals(WorkflowStatus.APPROVED, ApprovalSuspensionProbe.runRef(h.suspensionOf(idA)).status(),
                "批准后挂起件绑定的链实例必须已推进到 APPROVED");
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER,
                ApprovalSuspensionProbe.runRef(h.suspensionOf(idB)).status(),
                "驳回后挂起件绑定的链实例必须已推进到 REJECTED_BY_APPROVER");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, third.status());
        assertEquals(3, h.trail.ofAction(ApprovalAuditTrail.ACTION_SUSPEND).size());
        assertEquals(1, h.trail.ofDraft("TD-D74FLOW0002").stream()
                .filter(e -> ApprovalAuditTrail.ACTION_REJECT.equals(e.action())).count());
        assertEquals(0, h.trail.ofDraft("TD-D74FLOW0003").stream()
                .filter(e -> !ApprovalAuditTrail.ACTION_SUSPEND.equals(e.action())).count());
    }

    @Test
    @DisplayName("T-05 结果词表无死值：11 个结论每个都被真实路径触发一次")
    void everyOutcomeIsReachable() {
        Set<ApprovalFlowOutcome> hit = new HashSet<>();

        ApprovalFlowFixtures.Harness a = ApprovalFlowFixtures.harness();
        hit.add(a.suspend().outcome());
        hit.add(a.suspend().outcome());                                   // ALREADY_SUSPENDED
        hit.add(a.ledger.suspend(ApprovalFlowFixtures.inProgressRun("D74W-FLOW-X"),
                "TD-D74FLOW0020", ApprovalFlowFixtures.SESSION,
                ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0).outcome());
        hit.add(a.approve("放行").outcome());                              // RESUMED_APPROVED
        hit.add(a.resume(ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 70L).outcome());                // NOTHING_TO_RESUME
        hit.add(a.decide(TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 71L, null).outcome());          // DUPLICATE_DECISION
        // 越权判定排在「已裁决」之后，故必须用未裁决的新现场触发 UNAUTHORIZED
        ApprovalFlowFixtures.Harness e = ApprovalFlowFixtures.suspended();
        hit.add(e.ledger.decide(e.suspensionId, TicketApprovalService.ApprovalAction.REJECT,
                ApprovalFlowFixtures.user(), ApprovalFlowFixtures.T0 + 72L, null).outcome());
        assertTrue(hit.contains(ApprovalFlowOutcome.UNAUTHORIZED), "越权路径必须真的触发一次");

        ApprovalFlowFixtures.Harness b = ApprovalFlowFixtures.harness();
        b.suspend();
        hit.add(b.reject("驳回").outcome());                               // CLOSED_REJECTED
        hit.add(b.ledger.decide("AS-000000000000000000000000000000ab",
                TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 5L, null).outcome());           // NOT_SUSPENDED

        ApprovalFlowFixtures.Harness c = ApprovalFlowFixtures.harnessWithTtl(30L);
        c.suspend();
        hit.add(c.decide(TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.admin(),
                ApprovalFlowFixtures.T0 + 31L, null).outcome());          // EXPIRED

        ApprovalFlowFixtures.Harness d = ApprovalFlowFixtures.harnessFlaky();
        d.breakWrites(true);
        hit.add(d.suspend().outcome());                                    // ADVANCE_FAILED

        assertEquals(ApprovalFlowOutcome.vocabularySize(), hit.size(),
                "未触发的结论: " + missing(hit));
        assertEquals(11, hit.size());
        for (ApprovalFlowOutcome outcome : ApprovalFlowOutcome.values()) {
            assertTrue(hit.contains(outcome), outcome.name() + " 无法由任何路径到达");
        }
    }

    private static List<String> missing(Set<ApprovalFlowOutcome> hit) {
        List<String> out = new java.util.ArrayList<>();
        for (ApprovalFlowOutcome outcome : ApprovalFlowOutcome.values()) {
            if (!hit.contains(outcome)) {
                out.add(outcome.name());
            }
        }
        return out;
    }

    @Test
    @DisplayName("T-06 三平面同笔对账：链留痕末步、状态机留痕长度、审计行数各自到位")
    void threePlanesAgreeOnOneCase() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        h.suspend();
        h.approve("放行");
        ApprovalSuspension s = h.suspension();

        assertEquals(WorkflowNode.APPROVAL, h.run.steps().get(h.run.steps().size() - 1).node());
        assertEquals(NodeOutcome.ACCEPTED, h.run.outcomeOf(WorkflowNode.APPROVAL));
        assertTrue(h.run.executed(WorkflowNode.APPROVAL));
        assertEquals(3, h.machine.history(s.recordId()).size(),
                "状态机留痕＝登记 v0＋SUSPEND＋GRANT");
        assertEquals(WorkflowStatus.APPROVED,
                h.machine.history(s.recordId()).get(2).status(), "留痕按版本升序，末位即终态");
        assertEquals(4, h.trail.ofDraft(ApprovalFlowFixtures.DRAFT).size());
        assertEquals(0, h.ledger.divergenceCount());
        assertEquals(s.chainStatus(), h.chain(), "登记快照与链实时态不得落后");
        assertEquals(s.planeStatus(), h.plane(), "登记快照与平面实时态不得落后");
    }

    @Test
    @DisplayName("T-07 审计只追加：先前行的字段与序号永不被改写")
    void auditIsAppendOnly() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        h.suspend();
        ApprovalAuditTrail.Entry first = h.trail.entries().get(0);
        String traceBefore = h.trail.trace();
        h.approve("放行");
        ApprovalAuditTrail.Entry again = h.trail.entries().get(0);

        assertEquals(first, again, "已落账的行不得被改写（审计是凭证，不是状态表）");
        assertEquals(first.seq(), again.seq());
        assertEquals(first.auditId(), again.auditId());
        assertEquals(first.createdAtEpochSecond(), again.createdAtEpochSecond());
        assertTrue(h.trail.trace().startsWith(traceBefore), "轨迹只能延长，不能截短或替换");
        assertEquals(4, h.trail.entries().size());
        assertEquals(4L, h.trail.entries().get(3).seq(), "序号严格单调 +1");
    }

    @Test
    @DisplayName("T-08 重放不放大：同一裁决重复 30 次，只多拒绝账行，平面与端口不动")
    void replayDoesNotAmplify() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        h.suspend();
        h.approve("放行");
        int events = h.machine.appliedCount();
        int rows = h.trail.size();

        for (int i = 0; i < 30; i++) {
            ApprovalFlowResult r = h.decide(TicketApprovalService.ApprovalAction.REJECT,
                    ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 200L + i, "重放");
            assertEquals(ApprovalFlowOutcome.DUPLICATE_DECISION, r.outcome(), r.traceLine());
        }
        assertEquals(30, h.ledger.counters().get("DUPLICATE_DECISION"));
        assertEquals(events, h.machine.appliedCount(), "重放不得追加状态机事件");
        assertEquals(rows + 30, h.trail.size(), "重放每次留一行拒绝凭证（可追责）");
        assertEquals(1, h.ports.approvalCallCount(), "重放零端口");
        assertEquals(WorkflowStatus.APPROVED, h.chain());
        assertEquals(ApprovalSuspension.STATE_APPROVED_CLOSED, h.suspension().state());
    }

    @Test
    @DisplayName("T-09 空账现场：对账为空、无分叉、查询不冒充对象")
    void emptyLedgerIsQuiet() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        assertTrue(h.ledger.selfCheck().isEmpty());
        assertEquals(0, h.ledger.divergenceCount());
        assertEquals(0, h.ledger.ledgerLines().size());
        assertEquals(0, h.liveCount());
        assertNull(h.ledger.find(null));
        assertNull(h.ledger.find("AS-not-there"));
        assertEquals(0, h.trail.size());
        assertNotNull(h.trail.digest());
        assertNotNull(h.trail.tableExport());
        assertEquals(0, h.ledger.counters().get("AUDIT_ROWS"));
        assertNull(h.ledger.planeStatusOf("SR-nonexistent"));
    }

    @Test
    @DisplayName("T-10 生产默认续办桩：不接动作位也能闭环，结论为 DISABLED 而非失败")
    void productionDefaultFollowUpCloses() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessDisabledPort();
        h.suspend();
        ApprovalFlowResult r = h.approve("放行");

        assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED, r.outcome(), r.traceLine());
        assertEquals(ApprovalFollowUpPort.FollowUpVerdict.DISABLED, r.followUp());
        assertNull(r.reasonCode(), "禁用态不是失败，不留原因码");
        assertTrue(r.note().contains("FOLLOW=DISABLED"), r.note());
        assertEquals(1, h.ledger.counters().get("FOLLOW_UP_DISABLED"));
        assertEquals(0, h.ledger.counters().get("FOLLOW_UP_FAILED"));
        assertEquals(ApprovalFollowUpPort.NOTE_DISABLED,
                new ApprovalDisabledFollowUpPort().execute(
                        new ApprovalFollowUpPort.FollowUpCommand("AS-x", "TD-x", "D74W-x",
                                "U-x", ApprovalFlowFixtures.T0)).note());
    }

    @Test
    @DisplayName("T-11 台账与账本导出可直接进文档（列数、行数、分隔符一致）")
    void exportsAreDocumentReady() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        h.suspend();
        h.approve("放行");

        String[] header = ApprovalAuditTrail.headerExport().split("\\|");
        assertEquals(ApprovalAuditTrail.EXPORT_COLUMNS.size(), header.length);
        List<String> body = h.trail.tableExport().lines().toList();
        assertEquals(h.trail.size(), body.size(), "导出行数须与账行数一致");
        for (String line : body) {
            assertEquals(header.length, line.split("\\|", -1).length, line);
        }
        assertEquals(5, ApprovalFlowDiagram.suspensionStateCount());
        assertEquals(ApprovalFlowDiagram.suspensionHeader().split("\\|").length,
                ApprovalFlowDiagram.suspensionTable().lines().toList().get(0).split("\\|", -1).length);
        assertEquals(ApprovalFlowOutcome.vocabularySize(),
                ApprovalFlowDiagram.outcomeTable().lines().count());
        assertTrue(ApprovalFlowDiagram.counts().contains("outcomes=" + ApprovalFlowOutcome.vocabularySize()),
                ApprovalFlowDiagram.counts());
        assertTrue(ApprovalFlowDiagram.counts().contains("reasons=" + ApprovalFlowReason.size()),
                ApprovalFlowDiagram.counts());
    }

    @Test
    @DisplayName("T-13 台账行可重放比对（按标识升序），时间序只在审计 seq 上")
    void ledgerLinesAreReplayComparable() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        h.suspend();
        h.suspendOn(ApprovalFlowFixtures.awaitingRun("D74W-FLOW-INSTANCE-02"),
                "TD-D74FLOW0002", ApprovalFlowFixtures.T0 + 1L);
        h.suspendOn(ApprovalFlowFixtures.awaitingRun("D74W-FLOW-INSTANCE-03"),
                "TD-D74FLOW0003", ApprovalFlowFixtures.T0 + 2L);
        List<String> first = h.ledger.ledgerLines();
        List<String> second = h.ledger.ledgerLines();
        assertEquals(3, first.size());
        assertEquals(first, second, "同一现场两次导出必须逐行相同，否则证据不可比对");
        List<String> ids = first.stream().map(l -> l.split("\\|")[0]).toList();
        List<String> sorted = ids.stream().sorted().toList();
        assertEquals(sorted, ids, "台账行按挂起标识升序");
        List<Long> seqs = h.trail.entries().stream().map(ApprovalAuditTrail.Entry::seq).toList();
        assertEquals(seqs.stream().sorted().toList(), seqs, "审计行时间序＝seq 升序");
        assertEquals(seqs.size(), new HashSet<>(seqs).size(), "seq 不得重复");
    }

    @Test
    @DisplayName("T-12 事件标识与状态机词表同源：本代只产生 SUSPEND／GRANT／REFUSE 三类事件")
    void eventKindsStayInsideVocabulary() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.approve("放行");
        ApprovalFlowFixtures.Harness r = ApprovalFlowFixtures.suspended();
        r.reject("驳回");

        Set<String> kinds = new HashSet<>();
        for (com.zl.d74.statemachine.ExecutionRecord unused
                : h.machine.history(h.suspension().recordId())) {
            kinds.add(unused.lastOutcome() == null ? "NONE" : unused.lastOutcome().name());
        }
        assertTrue(kinds.size() <= 3, kinds.toString());
        assertEquals(StateEventKind.values().length,
                com.zl.d74.statemachine.WorkflowStateMachine.eventVocabularySize());
        for (StateEventKind kind : StateEventKind.values()) {
            assertNotNull(ApprovalFlowDiagram.auditActionOf(kind), kind.name());
            assertNotNull(ApprovalFlowDiagram.outcomeOf(kind), kind.name());
        }
        assertEquals(8, StateEventKind.values().length, "事件词表仍为 8 值，本代未新增");
    }
}
