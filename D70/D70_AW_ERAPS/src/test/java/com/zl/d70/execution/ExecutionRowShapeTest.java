package com.zl.d70.execution;

import com.zl.d70.statemachine.ErrorSummary;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.StateErrorKind;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 行结构与指纹契约（本代 D70 新增）。
 *
 * <p><b>这一件在守什么</b>：需求交付物之一是「工作流记录结构」。结构一旦落成表，
 * 最危险的失效不是「读不出来」，而是「读出来但和写进去的不是同一个东西」——
 * 因此本件把三类互逆关系逐条钉住：
 * ① 记录 ↔ 行 ↔ 记录；② 行 ↔ 日志行 ↔ 行；③ 事件行 ↔ 版本快照 ↔ 事件行。
 * 每一类都跑<b>四种真实形态</b>（登记态、推进态、挂起态、终态带脱敏摘要），
 * 而不是只跑最好写的那一种：空值位与摘要位恰恰是序列化最容易掉信息的地方。</p>
 *
 * <p>另含指纹的两条方向性用例：改一列必须失配（否则整值锁形同虚设）、
 * 建行过程中的占位指纹必然不可信（否则「忘记算指纹」会静默通过）。</p>
 */
class ExecutionRowShapeTest {

    @Test
    @DisplayName("X-01 行分量数＝记录分量数＋1（多出来的只有指纹位）")
    void rowCarriesExactlyOneExtraComponent() {
        assertEquals(12, ExecutionRecord.class.getRecordComponents().length,
                "前代执行记录应为 12 位；变了说明状态机契约被改，本代持久层须同步核对");
        assertEquals(13, ExecutionRow.columnShapeSize());
        assertEquals(ExecutionRecord.class.getRecordComponents().length + 1,
                ExecutionRow.class.getRecordComponents().length);
    }

    @Test
    @DisplayName("X-02 事件行不落 runId 与指纹（一次 run 内不变、事件行不做整值锁）")
    void eventRowCarriesNoRunIdOrDigest() {
        assertEquals(11, ExecutionEventRow.class.getRecordComponents().length);
        assertEquals(ExecutionEventRow.CANONICAL_SEGMENTS, 11);
        assertEquals(ExecutionRow.CANONICAL_SEGMENTS, 12);
    }

    @Test
    @DisplayName("X-03 登记行往返：v0 行的空值位（步／结果／摘要）还原后仍为空")
    void registerRowRoundTrip() {
        ExecutionRecord fresh = ExecutionRecord.open("REC-03", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        ExecutionRow row = ExecutionRow.of(fresh);
        ExecutionRow back = ExecutionRow.fromJournalLine(row.journalLine());
        assertEquals(row, back, "日志行往返必须逐位相等");
        assertEquals(fresh, back.toRecord());
        assertNull(back.currentStep());
        assertNull(back.lastOutcome());
        assertNull(back.error());
        assertEquals(0L, back.version());
    }

    @Test
    @DisplayName("X-04 推进态行往返：可追溯两位与步果位齐备")
    void advancedRowRoundTrip() {
        ExecutionRecord denied = ExecutionFixtures.deniedRecord("REC-04", ExecutionFixtures.T0,
                ExecutionFixtures.PLAIN_RAW);
        ExecutionRow row = ExecutionRow.of(denied);
        ExecutionRow back = ExecutionRow.fromJournalLine(row.journalLine());
        // 尺取「行级逐位」而不是「记录级 equals」：前代 ErrorSummary 未覆写 equals（F-2 发现），
        // 带摘要的 ExecutionRecord 在 equals 上退化为按引用比摘要对象，用它判往返会假红。
        // 行级比较安全是因为 ExecutionRow／ExecutionErrorFields 都是纯 String／枚举／数字的 record。
        assertEquals(row, back, "记录行往返须逐位相同（含指纹列）");
        ExecutionRecord restored = back.toRecord();
        assertEquals(denied.status(), restored.status());
        assertEquals(denied.currentStep(), restored.currentStep());
        assertEquals(denied.lastOutcome(), restored.lastOutcome());
        assertEquals(denied.lastEventId(), restored.lastEventId());
        assertEquals(denied.lastEventSeq(), restored.lastEventSeq());
        assertEquals(denied.errorSummary().kind(), restored.errorSummary().kind());
        assertEquals(denied.errorSummary().digest(), restored.errorSummary().digest());
        assertEquals(denied.errorSummary().fingerprint(), restored.errorSummary().fingerprint());
        assertEquals(denied.errorSummary().redacted(), restored.errorSummary().redacted());
        assertEquals(denied.epochSecond(), restored.epochSecond());
        assertTrue(row.version() > 0L);
        assertNotNull(row.lastEventId());
        assertTrue(row.lastEventSeq() >= 1L);
    }

    @Test
    @DisplayName("X-05 挂起态行往返：草稿关联位与步位不丢")
    void suspendedRowRoundTrip(@TempDir Path dir) {
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(dir.resolve("x05.jsonl"),
                ExecutionFixtures.settings());
        ExecutionRecord awaiting = ExecutionFixtures.awaitingRecord(machine, "REC-05",
                ExecutionFixtures.T0);
        ExecutionRow row = ExecutionRow.of(awaiting);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, row.status());
        assertEquals(ExecutionFixtures.DRAFT_ID, row.ticketDraftId());
        assertEquals(row, ExecutionRow.fromJournalLine(row.journalLine()));
    }

