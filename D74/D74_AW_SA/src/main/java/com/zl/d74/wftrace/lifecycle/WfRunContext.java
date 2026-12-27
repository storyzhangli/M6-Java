package com.zl.d74.wftrace.lifecycle;

import com.zl.d74.wftrace.TraceIds;
import com.zl.d74.wftrace.lifecycle.WorkflowRunIds;
import org.slf4j.MDC;

/**
 * 执行标识的请求级绑定（观测层定位「当前这一次执行」的唯一入口）。
 *
 * <p><b>为什么用 MDC 而不是 {@code ThreadLocal}</b>：{@code TraceIdFilter} 已经把
 * {@code requestId} 放进 MDC 供全部日志 pattern 使用（{@code %X{requestId}}），执行标识要与它
 * 并排出现在同一行日志里才有交叉价值。更关键的是本类<b>只提供显式传播，不提供隐式传播</b>：
 * MDC 后端是否为可继承容器不由本类决定，而 {@code InheritableThreadLocal} 那种「子线程自动带上」
 * 的写法在池化线程上是错的——线程会被复用，父子关系只在创建瞬间成立，之后每个任务都会
 * 沿用第一个任务留下的标识（这正是任务单 P1-01 点名的「串号」）。</p>
 *
 * <p><b>异步场景的明确立场</b>：不支持隐式跨线程传播。需要跨线程时调用
 * {@link #snapshot()} ＋ {@link #install(Snapshot)} 显式搬运，
 * 并由 {@code WfLifecycleGuardTest} 用真线程池断言「不搬运就没有轨迹」——
 * 与其做一个静默丢轨迹的「看起来支持」，不如让它在测试里显式失败。</p>
 *
 * <p><b>关闭语义</b>：{@link Scope#close()} 恢复绑定前的值而非直接删键
 * （与 {@link TraceIds.Scope} 同一纪律：请求层标识是访问日志的锚，观测层无权清掉它）。</p>
 */
public final class WfRunContext {

    /** MDC 键名（本类唯一声明位；与 {@code requestId} 并列，可同行进日志）。 */
    public static final String MDC_RUN_ID = "workflowRunId";

    /** 日志 pattern 可直接引用的组合键（两标识同现，便于人工串链）。 */
    public static final String LOG_FIELD_TRACE_ID = "requestId";

    private WfRunContext() {
    }

    /** 当前线程的执行标识；未绑定返回 {@code null}（观测层据此判「不参与观测」）。 */
    public static String current() {
        try {
            return WorkflowRunIds.normalize(MDC.get(MDC_RUN_ID));
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** 绑定一个<b>合法</b>执行标识；非法值不绑定并返回 {@link Scope#inactive()}（不抛）。 */
    public static Scope bind(String workflowRunId) {
        String effective = WorkflowRunIds.normalize(workflowRunId);
        if (effective == null) {
            return Scope.inactive();
        }
        return putAndScope(effective);
    }

    /** 当前上下文快照（跨线程显式搬运用；两标识各自独立取值，缺一个也不影响另一个）。 */
    public static Snapshot snapshot() {
        return new Snapshot(current(), TraceIds.current());
    }

    /** 把快照装进当前线程（{@code null} 位不装，避免把 absent 写成空串）。 */
    public static Scope install(Snapshot snapshot) {
        if (snapshot == null) {
            return Scope.inactive();
        }
        String beforeRun = current();
        String beforeTrace = TraceIds.current();
        try {
            if (snapshot.workflowRunId() != null) {
                MDC.put(MDC_RUN_ID, snapshot.workflowRunId());
            }
            if (snapshot.traceId() != null && TraceIds.isValid(snapshot.traceId())) {
                MDC.put(TraceIds.MDC_KEY, snapshot.traceId());
            }
        } catch (RuntimeException unavailable) {
            // MDC 不可用：按未绑定处理，业务照常。
            return Scope.inactive();
        }
        return new Scope(beforeRun, beforeTrace, true);
    }

    /** 无条件清理本层键（只清 {@value #MDC_RUN_ID}，绝不碰请求层标识）。 */
    public static void clear() {
        try {
            MDC.remove(MDC_RUN_ID);
        } catch (RuntimeException ignored) {
            // 清理失败不反向抛给业务；线程复用串号的风险由下一次 bind 覆盖兜住。
        }
    }

    private static Scope putAndScope(String effective) {
        String beforeRun = current();
        String beforeTrace = TraceIds.current();
        try {
            MDC.put(MDC_RUN_ID, effective);
        } catch (RuntimeException unavailable) {
            return Scope.inactive();
        }
        return new Scope(beforeRun, beforeTrace, true);
    }

    /** 跨线程搬运的载体（不可变，允许在闭包里捕获）。 */
    public record Snapshot(String workflowRunId, String traceId) {

        /** 快照是否可搬运（两标识全缺即无意义）。 */
        public boolean usable() {
            return workflowRunId != null || traceId != null;
        }
    }

    /** 绑定作用域（try-with-resources；{@code active=false} 时关闭什么都不做）。 */
    public static final class Scope implements AutoCloseable {

        private final String previousRunId;
        private final String previousTraceId;
        private final boolean active;

        Scope(String previousRunId, String previousTraceId, boolean active) {
            this.previousRunId = previousRunId;
            this.previousTraceId = previousTraceId;
            this.active = active;
        }

        static Scope inactive() {
            return new Scope(null, null, false);
        }

        /** 本次是否真的建立了上下文（未建立时调用方必须接受「无轨迹」而非报错）。 */
        public boolean isActive() {
            return active;
        }

        @Override
        public void close() {
            if (!active) {
                return;
            }
            try {
                if (previousRunId == null) {
                    MDC.remove(MDC_RUN_ID);
                } else {
                    MDC.put(MDC_RUN_ID, previousRunId);
                }
                if (previousTraceId == null) {
                    MDC.remove(TraceIds.MDC_KEY);
                } else {
                    MDC.put(TraceIds.MDC_KEY, previousTraceId);
                }
            } catch (RuntimeException ignored) {
                // 关闭失败绝不影响业务返回；漏清的键会被下一次 bind 或请求层 finally 覆盖。
            }
        }
    }
}
