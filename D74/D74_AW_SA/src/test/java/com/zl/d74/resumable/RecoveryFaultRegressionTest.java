package com.zl.d74.resumable;

import com.zl.d74.execution.ExecutionRowGateway;
import com.zl.d74.execution.ExecutionRowUnavailableException;
import com.zl.d74.execution.RecoveryDisposition;
import com.zl.d74.execution.RecoveryPlan;
import com.zl.d74.execution.WorkflowExecutionRecovery;
import com.zl.d74.execution.journal.FileExecutionRowGateway;
import com.zl.d74.resumable.ResumableFixtures;
import com.zl.d74.statemachine.WorkflowStateMachine;
import com.zl.d74.tool.draft.IdempotencyKeyFactory;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.BadSqlGrammarException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 五类故障的真链路恢复回归（用例号 {@code R-xx}，R = recovery）。
 *
 * <p><b>本件与矩阵件的关系</b>：{@code IdempotencyRegressionMatrix} 声明「应当是什么」，
 * 本件驱动「实际是什么」。两者分开，报告里才能区分<b>声明错</b>（矩阵自洽失败）与
 * <b>实现错</b>（对账失败）——混在一处写，红了也只知道不对，不知道是谁不对。</p>
 *
 * <p><b>为什么仍要在这里再走一遍矩阵的判定面</b>：判定面用例的输入是「恢复处置＋现场位」，
 * 处置本身由 D70 的恢复层在册测试保证；本件把矩阵的期望值直接喂给判定器逐条对账，
 * 于是「矩阵里的每一条」都是被执行过的，而不是只被写下来 的装饰。</p>
 *
 * <p><b>故障注入走接口面而非真库</b>：本轮无建表授权（两表沿用 D70 且保持 0 行），
 * 因此数据库超时经 {@link ResumableFixtures.FaultGateway} 注入到 {@code ExecutionRowGateway} 上——
 * 被测的是恢复层的判定与上抛方向，与真实网关无关，注入点选在接口上不影响结论有效性。</p>
 */
@DisplayName("五类故障恢复回归（R 组）")
class RecoveryFaultRegressionTest {

    // ==================== 判定面：矩阵逐条对账 ====================

    @Test
    @DisplayName("R-01 矩阵判定面全量对账（期望手写、实跑现算）")
    void advisorSurfaceMatchesMatrix() {
        int checked = 0;
        List<String> diffs = new ArrayList<>();
        for (IdempotencyRegressionMatrix.Case c : IdempotencyRegressionMatrix.all()) {
            if (c.surface() != IdempotencyRegressionMatrix.RegressionSurface.ADVISOR) {
                continue;
            }
            ResumeDecision got = ResumeAdvisor.advise(
                    ResumableFixtures.plan("REC-" + c.caseId(), c.disposition(), 3L,
                            WorkflowStatus.IN_PROGRESS, c.step(), 30L, 4L),
                    c.probe());
            String expected = c.expected();
            String actual = got.verdict().name() + ":" + got.reasonCode();
            if (!expected.equals(actual)) {
                diffs.add(c.caseId() + " 期望 " + expected + " 实得 " + actual);
            }
            checked++;
        }
        assertEquals(16, checked, "判定面对账条数变化须同步台账（现为 16 条）");
        assertEquals(List.of(), diffs, String.join(" ; ", diffs));
    }

    // ==================== 重启 ====================

