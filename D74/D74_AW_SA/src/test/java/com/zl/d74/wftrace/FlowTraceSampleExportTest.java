package com.zl.d74.wftrace;

import com.zl.d74.wftrace.WfTraceFixtures;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 可观测样例与导出件用例（E 组）。
 *
 * <p>本代交付物之一是「可观测样例」，样例必须是被测代码<b>真实导出</b>的产物，
 * 而不是手写的漂亮表格——否则文档与实现会在下一次改动后各自漂移。</p>
 */
@DisplayName("可观测样例导出与回读（E）")
class FlowTraceSampleExportTest {

    private static final Path OUT = Path.of("target", "d74-wftrace");

    /** 一条正常批准链 ＋ 一条越权重试链，导出面须同时容纳两种形态。 */
    private FlowTraceRecorder buildSample() {
        WfTraceFixtures.Scripted scripted = new WfTraceFixtures.Scripted();
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        TracingWorkflowPorts ports = WfTraceFixtures.wrap(scripted, recorder,
                0L, 1_200L, 1_200L, 4_400L, 4_400L, 260_000L, 260_000L, 610_000L,
                610_000L, 1_050_000L, 1_050_000L, 1_300_000L, 1_300_000L, 1_480_000L);

        ports.resolvePrincipal(WfTraceFixtures.request());
        ports.scopeOf(WfTraceFixtures.context());
        recorder.status(WorkflowStatus.IN_PROGRESS);
        ports.retrieveEvidence(new WorkflowPorts.EvidenceQuery("E-9", "硬件", "fault:E-9", 5), null);
        ports.writeDraft(new WorkflowPorts.DraftCommand(WfTraceFixtures.USER_ID, "E-9", "MX-100",
                "异响", "硬件", null, 1_700_000_000L), null);
        recorder.status(WorkflowStatus.AWAITING_APPROVAL);
        ports.decideApproval(null);
        recorder.status(WorkflowStatus.APPROVED);
        // 第二次改判属越界重入：由轮数闸拦下，仍要留下一行可审计的拒绝记录。
        ports.decideApproval(null);
        recorder.seal();
        return recorder;
    }

    @Test
    @DisplayName("E-01 导出三件套齐备，且行数与表头同列数")
    void exportsThreeArtifacts() throws IOException {
        FlowTraceRecorder recorder = buildSample();
        recorder.exportInto(OUT);

        try (Stream<Path> files = Files.list(OUT)) {
            List<String> names = files.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString()).sorted().toList();
            assertEquals(List.of("d74-flow-summary.txt", "d74-flow-trace.jsonl", "d74-flow-trace.md"), names);
        }

        List<String> md = Files.readAllLines(OUT.resolve("d74-flow-trace.md"), StandardCharsets.UTF_8);
        assertTrue(md.size() >= 2, "至少表头加一行");
        int columns = md.get(0).split("\\|", -1).length;
        assertEquals(FlowTraceRecord.EXPORT_COLUMNS, columns);
        for (String line : md.subList(1, md.size())) {
            assertEquals(columns, line.split("\\|", -1).length, "列数漂移：" + line);
        }
        assertEquals(1 + recorder.size(), md.size(), "表头一行 ＋ 轨迹六行（五步放行＋一次越界拒绝）");

        List<String> jsonl = Files.readAllLines(OUT.resolve("d74-flow-trace.jsonl"), StandardCharsets.UTF_8);
        assertEquals(6, jsonl.size());
        assertTrue(jsonl.get(0).startsWith("{\"traceId\":\""));

