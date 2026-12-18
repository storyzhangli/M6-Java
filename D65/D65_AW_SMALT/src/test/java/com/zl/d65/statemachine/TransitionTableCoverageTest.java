package com.zl.d65.statemachine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zl.d65.workflow.NodeOutcome;
import com.zl.d65.workflow.WorkflowNode;
import com.zl.d65.workflow.WorkflowStatus;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * T1／迁移表自校用例（当日交付物「状态表」的可执行形态）。
 *
 * <p>本件不测引擎行为，只测<b>表本身是否与枚举同源</b>。理由：状态机的正确性前提是先有
 * 一张与 {@code WorkflowStatus} 分家不了的表；一旦表被改成 13 行或多写一条边，
 * 引擎的所有正向用例依然会绿（它们只走各自那一条边），而真实链路会在某个未被覆盖的边上
 * 突然拒绝——那种失败离改动点很远，最难查。故把「行数＝Σ 后继集大小」这类全局不变量单独立件。</p>
 */
class TransitionTableCoverageTest {

    /** 逐字重算 {@code WorkflowStatus.nextStates()} 的合法边总数（不引用本代常量，防自证）。 */
    private static int recountEdges() {
        int sum = 0;
        for (WorkflowStatus status : WorkflowStatus.values()) {
            sum += status.nextStates().size();
        }
        return sum;
    }

    @Test
    void rowCountEqualsEnumEdgeSum() {
        int edges = recountEdges();
        assertEquals(14, edges, "枚举合法边总数应为 14（6＋5＋3＋0×6），现算值漂移说明枚举被改");
        assertEquals(edges, TransitionTable.rows().size(),
                "迁移表行数必须等于枚举合法边数：多一行＝写出口，少一行＝合法边无法表达");
        assertEquals(TransitionTable.EDGE_COUNT, TransitionTable.rows().size(), "表行数常量与实际不一致");
    }

    @Test
    void everyRowIsAdmittedByEnum() {
        for (TransitionRow row : TransitionTable.rows()) {
            assertTrue(row.from().nextStates().contains(row.to()),
                    "表内边不被枚举承认：" + row);
            assertFalse(row.from().isTerminal(), "终态不得有出边：" + row);
            assertNotNull(row.note(), "行缺设计依据：" + row);
            assertFalse(row.note().isBlank(), "行依据为空文：" + row);
        }
    }

    @Test
    void enumEdgesAllCoveredExactlyOnce() {
        Set<String> seen = new HashSet<>();
        for (TransitionRow row : TransitionTable.rows()) {
            String edge = row.from().name() + "->" + row.to().name();
            assertTrue(seen.add(edge), "同一合法边被两个事件占据（终点将依赖事件消歧，语义重复）：" + edge);
        }
        int covered = 0;
        for (WorkflowStatus from : WorkflowStatus.values()) {
            for (WorkflowStatus to : from.nextStates()) {
                boolean hit = false;
                for (TransitionRow row : TransitionTable.rows()) {
                    if (row.from() == from && row.to() == to) {
                        hit = true;
                        break;
                    }
                }
                assertTrue(hit, "枚举合法边无表行：" + from.name() + "->" + to.name());
                if (hit) {
                    covered++;
                }
            }
        }
        assertEquals(recountEdges(), covered, "覆盖计数与枚举边数不等");
    }

    @Test
    void fromKindPairIsUniqueFunction() {
        Set<String> keys = new HashSet<>();
        for (TransitionRow row : TransitionTable.rows()) {
            assertTrue(keys.add(row.from().name() + "|" + row.kind().name()),
                    "同一 (起点,事件) 出现两行，目标态不再唯一：" + row);
        }
    }

    @Test
    void allEventKindsAndAllStatesAreUsed() {
        Set<StateEventKind> usedKinds = EnumSet.noneOf(StateEventKind.class);
        Set<WorkflowStatus> usedStates = EnumSet.noneOf(WorkflowStatus.class);
        for (TransitionRow row : TransitionTable.rows()) {
            usedKinds.add(row.kind());
            usedStates.add(row.from());
            usedStates.add(row.to());
        }
        assertEquals(StateEventKind.values().length, usedKinds.size(),
                "存在无行的事件类（死词表会让调用方以为可投）");
        assertEquals(WorkflowStatus.values().length, usedStates.size(),
                "存在不参与任何迁移的链态（词表冗余）");
    }

