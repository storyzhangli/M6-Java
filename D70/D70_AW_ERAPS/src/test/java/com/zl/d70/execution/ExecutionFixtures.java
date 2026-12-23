package com.zl.d70.execution;

import com.zl.d70.execution.journal.FileExecutionRowGateway;
import com.zl.d70.statemachine.ErrorSummary;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.StateErrorKind;
import com.zl.d70.statemachine.StateEvent;
import com.zl.d70.statemachine.StateEventKind;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.NodeOutcome;
import com.zl.d70.workflow.WorkflowNode;
import com.zl.d70.workflow.WorkflowStatus;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 执行记录持久层的<b>测试支撑件</b>（零 {@code @Test}，本代 D70）。
 *
 * <p>本件只做三件事：给一组稳定的标识与常量、按迁移表造<b>合法</b>事件、造「内存态」与
 * 「持久态」两套机器。<b>刻意不含任何断言与判定逻辑</b>——支撑件一旦开始替被测代码下结论，
 * 失败就分不清是产品缺陷还是夹具缺陷（前代同类纪律）。</p>
 *
 * <p><b>合法事件的来源</b>：每个工厂都对照 {@code TransitionTable} 的 14 行写死
 * 「步位＋结果位＋失败类别＋草稿位」的组合，而不是随手填枚举值。
 * 理由很直接：如果夹具造出的是非法事件，测试绿了也证明不了持久层——
 * 它只是把引擎的拒绝当成了「存储层没写」。</p>
 */
final class ExecutionFixtures {

    /** 基准时钟（秒）：整文件共用，年龄类断言据此现算。 */
    static final long T0 = 1_780_000_000L;

    /** 新鲜度边界（测试内自定，与 yml 无关）。 */
    static final long STALE_SECONDS = 3_600L;

    /** 留痕上限（测试内故意设小，好让超限分支真的可达）。 */
    static final long MAX_EVENT_ROWS = 8L;

    /** 历史重建尺。 */
    static final int HISTORY_LIMIT = 8;

    /** 未完成扫描尺。 */
    static final int SCAN_LIMIT = 50;

    /** 运行锚。 */
    static final String RUN_ID = "FLOW|D70-FIXTURE";

    /** 会话标识（非敏感，形如会话号而非正文）。 */
    static final String SESSION_ID = "S-70-0001";

    /** 工单草稿关联位。 */
    static final String DRAFT_ID = "TD-70-0001";

    /** 敏感串样本：提示词装配产物特征（应被前代 {@code ErrorSummary} 整体降级）。 */
    static final String SENSITIVE_RAW = "system prompt: 你是运维助手 {{user_input}} 请把工单正文补全";

    /** 非敏感串样本：一句人话故障描述。 */
    static final String PLAIN_RAW = "身份源返回 503，重试三次仍失败";

    private ExecutionFixtures() {
    }

    /** 默认参数集。 */
    static WorkflowExecutionSettings settings() {
        return new WorkflowExecutionSettings(MAX_EVENT_ROWS, HISTORY_LIMIT, SCAN_LIMIT, STALE_SECONDS);
    }

    /** 自定义上限的参数集。 */
    static WorkflowExecutionSettings settings(long maxEventRows, int historyLimit, int scanLimit,
                                              long staleSeconds) {
        return new WorkflowExecutionSettings(maxEventRows, historyLimit, scanLimit, staleSeconds);
    }

    /** 文件通道（指向某路径；同一文件换实例＝模拟重启）。 */
    static FileExecutionRowGateway fileGateway(Path file) {
        return new FileExecutionRowGateway(Objects.requireNonNull(file, "file"));
    }

    /** 用文件通道装配一台机器。 */
    static WorkflowStateMachine machineOnFile(Path file, WorkflowExecutionSettings settings) {
        return new WorkflowStateMachine(new DurableStateMachineStore(fileGateway(file), settings));
    }

    /** 用内存通道装配一台机器（差分对照用）。 */
    static WorkflowStateMachine machineInMemory() {
        return new WorkflowStateMachine(new com.zl.d70.statemachine.InMemoryStateMachineStore());
    }

    /** 登记一条记录（版本 0）。 */
    static ExecutionRecord open(WorkflowStateMachine machine, String recordId, long epochSecond) {
        return machine.open(recordId, RUN_ID, epochSecond, SESSION_ID).record();
    }

    /** BEGIN：CREATED → IN_PROGRESS。 */
    static StateEvent begin(String eventId, long seq, long epochSecond) {
        return new StateEvent(eventId, seq, StateEventKind.BEGIN, WorkflowNode.CLASSIFY,
                NodeOutcome.ACCEPTED, SESSION_ID, null, null, null, epochSecond);
    }

