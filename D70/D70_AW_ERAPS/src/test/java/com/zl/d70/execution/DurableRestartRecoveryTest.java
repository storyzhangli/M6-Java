package com.zl.d70.execution;

import com.zl.d70.execution.journal.FileExecutionRowGateway;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>重启恢复</b>（本代 D70 新增，需求「重启后恢复未完成流程」的落点）。
 *
 * <p><b>本件唯一的特色：所有「重启」都是真的换对象</b>——
 * 每次重启都 {@code new} 一个指向同一文件的网关、一个新的存储实现、一台新的状态机，
 * 三者与上一段现场<b>不共享任何字段</b>。这条纪律是有意加的：
 * 只要复用旧实例，「恢复成功」就可能只是内存还活着，测不出持久层到底存了什么。
 * 前代的 {@code ApprovalFlowLedger} 已在使用状态机，但挂起现场随内存 store 进程即丢
 * ——本件验的正是「丢掉进程以后还能不能接着走」。</p>
 *
 * <p>用例编号取 {@code K-xx}（K = restart，重启线）。</p>
 */
class DurableRestartRecoveryTest {

    @Test
    @DisplayName("K-01 进程级重启后记录可读回，逐位与重启前一致")
    void recordSurvivesProcessRestart(@TempDir Path dir) {
        Path file = dir.resolve("k01.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        first.open("REC-K01", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        first.submit("REC-K01", ExecutionFixtures.begin("SEV-K01", 1L, ExecutionFixtures.T0 + 1L));
        ExecutionRecord before = first.current("REC-K01").orElseThrow();

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionRecord after = second.current("REC-K01").orElseThrow();
        assertEquals(before, after, "重启必须读回同一版本记录");
        assertEquals(WorkflowStatus.IN_PROGRESS, after.status());
        assertEquals(1L, after.version());
    }

    @Test
    @DisplayName("K-02 重启后继续推进成功，且留痕自 v0 完整重建")
    void advanceContinuesAfterRestart(@TempDir Path dir) {
        Path file = dir.resolve("k02.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        first.open("REC-K02", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        first.submit("REC-K02", ExecutionFixtures.begin("SEV-K02", 1L, ExecutionFixtures.T0 + 1L));

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        second.submit("REC-K02", ExecutionFixtures.answer("SEV-K02B", 2L, ExecutionFixtures.T0 + 2L));
        ExecutionRecord after = second.current("REC-K02").orElseThrow();
        assertEquals(WorkflowStatus.ANSWERED, after.status());
        assertEquals(2L, after.version());

        List<ExecutionRecord> history = second.history("REC-K02");
        assertEquals(3, history.size(), "登记态＋两次推进＝三段快照");
        assertEquals(WorkflowStatus.CREATED, history.get(0).status());
        assertEquals(0L, history.get(0).version());
        assertEquals(WorkflowStatus.ANSWERED, history.get(2).status());
    }

    @Test
    @DisplayName("K-03 挂起现场重启后不丢：草稿关联位与待人工态齐备")
    void suspensionSurvivesRestart(@TempDir Path dir) {
        Path file = dir.resolve("k03.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionRecord awaiting = ExecutionFixtures.awaitingRecord(first, "REC-K03", ExecutionFixtures.T0);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, awaiting.status());

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionRecord reloaded = second.current("REC-K03").orElseThrow();
        assertEquals(awaiting, reloaded);
        assertEquals(ExecutionFixtures.DRAFT_ID, reloaded.ticketDraftId(),
                "挂起链的草稿关联位必须落库，否则重启后无法续办");
        assertTrue(second.store() instanceof DurableStateMachineStore);
    }

    @Test
    @DisplayName("K-04 重启后人工裁决可继续（批准路径打通）")
    void approvalResumesAfterRestart(@TempDir Path dir) {
        Path file = dir.resolve("k04.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionFixtures.awaitingRecord(first, "REC-K04", ExecutionFixtures.T0);

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        second.submit("REC-K04", ExecutionFixtures.grant("SEV-K04-GRANT", 3L, ExecutionFixtures.T0 + 9L,
                ExecutionFixtures.DRAFT_ID));
        ExecutionRecord after = second.current("REC-K04").orElseThrow();
        assertEquals(WorkflowStatus.APPROVED, after.status());
        assertEquals(3L, after.version());
    }

    @Test
    @DisplayName("K-05 重启后重复事件仍判重复（去重位已落库，不随进程消失）")
    void dedupSurvivesRestart(@TempDir Path dir) {
        Path file = dir.resolve("k05.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        first.open("REC-K05", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        first.submit("REC-K05", ExecutionFixtures.begin("SEV-K05", 1L, ExecutionFixtures.T0 + 1L));

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        WorkflowStateMachine.SubmitResult replay = second.submit("REC-K05",
                ExecutionFixtures.begin("SEV-K05", 1L, ExecutionFixtures.T0 + 1L));
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, replay.outcome());
        assertEquals(1L, second.current("REC-K05").orElseThrow().version(), "重放不得推进版本");
    }

    @Test
    @DisplayName("K-06 重启后重复登记同标识被判重复，不产生第二条链")
    void registerIdempotentAcrossRestart(@TempDir Path dir) {
        Path file = dir.resolve("k06.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        first.open("REC-K06", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        WorkflowStateMachine.SubmitResult again = second.open("REC-K06", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, again.outcome());
        assertEquals(first.current("REC-K06").orElseThrow(), again.record());
        assertEquals(1, new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings()).size(), "同标识重复登记不得产生第二行");
    }

    @Test
    @DisplayName("K-07 终态记录重启后仍为终态，且摘要六列逐项还原")
    void terminalRecordAndSummarySurvive(@TempDir Path dir) {
        Path file = dir.resolve("k07.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        first.open("REC-K07", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        first.submit("REC-K07", ExecutionFixtures.abortBackend("SEV-K07", 1L, ExecutionFixtures.T0 + 1L,
                "检索库连接被重置，第 3 次仍失败"));
        ExecutionRecord before = first.current("REC-K07").orElseThrow();
        assertTrue(before.isTerminal());
        assertNotNull(before.errorSummary());

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionRecord after = second.current("REC-K07").orElseThrow();
        assertEquals(before.errorSummary().kind(), after.errorSummary().kind());
        assertEquals(before.errorSummary().digest(), after.errorSummary().digest());
        assertEquals(before.errorSummary().rawCodePoints(), after.errorSummary().rawCodePoints());
        assertEquals(before.errorSummary().rawChars(), after.errorSummary().rawChars());
        assertEquals(before.errorSummary().redacted(), after.errorSummary().redacted());
        assertEquals(before.errorSummary().fingerprint(), after.errorSummary().fingerprint());
        assertFalse(second.store().isEventApplied("REC-K07", "SEV-K07-NOT-THERE"));
    }

    @Test
    @DisplayName("K-08 未完成扫描只给非终态记录（终态不得被复活）")
    void unfinishedScanExcludesTerminal(@TempDir Path dir) {
        Path file = dir.resolve("k08.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionFixtures.awaitingRecord(machine, "REC-K08-A", ExecutionFixtures.T0);
        machine.open("REC-K08-B", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-K08-B", ExecutionFixtures.answer("SEV-K08-B", 1L, ExecutionFixtures.T0 + 1L));
        machine.open("REC-K08-C", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);

        DurableStateMachineStore reopened = new DurableStateMachineStore(
                ExecutionFixtures.fileGateway(file), ExecutionFixtures.settings());
        List<ExecutionRow> unfinished = reopened.unfinishedRows();
        assertEquals(2, unfinished.size(), "应为挂起链与登记未推进链");
        assertEquals("REC-K08-A", unfinished.get(0).recordId());
        assertEquals("REC-K08-C", unfinished.get(1).recordId());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, unfinished.get(0).status());
    }

    @Test
    @DisplayName("K-09 扫描结果按标识稳定升序，两次扫描可逐行对账")
    void scanOrderIsStableAcrossRestarts(@TempDir Path dir) {
        Path file = dir.resolve("k09.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        for (String id : List.of("REC-K09-C", "REC-K09-A", "REC-K09-B")) {
            machine.open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        }
        DurableStateMachineStore first = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        DurableStateMachineStore second = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        assertEquals(first.unfinishedRows(), second.unfinishedRows());
        List<String> ids = first.unfinishedRows().stream().map(ExecutionRow::recordId).toList();
        assertEquals(List.of("REC-K09-A", "REC-K09-B", "REC-K09-C"), ids);
    }

    @Test
    @DisplayName("K-10 恢复层在重启现场给出可继续处置，并把链推到终态")
    void recoveryDrivesChainToTerminalAfterRestart(@TempDir Path dir) {
        Path file = dir.resolve("k10.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        first.open("REC-K10", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        first.submit("REC-K10", ExecutionFixtures.begin("SEV-K10", 1L, ExecutionFixtures.T0 + 1L));

        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        WorkflowExecutionRecovery recovery = new WorkflowExecutionRecovery(gateway,
                ExecutionFixtures.settings(), () -> ExecutionFixtures.T0 + 60L);
        RecoveryPlan plan = recovery.inspect("REC-K10");
        assertEquals(RecoveryDisposition.RESUMABLE_FROM_VERSION, plan.disposition());
        assertEquals(1L, plan.version());
        assertEquals(59L, plan.ageSeconds(), "年龄＝判定时钟－记录最后推进时刻（推进发生在 T0＋1）");
        assertTrue(plan.resumable());

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        var result = recovery.restore(second, "REC-K10",
                ExecutionFixtures.answer("SEV-K10-END", 2L, ExecutionFixtures.T0 + 61L));
        assertTrue(result.isPresent(), "可恢复处置必须真的把待生效事件投出去");
        assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, result.get().outcome());
        assertEquals(WorkflowStatus.ANSWERED, second.current("REC-K10").orElseThrow().status());
    }

    @Test
    @DisplayName("K-11 恢复不产生额外写入：连续两次只读判定，行数量不变")
    void inspectIsReadOnly(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("k11.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionFixtures.awaitingRecord(machine, "REC-K11", ExecutionFixtures.T0);
        int linesBefore = java.nio.file.Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8).size();
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        int eventsBefore = gateway.countEvents("REC-K11");
        WorkflowExecutionRecovery recovery = new WorkflowExecutionRecovery(gateway,
                ExecutionFixtures.settings(), () -> ExecutionFixtures.T0 + 10L);
        for (int i = 0; i < 5; i++) {
            recovery.inspect("REC-K11");
            recovery.scanUnfinished();
        }
        assertEquals(eventsBefore, gateway.countEvents("REC-K11"), "判定路径不得写库");
        assertEquals(linesBefore,
                java.nio.file.Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8).size(),
                "判定路径不得追加日志行（尺取文件实际行数，禁取实例内计数器）");
        assertEquals(2L, gateway.findRow("REC-K11").version(), "挂起链＝登记后两步推进");
    }

    @Test
    @DisplayName("K-12 空文件首用即新现场：无历史、无未完成记录")
    void emptyJournalIsCleanSlate(@TempDir Path dir) {
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(dir.resolve("k12.jsonl"));
        assertEquals(0, gateway.countRows());
        assertEquals(0, gateway.findUnfinishedRows(10).size());
        assertNull(gateway.findRow("REC-NOT-EXIST"), "不存在必须读成空，禁抛异常");
        assertEquals(0, gateway.countEvents("REC-NOT-EXIST"));
        assertEquals(FileExecutionRowGateway.LAYER, gateway.layerName());
        assertEquals(0L, gateway.malformedLineCount());
    }
}
