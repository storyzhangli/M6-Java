package com.zl.d67.statemachine;

import com.zl.d67.statemachine.ErrorSummary;
import com.zl.d67.statemachine.StateEvent;
import com.zl.d67.statemachine.TransitionRow;
import com.zl.d67.statemachine.WorkflowStateMachine;
import com.zl.d67.workflow.NodeOutcome;
import com.zl.d67.workflow.WorkflowNode;
import com.zl.d67.workflow.WorkflowStatus;
import java.util.Objects;

/**
 * 执行记录的<b>持久形态</b>（不可变 record；一次推进＝一个新版本，禁原地改字段）。
 *
 * <p>本类即需求所指「执行状态＋当前步骤＋会话／工单关联＋版本＋错误摘要」的落点，
 * 五条语义分别对应下列位：</p>
 *
 * <ul>
 *   <li>{@link #status()}——执行状态，取值域是既有 {@code WorkflowStatus}（9 值），<b>不新建第二套</b>；</li>
 *   <li>{@link #currentStep()}＋{@link #lastOutcome()}——当前步骤与该步结果，取既有
 *       {@code WorkflowNode}（6 值）／{@code NodeOutcome}（8 值）；</li>
 *   <li>{@link #sessionId()}／{@link #ticketDraftId()}——会话与工单草稿的<b>关联位</b>，
 *       只存标识，<b>不存正文</b>；一经绑定禁改绑；</li>
 *   <li>{@link #version()}——乐观锁版本，每次成功推进 {@code +1}，由存储层做 CAS；</li>
 *   <li>{@link #errorSummary()}——失败摘要，{@link ErrorSummary} 类型上<b>不可能</b>携带原文。</li>
 * </ul>
 *
 * <p><b>为什么类型上没有 Prompt／回答文本位</b>：状态记录的生命周期远长于单次请求，
 * 一旦给它一个「文本」字段，下一位维护者一定会往里塞用户原话或模型输出，而这类内容
 * 既属敏感数据、又已由会话面（{@code chat_message}）与草稿面（{@code one_ticket_draft}）持有，
 * 存两份只会造成不一致与泄露面翻倍。所以本记录<b>只放标识与枚举</b>，
 * 由 {@code StateRecordSensitiveGuardTest} 从源码面锁死这条类型边界。</p>
 *
 * <p>不变式在紧凑构造器里集中校验（抛 {@link IllegalArgumentException}）：
 * 版本与事件可追溯性互锁、终态与摘要互锁、挂起／准许与草稿位互锁。
 * 校验放构造器而不是引擎，是为了让「反例记录」在任何路径下都无法被手工造出来绕过引擎——
 * 包括测试代码自己伪造的记录。</p>
 */
