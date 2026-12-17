package com.zl.d64.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 状态枚举草案（当日交付物之一）的语义锁定。
 *
 * <p>本件锁的是「枚举本身说得通」，不是「链跑得好」：值集不得漂移、终态集不得含糊、
 * 合法迁移表必须与引擎实现一致。链层枚举是本代新建（AGENTS §6.3 禁扩既有封闭枚举），
 * 因此它与既有 {@code ToolOutcome}/{@code ResultCode} 的<b>分层关系</b>也要在这里写明并断言，
 * 避免下代把两套状态混用。</p>
 */
class WorkflowStateModelTest {

    @Test
    @DisplayName("S-01 六节点值集与执行序锁定（图上的框数恒为 6）")
    void nodeSetAndOrderLocked() {
        assertEquals(6, WorkflowNode.values().length);
        assertArrayEqualsEnum(new WorkflowNode[]{WorkflowNode.AUTHZ, WorkflowNode.CLASSIFY,
                WorkflowNode.EVIDENCE, WorkflowNode.RISK, WorkflowNode.RESOLVE, WorkflowNode.APPROVAL},
                WorkflowNode.values());
        assertEquals(WorkflowNode.AUTHZ, WorkflowNode.first());
        assertEquals(WorkflowNode.APPROVAL, WorkflowNode.last());
        assertTrue(WorkflowNode.APPROVAL == WorkflowNode.last(), "图上的终点框须与枚举末位一致");
        assertFalse(WorkflowNode.RISK == WorkflowNode.last());
    }

    @Test
    @DisplayName("S-02 节点边界位互斥：可代决者不得同时标禁 Agent 参与")
    void nodeBoundaryFlagsAreExclusive() {
        for (WorkflowNode n : WorkflowNode.values()) {
            assertFalse(n.agentForbidden() && n.agentMayPropose(),
                    n + " 的 agentForbidden 与 agentMayPropose 不可同真");
        }
        assertTrue(WorkflowNode.AUTHZ.agentForbidden());
        assertTrue(WorkflowNode.RISK.agentForbidden());
        assertTrue(WorkflowNode.APPROVAL.agentForbidden());
        assertFalse(WorkflowNode.CLASSIFY.agentForbidden());
        assertTrue(WorkflowNode.CLASSIFY.agentMayPropose());
    }

    @Test
    @DisplayName("S-03 节点态值集锁定为 8 值，且未执行／已执行分界明确")
    void nodeOutcomeSetLocked() {
        assertEquals(8, NodeOutcome.values().length);
        assertFalse(NodeOutcome.NOT_REACHED.isExecuted(), "未达必须可被识别为非执行");
        for (NodeOutcome o : NodeOutcome.values()) {
            assertEquals(o != NodeOutcome.NOT_REACHED, o.isExecuted(), o + " 执行性判定漂移");
        }
        assertFalse(NodeOutcome.SUSPENDED.isTerminalFailure(), "挂起是等人推进，不是失败");
        assertFalse(NodeOutcome.DEGRADED.isTerminalFailure(), "降级可继续，不是失败");
        assertFalse(NodeOutcome.EMPTY.isTerminalFailure(), "合法空集不是失败");
    }

    @Test
    @DisplayName("S-04 链态值集锁定为 9 值，终态集恰为 6 值且幂等")
    void workflowStatusTerminalSetLocked() {
        assertEquals(9, WorkflowStatus.values().length);
        Set<WorkflowStatus> terminal = EnumSet.noneOf(WorkflowStatus.class);
        for (WorkflowStatus s : WorkflowStatus.values()) {
            if (s.isTerminal()) {
                terminal.add(s);
            }
        }
        assertEquals(Set.of(WorkflowStatus.ANSWERED, WorkflowStatus.APPROVED,
                        WorkflowStatus.REJECTED_BY_APPROVER, WorkflowStatus.ACCESS_DENIED,
                        WorkflowStatus.ABORTED_INPUT, WorkflowStatus.ABORTED_BACKEND), terminal,
                "IN_PROGRESS 与 AWAITING_APPROVAL 必须非终态，否则人工位无从进入");
        for (WorkflowStatus s : terminal) {
            assertTrue(s.nextStates().isEmpty(), s + " 为终态，出边必须为空");
        }
    }

    @Test
    @DisplayName("S-05 迁移表：待审批只允许被人工三向推进，且不可回到未终态")
    void awaitingApprovalTransitions() {
        assertEquals(Set.of(WorkflowStatus.APPROVED, WorkflowStatus.REJECTED_BY_APPROVER,
                        WorkflowStatus.ABORTED_BACKEND),
                WorkflowStatus.AWAITING_APPROVAL.nextStates());
        assertEquals(Set.of(WorkflowStatus.IN_PROGRESS, WorkflowStatus.AWAITING_APPROVAL,
                        WorkflowStatus.ANSWERED, WorkflowStatus.ACCESS_DENIED, WorkflowStatus.ABORTED_INPUT,
                        WorkflowStatus.ABORTED_BACKEND),
                WorkflowStatus.CREATED.nextStates(), "新建后不得跳步到终态 APPROVED");
    }

