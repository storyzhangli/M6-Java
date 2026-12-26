package com.zl.d73.tool;

import com.zl.d73.tool.ToolExecutionService;
import com.zl.d73.tool.ToolOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 工具执行并发有界闸（H17 落地； 两个真实缺口之一）。
 *
 * <p>替换 {@code ToolExecutionService} 原 {@code Executors.newVirtualThreadPerTaskExecutor()}
 * 的无界语义：虚拟线程本身不设上限，故「线程数」不等于「并发上界」——原实现下模型一轮内
 * 突发多调用可无界排队，仅靠单工具 deadline 兜底，缺一个显式的在飞（in-flight）上界。</p>
 *
 * <p>设计取舍（写入技术文档，勿再翻烧饼）：
 * ① 仍用虚拟线程执行器承载 {@code Future.get(timeout)} 的取消语义，**在其外加许可闸**，
 *    而非换成平台线程池——换池会改中断/取消行为，破坏 TIMEOUT 既有终态（H19 等价前提）；
 * ② 许可数经配置注入（{@code app.tool.concurrency.max-inflight}），<b>不带代际号</b>（H12 命名令）；
 * ③ 取不到许可即拒，不排队等待：等待会把链级预算（H18）耗在闸口，与本代「墙钟可算」目标相悖，
 *    故 {@code tryAcquire(0)} 语义 + WARN {@code CONCURRENCY_GUARD}，终态映射交上层
 *    （H19：并发超限落 {@link ToolOutcome#DENIED}，禁造新码）。</p>
 *
 * <p>观测：{@link #peakInFlight()} 为生命周期内实测峰值，供探针与测试断言「闸真生效」
 * （禁把「配了许可数」当作「限住了并发」——取证面先自证纪律）。</p>
 */
public final class ToolConcurrencyGate implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ToolConcurrencyGate.class);

    /** 缺省在飞上限：与 D45 冻结 maxToolCallsPerTurn 同源，禁在本类另立第二个数字。 */
    public static final int DEFAULT_MAX_IN_FLIGHT = ToolExecutionService.MAX_TOOL_CALLS_PER_TURN;

    private final Semaphore permits;
    private final int maxInFlight;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger peakInFlight = new AtomicInteger();
    private final java.util.concurrent.ConcurrentLinkedQueue<Future<?>> pending =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    public ToolConcurrencyGate(int maxInFlight) {
        this.maxInFlight = maxInFlight > 0 ? maxInFlight : DEFAULT_MAX_IN_FLIGHT;
        this.permits = new Semaphore(this.maxInFlight, true);
    }

    public static ToolConcurrencyGate withDefaults() {
        return new ToolConcurrencyGate(DEFAULT_MAX_IN_FLIGHT);
    }

    /** 拒绝策略：许可耗尽不等待，立即返回 false 由上层落 DENIED（H17/H19）。 */
    public boolean hasCapacity() {
        return permits.availablePermits() > 0;
    }

    /**
     * 在许可与单工具 deadline 双约束下执行一次调用。
     *
     * @return 执行结果
     * @throws ToolRejectedException 许可不足（未占用执行器，故不计入在飞）
     * @throws java.util.concurrent.TimeoutException 墙钟超 deadline（调用方已取消任务）
     */
    public <T> T submit(Callable<T> call, long deadlineMs) throws Exception {
        if (!permits.tryAcquire()) {
            throw new ToolRejectedException("in-flight 许可耗尽 maxInFlight=" + maxInFlight);
        }
        // R02 缺陷修复（D95/D96）：计数与峰值登记**必须先于任务交执行器**。
        // 改前顺序为 submit -> incrementAndGet，而虚拟线程可在自增发生前就已开跑执行体，
        // 造成两个真实后果：① peakInFlight 低报实测并发（本轮 KP43/DoD-5/H48 的取证面即该值，
        //    随机类序下 R27 实测 peak=3 而许可确实占满，即为该竞态）；
        // ② pending.add 同滞后，close() 的 drain 可能看不到刚开跑的任务，违 H17③「不留滞留任务」。
        int now = inFlight.incrementAndGet();
        peakInFlight.accumulateAndGet(now, Math::max);
        // 自建 FutureTask 并**先入 pending 再交执行器**：改前用 executor.submit(call)，
        // 任务可能在 pending.add 之前就已开跑（R28d 实测 close() 时 drain 到空队列，
        // 取消与停机判定双双落空），H17③「不留滞留任务」在该窗口内是虚的。
        FutureTask<T> future = new FutureTask<>(call);
        pending.add(future);
        try {
            executor.execute(future);
        } catch (RuntimeException | Error e) {
            // 提交失败必须同时回退计数、撤登记、归还许可：否则闸口单向收紧，累计后永久全拒。
            pending.remove(future);
            inFlight.decrementAndGet();
            permits.release();
            throw e;
        }
        try {
            return future.get(deadlineMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            throw e;
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw e;
        } finally {
            pending.remove(future);
            inFlight.decrementAndGet();
            permits.release();
        }
    }

    public int maxInFlight() {
        return maxInFlight;
    }

    public int availablePermits() {
        return permits.availablePermits();
    }

    /** 实测在飞峰值（探针/测试断言用，非估算）。 */
    public int peakInFlight() {
        return peakInFlight.get();
    }

    public void resetPeak() {
        peakInFlight.set(inFlight.get());
    }

    /** H17 第 3 款：停机闭环，继承原 {@code @PreDestroy shutdownNow} 纪律，不留滞留任务。 */
    @Override
    public void close() {
        Future[] drain = pending.toArray(new Future[0]);
        for (Future f : drain) {
            f.cancel(true);
        }
        pending.clear();
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                log.warn("CONCURRENCY_GUARD 执行器 2s 内未终止，虚拟线程可能滞留（已 shutdownNow）");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 并发超限信号量（非业务异常，由 ToolExecutionService 映射 DENIED，禁外泄）。 */
    public static final class ToolRejectedException extends RuntimeException {
        public ToolRejectedException(String message) {
            super(message);
        }
    }
}
