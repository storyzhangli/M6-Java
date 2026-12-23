package com.zl.d70.execution;

import com.zl.d70.execution.journal.FileExecutionRowGateway;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.NodeOutcome;
import com.zl.d70.workflow.WorkflowNode;
import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 追加式日志的<b>撕裂与坏行</b>处置（本代 D70 新增，文件通道的独有能力）。
 *
 * <p><b>为什么单独立一件</b>：真库靠事务给原子性，文件通道给不了——
 * 「一次生效写两行」之间崩掉是必然要发生的事，只是平时看不见。
 * 本件把这一情形显式造出来（手工往文件里补一行、截断一行），
 * 验的是<b>方向</b>而不是运气：写序定成「事件行先、记录行后」，
 * 崩溃就只能丢记录行，于是重放判重复、版本不推进——
 * 反过来（记录行先）会丢事件行，重放就会<b>双推进</b>，那是不可接受的失效模式。</p>
 *
 * <p>用例编号 {@code T-xx}（T = torn，撕裂线）。</p>
 */
class JournalTornWriteTest {

    @Test
    @DisplayName("T-01 写序锁定：每一步都先落事件行再落记录行")
    void writeOrderIsEventThenRow(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("t01.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-T01", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-T01", ExecutionFixtures.begin("SEV-T01-1", 1L, ExecutionFixtures.T0 + 1L));
        machine.submit("REC-T01", ExecutionFixtures.suspend("SEV-T01-2", 2L, ExecutionFixtures.T0 + 2L,
                ExecutionFixtures.DRAFT_ID));

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(6, lines.size(), "三步＝三对行");
        int previousEvent = -1;
        for (int i = 0; i < lines.size(); i += 2) {
            assertTrue(lines.get(i).startsWith("E|"), "第 " + i + " 行应为事件行");
            assertTrue(lines.get(i + 1).startsWith("R|"), "第 " + (i + 1) + " 行应为记录行");
            assertTrue(i > previousEvent);
            previousEvent = i;
        }
        assertEquals(2L, ExecutionFixtures.fileGateway(file).findRow("REC-T01").version());
    }

    @Test
    @DisplayName("T-02 半写记录行（段数不足）被跳过并计数，当前态读得到上一完整行")
    void truncatedRowLineIsSkipped(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("t02.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-T02", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-T02", ExecutionFixtures.begin("SEV-T02", 1L, ExecutionFixtures.T0 + 1L));

        FileExecutionRowGateway clean = ExecutionFixtures.fileGateway(file);
        String lastRow = clean.findRow("REC-T02").journalLine();
        assertEquals(13, lastRow.split("\\|", -1).length, "规范串尺：13 段");
        appendRaw(file, "R|" + lastRow.substring(0, lastRow.length() - 24));

        FileExecutionRowGateway reopened = ExecutionFixtures.fileGateway(file);
        ExecutionRow row = reopened.findRow("REC-T02");
        assertNotNull(row, "坏行不得把整条记录带走");
        assertEquals(1L, row.version());
        assertTrue(reopened.malformedLineCount() >= 1L, "跳过的坏行必须可观测");
        assertEquals(1, reopened.countRows());
    }

    @Test
    @DisplayName("T-03 撕裂方向锁定：只有事件行没记录行时判「未生效」，重放不双推进")
    void orphanEventLineDoesNotAdvance(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("t03.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        DurableStateMachineStore store = (DurableStateMachineStore) machine.store();
        ExecutionRecord v0 = ExecutionFixtures.open(machine, "REC-T03", ExecutionFixtures.T0);

        // 模拟「事件行已落、进程在写记录行之前崩掉」：只手工补事件行，记录行仍停在 v0
        ExecutionRecord pretendV1 = new ExecutionRecord(v0.recordId(), v0.runId(), WorkflowStatus.IN_PROGRESS,
                WorkflowNode.CLASSIFY, NodeOutcome.ACCEPTED, v0.sessionId(), null, 1L, "SEV-T03", 1L, null,
                v0.epochSecond() + 1L);
        appendRaw(file, "E|" + ExecutionEventRow.ofAdvance(pretendV1).canonical());

        FileExecutionRowGateway reopened = ExecutionFixtures.fileGateway(file);
        DurableStateMachineStore afterCrash = new DurableStateMachineStore(reopened,
                ExecutionFixtures.settings());
        assertEquals(0L, afterCrash.find("REC-T03").orElseThrow().version(), "记录行才是当前态，孤儿事件不算生效");
        assertEquals(1, afterCrash.history("REC-T03").size(), "超前事件不得进快照序列");
        assertEquals(2, reopened.countEvents("REC-T03"),
                "孤儿事件行留在文件里（只插不改不删），但当前态仍以记录行为准");
        assertTrue(afterCrash.historyComplete("REC-T03"),
                "完整性判定按「事件行数 >= 版本＋1」，多一条孤儿行不构成缺留痕");

        WorkflowStateMachine fresh = new WorkflowStateMachine(afterCrash);
        WorkflowStateMachine.SubmitResult replay = fresh.submit("REC-T03",
                ExecutionFixtures.begin("SEV-T03", 1L, ExecutionFixtures.T0 + 1L));
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, replay.outcome(),
                "同标识重放必须被去重位挡下（这就是把事件行写在前面的全部意义）");
        assertEquals(0L, fresh.current("REC-T03").orElseThrow().version());
    }

    @Test
    @DisplayName("T-04 整行可解析但违反不变式 → 判行不可信，禁当半写行静默跳过")
    void semanticViolationRowIsCorrupt(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("t04.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-T04", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-T04", ExecutionFixtures.begin("SEV-T04", 1L, ExecutionFixtures.T0 + 1L));
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        String[] parts = gateway.findRow("REC-T04").journalLine().split("\\|", -1);
        parts[2] = WorkflowStatus.AWAITING_APPROVAL.name();
        parts[6] = JournalText.NULL_MARK;
        appendRaw(file, "R|" + String.join("|", parts));

        FileExecutionRowGateway reopened = ExecutionFixtures.fileGateway(file);
        ExecutionRowUnavailableException ex = assertThrows(ExecutionRowUnavailableException.class,
                () -> reopened.findRow("REC-T04"));
        assertEquals(ExecutionRowUnavailableException.Reason.ROW_CORRUPT, ex.reason(),
                "待人工态缺草稿关联位＝被人改过，必须报错停手而不是返回空");
        assertTrue(ex.rowUntrusted());
        assertEquals("REC-T04", ex.recordId());
    }

    @Test
    @DisplayName("T-05 无法识别的行标签被忽略（不炸、不误计为记录）")
    void unknownTagLineIsIgnored(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("t05.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-T05", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        appendRaw(file, "X|这一行不属于本通道");
        appendRaw(file, "");
        FileExecutionRowGateway reopened = ExecutionFixtures.fileGateway(file);
        assertEquals(1, reopened.countRows());
        assertNotNull(reopened.findRow("REC-T05"));
        assertEquals(1, reopened.countEvents("REC-T05"));
    }

    @Test
    @DisplayName("T-06 半写事件行被跳过：留痕少一条可观测，且当前态不受影响")
    void truncatedEventLineIsSkipped(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("t06.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-T06", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-T06", ExecutionFixtures.begin("SEV-T06", 1L, ExecutionFixtures.T0 + 1L));
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        String tail = null;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.startsWith("E|") && !line.contains(ExecutionEventRow.REGISTER_PREFIX)) {
                tail = line;
            }
        }
        assertNotNull(tail, "夹具应能找到推进行");
        appendRaw(file, tail.substring(0, tail.length() - 10));

        FileExecutionRowGateway reopened = ExecutionFixtures.fileGateway(file);
        assertEquals(1L, reopened.findRow("REC-T06").version());
        assertEquals(2, reopened.countEvents("REC-T06"),
                "完整两行（登记行＋推进行）仍在，半写行被跳过而不牵连好行");
        assertTrue(reopened.malformedLineCount() >= 1L, "跳过必须留观测位（先触发一次事件行解析）");
        assertFalse(reopened.findUnfinishedRows(10).isEmpty());
        assertEquals(FileExecutionRowGateway.LAYER, reopened.layerName());
    }

    @Test
    @DisplayName("T-07 通道首用即建文件；文件被删后读判通道不可用")
    void channelLifecycle(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("nested").resolve("t07.jsonl");
        Files.createDirectories(file.getParent());
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        assertTrue(Files.exists(file), "构造即建文件，禁把「目录不存在」留到第一次写");
        assertTrue(gateway.insertRow(ExecutionRow.of(ExecutionRecord.open("REC-T07", ExecutionFixtures.RUN_ID,
                        ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID)),
                ExecutionEventRow.ofRegister(ExecutionRecord.open("REC-T07", ExecutionFixtures.RUN_ID,
                        ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID))));
        assertEquals(1, gateway.countRows());
        Files.delete(file);
        ExecutionRowUnavailableException ex = assertThrows(ExecutionRowUnavailableException.class,
                () -> gateway.findRow("REC-T07"));
        assertEquals(ExecutionRowUnavailableException.Reason.CHANNEL_MISSING, ex.reason());
        assertFalse(ex.rowUntrusted());
    }

    @Test
    @DisplayName("T-08 现场摘要与状态查询：无记录时给空与缺位说明，禁含摘要文本")
    void describeIsSafeOnMissing(@TempDir Path dir) {
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(dir.resolve("t08.jsonl"));
        assertNull(gateway.statusOf("REC-T08"));
        String text = gateway.describe("REC-T08");
        assertTrue(text.contains("ABSENT"), "缺位须写明处置值：" + text);
        assertFalse(text.contains(ExecutionFixtures.SENSITIVE_RAW));
        WorkflowStateMachine machine = new WorkflowStateMachine(new DurableStateMachineStore(gateway,
                ExecutionFixtures.settings()));
        machine.open("REC-T08-B", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-T08-B", ExecutionFixtures.abortBackend("SEV-T08", 1L, ExecutionFixtures.T0 + 1L,
                ExecutionFixtures.SENSITIVE_RAW));
        String present = gateway.describe("REC-T08-B");
        assertFalse(present.contains(ExecutionFixtures.SENSITIVE_RAW), "现场摘要禁带出原文");
        assertEquals(WorkflowStatus.ABORTED_BACKEND, gateway.statusOf("REC-T08-B"));
    }

    private static void appendRaw(Path file, String line) throws IOException {
        Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    }
}