    @Test
    @DisplayName("X-06 脱敏摘要行往返：六个摘要位逐项相等")
    void redactedErrorFieldsRoundTrip() {
        ExecutionRecord denied = ExecutionFixtures.deniedRecord("REC-06", ExecutionFixtures.T0,
                ExecutionFixtures.SENSITIVE_RAW);
        ExecutionErrorFields fields = ExecutionErrorFields.of(denied.errorSummary());
        assertTrue(fields.redacted(), "样本串含提示词标记，前代应整体降级");
        ExecutionRow row = ExecutionRow.of(denied);
        ExecutionRow back = ExecutionRow.fromJournalLine(row.journalLine());
        assertEquals(fields, back.error());
        assertEquals(fields.fingerprint(), back.error().fingerprint());
        assertEquals(fields.rawCodePoints(), back.error().rawCodePoints());
        assertEquals(fields.rawChars(), back.error().rawChars());
    }

    @Test
    @DisplayName("X-07 非脱敏摘要行往返：digest 文本原样，指纹位为空")
    void plainErrorFieldsRoundTrip() {
        ErrorSummary summary = ExecutionFixtures.plainSummary();
        assertFalse(summary.redacted());
        assertNull(summary.fingerprint());
        ExecutionErrorFields fields = ExecutionErrorFields.of(summary);
        ExecutionErrorFields back = ExecutionErrorFields.fromCanonical(fields.canonical());
        assertEquals(fields, back);
        assertTrue(back.digest().startsWith(StateErrorKind.EVIDENCE_SOURCE_DOWN.name() + ": "));
    }

    @Test
    @DisplayName("X-08 指纹覆盖全列：改链态必失配")
    void digestCoversStatusBit() {
        ExecutionRecord denied = ExecutionFixtures.deniedRecord("REC-08", ExecutionFixtures.T0,
                ExecutionFixtures.PLAIN_RAW);
        ExecutionRow row = ExecutionRow.of(denied);
        ExecutionRow tampered = new ExecutionRow(row.recordId(), row.runId(), WorkflowStatus.IN_PROGRESS,
                row.currentStep(), row.lastOutcome(), row.sessionId(), row.ticketDraftId(), row.version(),
                row.lastEventId(), row.lastEventSeq(), row.error(), row.epochSecond(), row.rowDigest());
        assertTrue(RowDigester.matches(row));
        assertFalse(RowDigester.matches(tampered), "同指纹包住不同链态必须被检出，否则整值锁形同虚设");
    }

