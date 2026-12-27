package com.zl.d74.resumable;

import com.zl.d74.resumable.ResumableFixtures;
import com.zl.d74.tool.draft.IdempotencyKeyFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 幂等键回归审计（用例号 {@code K-xx}，K = key）。
 *
 * <p>本代不改编排的键算法，只把「重启后是否还能算回同一把键」做成可反复运行的核对。
 * 审计全部走工厂的公开出口，不复算摘要——一旦自己算一遍，就有了第二份实现。</p>
 */
@DisplayName("幂等键回归审计（K 组）")
class IdempotencyKeyAuditTest {

    @Test
    @DisplayName("K-01 核对项尺：11 项全通过、违例表为空")
    void auditIsClean() {
        List<IdempotencyKeyAudit.Finding> findings =
                IdempotencyKeyAudit.run("u_audit", "e-4012", ResumableFixtures.T0, 3600L, "req-01_A.b:c");
        assertEquals(IdempotencyKeyAudit.checkCount(), findings.size());
        assertEquals(11, findings.size());
        assertEquals(List.of(), IdempotencyKeyAudit.failures(findings));
        for (IdempotencyKeyAudit.Finding f : findings) {
            assertTrue(f.pass(), f.check() + " 应通过，实测 " + f.actual());
            assertFalse(f.check().isBlank());
        }
    }

    @Test
    @DisplayName("K-02 缺省入参同样可审计（空值走哨兵与默认基准，不抛）")
    void auditToleratesBlankInputs() {
        List<IdempotencyKeyAudit.Finding> findings =
                IdempotencyKeyAudit.run(null, null, 0L, 0L, null);
        assertEquals(IdempotencyKeyAudit.checkCount(), findings.size());
        // 唯一允许不自洽的是 C-04：故障码为 null 时大小写归一无对象可比，仍须给结论而非静默跳过。
        IdempotencyKeyAudit.Finding c04 = findings.get(3);
        assertEquals("C-04 故障码大小写归一", c04.check());
        assertNotNull(c04.actual());
    }

    @Test
    @DisplayName("K-03 违例方向可被捕获（人为喂错期望时报告必须变红）")
    void failuresAreReportedNotSwallowed() {
        List<IdempotencyKeyAudit.Finding> bad = List.of(
                new IdempotencyKeyAudit.Finding("C-99 人造违例", "相等", "不等", false));
        assertEquals(1, IdempotencyKeyAudit.failures(bad).size());
        assertTrue(IdempotencyKeyAudit.failures(bad).get(0).contains("C-99"));
    }

    @Test
    @DisplayName("K-04 导出件带结论行且列数与表头一致")
    void exportShapeIsConsistent() {
        int cols = IdempotencyKeyAudit.header().split("\\|", -1).length;
        for (IdempotencyKeyAudit.Finding f : IdempotencyKeyAudit.run(
                "u_audit", "E-4012", ResumableFixtures.T0, 3600L, "req-9")) {
            assertEquals(cols, f.line().split("\\|", -1).length, "列数错位: " + f.line());
        }
        String md = IdempotencyKeyAudit.exportMarkdown("u_audit", "e-4012", ResumableFixtures.T0, 3600L, null);
        assertTrue(md.contains("审计结论：PASS"), md);
        assertTrue(md.contains("C-01") && md.contains("C-11"));
    }

    @Test
    @DisplayName("K-05 工厂的拒绝方向未被审计掩盖（三类非法入参仍必抛）")
    void factoryRejectionsRemainFailClosed() {
        assertThrows(IllegalArgumentException.class,
                () -> IdempotencyKeyFactory.requireUserId("a|b"));
        assertThrows(IllegalArgumentException.class,
                () -> IdempotencyKeyFactory.requireUserId(null));
        assertThrows(IllegalArgumentException.class,
                () -> IdempotencyKeyFactory.windowBucket(1L, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> IdempotencyKeyFactory.requireExplicitKey("bad key"));
        assertThrows(IllegalArgumentException.class,
                () -> IdempotencyKeyFactory.requireExplicitKey("x".repeat(129)));
        assertEquals(IdempotencyKeyFactory.FAULT_CODE_UNK, IdempotencyKeyFactory.normalizeFaultCode("   "));
    }
}