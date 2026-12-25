package com.zl.d72.resumable;

import com.zl.d72.execution.RecoveryDisposition;
import com.zl.d72.recovery.FailureFamily;
import com.zl.d72.recovery.FailureSite;
import com.zl.d72.recovery.RecoveryAction;
import com.zl.d72.recovery.TerminationCause;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 故障处理清单尺（用例号 {@code F-xx}，F = fault）。
 *
 * <p>清单的价值在于「它是导出的，不是手抄的」。因此本件的核心断言全部是
 * 「条数＝词表长度」这类同源核对，而不是逐条复述内容——复述等于抄第二份。</p>
 */
@DisplayName("故障处理清单（F 组）")
class FaultHandlingCatalogueTest {

    @Test
    @DisplayName("F-01 段数尺：七段且顺序固定")
    void sectionCount() {
        assertEquals(7, FaultHandlingCatalogue.SECTIONS.size());
        assertEquals("A 故障族", FaultHandlingCatalogue.SECTIONS.get(0));
        assertEquals("G 写面衔接规则", FaultHandlingCatalogue.SECTIONS.get(6));
    }

    @Test
    @DisplayName("F-02 每段条数与来源词表逐一相等")
    void sectionSizesMirrorSourceVocabulary() {
        assertEquals(FailureFamily.values().length, FaultHandlingCatalogue.items("A 故障族").size());
        assertEquals(FailureSite.values().length, FaultHandlingCatalogue.items("B 发生环节").size());
        assertEquals(RecoveryAction.values().length, FaultHandlingCatalogue.items("C 处置动作").size());
        assertEquals(TerminationCause.values().length, FaultHandlingCatalogue.items("D 终止原因").size());
        assertEquals(RecoveryDisposition.vocabularySize(),
                FaultHandlingCatalogue.items("E 持久化处置").size());
        assertEquals(ResumeVerdict.vocabularySize(), FaultHandlingCatalogue.items("F 续投判定").size());
        assertEquals(RecoverableNodeCatalog.writeEffectCount(),
                (long) FaultHandlingCatalogue.items("G 写面衔接规则").size());
    }

    @Test
    @DisplayName("F-03 清单自洽核对零违例")
    void selfCheckIsClean() {
        assertEquals(List.of(), FaultHandlingCatalogue.selfCheck());
    }

    @Test
    @DisplayName("F-04 在册原因码全部带入（重放与终止类共 11 行）")
    void reasonCodesCarriedThrough() {
        long withCode = FaultHandlingCatalogue.rows().stream()
                .filter(r -> !"-".equals(r.code())).count();
        assertEquals((long) RecoveryAction.values().length + TerminationCause.values().length, withCode);
        for (FaultHandlingCatalogue.Row r : FaultHandlingCatalogue.rows()) {
            if (!"-".equals(r.code())) {
                assertTrue(r.code().startsWith("RECOVERY_"), "在册原因码前缀漂移: " + r.code());
            }
        }
    }

    @Test
    @DisplayName("F-05 写面环节一律标注「先查落库自证」（本代新增规则的表达位）")
    void writeSitesCarryTheNewRule() {
        for (FailureSite s : FailureSite.values()) {
            String note = FaultHandlingCatalogue.rows().stream()
                    .filter(r -> "B 发生环节".equals(r.section()) && r.item().equals(s.name()))
                    .findFirst().orElseThrow().note();
            if (s.hasWriteEffect()) {
                assertTrue(note.contains("先查落库自证"), s + " 注记缺写面方向: " + note);
            } else {
                assertTrue(note.contains("不作锚"), s + " 注记缺读面方向: " + note);
            }
        }
    }

    @Test
    @DisplayName("F-06 导出成形：列数一致且结论行存在")
    void exportShapeIsConsistent() {
        int cols = FaultHandlingCatalogue.header().split("\\|", -1).length;
        for (FaultHandlingCatalogue.Row r : FaultHandlingCatalogue.rows()) {
            assertEquals(cols, r.line().split("\\|", -1).length, "列数错位: " + r.item());
        }
        String md = FaultHandlingCatalogue.exportMarkdown();
        assertTrue(md.contains("清单核对：PASS"), md);
        assertTrue(md.contains("G 写面衔接规则"));
        assertTrue(FaultHandlingCatalogue.size() >= 40, "实得 " + FaultHandlingCatalogue.size());
    }
}