        String summary = Files.readString(OUT.resolve("d74-flow-summary.txt"), StandardCharsets.UTF_8);
        assertTrue(summary.contains("sealed=true"));
        assertTrue(summary.contains("rows=6"));
    }

    @Test
    @DisplayName("E-02 导出件零敏感原值（样例即脱敏证明，可直接归档）")
    void artifactsCarryNoSecrets() throws IOException {
        FlowTraceRecorder recorder = buildSample();
        recorder.exportInto(OUT);
        for (Path p : List.of(OUT.resolve("d74-flow-trace.md"), OUT.resolve("d74-flow-trace.jsonl"),
                OUT.resolve("d74-flow-summary.txt"))) {
            String body = Files.readString(p, StandardCharsets.UTF_8);
            for (String secret : new String[]{WfTraceFixtures.USER_ID, WfTraceFixtures.TENANT_ID,
                    WfTraceFixtures.DEPT_ID, WfTraceFixtures.DEVICE_SERIAL, WfTraceFixtures.DRAFT_ID,
                    WfTraceFixtures.AUDIT_ID, WfTraceFixtures.DOC_REF}) {
                assertFalse(body.contains(secret), p.getFileName() + " 含敏感原值：" + secret);
            }
        }
    }

    @Test
    @DisplayName("E-03 样例可复盘：能一眼看出走了几步、耗时多少、哪步是慢步与拒绝")
    void sampleIsReadable() throws IOException {
        FlowTraceRecorder recorder = buildSample();
        recorder.exportInto(OUT);
        String md = Files.readString(OUT.resolve("d74-flow-trace.md"), StandardCharsets.UTF_8);

        assertTrue(md.contains("APPROVAL"), "改判步必须可辨");
        assertTrue(md.contains(TracingWorkflowPorts.ROUND_BUDGET_EXCEEDED),
                "越界重入必须在样例里留下可读的封闭码，而不是消失");
        assertEquals(6, recorder.size());
        assertEquals(3, recorder.slowCount(), "检索／建单／改判三步超阈值，前两步不超");
        assertEquals(3, recorder.writeStepCount(), "建单 ＋ 改判放行 ＋ 改判被拦");
        assertEquals(0, recorder.attentionCount(), "本样例无故障与冲突");
        assertTrue(recorder.totalElapsedMicros() > 0);
        assertEquals(recorder.rows().get(4), recorder.slowest());
    }

    @Test
    @DisplayName("E-04 状态轨迹与事件轨迹互不矛盾（链态只由链层注入）")
    void statusTrackAgreesWithEventTrack() throws IOException {
        FlowTraceRecorder recorder = buildSample();
        recorder.exportInto(OUT);
        List<String> jsonl = Files.readAllLines(OUT.resolve("d74-flow-trace.jsonl"), StandardCharsets.UTF_8);

        // 链态是「记录当时」的快照，因此越界重入那行会带着已批准态——这正是复盘要的错位证据。
        assertTrue(jsonl.get(0).contains("\"status\":\"CREATED\""), "未注入链态前只能是初始态");
        assertTrue(jsonl.get(2).contains("\"status\":\"IN_PROGRESS\""), "检索步已带入进行中");
        assertTrue(jsonl.get(3).contains("\"status\":\"IN_PROGRESS\""), "建单时链尚未挂起（挂起在写单之后）");
        assertTrue(jsonl.get(4).contains("\"status\":\"AWAITING_APPROVAL\""),
                "改判放行那行必须落在挂起态上，否则审批暂停无法按状态检索");
        assertTrue(jsonl.get(5).contains("\"status\":\"APPROVED\""),
                "被拦的行同样带链态：它证明终态之后仍有改判企图到达端口");
    }

    @Test
    @DisplayName("E-05 目录不存在时自建，且导出不删已有内容（证据目录可安全复用）")
    void createsDirectoryWithoutDeleting() throws IOException {
        FlowTraceRecorder recorder = WfTraceFixtures.recorder();
        recorder.record(TracedStep.PRINCIPAL, StepVerdict.PROCEED, "RESOLVED", 7L,
                "RESOLVED", 0, false, 0, true, null);
        Path fresh = OUT.resolve("nested");
        recorder.exportInto(fresh);
        assertTrue(Files.isDirectory(fresh));
        assertTrue(Files.exists(fresh.resolve("d74-flow-trace.md")));

        // 同目录二次导出：以最后一次为准，且不得因追加而出现重复表头。
        recorder.exportInto(fresh);
        List<String> md = Files.readAllLines(fresh.resolve("d74-flow-trace.md"), StandardCharsets.UTF_8);
        assertEquals(1, md.stream().filter(l -> l.startsWith("| seq") || l.contains("seq|traceId")).count());
    }
}