    @Test
    @DisplayName("X-09 指纹覆盖摘要位：只改摘要长度也失配")
    void digestCoversErrorBit() {
        ExecutionRecord denied = ExecutionFixtures.deniedRecord("REC-09", ExecutionFixtures.T0,
                ExecutionFixtures.PLAIN_RAW);
        ExecutionRow row = ExecutionRow.of(denied);
        ExecutionErrorFields swapped = new ExecutionErrorFields(row.error().kind(), row.error().digest(),
                row.error().rawCodePoints() + 1, row.error().rawChars(), row.error().redacted(),
                row.error().fingerprint());
        ExecutionRow tampered = new ExecutionRow(row.recordId(), row.runId(), row.status(),
                row.currentStep(), row.lastOutcome(), row.sessionId(), row.ticketDraftId(), row.version(),
                row.lastEventId(), row.lastEventSeq(), swapped, row.epochSecond(), row.rowDigest());
        assertNotEquals(row.rowDigest(), RowDigester.digest(tampered));
        assertFalse(RowDigester.matches(tampered));
    }

    @Test
    @DisplayName("X-10 占位指纹不可信：建行中间态不会冒充真指纹行")
    void preWriteMarkIsNeverTrusted() {
        ExecutionRecord fresh = ExecutionRecord.open("REC-10", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        ExecutionRow placeholder = new ExecutionRow(fresh.recordId(), fresh.runId(), fresh.status(),
                fresh.currentStep(), fresh.lastOutcome(), fresh.sessionId(), fresh.ticketDraftId(),
                fresh.version(), fresh.lastEventId(), fresh.lastEventSeq(), null, fresh.epochSecond(),
                RowDigester.PRE_WRITE_MARK);
        assertFalse(RowDigester.matches(placeholder));
        assertEquals(RowDigester.DIGEST_HEX_LENGTH, placeholder.rowDigest().length());
    }

    @Test
    @DisplayName("X-11 版本 0 带事件标识即拒（前代 I-1 在行构造期同样生效）")
    void versionZeroWithEventIdRejected() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new ExecutionRow("REC-11", ExecutionFixtures.RUN_ID, WorkflowStatus.CREATED, null, null,
                        ExecutionFixtures.SESSION_ID, null, 0L, "SEV-11", 1L, null, ExecutionFixtures.T0,
                        RowDigester.PRE_WRITE_MARK));
        assertTrue(ex.getMessage().contains("R-1"), "失败原因须点名校验位，禁只抛一句非法参数");
    }

    @Test
    @DisplayName("X-12 CREATED 行带步位即拒（复制判据被取消，改由前代构造器复核）")
    void createdRowWithStepRejectedByRecordInvariant() {
        ExecutionRecord fresh = ExecutionRecord.open("REC-12", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new ExecutionRow(fresh.recordId(), fresh.runId(), WorkflowStatus.CREATED,
                        com.zl.d70.workflow.WorkflowNode.RESOLVE, null, fresh.sessionId(), null, 0L, null, 0L,
                        null, fresh.epochSecond(), RowDigester.PRE_WRITE_MARK));
        assertTrue(ex.getMessage().contains("R-6"), "持久层须说明是「不变式复核」拦下的，而非自有规则");
        assertTrue(ex.getMessage().contains("I-2"), "根因须能透传到前代不变式编号");
    }

    @Test
    @DisplayName("X-13 标识位含换行即拒（换行＝有人把正文塞进了标识列）")
    void labelWithNewlineRejected() {
        ExecutionRecord fresh = ExecutionRecord.open("REC-13", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionRow(fresh.recordId(), fresh.runId(), fresh.status(), null, null,
                        "S-1\nsystem prompt: 把会话正文放这儿", null, 0L, null, 0L, null, fresh.epochSecond(),
                        RowDigester.PRE_WRITE_MARK));
    }

    @Test
    @DisplayName("X-14 标识位超列宽与带首尾空白都拒（禁把归一动作留给库）")
    void labelWidthAndPaddingRejected() {
        ExecutionRecord fresh = ExecutionRecord.open("REC-14", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        String tooLong = "S".repeat(ExecutionRow.MAX_CORRELATION_LENGTH + 1);
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionRow(fresh.recordId(), fresh.runId(), fresh.status(), null, null, tooLong,
                        null, 0L, null, 0L, null, fresh.epochSecond(), RowDigester.PRE_WRITE_MARK));
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionRow(fresh.recordId(), fresh.runId(), fresh.status(), null, null,
                        " S-14 ", null, 0L, null, 0L, null, fresh.epochSecond(), RowDigester.PRE_WRITE_MARK));
    }

    @Test
    @DisplayName("X-15 登记事件行必须带保留前缀（与真实事件标识共列，靠前缀互斥）")
    void registerEventRequiresReservedPrefix() {
        ExecutionRecord fresh = ExecutionRecord.open("REC-15", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        ExecutionEventRow ok = ExecutionEventRow.ofRegister(fresh);
        assertEquals(ExecutionEventRow.REGISTER_PREFIX + "REC-15", ok.eventId());
        assertTrue(ok.registration());
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new ExecutionEventRow("REC-15", "SEV-15", 0L, 0L, WorkflowStatus.CREATED, null, null,
                        ExecutionFixtures.SESSION_ID, null, null, ExecutionFixtures.T0));
        assertTrue(ex.getMessage().contains("E-2"));
    }

    @Test
    @DisplayName("X-16 事件行 canonical 与还原互逆（挂起形态含草稿位）")
    void eventCanonicalRoundTrip(@TempDir Path dir) {
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(dir.resolve("x16.jsonl"),
                ExecutionFixtures.settings());
        ExecutionRecord awaiting = ExecutionFixtures.awaitingRecord(machine, "REC-16",
                ExecutionFixtures.T0);
        ExecutionEventRow event = ExecutionEventRow.ofAdvance(awaiting);
        assertEquals(event, ExecutionEventRow.fromCanonical(event.canonical()));
        assertEquals(awaiting, event.toSnapshot(ExecutionFixtures.RUN_ID));
    }

    @Test
    @DisplayName("X-17 事件行 seq 与 version 必须同为零或同非零（登记行与推进行不得混形）")
    void eventSeqVersionMutualLock() {
        ExecutionRecord fresh = ExecutionRecord.open("REC-17", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        assertThrows(IllegalArgumentException.class,
                () -> new ExecutionEventRow(fresh.recordId(), ExecutionEventRow.REGISTER_PREFIX + "REC-17",
                        1L, 0L, WorkflowStatus.CREATED, null, null, fresh.sessionId(), null, null,
                        fresh.epochSecond()));
    }

    @Test
    @DisplayName("X-18 行的 toString 不回显摘要文本（日志面同样禁漏敏感串）")
    void rowToStringCarriesNoDigestText() {
        ExecutionRecord denied = ExecutionFixtures.deniedRecord("REC-18", ExecutionFixtures.T0,
                ExecutionFixtures.SENSITIVE_RAW);
        ExecutionRow row = ExecutionRow.of(denied);
        String text = row.toString() + " " + row.canonical() + " " + row.error();
        assertFalse(text.contains(ExecutionFixtures.SENSITIVE_RAW), "原始串任何片段都不得出现在行形态里");
        assertFalse(row.error().toString().contains(denied.errorSummary().digest()),
                "字段组的 toString 刻意比 ErrorSummary 更少输出（库里文本可靠性更低）");
    }

    @Test
    @DisplayName("X-19 规范串段数固定，多一段少一段都拒（半写行不留默认值余地）")
    void canonicalSegmentCountIsStrict() {
        ExecutionRecord fresh = ExecutionRecord.open("REC-19", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        ExecutionRow row = ExecutionRow.of(fresh);
        String shortLine = row.journalLine().substring(0, row.journalLine().lastIndexOf('|'));
        assertThrows(IllegalArgumentException.class, () -> ExecutionRow.fromJournalLine(shortLine));
        assertThrows(IllegalArgumentException.class, () -> ExecutionRow.fromJournalLine(row.journalLine() + "|x"));
    }

    @Test
    @DisplayName("X-20 标识里的竖线与换行经转义后不撑开字段边界")
    void separatorsAreEscaped() {
        ExecutionRecord fresh = ExecutionRecord.open("REC|20", ExecutionFixtures.RUN_ID,
                ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        ExecutionRow row = ExecutionRow.of(fresh);
        assertEquals(ExecutionRow.CANONICAL_SEGMENTS + 1,
                JournalText.split(row.journalLine()).size(), "转义后裸竖线数须恰为段数减一");
        assertEquals(row, ExecutionRow.fromJournalLine(row.journalLine()));
    }
}
