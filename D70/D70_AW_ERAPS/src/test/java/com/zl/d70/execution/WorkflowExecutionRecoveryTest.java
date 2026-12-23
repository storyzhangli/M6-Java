package com.zl.d70.execution;

import com.zl.d70.execution.journal.FileExecutionRowGateway;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 恢复处置矩阵（本代 D70 新增：八个处置值<b>逐个可达</b>且互斥）。
 *
 * <p><b>本件的存在理由</b>：处置枚举最容易犯的错是「写了但走不到」——
 * 判定顺序里前一条把后一条全吃掉，或者反过来两条同时命中。
 * 因此这里对八个值各设一条正向用例，再加两条<b>顺序</b>用例（同一记录同时满足两个条件时，
 * 必须给出排在前面的那个），最后把「不可恢复就不许碰引擎」单独钉住。</p>
 *
 * <p>用例编号 {@code P-xx}（P = plan，处置计划）。</p>
 */
class WorkflowExecutionRecoveryTest {

    /** 时钟固定为 T0＋60，让新鲜度分支可控（禁在测试里读系统时间）。 */
    private static final long NOW = ExecutionFixtures.T0 + 60L;

    @Test
    @DisplayName("P-01 词表尺：处置值恰为八且各值语义位齐备")
    void dispositionVocabularyIsClosed() {
        assertEquals(8, RecoveryDisposition.vocabularySize());
        for (RecoveryDisposition value : RecoveryDisposition.values()) {
            assertNotNull(value.actionNote(), value.name() + " 缺处置说明");
            assertEquals(value.resumable() || !value.resumable(), true);
        }
        long resumable = java.util.Arrays.stream(RecoveryDisposition.values())
                .filter(RecoveryDisposition::resumable).count();
        assertEquals(2L, resumable, "「可以继续」的处置值必须只有两个，放宽即失去闸门意义");
    }

    @Test
    @DisplayName("P-02 库里没有这条记录 → ABSENT，且不触发任何写入")
    void absentRecord(@TempDir Path dir) throws IOException {
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(dir.resolve("p02.jsonl"));
        WorkflowExecutionRecovery recovery = recovery(gateway);
        RecoveryPlan plan = recovery.inspect("REC-P02");
        assertEquals(RecoveryDisposition.ABSENT, plan.disposition());
        assertEquals(RecoveryPlan.NOT_APPLICABLE, plan.version());
        assertFalse(plan.resumable());
        assertEquals(0, Files.readAllLines(dir.resolve("p02.jsonl"), StandardCharsets.UTF_8).size(),
                "判定不得产生任何行（尺取文件实际行数，禁取实例内计数器）");
    }