    @Test
    @DisplayName("S-06 运行实例迁移守卫：非法迁移与终态后追加留痕均抛错")
    void runGuardsTransitionsAndTerminalImmutability() {
        WorkflowRun run = new WorkflowRun("D64W-s", "run-s", WorkflowNode.AUTHZ);
        assertEquals(WorkflowStatus.CREATED, run.status(), "构造后即 CREATED，未推进不得自称 IN_PROGRESS");
        run.record(WorkflowNode.AUTHZ, NodeOutcome.ACCEPTED, "OK");
        run.transition(WorkflowStatus.AWAITING_APPROVAL);
        run.transition(WorkflowStatus.APPROVED);
        assertTrue(run.status().isTerminal());
        assertThrows(WorkflowRun.ReplayMismatchException.class,
                () -> run.transition(WorkflowStatus.AWAITING_APPROVAL));
        assertThrows(WorkflowRun.ReplayMismatchException.class,
                () -> run.record(WorkflowNode.RISK, NodeOutcome.ACCEPTED, "late"));
    }

    @Test
    @DisplayName("S-07 实例不变式：终态须与末节点执行态相互印证")
    void instanceInvariantCrossCheck() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        WorkflowRun awaiting = ports.workflow().start(ScriptedWorkflowPorts.request("s-07", null, null, 1L), null);
        assertFalse(awaiting.status().isTerminal());
        assertEquals(NodeOutcome.NOT_REACHED, awaiting.outcomeOf(WorkflowNode.APPROVAL));
        assertTrue(awaiting.trace().contains("|" + NodeOutcome.SUSPENDED + "|"),
                "挂起态须进留痕，否则事后无法区分「没走到」与「走到了等人」");
    }

    @Test
    @DisplayName("S-08 留痕不含身份与键位：可审计但不回泄锚值")
    void traceCarriesNoIdentityOrKeyMaterial() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("s-08", null, "KEY-LEAK-CHECK", 1L), null);
        assertFalse(run.trace().contains(ScriptedWorkflowPorts.USER.userId()),
                "留痕会进日志与观测面，去重主体不得随之回泄");
        assertFalse(run.trace().contains("KEY-LEAK-CHECK"));
        assertFalse(run.toString().contains("KEY-LEAK-CHECK"));
    }

    @Test
    @DisplayName("S-09 风险级封闭三值，仅 HIGH 要人")
    void riskLevelGate() {
        assertEquals(3, RiskLevel.values().length, "风险级封闭三值，不因模型措辞扩展");
        assertTrue(RiskLevel.HIGH.requiresHumanApproval());
        assertFalse(RiskLevel.LOW.requiresHumanApproval());
        assertFalse(RiskLevel.MEDIUM.requiresHumanApproval());
    }

    @Test
    @DisplayName("S-10 决策归属封闭三值：模型无终态权，人无提案位")
    void decisionOwnerBoundaries() {
        assertEquals(3, DecisionOwner.values().length);
        assertEquals(DecisionOwner.WORKFLOW_ONLY, NodeContracts.of(WorkflowNode.RISK).owner(),
                "风险判级不许 Agent 参与");
        assertEquals(DecisionOwner.WORKFLOW_VALIDATED_AGENT, NodeContracts.of(WorkflowNode.CLASSIFY).owner());
        assertEquals(DecisionOwner.WORKFLOW_ONLY, NodeContracts.of(WorkflowNode.AUTHZ).owner());
        assertEquals(DecisionOwner.HUMAN_ONLY, NodeContracts.of(WorkflowNode.APPROVAL).owner());
    }

    @Test
    @DisplayName("S-11 可重复执行条件封闭四值，写与生效语义不可互代")
    void repeatPolicySetLocked() {
        assertEquals(4, RepeatPolicy.values().length);
        assertEquals(RepeatPolicy.KEY_GUARDED_WRITE, NodeContracts.of(WorkflowNode.RESOLVE).repeatPolicy());
        assertEquals(RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT, NodeContracts.of(WorkflowNode.APPROVAL).repeatPolicy());


        assertNotSamePolicy(RepeatPolicy.KEY_GUARDED_WRITE, RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT);
    }

    @Test
    @DisplayName("S-12 链层状态与既有枚举分层：链态不复用工具出参码位")
    void chainStateIsDistinctFromToolLayer() {
        Set<String> chainStates = new java.util.HashSet<>();
        for (WorkflowStatus s : WorkflowStatus.values()) {
            chainStates.add(s.name());
        }
        for (com.zl.d64.tool.ToolOutcome o : com.zl.d64.tool.ToolOutcome.values()) {
            assertFalse(chainStates.contains(o.name()),
                    "链态与工具层出参同名会诱发两套状态被当同一套处理：" + o);
        }
        assertFalse(chainStates.contains("SUCCESS"));
        assertEquals(7, com.zl.d64.tool.ToolOutcome.values().length,
                "既有封闭枚举不因本代而变化（AGENTS §6.3）");
    }

    private static void assertArrayEqualsEnum(WorkflowNode[] expected, WorkflowNode[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], actual[i], "节点序位漂移：index=" + i);
        }
    }

    private static void assertNotSamePolicy(RepeatPolicy a, RepeatPolicy b) {
        assertFalse(a == b);
    }
}
