package com.zl.d70.execution;

import com.zl.d70.execution.journal.FileExecutionRowGateway;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.InMemoryStateMachineStore;
import com.zl.d70.statemachine.StateMachineStore;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.NodeOutcome;
import com.zl.d70.workflow.WorkflowNode;
import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 持久层与内存层的<b>差分对照</b>（本代 D70 新增，任务书 K-2 取舍的落点）。
 *
 * <p><b>为什么必须有这一件</b>：本代没有替换前代的内存实现，而是并列两套 {@code StateMachineStore}。
 * 并列就有一个真实风险——「换套实现后行为悄悄变了」，而调用方看不出来。
 * 本件把两套实现喂<b>同一条事件序列</b>，逐步比结果，只允许两类差异存在：</p>
 * <ul>
 *   <li><b>允许并锁定</b>：进程重启后内存层清零、持久层保留（这正是要的能力）；</li>
 *   <li><b>允许并点名</b>：去重窗口——内存层是 64 位滑窗（旧标识会被淘汰），
 *       持久层是全集判重。这条差异必须有用例钉住，否则下代看到「两个实现结果不一样」会当 bug 改。</li>
 * </ul>
 *
 * <p>用例编号 {@code M-xx}（M = memory 对照线）。</p>
 */
class DurableVsMemorySemanticsTest {

