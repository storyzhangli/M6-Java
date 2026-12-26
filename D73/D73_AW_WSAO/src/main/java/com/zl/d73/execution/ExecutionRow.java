package com.zl.d73.execution;

import com.zl.d73.execution.ExecutionErrorFields;
import com.zl.d73.execution.RowDigester;
import com.zl.d73.statemachine.ExecutionRecord;
import com.zl.d73.workflow.NodeOutcome;
import com.zl.d73.workflow.WorkflowNode;
import com.zl.d73.workflow.WorkflowStatus;

import java.util.Objects;

/**
 * 工作流执行记录的<b>表行形态</b>（主件之一：{@code one_workflow_execution} 一行＝本对象一次）。
 *
 * <p><b>与 {@link ExecutionRecord} 的分工</b>（两条链禁互相替代）：
 * {@code ExecutionRecord} 是状态机侧的「一次推进＝一个不可变新版本」，不变式面向<b>编排正确性</b>
 * （版本与可追溯互锁、终态与摘要互锁、挂起与草稿位互锁）；本类是存储侧的「一行的全部列」，
 * 校验面向<b>落库形状</b>：标识列宽与禁换行、取值只能是既有枚举名、指纹位形态合法。
 * 两者字段几乎同形是<b>刻意</b>的——持久层不做二次建模，多一套字段就多一处会漂移的地方；
 * 真正属于本代的只有末位 {@link #rowDigest()}（整值锁位，见 {@link RowDigester}）。</p>
 *
 * <p><b>为什么行里没有正文字段</b>：需求「不存不必要的敏感 Prompt」在前代由类型面保证
 * （{@code ExecutionRecord} 没有文本位），但类型面只管得住内存对象，管不住「有人往表里加一列」。
 * 因此本类把可落库字段列成封闭的 13 个分量，并由 {@code ExecutionSqlShapeGuardTest}
 * 从源码面把「DDL 列集＝本 record 分量集（外加两个由库维护的时间列）」锁死：
 * 想加一列 {@code prompt_text}，必须同时改本类、改 DDL、改守卫断言，三处一起过不了静默审查。</p>
 *
 * <p><b>构造期校验（违例抛 {@link IllegalArgumentException}）</b>：
 * ① 标识位非空、长度受前代同源上限约束、禁换行、禁首尾空白（换行意味着有人把正文塞进了标识位）；
 * ② {@code version >= 0}，且 {@code version == 0} 时 {@code lastEventId} 必为 {@code null}、
 * {@code version > 0} 时可追溯两位齐备（R-1，与前代 I-1 同向；双写不是重复校验，而是「库里也可能被人写坏」）；
 * ③ <b>整组编排不变式由前代构造器复核</b>（R-6）：构造期就地用本行的 12 位建一次
 * {@link ExecutionRecord}，前代的 I-2／I-3／I-4／I-5 任一不满足即拒收本行——
 * 持久层<b>不复制</b>「哪些链态必须带摘要」这类词表知识（抄一份就成两处会各自漂移的规则），
 * 也让「库里一条不合法的行」在建对象那一刻失败，而不是等到被翻译成记录时才炸；
 * ④ 指纹位须为 16 位十六进制小写（R-5，只校形态，不校自洽——原因见下）。</p>
 *
 * <p><b>刻意的分工</b>：构造期<b>不</b>校验「指纹与内容是否相符」。原因是自引用——
 * 算指纹要读规范串，规范串由本对象字段构成，若把自洽校验放进构造器，就必须先用一个未完成的自己再建一个自己，
 * 直接递归。因此拆成两层：构造器保证「这行像一条行」，
 * {@link RowDigester#matches(ExecutionRow)} 在读侧保证「这行没被人改过」，
 * 写侧指纹一律由 {@link #of(ExecutionRecord)} 现算（不存在「写了行忘了算指纹」的入口）。</p>
 *
 * <p>记忆简语：record 管推进对不对，row 管库里像不像，读侧的 matches 管有没有被人改过。</p>
 */