    @Test
    void rowConstraintsAreUsable() {
        for (TransitionRow row : TransitionTable.rows()) {
            assertFalse(row.allowedSteps().isEmpty(), "节点允许集为空：" + row);
            assertFalse(row.allowedOutcomes().isEmpty(), "结果允许集为空：" + row);
            assertTrue(EnumSet.allOf(WorkflowNode.class).containsAll(row.allowedSteps()),
                    "节点允许集越出词表：" + row);
            assertTrue(EnumSet.allOf(NodeOutcome.class).containsAll(row.allowedOutcomes()),
                    "结果允许集越出词表：" + row);
            assertEquals(row.requiresError(), row.kind().requiresErrorSummary(), row.toString());
            assertEquals(row.requiresDraft(), row.kind().requiresDraftCorrelation(), row.toString());
            assertEquals(row.leadsToTerminal(), row.to().isTerminal(), row.toString());
        }
    }

    @Test
    void approvalNodeAppearsOnlyInHumanOrAbortRows() {
        for (TransitionRow row : TransitionTable.rows()) {
            boolean approvalOnly = row.allowedSteps().size() == 1
                    && row.allowedSteps().contains(WorkflowNode.APPROVAL);
            if (approvalOnly) {
                assertTrue(row.kind() == StateEventKind.GRANT || row.kind() == StateEventKind.REFUSE
                                || row.kind() == StateEventKind.ABORT_BACKEND,
                        "仅审批位的行必须是人工裁决或中止类：" + row);
            }
            if (row.kind() == StateEventKind.BEGIN) {
                assertFalse(row.allowedSteps().contains(WorkflowNode.APPROVAL),
                        "BEGIN 行允许进审批位＝引擎可自推进审批（边界失守）：" + row);
            }
        }
    }

    @Test
    void terminalRowsCarryNoPendingHumanState() {
        for (TransitionRow row : TransitionTable.rows()) {
            if (row.to().isTerminal()) {
                assertFalse(row.to().isAwaitingHuman(), "终态不应同时是待人工态：" + row);
            }
            if (row.kind() == StateEventKind.SUSPEND) {
                assertFalse(row.to().isTerminal(), "挂起必须可推进，不能落终态：" + row);
                assertTrue(row.to().isAwaitingHuman(), "SUSPEND 的终点应是待人工态：" + row);
            }
        }
    }

    @Test
    void findAndOutgoingQueriesAgreeWithRows() {
        Optional<TransitionRow> hit = TransitionTable.find(WorkflowStatus.CREATED, StateEventKind.BEGIN);
        assertTrue(hit.isPresent());
        assertEquals(WorkflowStatus.IN_PROGRESS, hit.orElseThrow().to());
        assertFalse(TransitionTable.find(WorkflowStatus.CREATED, StateEventKind.GRANT).isPresent(),
                "CREATED 直接准许审批属表外");
        assertFalse(TransitionTable.find(null, StateEventKind.BEGIN).isPresent());
        assertFalse(TransitionTable.find(WorkflowStatus.CREATED, null).isPresent());
        assertTrue(TransitionTable.isLegal(WorkflowStatus.IN_PROGRESS, StateEventKind.ANSWER));
        assertFalse(TransitionTable.isLegal(WorkflowStatus.ANSWERED, StateEventKind.ANSWER),
                "终态不得有任何合法事件");
        assertEquals(6, TransitionTable.outgoingFrom(WorkflowStatus.CREATED).size());
        assertEquals(5, TransitionTable.outgoingFrom(WorkflowStatus.IN_PROGRESS).size());
        assertEquals(3, TransitionTable.outgoingFrom(WorkflowStatus.AWAITING_APPROVAL).size());
        for (WorkflowStatus terminal : WorkflowStatus.values()) {
            if (terminal.isTerminal()) {
                assertEquals(0, TransitionTable.outgoingFrom(terminal).size(),
                        terminal.name() + " 终态出边非空");
            }
        }
        assertEquals(3, TransitionTable.rowsOf(StateEventKind.ABORT_BACKEND).size(),
                "后端中止应可从三个非终态发生");
    }

    @Test
    void describeOutputMatchesRowCountAndCarriesNoFreeText() {
        String text = TransitionTable.describe();
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        assertEquals(TransitionTable.rows().size(), lines.size(), "describe 行数与表行数不符（文档导出会失真）");
        for (String line : lines) {
            assertTrue(line.contains(" -[") && line.contains("]-> ") && line.contains("steps=")
                    && line.contains("nullStep=") && line.contains("outcomes=") && line.contains("monotonic=")
                    && line.contains("error=") && line.contains("draft="),
                    "describe 行缺少导出所需位：" + line);
        }
    }

    @Test
    void tableIsImmutableView() {
        List<TransitionRow> rows = TransitionTable.rows();
        assertThrows(UnsupportedOperationException.class,
                () -> rows.add(TransitionTable.outgoingFrom(WorkflowStatus.CREATED).get(0)));
        assertThrows(UnsupportedOperationException.class,
                () -> rows.remove(0));
        List<TransitionRow> outgoing = TransitionTable.outgoingFrom(WorkflowStatus.IN_PROGRESS);
        assertThrows(UnsupportedOperationException.class, outgoing::clear);
    }
}
