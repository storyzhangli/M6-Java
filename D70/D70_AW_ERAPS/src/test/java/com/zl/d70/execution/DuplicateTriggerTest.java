package com.zl.d70.execution;

import com.zl.d70.execution.journal.FileExecutionRowGateway;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.InMemoryStateMachineStore;
import com.zl.d70.statemachine.StateMachineStore;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 重复触发与去重（本代 D70 新增，需求「测试重复事件与重复触发」的落点）。
 *
 * <p><b>刻意分三层测</b>：引擎层（{@code machine.submit} 重投同一标识）、
 * 存储层（{@code store.isEventApplied}）、网关层（{@code gateway.applyCas} 撞唯一键）。
 * 只测引擎层是不够的——引擎判序第一步就去看去重位，
 * 如果存储层的判重本身坏了（比如登记行没写进去），引擎会「恰好」因为别的原因拒绝，
 * 用例照样绿，但下代换引擎实现时就会露馅。三层各钉一次，坏在哪层就红在哪层。</p>
 *
 * <p>用例编号 {@code D-xx}（D = duplicate）。</p>
 */
class DuplicateTriggerTest {

    @Test
    @DisplayName("D-01 引擎重投同一事件标识 → DUPLICATE，版本与留痕都不增加")
    void engineReplayIsDuplicate(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("d01.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-D01", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        int linesAfterOpen = lineCount(file);
        machine.submit("REC-D01", ExecutionFixtures.begin("SEV-D01", 1L, ExecutionFixtures.T0 + 1L));
        int linesAfterApply = lineCount(file);

        WorkflowStateMachine.SubmitResult replay = machine.submit("REC-D01",
                ExecutionFixtures.begin("SEV-D01", 1L, ExecutionFixtures.T0 + 1L));
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, replay.outcome());
        assertEquals(1L, machine.current("REC-D01").orElseThrow().version());
        assertEquals(linesAfterApply, lineCount(file), "重复触发必须零写入");
        assertTrue(linesAfterApply > linesAfterOpen, "一次生效须留下成对的两行");
    }