public record ExecutionRow(String recordId,
                           String runId,
                           WorkflowStatus status,
                           WorkflowNode currentStep,
                           NodeOutcome lastOutcome,
                           String sessionId,
                           String ticketDraftId,
                           long version,
                           String lastEventId,
                           long lastEventSeq,
                           ExecutionErrorFields error,
                           long epochSecond,
                           String rowDigest) {

    /** 标识位列宽（与库内 {@code VARCHAR(64)} 同源，取值来自前代 {@code ExecutionRecord}）。 */
    public static final int MAX_CORRELATION_LENGTH = ExecutionRecord.MAX_CORRELATION_LENGTH;

    /** 事件标识位宽上限（库内 {@code VARCHAR(128)}，本代新增列位）。 */
    public static final int MAX_EVENT_ID_LENGTH = 128;

    /** 规范串段数（参与指纹的 12 位，见 {@link #canonical()}）。 */
    public static final int CANONICAL_SEGMENTS = 12;

    public ExecutionRow {
        requireLabel("recordId", recordId, true);
        requireLabel("runId", runId, true);
        Objects.requireNonNull(status, "status 不可为空（链态位是恢复扫描的唯一筛选键）");
        if (version < 0L) {
            throw new IllegalArgumentException("version 须 >= 0，实为 " + version);
        }
        if (lastEventSeq < 0L) {
            throw new IllegalArgumentException("lastEventSeq 须 >= 0，实为 " + lastEventSeq);
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（时钟由调用方注入，禁存储层自取）: " + epochSecond);
        }
        requireLabel("sessionId", sessionId, false);
        requireLabel("ticketDraftId", ticketDraftId, false);
        requireLabel("lastEventId", lastEventId, false);
        if (lastEventId != null && lastEventId.length() > MAX_EVENT_ID_LENGTH) {
            throw new IllegalArgumentException("lastEventId 超上限 " + MAX_EVENT_ID_LENGTH + "，实为 "
                    + lastEventId.length());
        }
        if (version == 0L && lastEventId != null) {
            throw new IllegalArgumentException("R-1 违例：version=0 的行不应带 lastEventId");
        }
        if (version > 0L && (lastEventId == null || lastEventSeq < 1L)) {
            throw new IllegalArgumentException("R-1 违例：version=" + version + " 缺可追溯位（lastEventId／lastEventSeq）");
        }
        // R-6：编排不变式（I-2／I-3／I-4／I-5）一律交前代构造器核，本类禁复制一份字面判据。
        // 理由：requiresErrorFor 是包内可见，本类拿不到；更关键的是「哪些链态必须带摘要」属前代词表知识，
        // 抄一份到持久层就变成两处会各自漂移的规则。此处直接构造一次 record 让前代自己判——
        // 于是「库里一条不合法的行」在建对象那一刻就被拒，读侧与写侧同一条闸。
        try {
            new ExecutionRecord(recordId, runId, status, currentStep, lastOutcome, sessionId, ticketDraftId,
                    version, lastEventId, lastEventSeq, error == null ? null : error.toSummary(), epochSecond);
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new IllegalArgumentException("R-6 违例：行内容不满足状态机不变式（" + ex.getMessage() + "）", ex);
        }
        if (rowDigest == null || !RowDigester.hasWellFormedDigest(rowDigest)) {
            throw new IllegalArgumentException("R-5 违例：rowDigest 须为 " + RowDigester.DIGEST_HEX_LENGTH
                    + " 位十六进制小写（写侧请走 of()）");
        }
    }

    private static void requireLabel(String field, String value, boolean required) {
        if (value == null) {
            if (required) {
                throw new IllegalArgumentException(field + " 不可为空");
            }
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
        if (!value.equals(trimmed)) {
            throw new IllegalArgumentException(field + " 带首尾空白（落库前须归一，禁把补齐动作留给库）");
        }
    }

    /**
     * 由状态机记录建行（写侧唯一入口；指纹在此现算）。
     *
     * <p>{@code ExecutionRecord} 的构造器已挡掉「摘要含原文」的形态，本方法只做字段平移，
     * 摘要位经 {@link ExecutionErrorFields#of} 取六列，不复制任何文本处理逻辑。</p>
     */
    public static ExecutionRow of(ExecutionRecord record) {
        Objects.requireNonNull(record, "record");
        ExecutionRow body = new ExecutionRow(record.recordId(), record.runId(), record.status(),
                record.currentStep(), record.lastOutcome(), record.sessionId(), record.ticketDraftId(),
                record.version(), record.lastEventId(), record.lastEventSeq(),
                record.errorSummary() == null ? null : ExecutionErrorFields.of(record.errorSummary()),
                record.epochSecond(), RowDigester.PRE_WRITE_MARK);
        return body.withRecomputedDigest();
    }

    /** 还原为状态机侧记录（读侧唯一出口；前代构造器把编排不变式再核一遍，构成第二道闸）。 */
    public ExecutionRecord toRecord() {
        return new ExecutionRecord(recordId, runId, status, currentStep, lastOutcome,
                sessionId, ticketDraftId, version, lastEventId, lastEventSeq,
                error == null ? null : error.toSummary(), epochSecond);
    }

    /** 参与指纹的规范串（12 段；不含 {@code rowDigest} 自身，也不含库维护的两个时间列）。 */
    public String canonical() {
        return String.join(String.valueOf(JournalText.SEPARATOR),
                JournalText.escape(recordId),
                JournalText.escape(runId),
                status.name(),
                currentStep == null ? JournalText.NULL_MARK : currentStep.name(),
                lastOutcome == null ? JournalText.NULL_MARK : lastOutcome.name(),
                JournalText.encodeOptional(sessionId),
                JournalText.encodeOptional(ticketDraftId),
                Long.toString(version),
                JournalText.encodeOptional(lastEventId),
                Long.toString(lastEventSeq),
                // 摘要组自身是六段复合值，外层必须再转义一次：否则它的五个内部分隔符
                // 会被顶层 splitRequired 当成字段边界（段数 13 变 18），带摘要的行就读不回来了
                error == null ? JournalText.NULL_MARK : JournalText.escape(error.canonical()),
                Long.toString(epochSecond));
    }

    /** 文件日志一行＝规范串＋指纹位（13 段；读侧由此判断这行有没有被改过）。 */
    public String journalLine() {
        return canonical() + JournalText.SEPARATOR + rowDigest;
    }

    /**
     * 从日志行还原。
     *
     * <p>段数必须恰为 13：少一段＝半写行（进程在两次 append 之间崩过），
     * 这里刻意<b>不</b>按默认值补齐——补出来的行会带一个与内容无关的指纹，
     * 让读侧的 {@link RowDigester#matches} 失去意义。半写行由日志通道按「跳过并计数」处置。</p>
     *
     * <p><b>两类失败必须分开</b>：解析层失败（段数、数字、枚举名）走普通
     * {@link IllegalArgumentException}，通道把它当半写行跳过；
     * 而<b>语义层</b>失败（行本身完整、但违反状态机不变式）包成 {@link RowViolation}，
     * 通道须升级为「行不可信」并中断——因为一条被手工改坏的整行如果被跳过，
     * {@code find()} 会返回空，随后一次 {@code register()} 就会在同标识下追加第二条记录，
     * 把「一条链的历史」变成「两条无法分辨的链」。宁可报错停手，不可静默重建。</p>
     *
     * @throws RowViolation             行完整但不变式不成立
     * @throws IllegalArgumentException 段数不符或取值无法解析
     */
    public static ExecutionRow fromJournalLine(String line) {
        String[] p = JournalText.splitRequired(line, CANONICAL_SEGMENTS + 1);
        WorkflowStatus statusValue = WorkflowStatus.valueOf(p[2]);
        WorkflowNode step = JournalText.NULL_MARK.equals(p[3]) ? null : WorkflowNode.valueOf(p[3]);
        NodeOutcome outcome = JournalText.NULL_MARK.equals(p[4]) ? null : NodeOutcome.valueOf(p[4]);
        long versionValue = Long.parseLong(p[7]);
        long seqValue = Long.parseLong(p[9]);
        long epochValue = Long.parseLong(p[11]);
        ExecutionErrorFields errorFields = JournalText.NULL_MARK.equals(p[10]) ? null
                : ExecutionErrorFields.fromCanonical(JournalText.unescape(p[10]));
        try {
            return new ExecutionRow(p[0], p[1], statusValue, step, outcome,
                    JournalText.decodeOptional(p[5]), JournalText.decodeOptional(p[6]), versionValue,
                    JournalText.decodeOptional(p[8]), seqValue, errorFields, epochValue, p[12]);
        } catch (IllegalArgumentException ex) {
            throw new RowViolation("记录行语义非法（疑被手工改写）: " + ex.getMessage(), ex);
        }
    }

    /**
     * 语义层违例（{@link #fromJournalLine(String)} 专用）。
     *
     * <p>继承 {@link IllegalArgumentException} 是有意的：既有「按 IAE 处理」的调用方
     * 行为不变，而存储通道可以用 {@code catch (RowViolation)} 把它单独捞出来升级处置。</p>
     */
    public static final class RowViolation extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        RowViolation(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 返回带正确指纹的行（写侧内部使用，也是「修好一条被改坏的库行」的唯一安全动作）。 */
    public ExecutionRow withRecomputedDigest() {
        return new ExecutionRow(recordId, runId, status, currentStep, lastOutcome, sessionId, ticketDraftId,
                version, lastEventId, lastEventSeq, error, epochSecond, RowDigester.digest(this));
    }

    /** 是否终态行（恢复扫描的排除位，与前代 {@code WorkflowStatus#isTerminal()} 同源）。 */
    public boolean terminal() {
        return status.isTerminal();
    }

    /** 是否等待人工推进的行。 */
    public boolean awaitingHuman() {
        return status.isAwaitingHuman();
    }

    /** 该行的分量数口径（守卫用：13 位，其中 12 位进规范串、1 位为指纹）。 */
    public static int columnShapeSize() {
        return 13;
    }

    /** 日志与证据表用形式：标识＋版本＋枚举名，禁含摘要文本。 */
    @Override
    public String toString() {
        return "ExecutionRow[" + recordId + ", v" + version + ", " + status.name()
                + ", step=" + (currentStep == null ? "-" : currentStep.name())
                + ", outcome=" + (lastOutcome == null ? "-" : lastOutcome.name())
                + ", seq=" + lastEventSeq
                + ", err=" + (error == null ? "-" : error.kind().name())
                + ", digest=" + rowDigest + "]";
    }
}
