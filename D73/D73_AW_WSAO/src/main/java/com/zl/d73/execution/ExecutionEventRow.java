package com.zl.d73.execution;

import com.zl.d73.execution.ExecutionErrorFields;
import com.zl.d73.execution.ExecutionRow;
import com.zl.d73.execution.JournalText;
import com.zl.d73.statemachine.ExecutionRecord;
import com.zl.d73.workflow.NodeOutcome;
import com.zl.d73.workflow.WorkflowNode;
import com.zl.d73.workflow.WorkflowStatus;

import java.util.Objects;

/**
 * 生效事件的<b>持久留痕行</b>（本代 新增：{@code one_workflow_execution_event} 一行＝一次生效写入）。
 *
 * <p><b>一张行同时办三件事</b>（这是本件存在的唯一理由）：</p>
 * <ol>
 *   <li><b>去重位</b>——库内 {@code uk(record_id, event_id)} 是唯一裁决点。前代内存实现靠每记录
 *       64 个标识的滑窗判重，窗口外不再识别；落库后行不会被淘汰，于是「重复触发」的判定
 *       从「大概率识别」升级为「一定识别」（取舍见 {@code DurableStateMachineStore} 类注 K-2）。</li>
 *   <li><b>留痕位</b>——接口要求 {@code history(recordId)} 返回历次版本快照。快照要能重建，
 *       就得把「生效后该行是什么样」整套列存在事件行里（本类的 {@link #toStatus()} 等位），
 *       而不是只存一个指针：只存指针的表在重启后只能给出「当前态」，给不出「怎么走到这儿」。</li>
 *   <li><b>序号位</b>——{@code uk(record_id, seq)} 让乱序在库层面也被挡一道（前代只在引擎里判）。</li>
 * </ol>
 *
 * <p><b>登记行</b>：{@code register()} 一条记录时同步写一行 {@code seq=0}／{@code version=0}／
 * {@code event_id = } {@value #REGISTER_PREFIX} 前缀的合成行。这样留痕自 v0 起完整可重建
 * （与前代内存实现「留痕自登记那一格起算」的语义对齐），而且重复登记的判定路径
 * 与重复事件一致，读侧不需要两套特例。合成行的 {@code event_id} 带保留前缀，
 * 因此永远不会与真实事件标识相撞（真实标识由前代 {@code SEV-} 一类前缀给出，见 {@code StateEvent}）。</p>
 *
 * <p><b>崩溃语义（刻意选择）</b>：日志通道把事件行写在记录行<b>之前</b>。
 * 于是「两行只落下一行」的坏情况只会是「事件在、记录未推进」，
 * 重放同一标识时判为已生效→版本不动，<b>收敛成「这次没发生过」</b>；
 * 反过来（先记录后事件）会出现「记录已推进但去重位缺失」，
 * 同一事件会被二次推进——那是不可逆的双前进。取舍方向：宁可丢一次推进，不可推两次。</p>
 *
 * <p>记忆简语：一行既当门牌（去重），又当脚印（留痕）。</p>
 */
