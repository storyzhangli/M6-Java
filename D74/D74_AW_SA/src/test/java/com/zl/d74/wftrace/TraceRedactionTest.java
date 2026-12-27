package com.zl.d74.wftrace;

import com.zl.d74.wftrace.WfTraceFixtures;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 日志脱敏与不外泄用例（O 组）。
 *
 * <p>本组的立论不是「导出前把敏感词替换掉」，而是<b>采集面上不存在能放原文的字段</b>：
 * 身份原值、可见域标识、草稿标识、审计标识、证据引用、异常消息六类敏感位全部只有
 * 「结论名／计数／布尔」三种表达。只要字段形状是封闭的，漏脱敏在结构上就无从发生。</p>
 */
@DisplayName("日志脱敏与敏感位不外泄（O）")
class TraceRedactionTest {

    private static final com.fasterxml.jackson.databind.ObjectMapper PARSER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** 跑一遍「身份 → 可见域 → 检索 → 建单 → 裁决」全链，返回采集器。 */
    private FlowTraceRecorder fullChain(WfTraceFixtures.Scripted scripted) {
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder,
                0L, 1_500L, 1_500L, 2_000L, 2_000L, 800_000L, 800_000L, 900_000L, 900_000L, 950_000L);
        ports.resolvePrincipal(WfTraceFixtures.request());
        ports.scopeOf(WfTraceFixtures.context());
        recorder.status(WorkflowStatus.IN_PROGRESS);
        ports.retrieveEvidence(new WorkflowPorts.EvidenceQuery("E-9", "硬件", "fault:E-9", 5), null);
        ports.writeDraft(new WorkflowPorts.DraftCommand(WfTraceFixtures.USER_ID, "E-9", "MX-100",
                "异响", "硬件", null, 1_700_000_000L), null);
        recorder.status(WorkflowStatus.AWAITING_APPROVAL);
        ports.decideApproval(null);
        assertEquals(5, recorder.size(), "五步应各一行");
        return recorder;
    }

    @Test
    @DisplayName("O-01 身份三字段（用户／租户／部门）不出现在任何导出面")
    void identityNeverEscapes() {
        FlowTraceRecorder recorder = fullChain(new WfTraceFixtures.Scripted());
        String dump = recorder.tableExport() + recorder.jsonExport() + recorder.summaryLine();
        for (String secret : new String[]{WfTraceFixtures.USER_ID, WfTraceFixtures.TENANT_ID,
                WfTraceFixtures.DEPT_ID}) {
            assertFalse(dump.contains(secret), "身份原值入日志：" + secret);
        }
        assertFalse(dump.contains(WfTraceFixtures.DEVICE_SERIAL), "设备标识入日志");
        assertFalse(dump.contains(WfTraceFixtures.DRAFT_ID), "草稿标识可反查主体，禁入日志");
        assertFalse(dump.contains(WfTraceFixtures.AUDIT_ID), "审计标识可反查审批人，禁入日志");
        assertFalse(dump.contains(WfTraceFixtures.DOC_REF), "证据引用可反查库面坐标，禁入日志");
    }

    @Test
    @DisplayName("O-02 可见域只留数量与管理域标志")
    void scopeIsCountedNotCopied() {
        FlowTraceRecorder recorder = fullChain(new WfTraceFixtures.Scripted());
        FlowTraceRecord scopeRow = recorder.rows().stream()
                .filter(r -> r.step() == TracedStep.SCOPE).findFirst().orElseThrow();
        assertEquals(2, scopeRow.scopeCardinality(), "桩件给了两个设备域");
        assertTrue(scopeRow.scopeAdmin());
        assertEquals(StepVerdict.PROCEED, scopeRow.verdict());
        assertFalse(scopeRow.jsonLine().contains(WfTraceFixtures.TENANT_ID));
        assertFalse(scopeRow.tableRow().contains("SN-DEV-"));
    }

    @Test
    @DisplayName("O-03 异常原文不入轨迹，且异常原样重抛（脱敏不以吞异常为代价）")
    void exceptionTextStaysOut() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        scripted.throwOn = TracedStep.EVIDENCE.portMethod();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 10L);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> ports.retrieveEvidence(
                        new WorkflowPorts.EvidenceQuery("E-9", "硬件", "fault:E-9", 5), null));
        assertEquals(WfTraceFixtures.LEAK_TEXT, thrown.getMessage(), "重抛必须原样，观测层无权改写故障");

        assertEquals(1, recorder.size());
        FlowTraceRecord row = recorder.rows().get(0);
        assertEquals(StepVerdict.FAILURE, row.verdict());
        assertEquals(TracingWorkflowPorts.PORT_THROWN, row.reasonCode());
        assertTrue(row.redacted());
        String dump = recorder.tableExport() + recorder.jsonExport();
        assertFalse(dump.contains("10.0.0.8"), "连接串入日志");
        assertFalse(dump.contains("one_ticket_draft"), "表名入日志");
        assertFalse(dump.contains("timed out"), "异常文本入日志");
        assertFalse(dump.contains(WfTraceFixtures.USER_ID));
    }

    @Test
    @DisplayName("O-04 上游自由文本位经封闭化折算，不合格退到固定码")
    void unshapedNoteIsFolded() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        scripted.evidenceStatus = WorkflowPorts.EvidenceStatus.BACKEND_FAIL;
        scripted.evidenceNote = "用户 " + WfTraceFixtures.USER_ID + " 无权访问库 one_ticket_draft";
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 30L);

        ports.retrieveEvidence(new WorkflowPorts.EvidenceQuery("E-9", "硬件", "fault:E-9", 5), null);
        FlowTraceRecord row = recorder.rows().get(0);
        assertEquals(TracingWorkflowPorts.RAW_UNSHAPED, row.reasonCode(),
                "上游给了句子，必须折算成封闭码而不是原样收");
        assertFalse(row.jsonLine().contains(WfTraceFixtures.USER_ID));
        assertFalse(row.jsonLine().contains("one_ticket_draft"));
    }

    @Test
    @DisplayName("O-05 合格短码原样保留（封闭化不是一律抹平，否则线索全丢）")
    void shapedCodeIsKept() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        scripted.evidenceStatus = WorkflowPorts.EvidenceStatus.DENIED;
        scripted.evidenceNote = "SCOPE_DENIED";
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder, 0L, 30L);

        ports.retrieveEvidence(new WorkflowPorts.EvidenceQuery("E-9", "硬件", "fault:E-9", 5), null);
        assertEquals("SCOPE_DENIED", recorder.rows().get(0).reasonCode());
    }

    @Test
    @DisplayName("O-06 导出行免转义：值域封闭因此不含引号、反斜杠、竖线与换行")
    void exportNeedsNoEscaping() throws Exception {
        FlowTraceRecorder recorder = fullChain(new WfTraceFixtures.Scripted());
        for (String line : recorder.jsonExport().split("\n")) {
            assertTrue(line.startsWith("{") && line.endsWith("}"), "非法 JSON 行：" + line);
            assertFalse(line.contains("\\"), "封闭字符集里不该出现反斜杠");
            // 最硬的证法不是数字符，而是真解析：值域封闭 ⇒ Jackson 必然解析成功。
            com.fasterxml.jackson.databind.JsonNode node = PARSER.readTree(line);
            assertEquals(FlowTraceRecord.EXPORT_COLUMNS, node.size(), "JSON 字段数与导出列数不对应：" + line);
            assertTrue(TraceIds.isValid(node.get("traceId").asText()), "traceId 解析后必须仍是合法形状");
            assertEquals(WfTraceFixtures.TRACE, node.get("traceId").asText());
            assertTrue(node.get("seq").isIntegralNumber(), "数字位不得写成字符串");
            assertFalse(node.get("scopeAdmin").isTextual(), "布尔位须以 JSON 布尔呈现");
        }
        for (String row : recorder.tableExport().split("\n")) {
            assertEquals(FlowTraceRecord.EXPORT_COLUMNS, row.split("\\|", -1).length,
                    "竖线只应作为分隔符出现：" + row);
        }
    }

    @Test
    @DisplayName("O-07 表头与行同列数，且枚举词表规模钉死（加列必须同时改表头）")
    void headerAndRowsAlign() {
        assertEquals(FlowTraceRecord.EXPORT_COLUMNS, FlowTraceRecord.header().split("\\|", -1).length);
        assertEquals(5, TracedStep.vocabularySize());
        assertEquals(5, StepVerdict.vocabularySize());
        assertEquals(4, DataAccessKind.vocabularySize());
        assertEquals(5, TracedStep.values().length);
    }

    @Test
    @DisplayName("O-08 拒绝与故障行必须声明已丢弃原文（结构闸门，不靠调用方自觉）")
    void refusalMustDeclareRedaction() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(
                1, WfTraceFixtures.TRACE, WfTraceFixtures.INSTANCE, TracedStep.EVIDENCE,
                StepVerdict.DENIED, null, WorkflowStatus.IN_PROGRESS, 5L, DataAccessKind.READ,
                "RESOLVED", 0, false, 0, false, "SCOPE_DENIED"));
        assertTrue(e.getMessage().contains("原文"), "应给出可定位的拒因：" + e.getMessage());

        assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(
                1, WfTraceFixtures.TRACE, WfTraceFixtures.INSTANCE, TracedStep.EVIDENCE,
                StepVerdict.FAILURE, null, WorkflowStatus.IN_PROGRESS, 5L, DataAccessKind.READ,
                "RESOLVED", 0, false, 0, false, TracingWorkflowPorts.PORT_THROWN));

        // 成功且确无原值可丢时，false 是合法表达（证明本闸不是「一律置真」的假门）。
        FlowTraceRecord ok = new FlowTraceRecord(1, WfTraceFixtures.TRACE, WfTraceFixtures.INSTANCE,
                TracedStep.EVIDENCE, StepVerdict.PROCEED, "HIT", WorkflowStatus.IN_PROGRESS,
                5L, DataAccessKind.READ, "RESOLVED", 0, false, 2, false, null);
        assertFalse(ok.redacted());
    }

    @Test
    @DisplayName("O-09 空/拒绝/故障行禁带产出计数（拒绝却称有命中即自相矛盾）")
    void refusalCannotClaimOutput() {
        for (StepVerdict verdict : new StepVerdict[]{StepVerdict.EMPTY, StepVerdict.DENIED, StepVerdict.FAILURE}) {
            assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(
                    1, WfTraceFixtures.TRACE, WfTraceFixtures.INSTANCE, TracedStep.EVIDENCE,
                    verdict, verdict.name(), WorkflowStatus.IN_PROGRESS, 5L, DataAccessKind.READ,
                    verdict == StepVerdict.EMPTY ? "RESOLVED" : "ANONYMOUS", 0, false, 3,
                    verdict != StepVerdict.EMPTY, null), verdict + " 应拒带产出");
        }
        // 非可信主体却带可见域，同样在构造期被拒。
        assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(
                1, WfTraceFixtures.TRACE, WfTraceFixtures.INSTANCE, TracedStep.SCOPE,
                StepVerdict.PROCEED, "SCOPED", WorkflowStatus.IN_PROGRESS, 5L, DataAccessKind.NONE,
                "ANONYMOUS", 2, false, 0, true, null));
        // principal 位不是 PrincipalStatus 取值时同样拒收（杜绝把身份标识塞进结论名列）。
        IllegalArgumentException kind = assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(
                1, WfTraceFixtures.TRACE, WfTraceFixtures.INSTANCE, TracedStep.SCOPE,
                StepVerdict.PROCEED, "SCOPED", WorkflowStatus.IN_PROGRESS, 5L, DataAccessKind.NONE,
                WfTraceFixtures.USER_ID, 0, true, 0, true, null));
        assertTrue(kind.getMessage().contains("PrincipalStatus"), "应点名拒因：" + kind.getMessage());
    }

    @Test
    @DisplayName("O-10 访问性质必须等于步骤声明（写步不得自称只读）")
    void accessMustMatchStep() {
        assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(
                1, WfTraceFixtures.TRACE, WfTraceFixtures.INSTANCE, TracedStep.DRAFT,
                StepVerdict.PROCEED, "CREATED", WorkflowStatus.IN_PROGRESS, 5L, DataAccessKind.READ,
                "RESOLVED", 0, false, 1, true, null));
        assertThrows(IllegalArgumentException.class, () -> new FlowTraceRecord(
                1, WfTraceFixtures.TRACE, WfTraceFixtures.INSTANCE, TracedStep.APPROVAL,
                StepVerdict.PROCEED, "ALLOWED", WorkflowStatus.APPROVED, 5L, DataAccessKind.WRITE,
                "RESOLVED", 0, false, 1, true, null));
    }
}
