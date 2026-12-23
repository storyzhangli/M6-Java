package com.zl.d70.execution;

import com.zl.d70.execution.journal.FileExecutionRowGateway;
import com.zl.d70.statemachine.ErrorSummary;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.StateErrorKind;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 敏感面守卫（本代 D70 新增，需求「不存不必要的敏感 Prompt」的落点）。
 *
 * <p><b>本件的判定方式刻意是「读文件字节」而不是「读对象字段」</b>：
 * 对象层不敏感很容易做到（不返回就行），真正的风险在<b>落盘那一刻</b>——
 * 追加式日志会把手上拿到的任何东西留在磁盘上，之后谁都删不干净。
 * 所以这里的正向用例都是「跑完一条链，把文件原文读出来找敏感串」。</p>
 *
 * <p>前代 {@code ErrorSummary} 已做到「构造即脱敏」（D65 的 I-3 与唯一入口 {@code of}），
 * 本代只负责两件事：① 六列化后仍然不回显原文；② 从库里回建时<b>不二次脱敏</b>
 * （见 {@code ErrorSummary#restore} 的三条失真说明）。</p>
 *
 * <p>用例编号 {@code S-xx}（S = sensitive）。</p>
 */
class SensitiveSurfaceGuardTest {

    @Test
    @DisplayName("S-01 敏感原文不落盘：跑完链后文件全文找不到原串")
    void rawPromptNeverReachesDisk(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("s01.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-S01", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-S01", ExecutionFixtures.abortBackend("SEV-S01", 1L, ExecutionFixtures.T0 + 1L,
                ExecutionFixtures.SENSITIVE_RAW));
        String disk = Files.readString(file, StandardCharsets.UTF_8);
        assertFalse(disk.contains(ExecutionFixtures.SENSITIVE_RAW), "落盘面出现原文即失败");
        assertFalse(disk.contains("你是运维助手"));
        assertTrue(disk.contains(WorkflowStatus.ABORTED_BACKEND.name()));
        assertTrue(disk.contains(StateErrorKind.EVIDENCE_SOURCE_DOWN.name()));
    }

    @Test
    @DisplayName("S-02 人话描述可落盘（不是一刀切禁文本，而是禁未脱敏文本）")
    void plainDescriptionIsAllowed(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("s02.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-S02", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-S02", ExecutionFixtures.abortInput("SEV-S02", 1L, ExecutionFixtures.T0 + 1L,
                ExecutionFixtures.PLAIN_RAW));
        String disk = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(disk.contains(ExecutionFixtures.PLAIN_RAW),
                "单行人话描述本就是摘要内容，禁为了「看起来安全」把它也抹掉");
        assertFalse(disk.contains(ExecutionFixtures.SENSITIVE_RAW));
    }

    @Test
    @DisplayName("S-03 六列化后列宽与形态仍有界（220 列宽口径来自本代常量）")
    void digestBounded(@TempDir Path dir) {
        StringBuilder longRaw = new StringBuilder();
        while (longRaw.codePointCount(0, longRaw.length()) < 2_000) {
            longRaw.append("检索超时 retry timeout ");
        }
        ErrorSummary summary = ErrorSummary.of(StateErrorKind.EVIDENCE_SOURCE_DOWN, longRaw.toString());
        assertTrue(summary.redacted(), "超 160 码点须降级为指纹态");
        ExecutionErrorFields fields = ExecutionErrorFields.of(summary);
        assertTrue(fields.digestCodePoints() <= ExecutionErrorFields.DIGEST_COLUMN_WIDTH);
        assertTrue(fields.digestUtf8Bytes() <= ExecutionErrorFields.DIGEST_COLUMN_WIDTH * 4);
        assertEquals(longRaw.codePointCount(0, longRaw.length()), fields.rawCodePoints());
        assertTrue(fields.originalBlocked());
    }

    @Test
    @DisplayName("S-04  toString 不回显摘要文本（日志与证据表可直接打印对象）")
    void toStringCarriesNoDigestText(@TempDir Path dir) {
        ExecutionErrorFields fields = ExecutionErrorFields.of(
                ErrorSummary.of(StateErrorKind.SYSTEM_FAILURE, ExecutionFixtures.PLAIN_RAW));
        assertFalse(fields.toString().contains(ExecutionFixtures.PLAIN_RAW),
                "toString 刻意只给长度与形态位，禁把摘要带进日志");
        assertTrue(fields.toString().contains(StateErrorKind.SYSTEM_FAILURE.name()));
        ExecutionRow row = ExecutionRow.of(ExecutionFixtures.deniedRecord("REC-S04", ExecutionFixtures.T0,
                ExecutionFixtures.SENSITIVE_RAW));
        assertFalse(row.toString().contains(ExecutionFixtures.SENSITIVE_RAW));
        assertFalse(row.toString().contains("prompt"));
    }

    @Test
    @DisplayName("S-05 转义可逆：竖线与换行既不炸列也不丢内容")
    void escapingIsReversible() {
        String tricky = "a\\b|c\nd\re";
        String escaped = JournalText.escape(tricky);
        assertFalse(escaped.indexOf('|') >= 0, "转义后不得再有裸竖线");
        assertFalse(escaped.indexOf('\n') >= 0);
        assertEquals(tricky, JournalText.unescape(escaped));
        assertEquals(3, JournalText.splitRequired("x|y|z", 3).length);
        assertEquals(JournalText.NULL_MARK, JournalText.encodeOptional(null));
        assertEquals("v", JournalText.decodeOptional("v"));
        assertEquals(null, JournalText.decodeOptional(JournalText.NULL_MARK));
    }

    @Test
    @DisplayName("S-06 段数不符即拒（禁按默认值补齐出「看着合法」的行）")
    void splitRequiredRejectsWrongShape() {
        assertThrows(IllegalArgumentException.class, () -> JournalText.splitRequired("a|b", 3));
        assertThrows(IllegalArgumentException.class, () -> JournalText.splitRequired("a|b|c|d", 3));
    }

    @Test
    @DisplayName("S-07 摘要六列回建后逐字段一致（不二次脱敏，指纹仍是原文指纹）")
    void restoreKeepsOriginalFingerprint(@TempDir Path dir) {
        ErrorSummary original = ErrorSummary.of(StateErrorKind.SYSTEM_FAILURE, ExecutionFixtures.SENSITIVE_RAW);
        ExecutionErrorFields fields = ExecutionErrorFields.of(original);
        ErrorSummary rebuilt = fields.toSummary();
        assertEquals(original.kind(), rebuilt.kind());
        assertEquals(original.digest(), rebuilt.digest());
        assertEquals(original.rawCodePoints(), rebuilt.rawCodePoints());
        assertEquals(original.rawChars(), rebuilt.rawChars());
        assertEquals(original.redacted(), rebuilt.redacted());
        assertEquals(original.fingerprint(), rebuilt.fingerprint(),
                "指纹必须仍是原文的 sha-256，若被重算成摘要的哈希，日志对齐线索就断了");
        assertSameViaRowRoundTrip(original);
    }

    @Test
    @DisplayName("S-08 行往返保真：记录行写侧读侧逐位相同（含摘要列）")
    void rowRoundTripKeepsSummary(@TempDir Path dir) {
        ExecutionRecord record = ExecutionFixtures.deniedRecord("REC-S08", ExecutionFixtures.T0,
                ExecutionFixtures.SENSITIVE_RAW);
        ExecutionRow row = ExecutionRow.of(record);
        ExecutionRow parsed = ExecutionRow.fromJournalLine(row.journalLine());
        assertEquals(row, parsed);
        assertEquals(record.errorSummary().fingerprint(), parsed.toRecord().errorSummary().fingerprint());
        assertEquals(13, row.journalLine().split("\\|", -1).length);
    }

    @Test
    @DisplayName("S-09 事件行同样只带脱敏摘要")
    void eventRowCarriesNoRaw(@TempDir Path dir) {
        ExecutionRecord record = ExecutionFixtures.deniedRecord("REC-S09", ExecutionFixtures.T0,
                ExecutionFixtures.SENSITIVE_RAW);
        ExecutionEventRow event = ExecutionEventRow.ofAdvance(record);
        assertFalse(event.canonical().contains(ExecutionFixtures.SENSITIVE_RAW));
        assertFalse(event.toString().contains(ExecutionFixtures.SENSITIVE_RAW));
        assertEquals(11, event.canonical().split("\\|", -1).length);
        ExecutionEventRow parsed = ExecutionEventRow.fromCanonical(event.canonical());
        assertEquals(event, parsed);
    }

    @Test
    @DisplayName("S-10 恢复面不外泄：计划表头与行输出里没有摘要文本位")
    void recoveryPlanLeakFree(@TempDir Path dir) {
        Path file = dir.resolve("s10.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-S10", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit("REC-S10", ExecutionFixtures.deny("SEV-S10", 1L, ExecutionFixtures.T0 + 1L,
                StateErrorKind.PRINCIPAL_UNTRUSTED, ExecutionFixtures.SENSITIVE_RAW));
        WorkflowExecutionRecovery recovery = new WorkflowExecutionRecovery(
                ExecutionFixtures.fileGateway(file), ExecutionFixtures.settings(),
                () -> ExecutionFixtures.T0 + 30L);
        String table = RecoveryPlan.header() + "\n" + recovery.inspect("REC-S10").line();
        assertFalse(table.contains(ExecutionFixtures.SENSITIVE_RAW));
        assertTrue(table.contains("REC-S10"));
    }

    @Test
    @DisplayName("S-11 主码里不存在承载正文的字段名（结构级封堵，加列即红）")
    void noBodyColumnAnywhereInMainSource() {
        String all = ExecutionSourceScan.mainCode() + ExecutionSourceScan.dbCode()
                + ExecutionSourceScan.journalCode();
        for (String banned : List.of("promptText", "prompt_text", "sessionText", "session_text",
                "rawText", "raw_text", "bodyText", "body_text", "answerText", "answer_text",
                "contextText", "context_text")) {
            assertFalse(all.contains(banned), "持久层出现正文承载位命名: " + banned);
        }
    }

    @Test
    @DisplayName("S-12 敏感串即便作为关联位也会被长度位拦住")
    void longCorrelationRejected(@TempDir Path dir) {
        Path file = dir.resolve("s12.jsonl");
        DurableStateMachineStore store = new DurableStateMachineStore(ExecutionFixtures.fileGateway(file),
                ExecutionFixtures.settings());
        String longSession = "S".repeat(ExecutionRow.MAX_CORRELATION_LENGTH + 1);
        assertThrows(IllegalArgumentException.class,
                () -> store.register(ExecutionRecord.open("REC-S12", ExecutionFixtures.RUN_ID,
                        ExecutionFixtures.T0, longSession)),
                "关联位超长＝有人想把正文塞进关联列，须在写侧拦住");
        assertEquals(0, store.size());
    }

    @Test
    @DisplayName("S-13 文件通道不写任何非数据行（无表头、无注释、无空行前缀）")
    void journalHasNoDecoration(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("s13.jsonl");
        WorkflowStateMachine machine = ExecutionFixtures.machineOnFile(file, ExecutionFixtures.settings());
        machine.open("REC-S13", ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        for (String line : lines) {
            assertTrue(line.startsWith("E|") || line.startsWith("R|"), "行首只允许两种标签: " + line);
            assertTrue(line.length() < RowDigester.CANONICAL_WARN_LIMIT * 4, "单行体积须有界: " + line.length());
        }
        FileExecutionRowGateway gateway = ExecutionFixtures.fileGateway(file);
        assertNotNull(gateway.file());
        assertEquals(0L, gateway.malformedLineCount());
    }

    private static void assertSameViaRowRoundTrip(ErrorSummary original) {
        ExecutionRecord record = ExecutionFixtures.deniedRecord("REC-S07", ExecutionFixtures.T0,
                ExecutionFixtures.SENSITIVE_RAW);
        assertEquals(record.errorSummary().fingerprint(),
                ExecutionRow.fromJournalLine(ExecutionRow.of(record).journalLine())
                        .toRecord().errorSummary().fingerprint());
        assertEquals(original.redacted(), record.errorSummary().redacted());
    }
}
