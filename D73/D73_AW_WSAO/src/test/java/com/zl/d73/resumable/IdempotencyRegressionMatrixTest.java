package com.zl.d73.resumable;

import com.zl.d73.execution.RecoveryDisposition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 幂等回归矩阵的自洽尺（用例号 {@code M-xx}，M = matrix）。
 *
 * <p>本件只保证「矩阵本身可用」：条数、覆盖度、期望值合法、导出成形。
 * 矩阵与实际链路的对账在 {@code RecoveryFaultRegressionTest}——分开写是为了让
 * 「声明错」和「实现错」在报告里能被区分开来看。</p>
 */
@DisplayName("幂等回归矩阵自洽（M 组）")
class IdempotencyRegressionMatrixTest {

    @Test
    @DisplayName("M-01 用例数与分驱动下限")
    void caseCountAndCoverage() {
        List<IdempotencyRegressionMatrix.Case> cases = IdempotencyRegressionMatrix.all();
        assertTrue(cases.size() >= IdempotencyRegressionMatrix.MIN_CASES,
                "用例数 " + cases.size() + " 低于下限 " + IdempotencyRegressionMatrix.MIN_CASES);
        assertEquals(26, cases.size(), "本代基线为 26 条，增删须同步台账");
        for (IdempotencyRegressionMatrix.RegressionDriver d : IdempotencyRegressionMatrix.RegressionDriver.values()) {
            assertTrue(IdempotencyRegressionMatrix.byDriver(d).size()
                            >= IdempotencyRegressionMatrix.MIN_PER_DRIVER,
                    d.label() + " 用例不足");
        }
    }

    @Test
    @DisplayName("M-02 自洽核对零违例")
    void selfCheckIsClean() {
        assertEquals(List.of(), IdempotencyRegressionMatrix.selfCheck());
    }

    @Test
    @DisplayName("M-03 五类故障驱动与需求逐字对齐")
    void driversMatchRequirement() {
        List<String> labels = new ArrayList<>();
        for (IdempotencyRegressionMatrix.RegressionDriver d
                : IdempotencyRegressionMatrix.RegressionDriver.values()) {
            labels.add(d.label());
        }
        assertEquals(List.of("重启", "重复事件", "数据库超时", "审批回写", "工具重复响应"), labels,
                "故障驱动集合来自任务书，任何增删都要先改任务书再改代码");
    }

    @Test
    @DisplayName("M-04 期望值全部合法（判定与原因码均在在册词表内）")
    void expectedValuesAreValid() {
        for (IdempotencyRegressionMatrix.Case c : IdempotencyRegressionMatrix.all()) {
            assertNotNull(c.title(), c.caseId());
            if (c.surface() == IdempotencyRegressionMatrix.RegressionSurface.ADVISOR) {
                String[] parts = c.expected().split(":");
                assertEquals(2, parts.length, c.caseId());
                assertDoesNotThrow(() -> ResumeVerdict.valueOf(parts[0]),
                        c.caseId() + " 期望了词表外的判定: " + parts[0]);
                assertTrue(ResumeAdvisor.REASON_CODES.contains(parts[1]),
                        c.caseId() + " 期望了词表外的原因码: " + parts[1]);
            }
            if (c.surface() == IdempotencyRegressionMatrix.RegressionSurface.GATEWAY) {
                assertTrue(c.expected().equals("TIMEOUT") || c.expected().equals("CONNECTION")
                                || c.expected().equals("PERMISSION") || c.expected().equals("GRAMMAR")
                                || c.expected().equals("OTHER")
                                || c.expected().equals("SHAPE_VIOLATION") || c.expected().equals("ACCESS_DENIED")
                                || c.expected().equals("ROW_CORRUPT") || c.expected().equals("WRITE_CONFLICT")
                                || c.expected().equals("CHANNEL_MISSING"),
                        c.caseId() + " 期望了词表外的结论: " + c.expected());
            }
        }
    }

    @Test
    @DisplayName("M-05 判定面覆盖度：八值判定至少覆盖六个，不变式覆盖五项")
    void coverageFloors() {
        Set<ResumeVerdict> verdicts = IdempotencyRegressionMatrix.coveredVerdicts();
        assertTrue(verdicts.size() >= 6, "实得 " + verdicts.size());
        assertEquals(5, IdempotencyRegressionMatrix.invariants().size(),
                "五个不变式须全部有用例守着: " + IdempotencyRegressionMatrix.invariants());
    }

    @Test
    @DisplayName("M-06 导出成形：列数与表头一致，且带核对与计数两段结论")
    void exportShapeIsConsistent() {
        int cols = IdempotencyRegressionMatrix.header().split("\\|", -1).length;
        for (IdempotencyRegressionMatrix.Case c : IdempotencyRegressionMatrix.all()) {
            assertEquals(cols, c.line().split("\\|", -1).length,
                    "列数错位（场景描述里禁出现竖线）: " + c.caseId());
        }
        String md = IdempotencyRegressionMatrix.exportMarkdown();
        assertTrue(md.contains("矩阵自洽：PASS"), md);
        assertTrue(md.contains("分驱动用例数："), md);
        assertEquals(5, IdempotencyRegressionMatrix.driverCounts().size());
    }

    @Test
    @DisplayName("M-07 现场位边界：冷现场最保守，且 null 入行必拒")
    void probeBoundaries() {
        ResumeContext cold = ResumeContext.cold();
        assertFalse(cold.keyAvailable());
        assertFalse(cold.effectLanded());
        assertFalse(cold.humanAwaiting());
        assertThrows(IllegalArgumentException.class, () -> ResumeContext.from(null));
        assertTrue(cold.describe().contains("键可得=false"));
    }
}