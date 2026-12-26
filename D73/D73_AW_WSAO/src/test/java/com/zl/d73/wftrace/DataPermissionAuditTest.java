package com.zl.d73.wftrace;

import com.zl.d73.workflow.WorkflowPorts.ApprovalVerdict;
import com.zl.d73.workflow.WorkflowPorts.EvidenceStatus;
import com.zl.d73.workflow.WorkflowPorts.PrincipalStatus;
import com.zl.d73.workflow.WorkflowPorts.WriteVerdict;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 数据权限审计用例（P 组）。
 *
 * <p>权限面最怕两件事：一是把无权判定的结果连权限坐标一起记下来（日志成为二次泄漏点），
 * 二是把「无数据」与「被拒」混成同一种形态（排障时把策略生效读成查无数据）。</p>
 *
 * <p>本组对应用户要求的「数据权限」检查，取四种场景：可见域拿不到、身份未解析、
 * 空结果对无权结果、同请求内权限域发生变化。</p>
 */
@DisplayName("数据权限审计（P）")
class DataPermissionAuditTest {

    private static WorkflowPorts.EvidenceQuery query() {
        return new WorkflowPorts.EvidenceQuery("E-9", "硬件", "fault:E-9", 5);
    }

    @Test
    @DisplayName("P-01 可见域拿不到：记为不可信主体且零权限坐标，返回值语义不被改写")
    void nullScopeIsAuditedNotCopied() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        scripted.nullResult = true;
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 40L);

        assertNull(ports.scopeOf(WfTraceFixtures.context()), "装饰器不得改变端口原有契约");
        FlowTraceRecord row = recorder.rows().get(0);

        assertEquals(StepVerdict.FAILURE, row.verdict());
        // 拒绝行的 outcome 位留空、原因落封闭码：码位是 reason，不是替链层编造一个结论名。
        assertNull(row.outcomeCode());
        assertEquals(TracingWorkflowPorts.SCOPE_UNAVAILABLE, row.reasonCode());
        assertNull(row.principalKind(), "本实例未记录身份，禁凭空给出结论名");
        assertEquals(0, row.scopeCardinality());
        assertFalse(row.scopeAdmin());
        assertTrue(row.redacted());
        assertEquals(0, row.signalCount());
        assertFalse(recorder.jsonExport().contains(WfTraceFixtures.TENANT_ID));
        assertFalse(recorder.jsonExport().contains(WfTraceFixtures.DEPT_ID));
    }

    @Test
    @DisplayName("P-02 身份未解析三态：只留结论名，导出面零身份原值")
    void unresolvedIdentityLeavesOnlyVerdictName() {
        for (PrincipalStatus status : new PrincipalStatus[]{PrincipalStatus.ANONYMOUS,
                PrincipalStatus.INVALID, PrincipalStatus.BACKEND_FAIL}) {
            WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
            scripted.principalStatus = status;
            scripted.principalReason = "jdbc url for " + WfTraceFixtures.USER_ID;
            FlowTraceRecorder recorder = WfTraceFixtures.recorder();
            TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 25L);

            ports.resolvePrincipal(WfTraceFixtures.request());
            FlowTraceRecord row = recorder.rows().get(0);

            assertEquals(status.name(), row.principalKind());
            assertEquals(0, row.scopeCardinality());
            assertFalse(row.scopeAdmin());
            assertTrue(row.verdict().yieldsNothing(), "未解析即无产出");
            assertEquals(TracingWorkflowPorts.RAW_UNSHAPED, row.reasonCode(), "带原文的 reason 必须折算");
            String dump = recorder.tableExport() + recorder.jsonExport();
            assertFalse(dump.contains(WfTraceFixtures.USER_ID), status + " 态下身份原值入日志");
            assertFalse(dump.contains("jdbc"), status + " 态下连接串入日志");
            // 告警轴只认故障与冲突：身份「无权限」是策略生效，「后端故障」才是事故。
            int expected = status == PrincipalStatus.BACKEND_FAIL ? 1 : 0;
            assertEquals(expected, recorder.attentionCount(), status + " 的告警归属不符");
            assertEquals(expected == 1 ? StepVerdict.FAILURE : StepVerdict.DENIED, row.verdict());
        }
    }

    @Test
    @DisplayName("P-03 空结果与无权结果可区分：前者是策略正常，后者才是告警")
    void emptyAndDeniedAreDistinguishable() {
        WfTraceFixtures.Scripted emptyRun = new WfTraceFixtures.Scripted();
        emptyRun.evidenceStatus = EvidenceStatus.EMPTY;
        FlowTraceRecorder emptyRecorder = WfTraceFixtures.recorder();
        WfTraceFixtures.wrap(emptyRun, emptyRecorder, 0L, 10L)
                .retrieveEvidence(query(), null);

        WfTraceFixtures.Scripted deniedRun = new WfTraceFixtures.Scripted();
        deniedRun.evidenceStatus = EvidenceStatus.DENIED;
        FlowTraceRecorder deniedRecorder = WfTraceFixtures.recorder();
        WfTraceFixtures.wrap(deniedRun, deniedRecorder, 0L, 10L)
                .retrieveEvidence(query(), null);

        assertEquals(StepVerdict.EMPTY, emptyRecorder.rows().get(0).verdict());
        assertEquals(0, emptyRecorder.attentionCount(), "查无数据不应告警");
        assertTrue(emptyRecorder.rows().get(0).attentionNeeded() == false);

        assertEquals(StepVerdict.DENIED, deniedRecorder.rows().get(0).verdict());
        assertEquals(0, deniedRecorder.attentionCount(), "被拒是安全闸生效，不是故障，禁按告警处理");
        assertNotEquals(emptyRecorder.rows().get(0).verdict(), deniedRecorder.rows().get(0).verdict(),
                "空与无权必须留下两种不同结论，否则复盘时分不开");
        // 「拒绝却称有命中」这一矛盾形态在构造期即被拒，故日志里不可能出现它。
        assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(1, WfTraceFixtures.TRACE,
                WfTraceFixtures.INSTANCE, TracedStep.EVIDENCE, StepVerdict.DENIED, "DENIED",
                WorkflowStatus.IN_PROGRESS, 3L, DataAccessKind.READ, "RESOLVED", 2, false, 1, true,
                "SCOPE_DENIED"));
    }

    @Test
    @DisplayName("P-04 写与改判留痕：可数出发生了几次副作用，且不落业务标识")
    void effectsAreCountable() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder,
                0L, 10L, 10L, 20L, 20L, 30L, 30L, 40L);

        ports.writeDraft(new WorkflowPorts.DraftCommand(WfTraceFixtures.USER_ID, "E-9", "MX-100",
                "异响", "硬件", null, 1_700_000_000L), null);
        ports.decideApproval(null);

        assertEquals(2, recorder.writeStepCount(), "一次建单 + 一次改判");
        assertEquals(2, recorder.rows().stream().filter(FlowTraceRecord::writeEffect).count());
        assertEquals(DataAccessKind.WRITE, recorder.rows().get(0).dataAccess());
        assertEquals(DataAccessKind.DECISION, recorder.rows().get(1).dataAccess());
        assertEquals("CREATED", recorder.rows().get(0).outcomeCode());
        assertEquals("ALLOWED", recorder.rows().get(1).outcomeCode());
        assertFalse(recorder.tableExport().contains(WfTraceFixtures.DRAFT_ID));
        assertFalse(recorder.tableExport().contains(WfTraceFixtures.AUDIT_ID));

        // 幂等命中同样是「写过」：verdict 为 PROCEED 且产出计数为 1，可与真写区分但不能漏记。
        scripted.writeVerdict = WriteVerdict.DUPLICATE_HIT;
        FlowTraceRecorder dup = WfTraceFixtures.recorder();
        WfTraceFixtures.wrap(scripted, dup, 0L, 5L)
                .writeDraft(new WorkflowPorts.DraftCommand(WfTraceFixtures.USER_ID, "E-9", "MX-100",
                        "异响", "硬件", null, 1_700_000_000L), null);
        assertEquals("DUPLICATE_HIT", dup.rows().get(0).outcomeCode());
        // 幂等命中属冲突而非新产出：结论码已把它与真写区分开，产出位必须为 0。
        assertEquals(0, dup.rows().get(0).signalCount());
        assertEquals(StepVerdict.CONFLICT, dup.rows().get(0).verdict());
        assertEquals(1, dup.attentionCount(), "幂等命中计入冲突轴");
        assertEquals(1, dup.writeStepCount());
    }

    @Test
    @DisplayName("P-05 同请求内权限域变化：两行各自如实记录，不取并集也不覆盖")
    void scopeChangeWithinOneTraceIsPreserved() {
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        // 参数序为 (…, principalKind, scopeCardinality, scopeAdmin, signalCount, rawDiscarded, reasonCode)。
        recorder.record(TracedStep.SCOPE, StepVerdict.PROCEED, "SCOPED", 5L,
                "RESOLVED", 2, false, 2, true, null);
        recorder.record(TracedStep.SCOPE, StepVerdict.PROCEED, "SCOPED", 6L,
                "RESOLVED", 9, true, 9, true, null);

        assertEquals(2, recorder.rows().get(0).scopeCardinality());
        assertFalse(recorder.rows().get(0).scopeAdmin());
        assertEquals(9, recorder.rows().get(1).scopeCardinality());
        assertTrue(recorder.rows().get(1).scopeAdmin());
        assertEquals(recorder.rows().get(0).traceId(), recorder.rows().get(1).traceId(),
                "同一请求内两行必须共享关联号，否则无法复盘权限跃迁");
    }

    @Test
    @DisplayName("P-06 审批四结论全留痕且全部落在封闭词表内")
    void approvalVocabularyIsClosed() {
        ApprovalVerdict[] verdicts = ApprovalVerdict.values();
        assertEquals(4, verdicts.length);
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        for (ApprovalVerdict verdict : verdicts) {
            StepVerdict step = switch (verdict) {
                case CONFLICT -> StepVerdict.CONFLICT;
                case BACKEND_FAIL -> StepVerdict.FAILURE;
                case DENIED -> StepVerdict.DENIED;
                case ALLOWED -> StepVerdict.PROCEED;
            };
            // 只有放行的改判才算产出：拒绝与故障带产出计数会在构造期被拒（见 O-09 同闸）。
            recorder.record(TracedStep.APPROVAL, step, verdict.name(), 7L,
                    "RESOLVED", 2, true, step == StepVerdict.PROCEED || step == StepVerdict.CONFLICT ? 1 : 0,
                    true, null);
        }

        assertEquals(4, recorder.size());
        for (FlowTraceRecord row : recorder.rows()) {
            assertTrue(row.attentionNeeded() == (row.verdict() == StepVerdict.CONFLICT
                            || row.verdict() == StepVerdict.FAILURE),
                    row.outcomeCode() + " 的告警归属与结论不符");
            assertTrue(FlowTraceRecord.CODE_SHAPE.matcher(row.outcomeCode()).matches());
        }
        // DENIED 属正常治理结果：与 P-03 同口径，不因「被拒」本身告警。
        assertEquals(2, recorder.attentionCount());
    }

    @Test
    @DisplayName("P-07 链态由链层注入，采集器不自造状态")
    void statusComesFromChainLayer() {
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        recorder.record(TracedStep.PRINCIPAL, StepVerdict.PROCEED, "RESOLVED", 5L,
                "RESOLVED", 0, false, 0, true, null);
        assertEquals(WorkflowStatus.CREATED, recorder.rows().get(0).status(),
                "未注入链态时只能是初始态，不得猜终态");

        recorder.status(WorkflowStatus.APPROVED);
        recorder.record(TracedStep.APPROVAL, StepVerdict.PROCEED, "ALLOWED", 5L,
                "RESOLVED", 2, true, 1, true, null);
        assertEquals(WorkflowStatus.APPROVED, recorder.rows().get(1).status());
        assertEquals(WorkflowStatus.APPROVED, recorder.status());

        // 空链态属必填参数缺失：本线以 requireNonNull 表达，抛 NPE 而非 IAE，此处如实钉住实际契约。
        assertThrows(NullPointerException.class, () -> recorder.status(null));
    }
}
