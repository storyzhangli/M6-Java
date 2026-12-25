package com.zl.d72.resumable;

import com.zl.d72.execution.ExecutionEventRow;
import com.zl.d72.execution.ExecutionRow;
import com.zl.d72.execution.ExecutionRowGateway;
import com.zl.d72.execution.RecoveryPlan;
import com.zl.d72.execution.WorkflowExecutionRecovery;
import com.zl.d72.execution.WorkflowExecutionSettings;
import com.zl.d72.execution.journal.FileExecutionRowGateway;
import com.zl.d72.statemachine.StateErrorKind;
import com.zl.d72.statemachine.StateEvent;
import com.zl.d72.statemachine.StateEventKind;
import com.zl.d72.statemachine.WorkflowStateMachine;
import com.zl.d72.workflow.NodeOutcome;
import com.zl.d72.workflow.WorkflowNode;
import com.zl.d72.workflow.WorkflowStatus;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本代测试夹具（公开件，不复用 {@code com.zl.d72.execution.ExecutionFixtures}）。
 *
 * <p><b>为什么另起一份</b>：前代夹具是包私有的（{@code static} 无修饰符），跨包不可见——
 * 这是 D71 已登记的盘上事实（教训①）。在此复制一份不是重复劳动，而是<b>让本代测试与
 * 前代测试夹具解耦</b>：前代若改夹具语义，本代恢复矩阵应当显式感知，而不是被动跟着变绿。</p>
 */
public final class ResumableFixtures {

    /** 固定时间基准（禁在测试里读系统时间）。 */
    public static final long T0 = 1_766_000_000L;

    /** 演示记录前缀（本代真库面零写入，前缀仅用于文件账的隔离核对）。 */
    public static final String DEMO_PREFIX = "DEMO-D72-";

    /** 运行标识。 */
    public static final String RUN_ID = "RUN-D72-RESUMABLE";

    /** 会话标识。 */
    public static final String SESSION_ID = "SESS-D72-RESUMABLE";

    /** 草稿关联位。 */
    public static final String DRAFT_ID = "DRF-D72-0001";

    private ResumableFixtures() {
    }

    /** 默认恢复参数（四尺均正，且读尺不超留尺）。 */
    public static WorkflowExecutionSettings settings() {
        return new WorkflowExecutionSettings(64L, 32, 20, 3600L);
    }

    /** 文件账网关。 */
    public static FileExecutionRowGateway fileGateway(Path file) {
        return new FileExecutionRowGateway(file);
    }

    /** 记账状态机（等价于「重启后新进程里的引擎」）。 */
    public static WorkflowStateMachine machineOnFile(Path file, WorkflowExecutionSettings settings) {
        return new WorkflowStateMachine(
                new com.zl.d72.execution.DurableStateMachineStore(fileGateway(file), settings));
    }

    /** 恢复层（时钟固定为 {@code now}）。 */
    public static WorkflowExecutionRecovery recovery(ExecutionRowGateway gateway,
                                                     WorkflowExecutionSettings settings,
                                                     long now) {
        return new WorkflowExecutionRecovery(gateway, settings, () -> now);
    }

    /** 造一份恢复计划（不经存储，专供判定面使用）。 */
    public static RecoveryPlan plan(String recordId,
                                    com.zl.d72.execution.RecoveryDisposition disposition,
                                    long version,
                                    WorkflowStatus status,
                                    WorkflowNode step,
                                    long ageSeconds,
                                    long eventRows) {
        return new RecoveryPlan(recordId, disposition, version, status, step, ageSeconds, eventRows, null);
    }

    /** BEGIN 事件（CREATED → IN_PROGRESS，落 CLASSIFY 步）。 */
    public static StateEvent begin(String eventId, long seq, long epochSecond) {
        return new StateEvent(eventId, seq, StateEventKind.BEGIN, WorkflowNode.CLASSIFY,
                NodeOutcome.ACCEPTED, SESSION_ID, null, null, null, epochSecond);
    }

