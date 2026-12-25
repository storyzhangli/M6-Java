package com.zl.d72.resumable;

import com.zl.d72.execution.ExecutionRowGateway;
import com.zl.d72.execution.WorkflowExecutionRecovery;
import com.zl.d72.execution.journal.FileExecutionRowGateway;
import com.zl.d72.statemachine.WorkflowStateMachine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 恢复扫描与调度位尺（用例号 {@code S-xx}，S = sweep）。
 *
 * <p>本代刻意<b>不</b>把恢复层接进主链（D70 的 W-02／W-03 边界在册），因此扫描器必须能
 * 在「未接线」状态下安全存在——这正是 S-01 要钉的：接线位存在不等于已经在跑。</p>
 */
@DisplayName("恢复扫描与调度位（S 组）")
class RecoverySweepRunnerTest {

    @Test
    @DisplayName("S-01 未接线扫描器返回空报告而非抛（调度位可安全先落）")
    void unwiredRunnerIsInert() {
        RecoverySweepRunner runner = new RecoverySweepRunner(null, null);
        assertFalse(runner.wired());
        RecoverySweepRunner.SweepReport report = runner.sweepOnce();
        assertEquals(0, report.scanned());
        assertFalse(report.aborted());
        assertEquals(List.of(), report.decisions());
        assertEquals(List.of(), runner.attentionNeeded(report));
        assertTrue(report.summary().contains("扫描=0"));
    }

    @Test
    @DisplayName("S-02 空账扫描：扫到 0 条，且与「扫失败」严格区分")
    void emptyJournalScansToZero(@TempDir Path dir) {
        Path file = dir.resolve("s02.jsonl");
        ExecutionRowGateway gateway = ResumableFixtures.fileGateway(file);
        RecoverySweepRunner runner = new RecoverySweepRunner(
                ResumableFixtures.recovery(gateway, ResumableFixtures.settings(),
                        ResumableFixtures.T0 + 60L), null);
        assertTrue(runner.wired());
        assertEquals(0, runner.sweepOnce().scanned());
        // 实测：网关构造即落账件（文件存在不等于被写过），只扫不写的尺要用行数而不是存在性。
        assertEquals(0, gateway.countRows(), "只扫不写：扫描不得产生记录");
    }

    @Test
    @DisplayName("S-03 扫到未完成链时逐条给判定并按位计数")
    void scansUnfinishedChains(@TempDir Path dir) {
        Path file = dir.resolve("s03.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-S03A", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-S03A", ResumableFixtures.begin("SEV-S03A-1", 1L, ResumableFixtures.T0 + 1L));
        machine.open("REC-S03B", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        RecoverySweepRunner runner = new RecoverySweepRunner(
                ResumableFixtures.recovery(ResumableFixtures.fileGateway(file),
                        ResumableFixtures.settings(), ResumableFixtures.T0 + 60L), null);
        RecoverySweepRunner.SweepReport report = runner.sweepOnce();
        assertEquals(2, report.scanned(), "两条未完成链都须被扫到");
        assertEquals(report.scanned(), report.decisions().size(), "行集与条数必须一致");
        assertTrue(report.autoReplayable() >= 1,
                "已推进那条停在分类步，属可自动重放: " + report.summary());
        assertTrue(report.summary().contains("中断=否"));
    }

    @Test
    @DisplayName("S-04 扫描本身失败时报「中断」，不得伪报为「扫到 0 条」")
    void scanFailureIsVisible(@TempDir Path dir) {
        Path file = dir.resolve("s04.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-S04", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        FileExecutionRowGateway real = ResumableFixtures.fileGateway(file);
        ResumableFixtures.FaultGateway faulting = new ResumableFixtures.FaultGateway(real,
                "findUnfinishedRows", new org.springframework.dao.QueryTimeoutException("模拟查询超时"));
        RecoverySweepRunner runner = new RecoverySweepRunner(
                ResumableFixtures.recovery(faulting, ResumableFixtures.settings(),
                        ResumableFixtures.T0 + 60L), null);
        RecoverySweepRunner.SweepReport report = runner.sweepOnce();
        assertTrue(report.aborted(), "读扫描失败必须报中断，否则故障被翻译成「没有未完成流程」");
        assertEquals(0, report.scanned());
        assertTrue(report.abortNote().contains("查询/锁等待超时"), report.abortNote());
        assertTrue(report.abortNote().contains("QueryTimeoutException"), report.abortNote());
    }

    @Test
    @DisplayName("S-05 需人工子集只含人工位判定，且与扫描结论同源")
    void attentionSubsetIsConsistent(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("s05.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-S05", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-S05", ResumableFixtures.begin("SEV-S05-1", 1L, ResumableFixtures.T0 + 1L));
        machine.submit("REC-S05", ResumableFixtures.suspend("SEV-S05-2", 2L, ResumableFixtures.T0 + 2L,
                ResumableFixtures.DRAFT_ID));
        WorkflowExecutionRecovery recovery = ResumableFixtures.recovery(
                ResumableFixtures.fileGateway(file), ResumableFixtures.settings(),
                ResumableFixtures.T0 + 60L);
        RecoverySweepRunner runner = new RecoverySweepRunner(recovery, null);
        RecoverySweepRunner.SweepReport report = runner.sweepOnce();
        List<ResumeDecision> human = runner.attentionNeeded(report);
        assertFalse(human.isEmpty(), "挂起待人工的记录必须进入人工子集");
        for (ResumeDecision d : human) {
            assertTrue(d.humanRequired(), d.line());
            assertFalse(d.autoReplayAllowed(), d.line());
        }
        assertEquals(human.size(), report.humanRequired(),
                "人工子集条数须与扫描计数一致（两处口径不得各算一遍）");
        assertTrue(Files.exists(file), "现场必须由账件承载，否则用例等于只验内存");
    }

    @Test
    @DisplayName("S-06 调度位默认关闭且恢复层缺席时不隐式推接线")
    void schedulingGuardIsOffByDefault() throws IOException {
        Path src = Path.of("src/main/java/com/zl/d72/resumable/RecoverySweepConfiguration.java");
        assertTrue(Files.exists(src), "调度位源码缺失，尺无效: " + src.toAbsolutePath());
        String body = Files.readString(src, StandardCharsets.UTF_8);
        assertTrue(body.contains("ConditionalOnProperty"), "开关缺失即等于无条件启动调度");
        assertTrue(body.contains("havingValue = \"true\""));
        // 只看开关注解那一行：类注释里会正写「不写 matchIfMissing」，按全文判会假红。
        String gate = Arrays.stream(body.split("\n")).filter(x -> x.contains("@ConditionalOnProperty(")).findFirst().orElse("");
        assertTrue(gate.contains("havingValue"), "开关缺 havingValue 即等于无条件启动调度");
        assertFalse(gate.contains("matchIfMissing"), "开关行带 matchIfMissing 会翻转为默认开启");
        assertTrue(body.contains("ObjectProvider"), "直接注入会绕过 D70 的 W-02/W-03 边界");
        assertFalse(body.contains("new DurableStateMachineStore("), "调度位不得自行构造持久存储");
        assertFalse(body.contains("WorkflowExecutionProperties"), "调度位不得消费前代属性件（W-02 尺）");
        assertNotNull(body);
    }
}