    @Test
    @DisplayName("D-02 登记行本身即去重位：REG 前缀标识可被判重（留痕自 v0 起有效）")
    void registerEventIsAlsoDedupMarker(@TempDir Path dir) {
        Path file = dir.resolve("d02.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        ExecutionFixtures.open(newEngine(store), "REC-D02", ExecutionFixtures.T0);
        assertTrue(store.isEventApplied("REC-D02", ExecutionEventRow.REGISTER_PREFIX + "REC-D02"),
                "登记行必须进事件表，否则重复登记只能靠记录行的唯一键");
        assertEquals(1, store.countEventsFor("REC-D02"));
    }

    @Test
    @DisplayName("D-03 重复登记同标识 → 登记返回 false，不追加任何行")
    void duplicateRegisterWritesNothing(@TempDir Path dir) {
        Path file = dir.resolve("d03.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        ExecutionRecord fresh = ExecutionRecord.open("REC-D03", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        assertTrue(store.register(fresh));
        long lines = ExecutionFixtures.fileGateway(file).appendedLineCount();
        assertFalse(store.register(fresh));
        assertFalse(store.register(ExecutionRecord.open("REC-D03", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0 + 5L, ExecutionFixtures.SESSION_ID)), "时钟不同也必须认得这是同一标识");
        assertEquals(lines, ExecutionFixtures.fileGateway(file).appendedLineCount());
        assertEquals(1, store.size());
        assertEquals(2L, store.registerDuplicateCount());
    }

    @Test
    @DisplayName("D-04 去重域是「单条记录」：同事件标识挂在另一条记录下不算重复")
    void dedupScopeIsPerRecord(@TempDir Path dir) {
        Path file = dir.resolve("d04.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        WorkflowStateMachine machine = newEngine(store);
        machine.open("REC-D04-A", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.open("REC-D04-B", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-D04-A", ExecutionFixtures.begin("SEV-SHARED", 1L, ExecutionFixtures.T0 + 1L));
        assertFalse(store.isEventApplied("REC-D04-B", "SEV-SHARED"));
        machine.submit("REC-D04-B", ExecutionFixtures.begin("SEV-SHARED", 1L, ExecutionFixtures.T0 + 1L));
        assertEquals(1L, store.find("REC-D04-B").orElseThrow().version(),
                "两条记录各自独立推进，共用标识不得互相挡");
        assertTrue(store.isEventApplied("REC-D04-A", "SEV-SHARED"));
        assertTrue(store.isEventApplied("REC-D04-B", "SEV-SHARED"));
    }

    @Test
    @DisplayName("D-05 空事件标识不判重也不抛（把决定权交回引擎）")
    void blankEventIdIsNotDuplicate(@TempDir Path dir) {
        Path file = dir.resolve("d05.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        ExecutionFixtures.open(newEngine(store), "REC-D05", ExecutionFixtures.T0);
        assertFalse(store.isEventApplied("REC-D05", null));
        assertFalse(store.isEventApplied("REC-D05", "   "));
    }

    @Test
    @DisplayName("D-06 网关层撞唯一键 → applyCas 返回 false 且记录行不动")
    void gatewayRefusesExistingEventEvenIfVersionMatches(@TempDir Path dir) {
        Path file = dir.resolve("d06.jsonl");
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        DurableStateMachineStore store = new DurableStateMachineStore(gateway, ExecutionFixtures.settings());
        WorkflowStateMachine machine = newEngine(store);
        machine.open("REC-D06", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-D06", ExecutionFixtures.begin("SEV-D06", 1L, ExecutionFixtures.T0 + 1L));

        ExecutionRow current = gateway.findRow("REC-D06");
        ExecutionRecord base = store.find("REC-D06").orElseThrow();
        // 构造一个「基准版本对得上、事件标识已存在」的写入：单看版本会放行，撞唯一键必须挡下
        ExecutionRecord replayed = new ExecutionRecord(base.recordId(), base.runId(),
                WorkflowStatus.IN_PROGRESS, com.zl.d70.workflow.WorkflowNode.RESOLVE,
                com.zl.d70.workflow.NodeOutcome.ACCEPTED, base.sessionId(), null, 1L, "SEV-D06", 1L, null,
                base.epochSecond() + 1L);
        assertFalse(gateway.applyCas(current, ExecutionRow.of(replayed), ExecutionEventRow.ofAdvance(replayed)));
        assertEquals(current, gateway.findRow("REC-D06"), "冲突写入不得改动记录行");
    }

    @Test
    @DisplayName("D-07 同一事件被连续触发两百次，最终版本仍为一且只写四行")
    void repeatedMixedSubmissionsConverge(@TempDir Path dir) {
        Path file = dir.resolve("d07.jsonl");
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        DurableStateMachineStore store = new DurableStateMachineStore(gateway, ExecutionFixtures.settings());
        WorkflowStateMachine machine = newEngine(store);
        machine.open("REC-D07", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        for (int i = 0; i < 200; i++) {
            machine.submit("REC-D07", ExecutionFixtures.begin("SEV-D07", 1L, ExecutionFixtures.T0 + 1L));
        }
        assertEquals(1L, store.find("REC-D07").orElseThrow().version(), "重复触发必须收敛到一个版本");
        assertEquals(199, machine.duplicateCount());
        assertEquals(199L, store.duplicateEventHitCount());
        assertEquals(4L, gateway.appendedLineCount(),
                "只应有「登记行＋登记事件行＋推进行＋推进事件行」四行");
    }

    @Test
    @DisplayName("D-08 超窗重放仍判重复（持久面无滑窗，严于内存实现的 64 位窗口）")
    void dedupSurvivesBeyondMemoryWindow(@TempDir Path dir) {
        Path file = dir.resolve("d08.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings(256L, 256, 10, ExecutionFixtures.STALE_SECONDS));
        StateMachineStore memory = new InMemoryStateMachineStore();
        ExecutionRecord base = ExecutionFixtures.open(newEngine(store), "REC-D08", ExecutionFixtures.T0);
        ExecutionRecord memBase = ExecutionRecord.open("REC-D08", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        memory.register(memBase);

        ExecutionRecord previous = base;
        ExecutionRecord previousMem = memBase;
        for (int i = 1; i <= 70; i++) {
            ExecutionRecord next = step(previous, i);
            assertTrue(store.compareAndSwap(previous, next, "SEV-D08-" + i));
            ExecutionRecord nextMem = step(previousMem, i);
            assertTrue(memory.compareAndSwap(previousMem, nextMem, "SEV-D08-" + i));
            previous = next;
            previousMem = nextMem;
        }
        assertTrue(store.isEventApplied("REC-D08", "SEV-D08-1"), "持久层第 1 个标识 70 步后仍须认得");
        assertFalse(memory.isEventApplied("REC-D08", "SEV-D08-1"),
                "内存实现窗口为 64，第 1 个标识已被淘汰（该差异由 DurableVsMemorySemanticsTest 专门锁定）");
        assertEquals(70L, store.find("REC-D08").orElseThrow().version());
        assertEquals(71, store.countEventsFor("REC-D08"));
    }

    @Test
    @DisplayName("D-09 去重命中计数与重复登记计数分列（观测面禁混成一个数）")
    void countersAreSeparated(@TempDir Path dir) {
        Path file = dir.resolve("d09.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        WorkflowStateMachine machine = newEngine(store);
        machine.open("REC-D09", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-D09", ExecutionFixtures.begin("SEV-D09", 1L, ExecutionFixtures.T0 + 1L));
        store.isEventApplied("REC-D09", "SEV-D09");
        store.isEventApplied("REC-D09", "SEV-D09");
        assertEquals(2L, store.duplicateEventHitCount());
        assertEquals(0L, store.registerDuplicateCount());
        assertEquals(1L, store.registerSuccessCount());
        assertNotNull(store.describeCounters());
        assertTrue(store.describeCounters().contains(FileExecutionRowGateway.LAYER));
    }

    @Test
    @DisplayName("D-10 重复触发不改历史序列：history 长度恒等于版本数＋1")
    void historyLengthStableUnderReplays(@TempDir Path dir) {
        Path file = dir.resolve("d10.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings(64L, 64, 10, ExecutionFixtures.STALE_SECONDS));
        ExecutionRecord previous = ExecutionFixtures.open(new WorkflowStateMachine(store), "REC-D10",
                ExecutionFixtures.T0);
        // 直调存储层连推五步（引擎侧一条链最多推进两步仍非终态，见任务书迁移表推论）
        for (int i = 1; i <= 5; i++) {
            ExecutionRecord next = stepped(previous, i);
            assertTrue(store.compareAndSwap(previous, next, "SEV-D10-" + i));
            // 同标识重放：判重复，既不推进也不追加留痕
            assertFalse(store.compareAndSwap(previous, next, "SEV-D10-" + i));
            previous = next;
        }
        ExecutionRecord current = store.find("REC-D10").orElseThrow();
        assertEquals(5L, current.version());
        List<ExecutionRecord> history = store.history("REC-D10");
        assertEquals((int) current.version() + 1, history.size());
        assertEquals(0L, history.get(0).version());
        for (int i = 0; i < history.size(); i++) {
            assertEquals(i, history.get(i).version(), "留痕必须按版本升序连续，不得有洞");
        }
        assertTrue(store.historyComplete("REC-D10"));
        assertEquals(0L, store.historyTruncationCount(), "上限 64、实际 5 步，不应触发截断");
    }

    private static ExecutionRecord stepped(ExecutionRecord base, int version) {
        return new ExecutionRecord(base.recordId(), base.runId(), WorkflowStatus.IN_PROGRESS,
                com.zl.d70.workflow.WorkflowNode.RESOLVE, com.zl.d70.workflow.NodeOutcome.ACCEPTED,
                base.sessionId(), null, version, "SEV-D10-" + version, version, null,
                base.epochSecond() + version);
    }

    private static int lineCount(Path file) throws IOException {
        return java.nio.file.Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8).size();
    }

    private static ExecutionRecord step(ExecutionRecord base, int version) {
        return new ExecutionRecord(base.recordId(), base.runId(), WorkflowStatus.IN_PROGRESS,
                com.zl.d70.workflow.WorkflowNode.RESOLVE, com.zl.d70.workflow.NodeOutcome.ACCEPTED,
                base.sessionId(), null, version, "SEV-D08-" + version, version, null,
                base.epochSecond() + version);
    }

    private static WorkflowStateMachine newEngine(StateMachineStore store) {
        return new WorkflowStateMachine(store);
    }
}