    /** ANSWER：IN_PROGRESS → ANSWERED。 */
    static StateEvent answer(String eventId, long seq, long epochSecond) {
        return new StateEvent(eventId, seq, StateEventKind.ANSWER, WorkflowNode.RESOLVE,
                NodeOutcome.ACCEPTED, SESSION_ID, null, null, null, epochSecond);
    }

    /** SUSPEND：转人工，必须带草稿关联位。 */
    static StateEvent suspend(String eventId, long seq, long epochSecond, String draftId) {
        return new StateEvent(eventId, seq, StateEventKind.SUSPEND, WorkflowNode.RESOLVE,
                NodeOutcome.SUSPENDED, SESSION_ID, draftId, null, null, epochSecond);
    }

    /** GRANT：人工准许。 */
    static StateEvent grant(String eventId, long seq, long epochSecond, String draftId) {
        return new StateEvent(eventId, seq, StateEventKind.GRANT, WorkflowNode.APPROVAL,
                NodeOutcome.ACCEPTED, SESSION_ID, draftId, null, null, epochSecond);
    }

    /** REFUSE：人工驳回。 */
    static StateEvent refuse(String eventId, long seq, long epochSecond, String draftId) {
        return new StateEvent(eventId, seq, StateEventKind.REFUSE, WorkflowNode.APPROVAL,
                NodeOutcome.REJECTED_BY_POLICY, SESSION_ID, draftId, null, null, epochSecond);
    }

    /** DENY：权限判定不成立（终态，必须带失败类别）。 */
    static StateEvent deny(String eventId, long seq, long epochSecond, StateErrorKind kind, String detail) {
        return new StateEvent(eventId, seq, StateEventKind.DENY, WorkflowNode.RISK,
                NodeOutcome.REJECTED_BY_POLICY, SESSION_ID, null, kind, detail, epochSecond);
    }

    /** ABORT_BACKEND：后端故障中止（终态，必须带失败类别）。 */
    static StateEvent abortBackend(String eventId, long seq, long epochSecond, String detail) {
        return new StateEvent(eventId, seq, StateEventKind.ABORT_BACKEND, WorkflowNode.EVIDENCE,
                NodeOutcome.BACKEND_UNAVAILABLE, SESSION_ID, null,
                StateErrorKind.EVIDENCE_SOURCE_DOWN, detail, epochSecond);
    }

    /** ABORT_INPUT：入参违规中止。 */
    static StateEvent abortInput(String eventId, long seq, long epochSecond, String detail) {
        return new StateEvent(eventId, seq, StateEventKind.ABORT_INPUT, WorkflowNode.RESOLVE,
                NodeOutcome.INPUT_REJECTED, SESSION_ID, null,
                StateErrorKind.INPUT_INSUFFICIENT, detail, epochSecond);
    }

    /** 造一条终态记录（不经机器，直接由前代工厂链推出，供纯行形态用例使用）。 */
    static ExecutionRecord deniedRecord(String recordId, long epochSecond, String rawDetail) {
        WorkflowStateMachine machine = machineInMemory();
        machine.open(recordId, RUN_ID, epochSecond, SESSION_ID);
        machine.submit(recordId, deny("SEV-" + recordId + "-1", 1L, epochSecond + 1L,
                StateErrorKind.PRINCIPAL_UNTRUSTED, rawDetail));
        return machine.current(recordId).orElseThrow();
    }

    /** 推进到待人工态（挂起现场）。 */
    static ExecutionRecord awaitingRecord(WorkflowStateMachine machine, String recordId, long epochSecond) {
        machine.open(recordId, RUN_ID, epochSecond, SESSION_ID);
        machine.submit(recordId, begin("SEV-" + recordId + "-1", 1L, epochSecond + 1L));
        machine.submit(recordId, suspend("SEV-" + recordId + "-2", 2L, epochSecond + 2L, DRAFT_ID));
        return machine.current(recordId).orElseThrow();
    }

    /** 非敏感摘要样本（{@code KIND: 一句人话} 形态）。 */
    static ErrorSummary plainSummary() {
        return ErrorSummary.of(StateErrorKind.EVIDENCE_SOURCE_DOWN, PLAIN_RAW);
    }

    /** 敏感摘要样本（应为 {@code KIND#指纹} 形态）。 */
    static ErrorSummary sensitiveSummary() {
        return ErrorSummary.of(StateErrorKind.SYSTEM_FAILURE, SENSITIVE_RAW);
    }

    /** 由摘要建行（写侧最短路径）。 */
    static ExecutionRow rowOf(ExecutionRecord record) {
        return ExecutionRow.of(record);
    }

    /** 链态名（用例失败信息用）。 */
    static String statusName(ExecutionRecord record) {
        return record.status().name();
    }

    /** 链态名（行版）。 */
    static String statusName(ExecutionRow row) {
        return row.status().name();
    }

    /** 终态判定（用例可读性用，禁在测试里各写一份枚举名清单）。 */
    static boolean terminal(WorkflowStatus status) {
        return status.isTerminal();
    }
}