public record ExecutionEventRow(String recordId,
                                String eventId,
                                long seq,
                                long version,
                                WorkflowStatus toStatus,
                                WorkflowNode toStep,
                                NodeOutcome toOutcome,
                                String sessionId,
                                String ticketDraftId,
                                ExecutionErrorFields error,
                                long epochSecond) {

    /** 登记行的事件标识保留前缀（与真实事件标识共列，靠前缀互斥）。 */
    public static final String REGISTER_PREFIX = "REG:";

    /** 规范串段数（文件日志与守卫共用尺）。 */
    public static final int CANONICAL_SEGMENTS = 11;

    /** 不变式复核用的占位运行锚（仅在校验期出现，不落库、不进指纹；见构造期 E-4 注释）。 */
    private static final String RUN_ID_PROBE = "R6-PROBE";

    public ExecutionEventRow {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("recordId 不可为空（事件行必须挂在某条记录下）");
        }
        if (recordId.length() > ExecutionRow.MAX_CORRELATION_LENGTH) {
            throw new IllegalArgumentException("recordId 超上限 " + ExecutionRow.MAX_CORRELATION_LENGTH);
        }
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("eventId 不可为空（去重位没有空值语义）");
        }
        eventId = eventId.trim();
        if (eventId.length() > ExecutionRow.MAX_EVENT_ID_LENGTH) {
            throw new IllegalArgumentException("eventId 超上限 " + ExecutionRow.MAX_EVENT_ID_LENGTH
                    + "，实为 " + eventId.length());
        }
        if (eventId.indexOf('\n') >= 0 || eventId.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("eventId 含换行，疑似正文而非标识");
        }
        Objects.requireNonNull(toStatus, "toStatus 不可为空（留痕行必须说得清生效后落在哪）");
        if (seq < 0L) {
            throw new IllegalArgumentException("seq 须 >= 0，实为 " + seq);
        }
        if (version < 0L) {
            throw new IllegalArgumentException("version 须 >= 0，实为 " + version);
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + epochSecond);
        }
        // 登记行与推进行的互斥形态：seq/version 同为 0 才是登记行，且登记行标识必带保留前缀
        if ((seq == 0L) != (version == 0L)) {
            throw new IllegalArgumentException("E-1 违例：seq 与 version 必须同为 0（登记行）或同非 0（推进行），"
                    + "实为 seq=" + seq + " version=" + version);
        }
        if (version == 0L && !eventId.startsWith(REGISTER_PREFIX)) {
            throw new IllegalArgumentException("E-2 违例：登记行的标识必须以 " + REGISTER_PREFIX + " 起头");
        }
        if (version > 0L && eventId.startsWith(REGISTER_PREFIX)) {
            throw new IllegalArgumentException("E-2 违例：保留前缀不得用于推进行");
        }
        if (version > 0L && seq < 1L) {
            throw new IllegalArgumentException("E-1 违例：version>0 的行 seq 须 >= 1");
        }
        if (version == 0L && (toStep != null || toOutcome != null)) {
            throw new IllegalArgumentException("E-3 违例：登记行不得带步骤／结果位（CREATED 时尚未推进任何节点）");
        }
        // E-4：编排不变式交前代构造器复核（与 ExecutionRow 的 R-6 同一取向：持久层禁复制词表知识）。
        // 事件行的 runId 不在本表（一次 run 内不变，刻意不冗余），故用一个只为过校验的占位标识建快照——
        // 占位值不参与任何持久化与指纹，快照建完即弃。
        try {
            new ExecutionRecord(recordId, RUN_ID_PROBE, toStatus, toStep, toOutcome, sessionId, ticketDraftId,
                    version, version == 0L ? null : eventId, seq,
                    error == null ? null : error.toSummary(), epochSecond);
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new IllegalArgumentException("E-4 违例：事件行内容不满足状态机不变式（" + ex.getMessage() + "）", ex);
        }
    }

    /** 登记行（自 v0 起算留痕的第一格）。 */
    public static ExecutionEventRow ofRegister(ExecutionRecord created) {
        Objects.requireNonNull(created, "created");
        if (created.version() != 0L) {
            throw new IllegalArgumentException("ofRegister 只接受版本 0 的记录，实为 v" + created.version());
        }
        return new ExecutionEventRow(created.recordId(), REGISTER_PREFIX + created.recordId(),
                0L, 0L, created.status(), null, null, created.sessionId(), null, null, created.epochSecond());
    }

    /** 推进行（由生效后的记录反推：可追溯两位就是本行的标识与序号）。 */
    public static ExecutionEventRow ofAdvance(ExecutionRecord next) {
        Objects.requireNonNull(next, "next");
        if (next.version() == 0L || next.lastEventId() == null) {
            throw new IllegalArgumentException("ofAdvance 只接受已推进记录（version>0 且 lastEventId 非空）");
        }
        return new ExecutionEventRow(next.recordId(), next.lastEventId(), next.lastEventSeq(), next.version(),
                next.status(), next.currentStep(), next.lastOutcome(), next.sessionId(), next.ticketDraftId(),
                next.errorSummary() == null ? null : ExecutionErrorFields.of(next.errorSummary()),
                next.epochSecond());
    }

    /** 重建该版本快照（{@code runId} 由记录行给出——一次 run 内它不随版本变化）。 */
    public ExecutionRecord toSnapshot(String runId) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("重建快照需要记录行提供 runId（事件行刻意不冗余该列）");
        }
        return new ExecutionRecord(recordId, runId, toStatus, toStep, toOutcome, sessionId, ticketDraftId,
                version, version == 0L ? null : eventId, seq,
                error == null ? null : error.toSummary(), epochSecond);
    }

    /** 规范串（11 段，与 {@link #fromCanonical(String)} 互逆）。 */
    public String canonical() {
        return String.join(String.valueOf(JournalText.SEPARATOR),
                JournalText.escape(recordId),
                JournalText.escape(eventId),
                Long.toString(seq),
                Long.toString(version),
                toStatus.name(),
                toStep == null ? JournalText.NULL_MARK : toStep.name(),
                toOutcome == null ? JournalText.NULL_MARK : toOutcome.name(),
                JournalText.encodeOptional(sessionId),
                JournalText.encodeOptional(ticketDraftId),
                error == null ? JournalText.NULL_MARK : JournalText.escape(error.canonical()),
                Long.toString(epochSecond));
    }

    /** 从规范串还原（段数不符即抛，半写行不留默认值余地）。 */
    public static ExecutionEventRow fromCanonical(String line) {
        String[] p = JournalText.splitRequired(line, CANONICAL_SEGMENTS);
        return new ExecutionEventRow(p[0], p[1],
                Long.parseLong(p[2]), Long.parseLong(p[3]), WorkflowStatus.valueOf(p[4]),
                JournalText.NULL_MARK.equals(p[5]) ? null : WorkflowNode.valueOf(p[5]),
                JournalText.NULL_MARK.equals(p[6]) ? null : NodeOutcome.valueOf(p[6]),
                JournalText.decodeOptional(p[7]),
                JournalText.decodeOptional(p[8]),
                JournalText.NULL_MARK.equals(p[9]) ? null
                        : ExecutionErrorFields.fromCanonical(JournalText.unescape(p[9])),
                Long.parseLong(p[10]));
    }

    /** 是否登记行。 */
    public boolean registration() {
        return version == 0L;
    }

    /** 该行的日志友好形式（禁含摘要文本与任何正文位）。 */
    @Override
    public String toString() {
        return "ExecutionEventRow[" + recordId + ", " + eventId + ", seq=" + seq + ", v" + version
                + ", " + toStatus.name()
                + ", step=" + (toStep == null ? "-" : toStep.name())
                + ", err=" + (error == null ? "-" : error.kind().name()) + "]";
    }
}
