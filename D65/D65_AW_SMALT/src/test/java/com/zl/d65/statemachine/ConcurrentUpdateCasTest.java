package com.zl.d65.statemachine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zl.d65.workflow.NodeOutcome;
import com.zl.d65.workflow.WorkflowNode;
import com.zl.d65.workflow.WorkflowStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * T5／并发更新与版本 CAS 用例（需求「并发更新」）。
 *
 * <p>用真实线程而非模拟：{@link CyclicBarrier} 让全部工作线程在同一时刻起跑，
 * 把「读到同一基准版本」的窗口顶到最大。判定<b>不要求一定出现冲突</b>（线程调度不由测试决定），
 * 要求的是任何调度下都不许出现两次生效：最终版本恰好 +1、终态唯一、
 * 未生效线程一律以 {@code VersionConflict}／{@code IllegalTransition}／{@code StaleEvent}
 * 三种可解释形态收场。</p>
 *
 * <p>两种偷懒都会被本件抓住：存储层若退化成无比较的 {@code put}，会以「applied &gt; 1」或版本跳号失败；
 * 引擎若靠自身加锁把并发串行化，会以「冲突位恒为 0」在 C1 与 {@link #staleBaseIsRejectedDeterministically}
 * 的分布断言上暴露——真并发下读到旧基准的一方必然吃一次冲突。</p>
 */
class ConcurrentUpdateCasTest {

    private static final int THREADS = 8;

    /** 幂等返回不是异常，用轻量信号把 DUPLICATE 结果转成可计数分支。 */
    private static final class DuplicateSignal extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /** 一次竞争的结果收集（异常按类型归类，不做字符串匹配）。 */
    private static final class Outcome {
        private final AtomicInteger applied = new AtomicInteger();
        private final AtomicInteger duplicate = new AtomicInteger();
        private final AtomicInteger conflict = new AtomicInteger();
        private final AtomicInteger illegal = new AtomicInteger();
        private final AtomicInteger stale = new AtomicInteger();
        private final AtomicInteger unexpected = new AtomicInteger();
        private final List<String> unexpectedMessages = Collections.synchronizedList(new ArrayList<>());
    }

    private static void runRace(List<Runnable> tasks) throws Exception {
        CyclicBarrier gate = new CyclicBarrier(tasks.size());
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<?>> futures = new ArrayList<>(tasks.size());
            for (Runnable task : tasks) {
                futures.add(pool.submit(() -> {
                    gate.await(10, TimeUnit.SECONDS);
                    task.run();
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "线程池未按时收敛");
        }
    }

    private static Runnable classify(Outcome out, Runnable body) {
        return () -> {
            try {
                body.run();
                out.applied.incrementAndGet();
            } catch (DuplicateSignal signal) {
                out.duplicate.incrementAndGet();
            } catch (WorkflowStateMachine.VersionConflictException ex) {
                out.conflict.incrementAndGet();
            } catch (WorkflowStateMachine.IllegalTransitionException ex) {
                out.illegal.incrementAndGet();
            } catch (WorkflowStateMachine.StaleEventException ex) {
                out.stale.incrementAndGet();
            } catch (RuntimeException ex) {
                out.unexpected.incrementAndGet();
                out.unexpectedMessages.add(ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        };
    }

    private static void submitOrSignal(WorkflowStateMachine machine, String recordId, StateEvent event) {
        WorkflowStateMachine.SubmitResult result = machine.submit(recordId, event);
        if (result.outcome() == WorkflowStateMachine.ApplyOutcome.DUPLICATE) {
            throw new DuplicateSignal();
        }
    }

    /** 把记录推到 IN_PROGRESS（v1）。 */
    private static void toInProgress(WorkflowStateMachine machine, String recordId, String session) {
        machine.open(recordId, "RUN-" + recordId, 1_734_800_000L, session);
        machine.submit(recordId, new StateEvent("EV-C-BEGIN-" + recordId, 1L, StateEventKind.BEGIN,
                WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null, null, null, 1_734_800_001L));
        assertEquals(WorkflowStatus.IN_PROGRESS, machine.current(recordId).orElseThrow().status());
    }

    @Test
    void concurrentLegalCompetitorsProduceExactlyOneAdvance() throws Exception {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        toInProgress(machine, "R-RACE1", "SE-RACE1");
        ExecutionRecord base = machine.current("R-RACE1").orElseThrow();

        Outcome out = new Outcome();
        List<Runnable> tasks = new ArrayList<>(THREADS);
        for (int i = 0; i < THREADS; i++) {
            final int index = i;
            // 偶数线程抢 ANSWER（→终态），奇数线程抢 SUSPEND（→挂起）：两条边都合法，真竞争
            tasks.add(classify(out, () -> {
                StateEvent event = index % 2 == 0
                        ? new StateEvent("EV-R1-A-" + index, base.lastEventSeq() + 1L,
                        StateEventKind.ANSWER, WorkflowNode.RESOLVE, NodeOutcome.ACCEPTED,
                        null, null, null, null, 1_734_800_100L + index)
                        : new StateEvent("EV-R1-S-" + index, base.lastEventSeq() + 1L,
                        StateEventKind.SUSPEND, WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED,
                        null, "DR-R1-" + index, null, null, 1_734_800_100L + index);
                machine.submit("R-RACE1", event);
            }));
        }
        runRace(tasks);

        assertEquals(0, out.unexpected.get(), "出现未预期异常：" + out.unexpectedMessages);
        assertEquals(1, out.applied.get(), "同基准并发必须只有一个生效");
        assertEquals(THREADS - 1, out.conflict.get() + out.illegal.get() + out.stale.get(),
                "其余线程须以冲突／表外／乱序三种形态之一收场");
        ExecutionRecord last = machine.current("R-RACE1").orElseThrow();
        assertEquals(2L, last.version(), "版本恰好 +1，无跳号");
        assertTrue(last.status() == WorkflowStatus.ANSWERED
                        || last.status() == WorkflowStatus.AWAITING_APPROVAL,
                "最终态必须是两条竞争边之一，实为 " + last.status());
        assertEquals(3, machine.appliedCount(), "登记＋BEGIN＋一次抢位成功");
        assertTrue(store.casSuccessCount() >= 2, "存储层成功条件写至少两次（BEGIN 与抢位）");
    }

    @Test
    void sameEventIdRacingNeverAdvancesTwice() throws Exception {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        toInProgress(machine, "R-RACE2", "SE-RACE2");
        ExecutionRecord base = machine.current("R-RACE2").orElseThrow();

        Outcome out = new Outcome();
        List<Runnable> tasks = new ArrayList<>(THREADS);
        for (int i = 0; i < THREADS; i++) {
            tasks.add(classify(out, () -> submitOrSignal(machine, "R-RACE2",
                    new StateEvent("EV-R2-SAME", base.lastEventSeq() + 1L, StateEventKind.ANSWER,
                            WorkflowNode.RESOLVE, NodeOutcome.ACCEPTED, null, null, null, null,
                            1_734_800_200L))));
        }
        runRace(tasks);

        assertEquals(0, out.unexpected.get(), "出现未预期异常：" + out.unexpectedMessages);
        assertEquals(1, out.applied.get(), "同一事件标识并发投递至多一次生效");
        // 非生效线程的收场取决于它读到旧值还是新值：去重、版本冲突、或读到终态后被拒，三者皆可
        assertEquals(THREADS - 1, out.duplicate.get() + out.conflict.get() + out.illegal.get(),
                "非生效线程只能是重复、冲突或终态拒");
        ExecutionRecord last = machine.current("R-RACE2").orElseThrow();
        assertEquals(2L, last.version());
        assertEquals(WorkflowStatus.ANSWERED, last.status());
        assertEquals(1, store.size(), "重放不得增记录");
        assertEquals(0, machine.staleCount(), "同标识重放应在去重位拦下，不该落到序号位");
    }

    @Test
    void parallelRecordsKeepTheirOwnCorrelation() throws Exception {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        int records = 16;
        List<String> ids = new ArrayList<>(records);
        for (int i = 0; i < records; i++) {
            String id = "R-P" + i;
            ids.add(id);
            machine.open(id, "RUN-" + id, 1_734_800_000L, "SE-" + i);
        }
        Outcome out = new Outcome();
        List<Runnable> tasks = new ArrayList<>(records);
        for (int i = 0; i < records; i++) {
            final int index = i;
            final String id = ids.get(index);
            // 同一线程内顺序完成 BEGIN→DENY，跨记录并发：验的是「并发不串线」而非同记录抢位
            tasks.add(classify(out, () -> {
                machine.submit(id, new StateEvent("EV-P-" + index + "-B", 1L, StateEventKind.BEGIN,
                        WorkflowNode.RISK, NodeOutcome.ACCEPTED, null, null, null, null,
                        1_734_800_300L));
                machine.submit(id, new StateEvent("EV-P-" + index + "-D", 2L, StateEventKind.DENY,
                        WorkflowNode.RISK, NodeOutcome.REJECTED_BY_POLICY, null, null,
                        StateErrorKind.SCOPE_NOT_DERIVED, "可见域与主体不同主", 1_734_800_301L));
            }));
        }
        Collections.shuffle(tasks);
        runRace(tasks);

        assertEquals(0, out.unexpected.get(), "出现未预期异常：" + out.unexpectedMessages);
        assertEquals(records, out.applied.get(), "跨记录并发不应互相挤掉");
        assertEquals(0, out.conflict.get(), "每记录内为顺序提交，跨记录互不竞争版本");
        assertEquals(0, store.casConflictCount(), "本用例不应出现版本冲突");
        assertEquals(records * 2, store.casSuccessCount(), "每记录两次条件写");
        assertEquals(records, store.size());
        for (int i = 0; i < records; i++) {
            ExecutionRecord record = machine.current(ids.get(i)).orElseThrow();
            assertEquals("SE-" + i, record.sessionId(), "记录 " + i + " 的会话位被串到别处");
            assertEquals(WorkflowStatus.ACCESS_DENIED, record.status());
            assertEquals(2L, record.version(), "BEGIN 与 DENY 应在同一线程内先后生效");
            assertNotNull(record.errorSummary());
            assertEquals(StateErrorKind.SCOPE_NOT_DERIVED, record.errorSummary().kind());
        }
    }

    @Test
    void staleBaseIsRejectedDeterministically() {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        toInProgress(machine, "R-STALE", "SE-STALE");
        ExecutionRecord snapshot = machine.current("R-STALE").orElseThrow();
        // 模拟另一进程先写：以快照为基准的条件写先成功一次，再以同一快照为基准必失败
        ExecutionRecord intruder = snapshot.advancedBy(
                TransitionTable.find(WorkflowStatus.IN_PROGRESS, StateEventKind.ANSWER).orElseThrow(),
                new StateEvent("EV-INTRUDER", snapshot.lastEventSeq() + 1L, StateEventKind.ANSWER,
                        WorkflowNode.RESOLVE, NodeOutcome.ACCEPTED, null, null, null, null,
                        1_734_800_400L), null);
        assertTrue(store.compareAndSwap(snapshot, intruder, "EV-INTRUDER"));
        ExecutionRecord late = snapshot.advancedBy(
                TransitionTable.find(WorkflowStatus.IN_PROGRESS, StateEventKind.SUSPEND).orElseThrow(),
                new StateEvent("EV-LATE", snapshot.lastEventSeq() + 1L, StateEventKind.SUSPEND,
                        WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED, null, "DR-LATE", null, null,
                        1_734_800_401L), "DR-LATE");
        assertTrue(!store.compareAndSwap(snapshot, late, "EV-LATE"), "陈旧基准的条件写必须失败");
        ExecutionRecord last = machine.current("R-STALE").orElseThrow();
        assertEquals(WorkflowStatus.ANSWERED, last.status());
        assertEquals(2L, last.version(), "版本由 v1 到 v2，无跳号");
        assertEquals(1, store.casConflictCount(), "陈旧基准的第二次提交应计为冲突");
    }

    @Test
    void countersRemainConsistentAcrossMixedLoad() throws Exception {
        InMemoryStateMachineStore store = new InMemoryStateMachineStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open("R-MIX", "RUN-R-MIX", 1_734_800_000L, "SE-MIX");
        machine.submit("R-MIX", new StateEvent("EV-MIX-1", 1L, StateEventKind.BEGIN,
                WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, null, null, null, null, 1_734_800_001L));

        Outcome out = new Outcome();
        List<Runnable> tasks = new ArrayList<>(THREADS);
        for (int i = 0; i < THREADS; i++) {
            final int index = i;
            tasks.add(classify(out, () -> {
                if (index % 2 == 0) {
                    // 重放已生效的 BEGIN 标识：应被去重位拦下
                    submitOrSignal(machine, "R-MIX", new StateEvent("EV-MIX-1", 1L,
                            StateEventKind.BEGIN, WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED,
                            null, null, null, null, 1_734_800_001L));
                } else {
                    machine.submit("R-MIX", new StateEvent("EV-MIX-NEW-" + index, 2L + index,
                            StateEventKind.SUSPEND, WorkflowNode.RESOLVE, NodeOutcome.SUSPENDED,
                            null, "DR-MIX-" + index, null, null, 1_734_800_002L + index));
                }
            }));
        }
        runRace(tasks);

        assertEquals(0, out.unexpected.get(), "出现未预期异常：" + out.unexpectedMessages);
        assertTrue(out.applied.get() <= 1, "新事件至多一次生效，实为 " + out.applied.get());
        assertTrue(out.duplicate.get() >= 3, "四次重放应基本都被去重识别，实为 " + out.duplicate.get());
        int engineTotal = machine.appliedCount() + machine.duplicateCount() + machine.rejectedCount()
                + machine.conflictCount() + machine.staleCount();
        assertEquals(THREADS + 2, engineTotal,
                "引擎五项计数之和应等于「登记＋首次推进＋本次并发提交数」：" + countersText(machine));
        ExecutionRecord last = machine.current("R-MIX").orElseThrow();
        assertTrue(last.status() == WorkflowStatus.IN_PROGRESS
                        || last.status() == WorkflowStatus.AWAITING_APPROVAL,
                "最终态应仍在两值之内，实为 " + last.status());
        assertEquals(last.version(), machine.appliedCount() - 1L, "版本数应等于生效推进次数（登记不计版本）");
    }

    private static String countersText(WorkflowStateMachine machine) {
        return "applied=" + machine.appliedCount() + " duplicate=" + machine.duplicateCount()
                + " rejected=" + machine.rejectedCount() + " conflict=" + machine.conflictCount()
                + " stale=" + machine.staleCount();
    }
}