    /** SUSPEND 事件（转人工，落 RESOLVE 步并带草稿号）。 */
    public static StateEvent suspend(String eventId, long seq, long epochSecond, String draftId) {
        return new StateEvent(eventId, seq, StateEventKind.SUSPEND, WorkflowNode.RESOLVE,
                NodeOutcome.SUSPENDED, SESSION_ID, draftId, null, null, epochSecond);
    }

    /** GRANT 事件（人工准许，落 APPROVAL 步）。 */
    public static StateEvent grant(String eventId, long seq, long epochSecond, String draftId) {
        return new StateEvent(eventId, seq, StateEventKind.GRANT, WorkflowNode.APPROVAL,
                NodeOutcome.ACCEPTED, SESSION_ID, draftId, null, null, epochSecond);
    }

    /** ANSWER 事件（IN_PROGRESS → ANSWERED）。 */
    public static StateEvent answer(String eventId, long seq, long epochSecond) {
        return new StateEvent(eventId, seq, StateEventKind.ANSWER, WorkflowNode.RESOLVE,
                NodeOutcome.ACCEPTED, SESSION_ID, null, null, null, epochSecond);
    }

    /** DENY 事件（终态，必须带失败类别）。 */
    public static StateEvent deny(String eventId, long seq, long epochSecond) {
        return new StateEvent(eventId, seq, StateEventKind.DENY, WorkflowNode.RISK,
                NodeOutcome.REJECTED_BY_POLICY, SESSION_ID, null,
                StateErrorKind.PRINCIPAL_UNTRUSTED, "身份不可信", epochSecond);
    }


    /**
     * 可编程故障网关：按方法名抛指定异常，其余委托给真实文件账。
     *
     * <p>用于「数据库超时」维度——真库面本轮无授权（两表沿用且禁写），因此故障注入走接口面，
     * 但被测代码路径（恢复层的判定与上抛方向）与真实网关完全一致。</p>
     */
    public static final class FaultGateway implements ExecutionRowGateway {

        private final ExecutionRowGateway delegate;
        private final String failOn;
        private final RuntimeException failure;
        private final AtomicInteger calls = new AtomicInteger();

        /**
         * @param delegate 真实网关
         * @param failOn   要失败的方法名（{@code findRow}／{@code findUnfinishedRows} 等）
         * @param failure  要抛出的异常
         */
        public FaultGateway(ExecutionRowGateway delegate, String failOn, RuntimeException failure) {
            this.delegate = delegate;
            this.failOn = failOn;
            this.failure = failure;
            this.calls.set(0);
        }

        /** 记录复位（同实例跨用例复用时必须显式重置，否则计数串场景）。 */
        public void reset() {
            calls.set(0);
        }

        /** 已拦截次数。 */
        public int intercepted() {
            return calls.get();
        }

        private void boom(String method) {
            calls.incrementAndGet();
            if (method.equals(failOn)) {
                throw failure;
            }
        }

        @Override
        public ExecutionRow findRow(String recordId) {
            boom("findRow");
            return delegate.findRow(recordId);
        }

        @Override
        public boolean insertRow(ExecutionRow initial, ExecutionEventRow registerEvent) {
            boom("insertRow");
            return delegate.insertRow(initial, registerEvent);
        }

        @Override
        public boolean applyCas(ExecutionRow expected, ExecutionRow next, ExecutionEventRow event) {
            boom("applyCas");
            return delegate.applyCas(expected, next, event);
        }

        @Override
        public ExecutionEventRow findEvent(String recordId, String eventId) {
            boom("findEvent");
            return delegate.findEvent(recordId, eventId);
        }

        @Override
        public List<ExecutionEventRow> listEvents(String recordId, int limit) {
            boom("listEvents");
            return delegate.listEvents(recordId, limit);
        }

        @Override
        public int countEvents(String recordId) {
            boom("countEvents");
            return delegate.countEvents(recordId);
        }

        @Override
        public List<ExecutionRow> findUnfinishedRows(int limit) {
            boom("findUnfinishedRows");
            return delegate.findUnfinishedRows(limit);
        }

        @Override
        public int countRows() {
            boom("countRows");
            return delegate.countRows();
        }

        @Override
        public String layerName() {
            return delegate.layerName() + "+FAULT(" + failOn + ")";
        }
    }
}