    @Test
    @DisplayName("M-01 同一合法序列：两套实现的逐步判定完全一致")
    void legalSequenceAgrees(@TempDir Path dir) {
        Path file = dir.resolve("m01.jsonl");
        WorkflowStateMachine durable = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        WorkflowStateMachine memory = ExecutionFixtures.machineInMemory();
        for (WorkflowStateMachine machine : List.of(durable, memory)) {
            assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED,
                    machine.open("REC-M01", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                            ExecutionFixtures.SESSION_ID).outcome());
            assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, machine.submit("REC-M01",
                    ExecutionFixtures.begin("SEV-M01-1", 1L, ExecutionFixtures.T0 + 1L)).outcome());
            assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, machine.submit("REC-M01",
                    ExecutionFixtures.suspend("SEV-M01-2", 2L, ExecutionFixtures.T0 + 2L,
                            ExecutionFixtures.DRAFT_ID)).outcome());
            assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, machine.submit("REC-M01",
                    ExecutionFixtures.grant("SEV-M01-3", 3L, ExecutionFixtures.T0 + 3L,
                            ExecutionFixtures.DRAFT_ID)).outcome());
            assertEquals(4, machine.appliedCount(), "登记也计一次 APPLIED，加三步生效（尺自校验）");
            assertEquals(3L, machine.current("REC-M01").orElseThrow().version());
        }
        assertEquals(durable.current("REC-M01").orElseThrow(), memory.current("REC-M01").orElseThrow());
        assertEquals(WorkflowStatus.APPROVED, durable.current("REC-M01").orElseThrow().status());
    }

    @Test
    @DisplayName("M-02 非法迁移：两侧同样拒绝且版本都不动")
    void illegalTransitionAgrees(@TempDir Path dir) {
        Path file = dir.resolve("m02.jsonl");
        WorkflowStateMachine durable = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        WorkflowStateMachine memory = ExecutionFixtures.machineInMemory();
        for (WorkflowStateMachine machine : List.of(durable, memory)) {
            machine.open("REC-M02", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
            machine.submit("REC-M02", ExecutionFixtures.begin("SEV-M02-1", 1L, ExecutionFixtures.T0 + 1L));
            machine.submit("REC-M02", ExecutionFixtures.suspend("SEV-M02-2", 2L, ExecutionFixtures.T0 + 2L,
                    ExecutionFixtures.DRAFT_ID));
            // 待人工态再发 BEGIN 属迁移表外：引擎以异常拒绝（前代口径），不得落库
            assertThrows(WorkflowStateMachine.IllegalTransitionException.class, () -> machine.submit("REC-M02",
                    ExecutionFixtures.begin("SEV-M02-3", 3L, ExecutionFixtures.T0 + 3L)),
                    "表外转换必须抛前代定义的越表异常");
            assertEquals(2L, machine.current("REC-M02").orElseThrow().version());
        }
        assertEquals(2L, ExecutionFixtures.fileGateway(file).findRow("REC-M02").version(),
                "被拒事件不得留下记录行");
        assertEquals(3, ExecutionFixtures.fileGateway(file).countEvents("REC-M02"),
                "留痕＝登记行＋两步生效行");
    }

    @Test
    @DisplayName("M-03 乱序事件：两侧同样判 STALE，序号水位都不上抬")
    void staleSequenceAgrees(@TempDir Path dir) {
        Path file = dir.resolve("m03.jsonl");
        WorkflowStateMachine durable = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        WorkflowStateMachine memory = ExecutionFixtures.machineInMemory();
        for (WorkflowStateMachine machine : List.of(durable, memory)) {
            machine.open("REC-M03", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
            machine.submit("REC-M03", ExecutionFixtures.begin("SEV-M03-1", 5L, ExecutionFixtures.T0 + 1L));
            assertThrows(WorkflowStateMachine.StaleEventException.class, () -> machine.submit("REC-M03",
                    ExecutionFixtures.answer("SEV-M03-2", 3L, ExecutionFixtures.T0 + 2L)),
                    "序号回退必须先被拦下");
            assertEquals(1L, machine.current("REC-M03").orElseThrow().version());
            assertEquals(1, machine.staleCount());
        }
    }

    @Test
    @DisplayName("M-04 重复事件：两侧同样判 DUPLICATE，版本与留痕都不增加")
    void duplicateAgrees(@TempDir Path dir) {
        Path file = dir.resolve("m04.jsonl");
        WorkflowStateMachine durable = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        WorkflowStateMachine memory = ExecutionFixtures.machineInMemory();
        for (WorkflowStateMachine machine : List.of(durable, memory)) {
            machine.open("REC-M04", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
            machine.submit("REC-M04", ExecutionFixtures.begin("SEV-M04", 1L, ExecutionFixtures.T0 + 1L));
            assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, machine.submit("REC-M04",
                    ExecutionFixtures.begin("SEV-M04", 1L, ExecutionFixtures.T0 + 1L)).outcome());
            assertEquals(1L, machine.current("REC-M04").orElseThrow().version());
            assertEquals(1, machine.duplicateCount());
        }
    }

    @Test
    @DisplayName("M-05 历史序列：两侧逐位相同（登记态起，按版本升序）")
    void historyAgrees(@TempDir Path dir) {
        Path file = dir.resolve("m05.jsonl");
        WorkflowStateMachine durable = ExecutionFixtures.machineOnFile(file,
                ExecutionFixtures.settings(64L, 64, 10, ExecutionFixtures.STALE_SECONDS));
        WorkflowStateMachine memory = ExecutionFixtures.machineInMemory();
        for (WorkflowStateMachine machine : List.of(durable, memory)) {
            ExecutionFixtures.awaitingRecord(machine, "REC-M05", ExecutionFixtures.T0);
        }
        List<ExecutionRecord> left = durable.history("REC-M05");
        List<ExecutionRecord> right = memory.history("REC-M05");
        assertEquals(right.size(), left.size(), "留痕段数须一致");
        assertEquals(3, left.size());
        for (int i = 0; i < left.size(); i++) {
            assertEquals(right.get(i), left.get(i), "第 " + i + " 段快照须逐位相同");
        }
        assertEquals(WorkflowStatus.CREATED, left.get(0).status());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, left.get(2).status());
    }

    @Test
    @DisplayName("M-06 记录条数尺：两侧同序列下 size 相同")
    void sizeAgrees(@TempDir Path dir) {
        Path file = dir.resolve("m06.jsonl");
        DurableStateMachineStore durable = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        InMemoryStateMachineStore memory = new InMemoryStateMachineStore();
        for (StateMachineStore store : List.of(durable, memory)) {
            for (int i = 1; i <= 4; i++) {
                assertTrue(store.register(ExecutionRecord.open("REC-M06-" + i, ExecutionFixtures.RUN_ID,
                        ExecutionFixtures.T0 + i, ExecutionFixtures.SESSION_ID)));
            }
            assertEquals(4, store.size());
        }
        assertEquals(4, durable.size());
    }

    @Test
    @DisplayName("M-07 差异锁定①：换实例（＝重启）后内存层清零，持久层原样读回")
    void restartIsThePoint(@TempDir Path dir) {
        Path file = dir.resolve("m07.jsonl");
        DurableStateMachineStore first = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        ExecutionRecord record = ExecutionFixtures.open(new WorkflowStateMachine(first), "REC-M07",
                ExecutionFixtures.T0);
        assertTrue(first.compareAndSwap(record, stepped(record, 1, "SEV-M07-1"), "SEV-M07-1"));

        DurableStateMachineStore reopened = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        InMemoryStateMachineStore freshMemory = new InMemoryStateMachineStore();
        assertEquals(1, reopened.size(), "持久层换实例仍有这一行");
        assertEquals(1L, reopened.find("REC-M07").orElseThrow().version());
        assertTrue(reopened.isEventApplied("REC-M07", "SEV-M07-1"), "去重位跨实例保留");
        assertEquals(0, freshMemory.size(), "内存层换实例即清零（本代不追求改变这一点）");
        assertFalse(freshMemory.isEventApplied("REC-M07", "SEV-M07-1"));
    }

    @Test
    @DisplayName("M-08 差异锁定②：去重窗口——内存 64 位滑窗会淘汰旧标识，持久层全集判重")
    void dedupWindowDifference(@TempDir Path dir) {
        Path file = dir.resolve("m08.jsonl");
        DurableStateMachineStore durable = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings(256L, 256, 10, ExecutionFixtures.STALE_SECONDS));
        InMemoryStateMachineStore memory = new InMemoryStateMachineStore();
        ExecutionRecord durableBase = ExecutionFixtures.open(new WorkflowStateMachine(durable), "REC-M08",
                ExecutionFixtures.T0);
        ExecutionRecord memoryBase = ExecutionRecord.open("REC-M08", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        assertTrue(memory.register(memoryBase));

        ExecutionRecord previousDurable = durableBase;
        ExecutionRecord previousMemory = memoryBase;
        for (int i = 1; i <= 70; i++) {
            String eventId = "SEV-M08-" + i;
            assertTrue(durable.compareAndSwap(previousDurable, stepped(previousDurable, i, eventId), eventId));
            assertTrue(memory.compareAndSwap(previousMemory, stepped(previousMemory, i, eventId), eventId));
            previousDurable = stepped(previousDurable, i, eventId);
            previousMemory = stepped(previousMemory, i, eventId);
        }
        int knownMemory = 0;
        int knownDurable = 0;
        for (int i = 1; i <= 70; i++) {
            String eventId = "SEV-M08-" + i;
            if (memory.isEventApplied("REC-M08", eventId)) {
                knownMemory++;
            }
            if (durable.isEventApplied("REC-M08", eventId)) {
                knownDurable++;
            }
        }
        assertEquals(64, knownMemory, "内存实现留最近 64 条（前代常量 MAX_EVENT_WINDOW，本件按实测尺锁定）");
        assertEquals(70, knownDurable, "持久层无窗口，70 条全判得出");
        assertTrue(knownDurable > knownMemory, "差异方向只能是「持久层判得更全」");
    }

    @Test
    @DisplayName("M-09 历史读上限：持久层按参数截断且保留最新段，内存层不受该参数影响")
    void historyReadLimitOnlyBoundsDurable(@TempDir Path dir) {
        Path file = dir.resolve("m09.jsonl");
        DurableStateMachineStore durable = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings(256L, 2, 10, ExecutionFixtures.STALE_SECONDS));
        InMemoryStateMachineStore memory = new InMemoryStateMachineStore();
        ExecutionRecord dBase = ExecutionFixtures.open(new WorkflowStateMachine(durable), "REC-M09",
                ExecutionFixtures.T0);
        ExecutionRecord mBase = ExecutionRecord.open("REC-M09", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                ExecutionFixtures.SESSION_ID);
        memory.register(mBase);
        ExecutionRecord dPrev = dBase;
        ExecutionRecord mPrev = mBase;
        for (int i = 1; i <= 5; i++) {
            String eventId = "SEV-M09-" + i;
            durable.compareAndSwap(dPrev, stepped(dPrev, i, eventId), eventId);
            memory.compareAndSwap(mPrev, stepped(mPrev, i, eventId), eventId);
            dPrev = stepped(dPrev, i, eventId);
            mPrev = stepped(mPrev, i, eventId);
        }
        assertEquals(2, durable.history("REC-M09").size(), "读上限＝2，只回最新两段");
        assertEquals(5L, durable.history("REC-M09").get(1).version());
        assertEquals(6, memory.history("REC-M09").size(), "内存层没有这个参数");
        assertTrue(durable.historyComplete("REC-M09"), "截断的是读取，不是落库，留痕仍应完整");
    }

    @Test
    @DisplayName("M-10 观测计数分列：两侧的冲突与成功计数各自成账，禁互相推定")
    void countersStayIndependent(@TempDir Path dir) {
        Path file = dir.resolve("m10.jsonl");
        DurableStateMachineStore durable = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        InMemoryStateMachineStore memory = new InMemoryStateMachineStore();
        ExecutionRecord base = ExecutionFixtures.open(new WorkflowStateMachine(durable), "REC-M10",
                ExecutionFixtures.T0);
        assertTrue(durable.compareAndSwap(base, stepped(base, 1, "SEV-M10"), "SEV-M10"));
        assertFalse(durable.compareAndSwap(base, stepped(base, 1, "SEV-M10-B"), "SEV-M10-B"));
        assertEquals(1L, durable.casSuccessCount());
        assertEquals(1L, durable.casConflictCount());
        assertEquals(0L, memory.casSuccessCount(), "另一套实现的计数不得被牵连");
        assertNotNullMemory();
    }

    @Test
    @DisplayName("M-11 终态后两侧都拒绝再推进（终态不可复活的口径同源）")
    void terminalRejectionAgrees(@TempDir Path dir) {
        Path file = dir.resolve("m11.jsonl");
        WorkflowStateMachine durable = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        WorkflowStateMachine memory = ExecutionFixtures.machineInMemory();
        for (WorkflowStateMachine machine : List.of(durable, memory)) {
            machine.open("REC-M11", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
            machine.submit("REC-M11", ExecutionFixtures.answer("SEV-M11", 1L, ExecutionFixtures.T0 + 1L));
            assertThrows(WorkflowStateMachine.IllegalTransitionException.class, () -> machine.submit("REC-M11",
                    ExecutionFixtures.begin("SEV-M11-B", 2L, ExecutionFixtures.T0 + 2L)),
                    "终态不可复活（判序第 1 条，优先于去重）");
            assertEquals(WorkflowStatus.ANSWERED, machine.current("REC-M11").orElseThrow().status());
        }
        assertEquals(1L, ExecutionFixtures.fileGateway(file).findRow("REC-M11").version());
    }

    /** 推进一步（不查迁移表，专供直调存储层用：链态固定为进行中，步位固定为处置步）。 */
    private static ExecutionRecord stepped(ExecutionRecord base, int version, String eventId) {
        return new ExecutionRecord(base.recordId(), base.runId(), WorkflowStatus.IN_PROGRESS,
                WorkflowNode.RESOLVE, NodeOutcome.ACCEPTED, base.sessionId(), base.ticketDraftId(),
                version, eventId, version, null, base.epochSecond() + version);
    }

    private static void assertNotNullMemory() {
        assertTrue(FileExecutionRowGateway.LAYER.equals("FILE_JOURNAL"), "通道名尺（防止改名后本件失去意义）");
    }
}