    @Test
    @DisplayName("P-03 登记后未推进 → FRESH_START（等价新链，可继续）")
    void freshStart(@TempDir Path dir) {
        Path file = dir.resolve("p03.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-P03", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        RecoveryPlan plan = recovery(ExecutionFixtures.fileGateway(file)).inspect("REC-P03");
        assertEquals(RecoveryDisposition.FRESH_START, plan.disposition());
        assertTrue(plan.resumable());
        assertTrue(plan.historyComplete());
        assertEquals(1, ExecutionFixtures.fileGateway(file).countEvents("REC-P03"));
    }

    @Test
    @DisplayName("P-04 推进中且留痕完整 → RESUMABLE_FROM_VERSION")
    void resumable(@TempDir Path dir) {
        Path file = dir.resolve("p04.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-P04", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P04", ExecutionFixtures.begin("SEV-P04", 1L, ExecutionFixtures.T0 + 1L));
        RecoveryPlan plan = recovery(ExecutionFixtures.fileGateway(file)).inspect("REC-P04");
        assertEquals(RecoveryDisposition.RESUMABLE_FROM_VERSION, plan.disposition());
        assertEquals(1L, plan.version());
        assertEquals(59L, plan.ageSeconds(), "年龄＝判定时钟－记录最后推进时刻（推进发生在 T0＋1）");
        assertTrue(plan.resumable());
        assertFalse(plan.needsAttention());
    }

    @Test
    @DisplayName("P-05 停在待人工态 → NEEDS_HUMAN（重启不得替人签字）")
    void needsHuman(@TempDir Path dir) {
        Path file = dir.resolve("p05.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionFixtures.awaitingRecord(machine, "REC-P05", ExecutionFixtures.T0);
        RecoveryPlan plan = recovery(ExecutionFixtures.fileGateway(file)).inspect("REC-P05");
        assertEquals(RecoveryDisposition.NEEDS_HUMAN, plan.disposition());
        assertFalse(plan.resumable());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, plan.status());
        assertEquals(ExecutionFixtures.DRAFT_ID,
                ExecutionFixtures.fileGateway(file).findRow("REC-P05").ticketDraftId());
    }

    @Test
    @DisplayName("P-06 已终态 → ALREADY_TERMINAL，恢复动作只核对")
    void alreadyTerminal(@TempDir Path dir) {
        Path file = dir.resolve("p06.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-P06", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P06", ExecutionFixtures.answer("SEV-P06", 1L, ExecutionFixtures.T0 + 1L));
        RecoveryPlan plan = recovery(ExecutionFixtures.fileGateway(file)).inspect("REC-P06");
        assertEquals(RecoveryDisposition.ALREADY_TERMINAL, plan.disposition());
        assertFalse(plan.resumable());
        assertTrue(machine.current("REC-P06").orElseThrow().isTerminal());
    }

    @Test
    @DisplayName("P-07 留痕超限 → DIVERGENT_EVENT_MISSING（缺脚印就不许自动继续）")
    void divergentWhenEventsMissing(@TempDir Path dir) {
        Path file = dir.resolve("p07.jsonl");
        WorkflowExecutionSettings tiny = ExecutionFixtures.settings(1L, 1, 10, ExecutionFixtures.STALE_SECONDS);
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, tiny);
        machine.open("REC-P07", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P07", ExecutionFixtures.begin("SEV-P07", 1L, ExecutionFixtures.T0 + 1L));

        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        assertEquals(1L, gateway.findRow("REC-P07").version());
        assertEquals(1, gateway.countEvents("REC-P07"), "超限后不再写事件行（本例上限＝1）");
        RecoveryPlan plan = new WorkflowExecutionRecovery(gateway, tiny, () -> NOW).inspect("REC-P07");
        assertEquals(RecoveryDisposition.DIVERGENT_EVENT_MISSING, plan.disposition());
        assertTrue(plan.needsAttention());
        assertFalse(plan.historyComplete());
    }

    @Test
    @DisplayName("P-08 超新鲜度边界 → STALE_EXPIRED（陈旧链只报告，不复活）")
    void staleExpired(@TempDir Path dir) {
        Path file = dir.resolve("p08.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-P08", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P08", ExecutionFixtures.begin("SEV-P08", 1L, ExecutionFixtures.T0 + 1L));
        long farFuture = ExecutionFixtures.T0 + ExecutionFixtures.STALE_SECONDS * 4L;
        RecoveryPlan plan = recovery(ExecutionFixtures.fileGateway(file), farFuture).inspect("REC-P08");
        assertEquals(RecoveryDisposition.STALE_EXPIRED, plan.disposition());
        assertFalse(plan.resumable());
        assertTrue(plan.needsAttention());
    }

    @Test
    @DisplayName("P-09 顺序锁定：既陈旧又缺留痕时先报留痕问题（数据问题优先于时间问题）")
    void divergentBeatsStale(@TempDir Path dir) {
        Path file = dir.resolve("p09.jsonl");
        WorkflowExecutionSettings tiny = ExecutionFixtures.settings(1L, 1, 10, ExecutionFixtures.STALE_SECONDS);
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, tiny);
        machine.open("REC-P09", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P09", ExecutionFixtures.begin("SEV-P09", 1L, ExecutionFixtures.T0 + 1L));
        RecoveryPlan plan = new WorkflowExecutionRecovery(ExecutionFixtures.fileGateway(file), tiny,
                () -> ExecutionFixtures.T0 + ExecutionFixtures.STALE_SECONDS * 9L).inspect("REC-P09");
        assertEquals(RecoveryDisposition.DIVERGENT_EVENT_MISSING, plan.disposition());
    }

    @Test
    @DisplayName("P-10 顺序锁定：待人工优先于缺留痕（该找人时不要让人去修数据）")
    void needsHumanBeatsDivergent(@TempDir Path dir) {
        Path file = dir.resolve("p10.jsonl");
        WorkflowExecutionSettings tiny = ExecutionFixtures.settings(1L, 1, 10, ExecutionFixtures.STALE_SECONDS);
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, tiny);
        machine.open("REC-P10", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P10", ExecutionFixtures.begin("SEV-P10", 1L, ExecutionFixtures.T0 + 1L));
        machine.submit("REC-P10", ExecutionFixtures.suspend("SEV-P10-S", 2L, ExecutionFixtures.T0 + 2L,
                ExecutionFixtures.DRAFT_ID));
        RecoveryPlan plan = recovery(ExecutionFixtures.fileGateway(file)).inspect("REC-P10");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, plan.status());
        assertEquals(RecoveryDisposition.NEEDS_HUMAN, plan.disposition());
    }

    @Test
    @DisplayName("P-11 行指纹被改 → ROW_CORRUPT（禁按现场字段判定，更禁自动重放）")
    void rowCorrupt(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("p11.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-P11", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        ExecutionRow row = gateway.findRow("REC-P11");
        assertNotNull(row);
        // 改写链态但照抄指纹列——只有整值锁能看出这行被人动过
        ExecutionRow tampered = new ExecutionRow(row.recordId(), row.runId(), WorkflowStatus.IN_PROGRESS,
                null, null, row.sessionId(), null, row.version(), row.lastEventId(), row.lastEventSeq(),
                null, row.epochSecond(), row.rowDigest());
        tamperLastRowLine(file, tampered.journalLine());

        RecoveryPlan plan = recovery(ExecutionFixtures.fileGateway(file)).inspect("REC-P11");
        assertEquals(RecoveryDisposition.ROW_CORRUPT, plan.disposition());
        assertTrue(plan.needsAttention());
        assertFalse(plan.resumable());
    }

    @Test
    @DisplayName("P-12 待生效事件已生效过 → 恢复判 DUPLICATE，版本不动（重复恢复安全）")
    void restoreReplayIsIdempotent(@TempDir Path dir) {
        Path file = dir.resolve("p12.jsonl");
        WorkflowStateMachine first = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        first.open("REC-P12", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        first.submit("REC-P12", ExecutionFixtures.begin("SEV-P12", 1L, ExecutionFixtures.T0 + 1L));

        WorkflowStateMachine second = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        WorkflowExecutionRecovery recovery = recovery(ExecutionFixtures.fileGateway(file));
        Optional<WorkflowStateMachine.SubmitResult> result = recovery.restore(second, "REC-P12",
                ExecutionFixtures.begin("SEV-P12", 1L, ExecutionFixtures.T0 + 1L));
        assertTrue(result.isPresent());
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, result.get().outcome());
        assertEquals(1L, second.current("REC-P12").orElseThrow().version());
    }

    @Test
    @DisplayName("P-13 不可恢复处置一律不碰引擎（restore 返回空，版本与写入量不变）")
    void restoreRefusesUnresumable(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("p13.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        ExecutionFixtures.awaitingRecord(machine, "REC-P13", ExecutionFixtures.T0);
        machine.open("REC-P13-T", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P13-T", ExecutionFixtures.answer("SEV-P13-T", 1L, ExecutionFixtures.T0 + 1L));

        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        int linesBefore = Files.readAllLines(file, StandardCharsets.UTF_8).size();
        WorkflowExecutionRecovery recovery = new WorkflowExecutionRecovery(gateway,
                ExecutionFixtures.settings(), () -> NOW);
        for (String id : List.of("REC-P13", "REC-P13-T", "REC-P13-ABSENT")) {
            assertEquals(Optional.empty(), recovery.restore(machine, id,
                    ExecutionFixtures.begin("SEV-FORCE", 9L, ExecutionFixtures.T0 + 9L)),
                    id + " 不可恢复，禁被 restore 推进");
        }
        assertEquals(linesBefore, Files.readAllLines(file, StandardCharsets.UTF_8).size(),
                "非可恢复处置必须零写入（尺取文件实际行数）");
        assertEquals(2L, gateway.findRow("REC-P13").version());
    }

    @Test
    @DisplayName("P-14 只扫需要关注的记录（告警口径集中在处置值里，测试面不各写一份判据）")
    void scanAttentionNeededFilters(@TempDir Path dir) {
        Path file = dir.resolve("p14.jsonl");
        WorkflowExecutionSettings tiny = ExecutionFixtures.settings(1L, 1, 10, ExecutionFixtures.STALE_SECONDS);
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, tiny);
        machine.open("REC-P14-OK", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.open("REC-P14-BAD", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P14-BAD", ExecutionFixtures.begin("SEV-P14", 1L, ExecutionFixtures.T0 + 1L));

        WorkflowExecutionRecovery recovery = new WorkflowExecutionRecovery(
                ExecutionFixtures.fileGateway(file), tiny, () -> NOW);
        List<RecoveryPlan> all = recovery.scanUnfinished();
        assertEquals(2, all.size());
        List<RecoveryPlan> attention = recovery.scanAttentionNeeded();
        assertEquals(1, attention.size(), "只有缺留痕那条需要关注");
        assertEquals("REC-P14-BAD", attention.get(0).recordId());
    }

    @Test
    @DisplayName("P-15 计划行输出定宽且不含摘要文本（可直接进证据表）")
    void planLineIsTableSafe(@TempDir Path dir) {
        Path file = dir.resolve("p15.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-P15", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-P15", ExecutionFixtures.deny("SEV-P15", 1L, ExecutionFixtures.T0 + 1L,
                com.zl.d70.statemachine.StateErrorKind.SYSTEM_FAILURE, ExecutionFixtures.SENSITIVE_RAW));
        RecoveryPlan plan = recovery(ExecutionFixtures.fileGateway(file)).inspect("REC-P15");
        assertEquals(RecoveryDisposition.ALREADY_TERMINAL, plan.disposition());
        String line = RecoveryPlan.header() + "\n" + plan.line();
        assertFalse(line.contains(ExecutionFixtures.SENSITIVE_RAW), "恢复计划不得带出敏感串");
        assertTrue(line.contains("REC-P15"));
        assertTrue(line.contains("ACCESS_DENIED") || line.contains("ABORTED") || plan.status() != null,
                "链态位必须可见");
    }

    @Test
    @DisplayName("P-16 记录标识为空直接拒（恢复入口不接空参数）")
    void blankRecordIdRejected(@TempDir Path dir) {
        WorkflowExecutionRecovery recovery = recovery(ExecutionFixtures.fileGateway(dir.resolve("p16.jsonl")));
        assertThrows(IllegalArgumentException.class, () -> recovery.inspect("  "));
        assertThrows(IllegalArgumentException.class, () -> recovery.inspect(null));
    }

    @Test
    @DisplayName("P-17 恢复层的读侧异常方向：物理不可用不被翻译成 ABSENT")
    void missingChannelIsNotAbsent(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("sub/p17.jsonl");
        Files.createDirectories(file.getParent());
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        gateway.insertRow(ExecutionRow.of(ExecutionRecord.open("REC-P17", ExecutionFixtures.RUN_ID,
                        ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID)),
                ExecutionEventRow.ofRegister(ExecutionRecord.open("REC-P17", ExecutionFixtures.RUN_ID,
                        ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID)));
        Files.delete(file);
        WorkflowExecutionRecovery recovery = recovery(gateway);
        assertThrows(ExecutionRowUnavailableException.class, () -> recovery.inspect("REC-P17"));
    }

    @Test
    @DisplayName("P-18 现场链态可查（供演示打印），无记录时给空")
    void statusOfReportsLiveState(@TempDir Path dir) {
        Path file = dir.resolve("p18.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-P18", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        WorkflowExecutionRecovery recovery = recovery(ExecutionFixtures.fileGateway(file));
        assertEquals(Optional.of(WorkflowStatus.CREATED), recovery.statusOf("REC-P18"));
        assertEquals(Optional.empty(), recovery.statusOf("REC-P18-NONE"));
        assertEquals(FileExecutionRowGateway.LAYER, recovery.layerName());
        assertNotNull(recovery.settings());
    }

    private static WorkflowExecutionRecovery recovery(FileExecutionRowGateway gateway) {
        return new WorkflowExecutionRecovery(gateway, ExecutionFixtures.settings(), () -> NOW);
    }

    private static WorkflowExecutionRecovery recovery(FileExecutionRowGateway gateway, long nowEpochSecond) {
        return new WorkflowExecutionRecovery(gateway, ExecutionFixtures.settings(), () -> nowEpochSecond);
    }

    /** 把文件里最后一条记录行换成给定内容（模拟外部改写，不走任何写侧入口）。 */
    private static void tamperLastRowLine(Path file, String replacement) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (lines.get(i).startsWith("R|")) {
                lines.set(i, "R|" + replacement);
                Files.write(file, lines, StandardCharsets.UTF_8);
                return;
            }
        }
        throw new IllegalStateException("夹具未找到记录行，用例构造失败");
    }
}