public record ExecutionRecord(String recordId,
                              String runId,
                              WorkflowStatus status,
                              WorkflowNode currentStep,
                              NodeOutcome lastOutcome,
                              String sessionId,
                              String ticketDraftId,
                              long version,
                              String lastEventId,
                              long lastEventSeq,
                              ErrorSummary errorSummary,
                              long epochSecond) {

    /** 关联位长度上限（与既有会话／草稿标识面同量级，禁把正文塞进标识位）。 */
    public static final int MAX_CORRELATION_LENGTH = 64;

    public ExecutionRecord {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("recordId 不可为空");
        }
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId 不可为空");
        }
        Objects.requireNonNull(status, "status 不可为空");
        if (version < 0L) {
            throw new IllegalArgumentException("version 须 >= 0: " + version);
        }
        if (lastEventSeq < 0L) {
            throw new IllegalArgumentException("lastEventSeq 须 >= 0: " + lastEventSeq);
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + epochSecond);
        }
        checkCorrelation("sessionId", sessionId);
        checkCorrelation("ticketDraftId", ticketDraftId);

        // I-1：版本与可追溯性互锁——推进过的记录必须能说出是被哪个事件推进的
        if (version > 0L && (lastEventId == null || lastEventId.isBlank())) {
            throw new IllegalArgumentException("I-1 违例：version=" + version + " 但缺 lastEventId");
        }
        if (version > 0L && lastEventSeq < 1L) {
            throw new IllegalArgumentException("I-1 违例：version=" + version + " 但 lastEventSeq=" + lastEventSeq);
        }
        if (version == 0L && lastEventId != null) {
            throw new IllegalArgumentException("I-1 违例：version=0 不应带 lastEventId");
        }
        // I-2：初始态只能是刚打开的样子
        if (status == WorkflowStatus.CREATED
                && (version != 0L || currentStep != null || lastOutcome != null || errorSummary != null)) {
            throw new IllegalArgumentException("I-2 违例：CREATED 记录必须 version=0 且无步骤／结果／摘要");
        }
        // I-3：三个失败终态必须带摘要（与 StateEventKind.requiresErrorSummary 同源）
        if (requiresErrorFor(status) && errorSummary == null) {
            throw new IllegalArgumentException("I-3 违例：" + status.name() + " 必须携带错误摘要");
        }
        // I-4：挂起态与准许态必须已绑定草稿位
        if ((status == WorkflowStatus.AWAITING_APPROVAL || status == WorkflowStatus.APPROVED)
                && (ticketDraftId == null || ticketDraftId.isBlank())) {
            throw new IllegalArgumentException("I-4 违例：" + status.name() + " 缺工单草稿关联位");
        }
        // I-5：待人工态禁带失败摘要（挂了就还没失败，带了即状态与证据矛盾）
        if (status.isAwaitingHuman() && errorSummary != null) {
            throw new IllegalArgumentException("I-5 违例：AWAITING_APPROVAL 不应携带错误摘要");
        }
    }

    /** 该链态是否属「必须有失败摘要」的三值（与迁移表的 error 位同源，禁两处各写一遍字面）。 */
    static boolean requiresErrorFor(WorkflowStatus status) {
        return status == WorkflowStatus.ACCESS_DENIED
                || status == WorkflowStatus.ABORTED_INPUT
                || status == WorkflowStatus.ABORTED_BACKEND;
    }

    private static void checkCorrelation(String field, String value) {
        if (value == null) {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(field + " 不得为空白串（要么给标识，要么给 null）");
        }
        if (trimmed.length() > MAX_CORRELATION_LENGTH) {
            throw new IllegalArgumentException(field + " 超上限 " + MAX_CORRELATION_LENGTH + " 字符");
        }
        if (trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0) {
            throw new IllegalArgumentException(field + " 含换行，疑似正文而非标识");
        }
    }

    /** 打开一条新记录（版本 0，链态 {@code CREATED}）。 */
    public static ExecutionRecord open(String recordId, String runId, long epochSecond, String sessionId) {
        return new ExecutionRecord(recordId, runId, WorkflowStatus.CREATED, null, null,
                sessionId, null, 0L, null, 0L, null, epochSecond);
    }

    /**
     * 按表推进一个版本（唯一生成非 0 版本记录的入口）。
     *
     * <p>目标态取自行（{@link TransitionRow#to()}），调用方无法指定——这是「表外即拒」的
     * 结构保证。关联位遵循<b>只绑不改</b>：事件给了且记录为空则绑定；给了不同值则由
     * {@link WorkflowStateMachine} 先行拒绝（本方法不再判，避免同一规则两处裁决口径漂移）。</p>
     */
    ExecutionRecord advancedBy(TransitionRow row, StateEvent event, String boundDraftId) {
        Objects.requireNonNull(row, "row");
        Objects.requireNonNull(event, "event");
        WorkflowNode step = event.step() == null ? this.currentStep : event.step();
        NodeOutcome outcome = event.outcome() == null ? this.lastOutcome : event.outcome();
        String session = this.sessionId != null ? this.sessionId : trimToNull(event.sessionId());
        String draft = boundDraftId;
        // 摘要只可能由失败类行写入（引擎已拒绝非失败事件携带 errorKind），故此处只按行位取值
        ErrorSummary summary = row.requiresError() ? event.errorSummaryOrNull() : this.errorSummary;
        return new ExecutionRecord(this.recordId, this.runId, row.to(), step, outcome,
                session, draft, this.version + 1L, event.eventId(), event.seq(),
                summary, event.epochSecond());
    }

    /** 是否终态（终态记录禁再推进）。 */
    public boolean isTerminal() {
        return status.isTerminal();
    }

    /** 是否等待人工推进。 */
    public boolean awaitingHuman() {
        return status.isAwaitingHuman();
    }

    /** 已绑定的关联位数（会话位＋草稿位，0／1／2）。 */
    public int boundCorrelationCount() {
        int count = 0;
        if (sessionId != null) {
            count++;
        }
        if (ticketDraftId != null) {
            count++;
        }
        return count;
    }

    /** 本记录的全部枚举位取值域之和（导出状态表时的口径校验：9＋6＋8＝23）。 */
    public static int vocabularySize() {
        return WorkflowStatus.values().length
                + WorkflowNode.values().length
                + NodeOutcome.values().length;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 日志友好形式：只输出标识与枚举名＋版本号，<b>不含</b>摘要原文（{@link ErrorSummary#toString()}
     * 同样不回带原文），因此本方法可安全用于 INFO 级输出。
     */
    @Override
    public String toString() {
        return "ExecutionRecord[" + recordId + ", v" + version + ", " + status.name()
                + ", step=" + (currentStep == null ? "-" : currentStep.name())
                + ", outcome=" + (lastOutcome == null ? "-" : lastOutcome.name())
                + ", seq=" + lastEventSeq
                + ", summary=" + (errorSummary == null ? "-" : errorSummary.kind().name()) + "]";
    }
}
