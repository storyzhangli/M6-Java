package com.zl.d73.resumable;

import com.zl.d73.workflow.DecisionOwner;
import com.zl.d73.workflow.NodeContract;
import com.zl.d73.workflow.NodeContracts;
import com.zl.d73.workflow.RepeatPolicy;
import com.zl.d73.workflow.WorkflowNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 可恢复节点目录与续投词表尺（用例号 {@code X-xx}，X = eXistence 目录面）。
 *
 * <p><b>本件锁三件事</b>：① 词表尺寸（改动必须显式改尺）；② 目录与契约表同源
 * （派生关系一旦断掉，恢复层就会拿着过时属性去放行重放）；③ 派生闸门不可绕过
 * （手写一份「可恢复节点」正是本代要防的第二事实源）。</p>
 */
@DisplayName("可恢复节点目录（X 组）")
class RecoverableNodeCatalogTest {

    @Test
    @DisplayName("X-01 词表尺：续投判定恰为 8 值且放行者只有 4 值")
    void verdictVocabularyIsClosed() {
        assertEquals(8, ResumeVerdict.vocabularySize());
        assertEquals(4L, ResumeVerdict.autoReplayCount(),
                "允许自动重放的判定必须恰为 4 个（三读面形态＋一次全新提交）");
        for (ResumeVerdict v : ResumeVerdict.values()) {
            assertNotNull(v.actionNote(), v.name() + " 缺动作注记，导出件会出现空列");
            assertTrue(!v.actionNote().isBlank(), v.name() + " 动作注记不得为空白");
        }
    }

    @Test
    @DisplayName("X-02 目录规模与节点枚举、契约表三处同源")
    void catalogSizeMirrorsContractTable() {
        assertEquals(WorkflowNode.values().length, RecoverableNodeCatalog.size());
        assertEquals(NodeContracts.all().size(), RecoverableNodeCatalog.size());
        assertEquals(6, RecoverableNodeCatalog.size(), "本代基线为六节点，改动须同步任务书");
    }

    @Test
    @DisplayName("X-03 目录自洽核对零违例")
    void catalogSelfCheckIsClean() {
        assertEquals(List.of(), RecoverableNodeCatalog.selfCheck(),
                "派生目录出现违例，说明契约表已被改动而本代未同步");
    }

    @Test
    @DisplayName("X-04 写面恰 2、键源恰 2、纯读面恰 3、可自动重放恰 5（四处计数互锁）")
    void writeSurfaceCountsAreLocked() {
        assertEquals(2L, RecoverableNodeCatalog.writeEffectCount(), "写面节点必须恰为 RESOLVE＋APPROVAL");
        assertEquals(RecoverableNodeCatalog.writeEffectCount(), RecoverableNodeCatalog.keySourceCount(),
                "键源声明数必须等于写面节点数（多一个即无依据宣称可重放写）");
        assertEquals(3L, RecoverableNodeCatalog.idempotentReadCount(),
                "纯读面（IDEMPOTENT_READ）必须恰为 AUTHZ＋CLASSIFY＋RISK");
        // 实测修正：可自动重放不等于读面——键控写面在有键时也放行自动重放，故为 5（除单次效应的 APPROVAL）。
        assertEquals(5L, RecoverableNodeCatalog.autoReplayCount());
        assertEquals(RecoverableNodeCatalog.size() - RecoverableNodeCatalog.writeEffectCount() + 1L,
                RecoverableNodeCatalog.autoReplayCount(), "可自动重放＝全节点减单次效应节点");
    }

    @Test
    @DisplayName("X-05 策略到判定的映射逐值核对（四个策略各对应一个判定）")
    void policyToVerdictMappingIsTotal() {
        assertEquals(RepeatPolicy.values().length, ResumeVerdict.values().length - 4,
                "四个策略映射四个默认判定，另四值来自现场而非策略");
        assertEquals(ResumeVerdict.REPLAY_SAFE_READ, RecoverableNode.defaultVerdictFor(RepeatPolicy.IDEMPOTENT_READ));
        assertEquals(ResumeVerdict.REPLAY_UNANCHORED,
                RecoverableNode.defaultVerdictFor(RepeatPolicy.REPEATABLE_NON_ANCHORING));
        assertEquals(ResumeVerdict.REPLAY_WITH_KEY,
                RecoverableNode.defaultVerdictFor(RepeatPolicy.KEY_GUARDED_WRITE));
        assertEquals(ResumeVerdict.FORBIDDEN_AFTER_EFFECT,
                RecoverableNode.defaultVerdictFor(RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT));
        assertThrows(IllegalArgumentException.class, () -> RecoverableNode.defaultVerdictFor(null));
    }

    @Test
    @DisplayName("X-06 派生闸门不可绕过：三种手写违例必抛")
    void handWrittenNodesAreRejected() {
        NodeContract src = NodeContracts.of(WorkflowNode.RESOLVE);
        // 违例一：写面却声称无键源。
        assertThrows(IllegalArgumentException.class, () -> new RecoverableNode(src.node(), src.repeatPolicy(),
                src.owner(), src.maxAttempts(), false, ResumeVerdict.REPLAY_WITH_KEY));
        // 违例二：绕过映射表手写判定值。
        assertThrows(IllegalArgumentException.class, () -> new RecoverableNode(src.node(), src.repeatPolicy(),
                src.owner(), src.maxAttempts(), true, ResumeVerdict.REPLAY_SAFE_READ));
        // 违例三：单次效应节点给了两次执行上限。
        assertThrows(IllegalArgumentException.class, () -> new RecoverableNode(WorkflowNode.APPROVAL,
                RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT, DecisionOwner.HUMAN_ONLY, 2, true,
                ResumeVerdict.FORBIDDEN_AFTER_EFFECT));
        assertThrows(IllegalArgumentException.class, () -> RecoverableNode.of(null));
        assertThrows(IllegalArgumentException.class, () -> RecoverableNodeCatalog.of(null));
    }

    @Test
    @DisplayName("X-07 导出行与表头列数一致（报告不得出现错位列）")
    void exportRowsMatchHeader() {
        int cols = RecoverableNodeCatalog.header().split("\\|", -1).length;
        for (String row : RecoverableNodeCatalog.exportRows()) {
            assertEquals(cols, row.split("\\|", -1).length, "列数错位: " + row);
        }
        String md = RecoverableNodeCatalog.exportMarkdown();
        assertTrue(md.contains("自洽核对：PASS"), "导出件必须带上核对结论");
        assertTrue(md.contains("RESOLVE") && md.contains("APPROVAL"));
    }

    @Test
    @DisplayName("X-08 后继关系与契约图同源（5 条边、APPROVAL 为终点）")
    void successorsComeFromGraph() {
        assertEquals(5, NodeContracts.edges().size());
        assertEquals(List.of(), RecoverableNodeCatalog.successorsOf(WorkflowNode.APPROVAL),
                "审批步无后继，判定为跳过时不得凭空造下一步");
        assertEquals(List.of(WorkflowNode.APPROVAL),
                RecoverableNodeCatalog.successorsOf(WorkflowNode.RESOLVE));
        assertThrows(IllegalArgumentException.class, () -> NodeContracts.of(null));
    }
}