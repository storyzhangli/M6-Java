package com.zl.d69.statemachine;

import com.zl.d69.statemachine.StateErrorKind;
import com.zl.d69.statemachine.StateEvent;
import com.zl.d69.statemachine.TransitionRow;
import com.zl.d69.workflow.NodeOutcome;
import com.zl.d69.workflow.WorkflowNode;
import com.zl.d69.workflow.WorkflowStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 工作流<b>状态机</b>（增量的执行体：表驱动、事件进、版本出）。
 * <p><b>本类解决的实测缺陷</b>：迁入件 {@code WorkflowRun#transition} 只做
 * {@code status.isTerminal() && status != next} 判断，<b>从不查</b> {@code nextStates()}；
 * 也就是说 {@code CREATED -> APPROVED} 这种被枚举明文否认的跳转，在 D64 的运行时写入口
 * <b>不会被拒</b>——合法转换表只活在注释和测试断言里。本代把表变成唯一入口：
 * 目标态由 {@link TransitionTable} 给出，调用方既不能指定目标态，也不能绕过本类改写记录。</p>

 * <p><b>四类输入各有确定归宿</b>（计数位可读，证据链靠它们而不是靠日志捞）：</p>
 * <ul>
 *   <li><b>合法事件</b> → 版本 +1 写入，计 {@link #appliedCount()}；</li>
 *   <li><b>重复事件</b>（同 {@code eventId} 已生效）→ <b>幂等无副作用</b>：返回原记录、版本不变、
 *       不写存储，计 {@link #duplicateCount()}。理由是「重试不该造出第二个终态」；</li>
 *   <li><b>非法事件</b>（表外、终态后再推、约束不符、改绑关联位）→ 抛
 *       {@link IllegalTransitionException} 并带 {@code reasonCode}，计 {@link #rejectedCount()}；</li>
 *   <li><b>并发抢先</b>（CAS 版本不符）→ 抛 {@link VersionConflictException}，
 *       记录停在原版本，计 {@link #conflictCount()}；乱序（{@code seq} 不增）→
 *       {@link StaleEventException}。</li>
 * </ul>
 *
 * <p><b>判定顺序是刻意的</b>：先判终态（不可逆优先于一切），再判去重（幂等不得被后续校验误伤），
 * 再查表，再判行内约束，最后判序号。顺序换了结果就变——例如挂起态收到同标识的重放，
 * 若先判序号会被当乱序拒绝，而正确语义是「无事发生」。</p>
 *
 * <p>本类<b>无状态</b>（除计数位），可被多线程共享；线程安全性完全由
 * {@link StateMachineStore#compareAndSwap} 的原子性承担，本类不额外加锁：
 * 在引擎层加锁会把「并发冲突」这一真实工程事实掩盖成串行假象，也就测不出 CAS 到底生不生效。</p>
 */
public final class WorkflowStateMachine {

    /** 一次提交的结果形态。 */
    public enum ApplyOutcome {
        /** 已生效（版本 +1）。 */
        APPLIED,
        /** 重复事件，幂等无副作用（版本不变）。 */
        DUPLICATE
    }

    /** 提交结果：形态＋生效后的记录＋可空说明位（不携带任何正文）。 */
    public record SubmitResult(ApplyOutcome outcome, ExecutionRecord record, String note) {
        public SubmitResult {
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(record, "record");
        }
    }

    /** 非法转换（表外／终态后再推／约束不符／改绑关联位）。 */
    public static final class IllegalTransitionException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String reasonCode;

        IllegalTransitionException(String reasonCode, String message) {
            super(message);
            this.reasonCode = reasonCode;
        }

        /** 机器可读拒绝原因（取值见本类 {@code REJECT_*}/{@code GUARD_*} 常量，非新增错误码）。 */
        public String reasonCode() {
            return reasonCode;
        }
    }

    /** 乱序事件（{@code seq} 不大于记录已见序号，且非同一事件的重放）。 */
    public static final class StaleEventException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final long seenSeq;
        private final long incomingSeq;

        StaleEventException(long seenSeq, long incomingSeq) {
            super("事件乱序：记录已见 seq=" + seenSeq + "，本次 seq=" + incomingSeq);
            this.seenSeq = seenSeq;
            this.incomingSeq = incomingSeq;
        }

        /** 记录侧已见序号。 */
        public long seenSeq() {
            return seenSeq;
        }

        /** 本次入参序号。 */
        public long incomingSeq() {
            return incomingSeq;
        }
    }

    /** 并发抢先（CAS 失败），记录保持原版本。 */
    public static final class VersionConflictException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String recordId;
        private final long expectedVersion;

        VersionConflictException(String recordId, long expectedVersion) {
            super("版本冲突：recordId=" + recordId + " 期望基准 v" + expectedVersion + " 已被并发改写");
            this.recordId = recordId;
            this.expectedVersion = expectedVersion;
        }

        /** 记录标识。 */
        public String recordId() {
            return recordId;
        }

        /** 本次提交读到的基准版本。 */
        public long expectedVersion() {
            return expectedVersion;
        }
    }

    /** 记录不存在（未登记即提交）。 */
    public static final class RecordNotFoundException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        RecordNotFoundException(String recordId) {
            super("记录不存在：recordId=" + recordId + "（须先 open 登记）");
        }
    }

    private final StateMachineStore store;
    private final AtomicInteger appliedCount = new AtomicInteger();
    private final AtomicInteger duplicateCount = new AtomicInteger();
    private final AtomicInteger rejectedCount = new AtomicInteger();
    private final AtomicInteger conflictCount = new AtomicInteger();
    private final AtomicInteger staleCount = new AtomicInteger();
    /** 拒绝原因分布（仅计数，不存原文，便于日志面直接取用）。 */
    private final Map<String, AtomicInteger> rejectReasons = new LinkedHashMap<>();

    /**
     * @param store 存储端口，不可为空
     */
    public WorkflowStateMachine(StateMachineStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    /**
     * 登记一条新记录（幂等：已存在则返回既有记录并计入重复）。
     *
     * @param sessionId 可空——链首未必已知会话；已知即绑定，后续禁改绑
     */
    public SubmitResult open(String recordId, String runId, long epochSecond, String sessionId) {
        ExecutionRecord fresh = ExecutionRecord.open(recordId, runId, epochSecond, sessionId);
        if (store.register(fresh)) {
            appliedCount.incrementAndGet();
            return new SubmitResult(ApplyOutcome.APPLIED, fresh, "REGISTERED");
        }
        ExecutionRecord existing = store.find(recordId)
                .orElseThrow(() -> new IllegalStateException("登记失败但记录不可读：" + recordId));
        duplicateCount.incrementAndGet();
        return new SubmitResult(ApplyOutcome.DUPLICATE, existing, "ALREADY_REGISTERED");
    }

    /** 读当前记录（不存在返回空）。 */
    public Optional<ExecutionRecord> current(String recordId) {
        return store.find(recordId);
    }

    /**
     * 读某条记录的推进留痕（版本升序，自登记时的 v0 起算）。
     *
     * <p>只有<b>生效写入</b>才增痕：重复事件、非法事件、乱序事件、CAS 失败一律不增——
     * 这条性质是「重放不会伪造历史」的保证，由 {@code DuplicateEventIdempotencyTest} 锁定。
     * 元素是 {@link ExecutionRecord} 快照，类型上不含正文字段，可安全进日志。</p>
     */
    public List<ExecutionRecord> history(String recordId) {
        return store.history(recordId);
    }

    /**
     * 提交一个事件（状态机的唯一推进入口）。
     *
     * @param recordId 记录标识
     * @param event    事件（不携带目标态）
     * @return 提交结果
     * @throws RecordNotFoundException   记录未登记
     * @throws IllegalTransitionException 表外或约束不符（含终态后再推进、改绑关联位）
     * @throws StaleEventException       乱序
     * @throws VersionConflictException  并发抢先
     */
    public SubmitResult submit(String recordId, StateEvent event) {
        Objects.requireNonNull(event, "event");
        ExecutionRecord base = store.find(recordId)
                .orElseThrow(() -> new RecordNotFoundException(recordId));

        // 判序 1：终态不可逆（优先于去重——终态后收到任何事件都是越表，不是重放）
        if (base.isTerminal()) {
            throw reject("REJECT_TERMINAL", "终态禁再推进：" + base.status().name()
                    + " 收到事件 " + event.kind().name());
        }

        // 判序 2：去重（幂等必须在查表之前，否则重放会被误判为越表）
        if (store.isEventApplied(recordId, event.eventId())) {
            duplicateCount.incrementAndGet();
            return new SubmitResult(ApplyOutcome.DUPLICATE, base, "DUPLICATE_EVENT");
        }

        // 判序 3：查表
        TransitionRow row = TransitionTable.find(base.status(), event.kind())
                .orElseThrow(() -> reject("REJECT_NOT_IN_TABLE",
                        "表外转换：" + base.status().name() + " 不接受事件 " + event.kind().name()));

        // 判序 4：行内约束
        checkRow(row, base, event);

        // 判序 5：序号单调
        if (event.seq() <= base.lastEventSeq()) {
            staleCount.incrementAndGet();
            throw new StaleEventException(base.lastEventSeq(), event.seq());
        }

        ExecutionRecord next = base.advancedBy(row, event, resolveDraft(row, base, event));
        if (!store.compareAndSwap(base, next, event.eventId())) {
            conflictCount.incrementAndGet();
            throw new VersionConflictException(recordId, base.version());
        }
        appliedCount.incrementAndGet();
        return new SubmitResult(ApplyOutcome.APPLIED, next, row.kind().name());
    }

    // ---------- 行内约束 ----------

    private void checkRow(TransitionRow row, ExecutionRecord base, StateEvent event) {
        WorkflowNode step = event.step();
        if (step == null) {
            if (!row.nullStepAllowed()) {
                throw reject("GUARD_STEP_REQUIRED", row + " 必须携带节点位");
            }
        } else {
            if (!row.allowedSteps().contains(step)) {
                throw reject("GUARD_STEP_NOT_ALLOWED", row + " 不接受节点 " + step.name()
                        + "（允许集 " + row.allowedSteps().size() + " 值）");
            }
            if (row.stepMonotonic() && base.currentStep() != null
                    && step.ordinal() < base.currentStep().ordinal()) {
                throw reject("GUARD_STEP_REGRESSION", row + " 节点位回退："
                        + base.currentStep().name() + " -> " + step.name());
            }
        }
        NodeOutcome outcome = event.outcome();
        if (outcome == null) {
            if (!row.nullOutcomeAllowed()) {
                throw reject("GUARD_OUTCOME_REQUIRED", row + " 必须携带结果位");
            }
        } else if (!row.allowedOutcomes().contains(outcome)) {
            throw reject("GUARD_OUTCOME_NOT_ALLOWED", row + " 不接受结果 " + outcome.name());
        }
        if (row.requiresError()) {
            if (event.errorKind() == null) {
                throw reject("GUARD_ERROR_REQUIRED", row + " 必须携带失败类别（否则事后无法区分被拒与故障）");
            }
            if (event.errorDetail() != null && !event.errorDetail().isBlank()) {
                // 触发脱敏构造，确保落记录的是摘要而非原文；原文不留本类
                ErrorSummary probe = event.errorSummaryOrNull();
                if (probe.digestCodePoints() > ErrorSummary.MAX_CODEPOINTS) {
                    throw reject("GUARD_ERROR_DIGEST_OVERFLOW",
                            "摘要超出码点上限：" + probe.digestCodePoints());
                }
            }
        } else if (event.errorKind() != null) {
            throw reject("GUARD_ERROR_NOT_ALLOWED", row + " 非失败类事件不接受失败类别");
        }
        // 关联位只绑不改（改绑＝跨会话／跨草稿串线，属最严重的一类拒绝）
        checkRebind("sessionId", base.sessionId(), event.sessionId());
        checkRebind("ticketDraftId", base.ticketDraftId(), event.draftId());
    }

    private void checkRebind(String field, String bound, String incoming) {
        if (incoming == null || incoming.isBlank()) {
            return;
        }
        if (bound != null && !bound.equals(incoming.trim())) {
            throw reject("GUARD_CORRELATION_REBIND",
                    field + " 已绑定，禁改绑（防跨会话／跨草稿串线）");
        }
        if (bound == null && incoming.trim().length() > ExecutionRecord.MAX_CORRELATION_LENGTH) {
            throw reject("GUARD_CORRELATION_TOO_LONG",
                    field + " 超上限 " + ExecutionRecord.MAX_CORRELATION_LENGTH + " 字符");
        }
    }

    /** 生效的草稿关联位：记录已绑优先，否则取事件所带（行要求时缺失已在 checkRow 前拦截）。 */
    private String resolveDraft(TransitionRow row, ExecutionRecord base, StateEvent event) {
        if (base.ticketDraftId() != null) {
            return base.ticketDraftId();
        }
        String fromEvent = event.draftId() == null ? null : event.draftId().trim();
        if (row.requiresDraft() && (fromEvent == null || fromEvent.isEmpty())) {
            throw reject("GUARD_DRAFT_REQUIRED", row.kind().label() + " 必须携带工单草稿关联位");
        }
        return fromEvent;
    }

    private IllegalTransitionException reject(String reasonCode, String message) {
        rejectedCount.incrementAndGet();
        synchronized (rejectReasons) {
            rejectReasons.computeIfAbsent(reasonCode, key -> new AtomicInteger()).incrementAndGet();
        }
        return new IllegalTransitionException(reasonCode, message);
    }

    // ---------- 观测位 ----------

    /** 生效推进次数（含登记）。 */
    public int appliedCount() {
        return appliedCount.get();
    }

    /** 重复（幂等吞掉）次数。 */
    public int duplicateCount() {
        return duplicateCount.get();
    }

    /** 拒绝次数。 */
    public int rejectedCount() {
        return rejectedCount.get();
    }

    /** 并发冲突次数。 */
    public int conflictCount() {
        return conflictCount.get();
    }

    /** 乱序次数。 */
    public int staleCount() {
        return staleCount.get();
    }

    /** 拒绝原因分布（按原因码字典序，只含计数）。 */
    public Map<String, Integer> rejectReasonDistribution() {
        synchronized (rejectReasons) {
            Map<String, Integer> out = new TreeMap<>();
            for (Map.Entry<String, AtomicInteger> entry : rejectReasons.entrySet()) {
                out.put(entry.getKey(), entry.getValue().get());
            }
            return out;
        }
    }

    /** 存储后端（只读回引用，供观测与导出使用，禁由此绕开 {@link #submit} 改记录）。 */
    public StateMachineStore store() {
        return store;
    }

    /** 链态取值数（＝9，导出状态表时的口径位）。 */
    public static int statusVocabularySize() {
        return WorkflowStatus.values().length;
    }

    /** 节点取值数（＝6）。 */
    public static int nodeVocabularySize() {
        return WorkflowNode.values().length;
    }

    /** 节点结果取值数（＝8）。 */
    public static int outcomeVocabularySize() {
        return NodeOutcome.values().length;
    }

    /** 事件取值数（＝8）。 */
    public static int eventVocabularySize() {
        return StateEventKind.values().length;
    }

    /** 失败类别取值数（＝11，全部读回既有 {@code ResultCode} 字面名）。 */
    public static int errorKindVocabularySize() {
        return StateErrorKind.values().length;
    }
}