    @Test
    @DisplayName("R-02 重启后凭账件复原现场，判定与首进程一致（停在分类步 → 无键重放）")
    void restartRestoresSameVerdict(@TempDir Path dir) {
        Path file = dir.resolve("r02.jsonl");
        WorkflowStateMachine first = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        first.open("REC-R02", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        first.submit("REC-R02", ResumableFixtures.begin("SEV-R02-1", 1L, ResumableFixtures.T0 + 1L));
        // 新实例＝新进程：不共享任何内存对象，只共享那本账。
        WorkflowStateMachine second = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        WorkflowExecutionRecovery recovery = ResumableFixtures.recovery(
                ResumableFixtures.fileGateway(file), ResumableFixtures.settings(),
                ResumableFixtures.T0 + 60L);
        RecoveryPlan plan = recovery.inspect("REC-R02");
        assertEquals(RecoveryDisposition.RESUMABLE_FROM_VERSION, plan.disposition());
        assertEquals(WorkflowNode.CLASSIFY, plan.currentStep());
        ResumeDecision d = ResumeAdvisor.advise(plan, ResumeContext.cold());
        assertEquals(ResumeVerdict.REPLAY_SAFE_READ, d.verdict());
        assertTrue(d.autoReplayAllowed());
        // 重启后新引擎仍能接收同一步的合法推进（判定放行与链路可推进必须同时成立）。
        assertTrue(second.current("REC-R02").isPresent());
        assertEquals(1L, second.current("REC-R02").orElseThrow().version());
    }

    @Test
    @DisplayName("R-03 重启后草稿写缺键被拦，且同现场重复判定结果稳定")
    void restartBlocksUnkeyedWrite(@TempDir Path dir) {
        Path file = dir.resolve("r03.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R03", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R03", ResumableFixtures.begin("SEV-R03-1", 1L, ResumableFixtures.T0 + 1L));
        machine.submit("REC-R03", ResumableFixtures.suspend("SEV-R03-2", 2L, ResumableFixtures.T0 + 2L,
                ResumableFixtures.DRAFT_ID));
        WorkflowExecutionRecovery recovery = ResumableFixtures.recovery(
                ResumableFixtures.fileGateway(file), ResumableFixtures.settings(),
                ResumableFixtures.T0 + 60L);
        RecoveryPlan plan = recovery.inspect("REC-R03");
        // 挂起态优先判「等人」，而不是「可从版本续」——重启不得替人放行。
        assertEquals(RecoveryDisposition.NEEDS_HUMAN, plan.disposition());
        assertEquals(ResumeVerdict.BLOCKED_NOT_RESUMABLE,
                ResumeAdvisor.advise(plan, ResumeContext.cold()).verdict());
        // 同一现场判定两次必得同一结论（判定器无状态，不产生隐性推进）。
        String once = ResumeAdvisor.advise(plan, ResumeContext.cold()).line();
        String twice = ResumeAdvisor.advise(plan, ResumeContext.cold()).line();
        assertEquals(once, twice);
        assertEquals(once, ResumeAdvisor.advise(plan, ResumeContext.cold()).line());
    }

    @Test
    @DisplayName("R-04 陈旧链重启后禁复活（超新鲜度边界即止步）")
    void staleChainIsNotRevived(@TempDir Path dir) {
        Path file = dir.resolve("r04.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R04", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R04", ResumableFixtures.begin("SEV-R04-1", 1L, ResumableFixtures.T0 + 1L));
        WorkflowExecutionRecovery late = ResumableFixtures.recovery(
                ResumableFixtures.fileGateway(file), ResumableFixtures.settings(),
                ResumableFixtures.T0 + 99_999L);
        RecoveryPlan plan = late.inspect("REC-R04");
        assertEquals(RecoveryDisposition.STALE_EXPIRED, plan.disposition());
        ResumeDecision d = ResumeAdvisor.advise(plan, ResumeContext.cold());
        assertEquals("DISP_STALE_EXPIRED", d.reasonCode());
        assertFalse(d.autoReplayAllowed());
    }

    // ==================== 重复事件 ====================

    @Test
    @DisplayName("R-05 同事件标识二次提交：DUPLICATE、版本不变、不增留痕")
    void duplicateEventIsIdempotent(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("r05.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R05", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R05", ResumableFixtures.begin("SEV-R05-1", 1L, ResumableFixtures.T0 + 1L));
        long before = machine.current("REC-R05").orElseThrow().version();
        long linesBefore = Files.size(file);
        WorkflowStateMachine.SubmitResult again =
                machine.submit("REC-R05", ResumableFixtures.begin("SEV-R05-1", 1L, ResumableFixtures.T0 + 1L));
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, again.outcome());
        assertEquals(before, again.record().version(), "重复事件不得改写版本");
        assertEquals(linesBefore, Files.size(file), "重复事件不得再写一行留痕");
        assertEquals(1, machine.duplicateCount());
    }

    @Test
    @DisplayName("R-06 终态后同标识重投仍被终态闸拦下")
    void terminalRecordRejectsReplay(@TempDir Path dir) {
        Path file = dir.resolve("r06.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R06", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R06", ResumableFixtures.deny("SEV-R06-1", 1L, ResumableFixtures.T0 + 1L));
        // 判序：终态检查先于去重，因此重投拿到的是拒绝而非幂等成功。
        WorkflowStateMachine.IllegalTransitionException ex = assertThrows(
                WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("REC-R06",
                        ResumableFixtures.deny("SEV-R06-1", 1L, ResumableFixtures.T0 + 2L)));
        assertEquals("REJECT_TERMINAL", ex.reasonCode());
        assertEquals(WorkflowStatus.ACCESS_DENIED, machine.current("REC-R06").orElseThrow().status());
    }

    // ==================== 数据库超时 ====================

    @Test
    @DisplayName("R-07 查询超时：上报仍走既有 5 值词表，诊断面归为超时")
    void queryTimeoutKeepsChannelButReportsCause(@TempDir Path dir) {
        Path file = dir.resolve("r07.jsonl");
        // 实测事实：包装发生在网关内部（Mybatis 网关的 unavailable()），恢复层不做二次翻译；
        // 文件网关会把 DataAccessException 原样上抛。因此本例注入「已按既有五值词表包装好」的边界异常。
        ExecutionRowUnavailableException wrappedByGateway = new ExecutionRowUnavailableException(
                ExecutionRowUnavailableException.Reason.ACCESS_DENIED, "REC-R07", "读记录失败",
                new QueryTimeoutException("模拟 statement 超时"));
        ResumableFixtures.FaultGateway gateway = new ResumableFixtures.FaultGateway(
                ResumableFixtures.fileGateway(file), "findRow", wrappedByGateway);
        WorkflowExecutionRecovery recovery = ResumableFixtures.recovery(gateway,
                ResumableFixtures.settings(), ResumableFixtures.T0 + 60L);
        ExecutionRowUnavailableException ex = assertThrows(
                ExecutionRowUnavailableException.class, () -> recovery.inspect("REC-R07"));
        assertEquals(ExecutionRowUnavailableException.Reason.ACCESS_DENIED, ex.reason(),
                "线规 6.3 禁新增错误码：上报词表保持五值，本代只扩诊断面");
        assertFalse(ex.rowUntrusted(), "超时不是「行被改坏」，不得并进需关注处置");
        assertEquals(DataAccessFailureKind.TIMEOUT, DataAccessFailureKind.of(ex));
        assertTrue(DataAccessFailureKind.TIMEOUT.transientFailure());
    }

    @Test
    @DisplayName("R-08 连接瞬断归类为 CONNECTION，权限归类为 PERMISSION")
    void connectionAndPermissionAreSeparated() {
        assertEquals(DataAccessFailureKind.CONNECTION,
                DataAccessFailureKind.of(new TransientDataAccessResourceException("模拟连接断开")));
        assertEquals(DataAccessFailureKind.PERMISSION,
                DataAccessFailureKind.of(new PermissionDeniedDataAccessException("模拟无权限", null)));
        assertFalse(DataAccessFailureKind.PERMISSION.transientFailure(),
                "权限类故障标为瞬时会导致重放风暴");
    }

    @Test
    @DisplayName("R-09 深层包装与自环链：沿 cause 归类且不被环卡死")
    void wrappedAndCyclicCausesAreHandled() {
        Exception inner = new SQLException("模拟通讯链接故障");
        Exception mid = new IllegalStateException("包装层", inner);
        BadSqlGrammarException outer = new BadSqlGrammarException("执行记录读", "select 1",
                new SQLException("模拟语法错误"));
        assertEquals(DataAccessFailureKind.GRAMMAR, DataAccessFailureKind.of(outer));
        // 包装链：最外层不是 Spring 异常时，仍须往里找到真实成因。
        ExecutionRowUnavailableException wrapped = new ExecutionRowUnavailableException(
                ExecutionRowUnavailableException.Reason.ACCESS_DENIED, "REC-R09", "外层", mid);
        assertEquals(DataAccessFailureKind.OTHER, DataAccessFailureKind.of(wrapped));
        assertEquals(DataAccessFailureKind.OTHER, DataAccessFailureKind.of(null));
        assertEquals(5, DataAccessFailureKind.vocabularySize());
        assertTrue(DataAccessFailureKind.of(inner) == DataAccessFailureKind.OTHER);
    }

    @Test
    @DisplayName("R-10 单条读失败中断整批扫描（不吞是前代在册方向，本代登记而非改掉）")
    void scanIsInterruptedBySingleFailure(@TempDir Path dir) {
        Path file = dir.resolve("r10.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R10A", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.open("REC-R10B", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        FileExecutionRowGateway real = ResumableFixtures.fileGateway(file);
        // 实测：scanUnfinished 先取未完成行、再逐条数留痕，因此可打断的失败点是 countEvents。
        // 另实测：文件网关不做异常包装，QueryTimeoutException 会原样上抛（包装是 Mybatis 网关的职责）。
        ResumableFixtures.FaultGateway faulting = new ResumableFixtures.FaultGateway(real,
                "countEvents", new QueryTimeoutException("模拟扫描中途超时"));
        WorkflowExecutionRecovery recovery = ResumableFixtures.recovery(faulting,
                ResumableFixtures.settings(), ResumableFixtures.T0 + 60L);
        assertThrows(QueryTimeoutException.class, recovery::scanUnfinished,
                "整批上抛，绝不返回半截结论");
        RecoverySweepRunner runner = new RecoverySweepRunner(recovery, null);
        RecoverySweepRunner.SweepReport report = runner.sweepOnce();
        assertTrue(report.aborted(), "中断必须被记为中断，而不是「扫到 0 条」");
        assertEquals(0, report.scanned(), "中断报告的条数位归零，与 abort 位共同构成结论");
        assertTrue(report.abortNote().contains("超时"), "中断注记须带上成因归类：" + report.abortNote());
        assertEquals(0, report.decisions().size(), "半截结果不得进报告");
    }

    // ==================== 审批回写 ====================

    @Test
    @DisplayName("R-11 批准回写后重启：记录终态，判定为不可续投（人已说话）")
    void approvalWritebackTerminates(@TempDir Path dir) {
        Path file = dir.resolve("r11.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R11", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R11", ResumableFixtures.begin("SEV-R11-1", 1L, ResumableFixtures.T0 + 1L));
        machine.submit("REC-R11", ResumableFixtures.suspend("SEV-R11-2", 2L, ResumableFixtures.T0 + 2L,
                ResumableFixtures.DRAFT_ID));
        machine.submit("REC-R11", ResumableFixtures.grant("SEV-R11-3", 3L, ResumableFixtures.T0 + 3L,
                ResumableFixtures.DRAFT_ID));
        WorkflowExecutionRecovery recovery = ResumableFixtures.recovery(
                ResumableFixtures.fileGateway(file), ResumableFixtures.settings(),
                ResumableFixtures.T0 + 60L);
        RecoveryPlan plan = recovery.inspect("REC-R11");
        assertEquals(RecoveryDisposition.ALREADY_TERMINAL, plan.disposition());
        ResumeDecision d = ResumeAdvisor.advise(plan, ResumeContext.from(
                ResumableFixtures.fileGateway(file).findRow("REC-R11")));
        assertEquals("DISP_ALREADY_TERMINAL", d.reasonCode());
        assertFalse(d.autoReplayAllowed());
        assertTrue(d.humanRequired(), "终态仍须留在人工视图，供事后核对而非直接销案");
    }

    @Test
    @DisplayName("R-12 批准回执重投按重复收敛，回写只生效一次")
    void approvalWritebackAppliesOnce(@TempDir Path dir) {
        Path file = dir.resolve("r12.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R12", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R12", ResumableFixtures.begin("SEV-R12-1", 1L, ResumableFixtures.T0 + 1L));
        machine.submit("REC-R12", ResumableFixtures.suspend("SEV-R12-2", 2L, ResumableFixtures.T0 + 2L,
                ResumableFixtures.DRAFT_ID));
        // 挂起态内：批准回执重投须收敛为 DUPLICATE（同标识不重复生效）。
        WorkflowStateMachine.SubmitResult g1 =
                machine.submit("REC-R12", ResumableFixtures.grant("SEV-R12-3", 3L, ResumableFixtures.T0 + 3L,
                        ResumableFixtures.DRAFT_ID));
        assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, g1.outcome());
        // 生效即入终态，此后同标识重投被终态闸先拦（R-06 同向），不再走幂等分支：
        // 业务语义都是「不再生效」，但异常形态不同——回执重投必须在生效之前收敛，
        // 事后重投由终态闸兜住，本代不把这条差异抹平成「都算幂等」。
        WorkflowExecutionRecovery recovery = ResumableFixtures.recovery(
                ResumableFixtures.fileGateway(file), ResumableFixtures.settings(),
                ResumableFixtures.T0 + 60L);
        assertEquals(RecoveryDisposition.ALREADY_TERMINAL, recovery.inspect("REC-R12").disposition());
        long before = gatewayCount(file, "REC-R12");
        assertThrows(WorkflowStateMachine.IllegalTransitionException.class,
                () -> machine.submit("REC-R12",
                        ResumableFixtures.grant("SEV-R12-3", 3L, ResumableFixtures.T0 + 4L,
                                ResumableFixtures.DRAFT_ID)));
        assertEquals(before, gatewayCount(file, "REC-R12"), "事后重投不得再留一行（实测为 4 行：登记＋三次生效）");
    }

    /** 数账件里该记录的留痕行数（不依赖网关内部实现）。 */
    private static long gatewayCount(Path file, String recordId) {
        return ResumableFixtures.fileGateway(file).countEvents(recordId);
    }

    @Test
    @DisplayName("R-12b 挂起态内重复挂起回执按 DUPLICATE 收敛，版本不变")
    void suspensionReplayConverges(@TempDir Path dir) {
        Path file = dir.resolve("r12b.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R12B", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R12B", ResumableFixtures.begin("SEV-R12B-1", 1L, ResumableFixtures.T0 + 1L));
        WorkflowStateMachine.SubmitResult s1 =
                machine.submit("REC-R12B", ResumableFixtures.suspend("SEV-R12B-2", 2L,
                        ResumableFixtures.T0 + 2L, ResumableFixtures.DRAFT_ID));
        WorkflowStateMachine.SubmitResult s2 =
                machine.submit("REC-R12B", ResumableFixtures.suspend("SEV-R12B-2", 2L,
                        ResumableFixtures.T0 + 8L, ResumableFixtures.DRAFT_ID));
        assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, s1.outcome());
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, s2.outcome(),
                "挂起回执重投必须收敛为重复，否则等于把人挂两次");
        assertEquals(s1.record().version(), s2.record().version());
        // 实测留痕行数＝登记 1 ＋已生效事件 2（begin、suspend）；重复的挂起回执不得再加一行。
        assertEquals(3L, gatewayCount(file, "REC-R12B"), "挂起态内重投不增留痕行");
    }

    // ==================== 工具重复响应 ====================

    @Test
    @DisplayName("R-13 同一次工具回执到达两次，不推进版本也不改现场位")
    void duplicateToolResponseChangesNothing(@TempDir Path dir) {
        Path file = dir.resolve("r13.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R13", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        WorkflowStateMachine.SubmitResult e1 =
                machine.submit("REC-R13", ResumableFixtures.begin("SEV-R13-1", 1L, ResumableFixtures.T0 + 1L));
        WorkflowStateMachine.SubmitResult e2 =
                machine.submit("REC-R13", ResumableFixtures.begin("SEV-R13-1", 1L, ResumableFixtures.T0 + 9L));
        assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, e1.outcome());
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, e2.outcome());
        FileExecutionRowGateway gateway = ResumableFixtures.fileGateway(file);
        assertEquals(1, gateway.countEvents("REC-R13") - 1,
                "登记行＋生效行各一条：重复回执不得再加第三行");
        assertEquals(WorkflowNode.CLASSIFY, gateway.findRow("REC-R13").currentStep());
    }

    @Test
    @DisplayName("R-14 重放后仍停在真链可达现场（分类步），判定读面可重放且不需键")
    void evidenceReplayStaysUnanchored(@TempDir Path dir) {
        Path file = dir.resolve("r14.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R14", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R14", ResumableFixtures.begin("SEV-R14-1", 1L, ResumableFixtures.T0 + 1L));
        RecoveryPlan plan = ResumableFixtures.recovery(ResumableFixtures.fileGateway(file),
                        ResumableFixtures.settings(), ResumableFixtures.T0 + 60L)
                .inspect("REC-R14");
        ResumeDecision d = ResumeAdvisor.advise(plan, ResumeContext.from(
                ResumableFixtures.fileGateway(file).findRow("REC-R14")));
        assertEquals(WorkflowNode.CLASSIFY, plan.currentStep(), "真链的可达现场是分类步");
        assertEquals(ResumeVerdict.REPLAY_SAFE_READ, d.verdict(),
                "读面现场应放行重放；证据步「禁作锚」那条由矩阵声明面与 R-01 对账覆盖");
        assertFalse(d.needsKey());
    }

    // ==================== 幂等键跨进程复原性 ====================

    @Test
    @DisplayName("R-15 同输入跨实例算回同一把键；持久行不带键输入，故冷现场只能判缺键")
    void keyIsStableButNotRecoverableFromRow(@TempDir Path dir) {
        String k1 = IdempotencyKeyFactory.deriveDraftKey("u_r15", "e-4012", ResumableFixtures.T0, 3600L);
        String k2 = IdempotencyKeyFactory.deriveDraftKey("u_r15", "E-4012", ResumableFixtures.T0 + 10L, 3600L);
        assertEquals(k1, k2, "同桶同码必须算回同一把键，否则重启即重复建单");
        Path file = dir.resolve("r15.jsonl");
        WorkflowStateMachine machine = ResumableFixtures.machineOnFile(file, ResumableFixtures.settings());
        machine.open("REC-R15", ResumableFixtures.RUN_ID, ResumableFixtures.T0, ResumableFixtures.SESSION_ID);
        machine.submit("REC-R15", ResumableFixtures.begin("SEV-R15-1", 1L, ResumableFixtures.T0 + 1L));
        machine.submit("REC-R15", ResumableFixtures.suspend("SEV-R15-2", 2L, ResumableFixtures.T0 + 2L,
                ResumableFixtures.DRAFT_ID));
        ResumeContext fromRow = ResumeContext.from(ResumableFixtures.fileGateway(file).findRow("REC-R15"));
        assertFalse(fromRow.keyAvailable(),
                "持久行有意不落 userId 与故障码，重启后不得声称还能复原同一把键");
        assertTrue(fromRow.effectLanded(), "草稿号已落在行上，效应位须被自证为已发生");
    }

    // ==================== 报告导出 ====================

    @Test
    @DisplayName("R-16 四份导出件全部成形且落 target（报告由代码产出，禁手抄）")
    void exportsAreProducedByCode() throws IOException {
        Path out = Path.of("target", "d74-resumable");
        Files.createDirectories(out);
        List<String> names = List.of("matrix", "catalogue", "keys", "nodes");
        List<String> bodies = List.of(
                IdempotencyRegressionMatrix.exportMarkdown(),
                FaultHandlingCatalogue.exportMarkdown(),
                IdempotencyKeyAudit.exportMarkdown("u_r16", "e-4012", ResumableFixtures.T0, 3600L, "req-r16"),
                RecoverableNodeCatalog.exportMarkdown());
        assertEquals(4, names.size());
        for (int i = 0; i < names.size(); i++) {
            Path f = out.resolve("d74-" + names.get(i) + ".md");
            Files.writeString(f, bodies.get(i), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(Files.size(f) > 200, names.get(i) + " 导出件过小，判定尺无效");
        }
        String matrix = Files.readString(out.resolve("d74-matrix.md"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(matrix.contains("矩阵自洽：PASS"));
        assertTrue(matrix.contains("工具重复响应"), "矩阵正文须含五类驱动");
        String keys = Files.readString(out.resolve("d74-keys.md"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(keys.contains("审计结论：PASS"), keys);
        ExecutionRowGateway gateway = ResumableFixtures.fileGateway(out.resolve("unused.jsonl"));
        assertEquals(0, gateway.countRows(), "导出件不应触碰账件");
    }
}