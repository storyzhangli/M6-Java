package com.zl.d64.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 节点契约表面（交付物「节点契约」的机器锁）。
 *
 * <p>本件验的不是「代码跑出了什么」，而是<b>契约本身是否完整</b>：六节点是否一一在册、
 * 每个节点的四要素（输入 / 输出 / 失败状态 / 可重复执行条件）是否都声明到位、声明之间是否自相矛盾。
 * 契约表缺要素时引擎仍能跑出「看似正确」的结果——那种情况下行为测试会绿而边界是空的，
 * 故本件先于行为测试存在。</p>
 *
 * <p>负向断言同在本件：构造一份不完整或自相矛盾的契约<b>必须抛</b>。
 * 只测正向构造成立，等于没测闸门。</p>
 */
class NodeContractTableTest {

    private static final List<NodeContract> ALL = NodeContracts.all();

    @Test
    @DisplayName("N-01 契约表与节点枚举一一对应且顺序即执行序（六节点，不增不减）")
    void tableMirrorsNodeEnumInOrder() {
        assertEquals(6, ALL.size(), "设备问题处理链须恰为六节点");
        List<WorkflowNode> fromTable = ALL.stream().map(NodeContract::node).toList();
        assertEquals(Arrays.asList(WorkflowNode.values()), fromTable, "契约表顺序须与枚举值序一致");
        assertEquals(WorkflowNode.AUTHZ, fromTable.get(0), "首节点须为鉴权");
        assertEquals(WorkflowNode.APPROVAL, fromTable.get(5), "末节点须为审批");
        assertEquals(6, new LinkedHashSet<>(fromTable).size(), "节点不得重复登记");
    }

    @Test
    @DisplayName("N-02 每节点四要素齐备：输入位、输出位、非成功态、可重复执行策略")
    void everyNodeDeclaresAllFourItems() {
        for (NodeContract c : ALL) {
            assertFalse(c.requiredInputs().isEmpty(), c.node() + " 缺输入位声明");
            assertFalse(c.declaredOutputs().isEmpty(), c.node() + " 缺输出位声明");
            assertFalse(c.acceptedOutcomes().isEmpty(), c.node() + " 缺合法成功态声明");
            assertFalse(c.altOutcomes().isEmpty(), c.node() + " 缺失败/拒绝态声明");
            assertTrue(c.repeatPolicy() != null, c.node() + " 缺可重复执行策略");
            assertTrue(c.owner() != null, c.node() + " 缺判定权归属");
            assertTrue(c.maxAttempts() >= 1, c.node() + " maxAttempts 非法");
        }
    }

    @Test
    @DisplayName("N-03 成功态与非成功态互斥，且非成功态禁含 ACCEPTED/NOT_REACHED")
    void outcomeSetsAreDisjoint() {
        for (NodeContract c : ALL) {
            for (NodeOutcome o : c.altOutcomes()) {
                assertFalse(c.acceptedOutcomes().contains(o),
                        c.node() + " 同一态 " + o + " 既算成功又算失败，状态机失去分辨力");
                assertTrue(o != NodeOutcome.ACCEPTED, c.node() + " 非成功态集合含 ACCEPTED");
                assertTrue(o != NodeOutcome.NOT_REACHED, c.node() + " 非成功态禁含未达");
            }
            assertFalse(c.acceptedOutcomes().contains(NodeOutcome.NOT_REACHED),
                    c.node() + " 未达不是本节点的判定结果");
        }
    }

    @Test
    @DisplayName("N-04 鉴权/风险/审批三节点禁 Agent 判定；边界布尔位与判定权归属同源")
    void agentForbiddenNodesAreWorkflowOrHumanOwned() {
        assertEquals(DecisionOwner.WORKFLOW_ONLY, NodeContracts.of(WorkflowNode.AUTHZ).owner());
        assertEquals(DecisionOwner.WORKFLOW_ONLY, NodeContracts.of(WorkflowNode.RISK).owner());
        assertEquals(DecisionOwner.HUMAN_ONLY, NodeContracts.of(WorkflowNode.APPROVAL).owner());
        for (NodeContract c : ALL) {
            assertTrue(c.node().isBoundaryCoherent(), c.node() + " 禁判定与允许提案同时为真");
            boolean ownerAllowsAgent = c.owner() == DecisionOwner.WORKFLOW_VALIDATED_AGENT;
            assertEquals(c.node().agentMayPropose(), ownerAllowsAgent,
                    c.node() + " 边界布尔位与判定权归属矛盾：owner=" + c.owner());
            assertEquals(c.node().agentForbidden(), !ownerAllowsAgent,
                    c.node() + " agentForbidden 与 owner 不同源");
            assertEquals(c.rejectsAgentDecision(), !ownerAllowsAgent, c.node() + " 视图不同源");
        }
    }

    @Test
    @DisplayName("N-05 写副作用节点必声明幂等键来源；只读节点禁声明")
    void writeNodesMustDeclareKeySource() {
        for (NodeContract c : ALL) {
            if (c.repeatPolicy().hasWriteEffect()) {
                assertTrue(c.keySource() != null && !c.keySource().isBlank(),
                        c.node() + " 写副作用无键来源声明，等于允许可重复写");
            } else {
                assertTrue(c.keySource() == null, c.node() + " 无写副作用却声明了键来源");
            }
        }
        assertTrue(NodeContracts.of(WorkflowNode.RESOLVE).keySource().contains("IdempotencyKeyFactory"),
                "建单键来源须指向既有唯一事实源，禁本代自造");
        assertTrue(NodeContracts.of(WorkflowNode.APPROVAL).keySource().contains("uk_draft_key"),
                "审批单次性须以既有唯一约束为据，禁自造锁");
    }

    @Test
    @DisplayName("N-06 Agent 候选位必须真实存在于 AgentProposal 组件（契约与类型同源）")
    void agentCandidateFieldsExistOnProposalType() {
        Set<String> components = new LinkedHashSet<>();
        for (RecordComponent rc : AgentProposal.class.getRecordComponents()) {
            components.add(rc.getName());
        }
        assertEquals(Set.of("suggestedCategory", "suggestedQuery", "answerDraft"), components,
                "Agent 可提交面须恰为三候选位，禁新增身份/键/裁决位");
        for (NodeContract c : ALL) {
            if (c.agentInputField() != null) {
                assertTrue(components.contains(c.agentInputField()),
                        c.node() + " 声明的候选位 " + c.agentInputField() + " 在 AgentProposal 上不存在");
            } else {
                assertTrue(c.rejectsAgentDecision(), c.node() + " 无候选位却允许 Agent 判定");
            }
        }
    }

    @Test
    @DisplayName("N-07 审批单次执行：maxAttempts 恒 1 且策略为不可逆副作用")
    void approvalIsSingleShot() {
        NodeContract approval = NodeContracts.of(WorkflowNode.APPROVAL);
        assertEquals(RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT, approval.repeatPolicy());
        assertEquals(1, approval.maxAttempts(), "终态不可逆，禁声明多次执行");
        NodeContract resolve = NodeContracts.of(WorkflowNode.RESOLVE);
        assertEquals(RepeatPolicy.KEY_GUARDED_WRITE, resolve.repeatPolicy());
        assertEquals(1, resolve.maxAttempts());
        assertTrue(approval.repeatPolicy().hasWriteEffect());
        assertFalse(resolve.repeatPolicy().isSafeToReplayWithoutKey(), "建单禁无键重放");
    }

    @Test
    @DisplayName("N-08 只读节点可重复；证据节点可重放但禁作幂等锚")
    void readNodesAreReplayable() {
        for (WorkflowNode n : List.of(WorkflowNode.AUTHZ, WorkflowNode.CLASSIFY, WorkflowNode.RISK)) {
            assertEquals(RepeatPolicy.IDEMPOTENT_READ, NodeContracts.of(n).repeatPolicy(),
                    n + " 应为无副作用可重复");
            assertTrue(NodeContracts.of(n).repeatPolicy().isSafeToReplayWithoutKey());
        }
        RepeatPolicy evidence = NodeContracts.of(WorkflowNode.EVIDENCE).repeatPolicy();
        assertEquals(RepeatPolicy.REPEATABLE_NON_ANCHORING, evidence);
        assertFalse(evidence.hasWriteEffect(), "检索面本代不写库");
        assertTrue(evidence.isSafeToReplayWithoutKey(), "检索可重放（结果不进键）");
    }

    @Test
    @DisplayName("N-09 负向闸门：十类不完整或自相矛盾的契约构造必须被拒")
    void incompleteContractsCannotBeConstructed() {
        List<NodeContract> rejects = new ArrayList<>();

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.RISK, List.of(), List.of("route"), List.of(NodeOutcome.ACCEPTED),
                List.of(NodeOutcome.INPUT_REJECTED), RepeatPolicy.IDEMPOTENT_READ,
                DecisionOwner.WORKFLOW_ONLY, 1, null, null)), "缺输入位应拒");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.RISK, List.of("ticketCategory"), List.of(), List.of(NodeOutcome.ACCEPTED),
                List.of(NodeOutcome.INPUT_REJECTED), RepeatPolicy.IDEMPOTENT_READ,
                DecisionOwner.WORKFLOW_ONLY, 1, null, null)), "缺输出位应拒");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.RISK, List.of("ticketCategory"), List.of("route"), List.of(NodeOutcome.ACCEPTED),
                List.of(), RepeatPolicy.IDEMPOTENT_READ,
                DecisionOwner.WORKFLOW_ONLY, 1, null, null)), "缺非成功态应拒");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.RISK, List.of("ticketCategory"), List.of("route"),
                List.of(NodeOutcome.ACCEPTED, NodeOutcome.NOT_REACHED),
                List.of(NodeOutcome.INPUT_REJECTED), RepeatPolicy.IDEMPOTENT_READ,
                DecisionOwner.WORKFLOW_ONLY, 1, null, null)), "未达不得为成功态");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.RESOLVE, List.of("route"), List.of("draftId"), List.of(NodeOutcome.SUSPENDED),
                List.of(NodeOutcome.BACKEND_UNAVAILABLE), RepeatPolicy.KEY_GUARDED_WRITE,
                DecisionOwner.WORKFLOW_VALIDATED_AGENT, 1, null, "answerDraft")), "写副作用缺键来源应拒");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.RISK, List.of("ticketCategory"), List.of("route"), List.of(NodeOutcome.ACCEPTED),
                List.of(NodeOutcome.INPUT_REJECTED), RepeatPolicy.IDEMPOTENT_READ,
                DecisionOwner.WORKFLOW_ONLY, 1, "自造键", null)), "只读节点声明键来源应拒");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.APPROVAL, List.of("draftId"), List.of("approvalAllowed"),
                List.of(NodeOutcome.ACCEPTED), List.of(NodeOutcome.REJECTED_BY_POLICY),
                RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT, DecisionOwner.HUMAN_ONLY, 2, "uk_draft_key", null)),
                "单次执行节点声明 maxAttempts>1 应拒");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.AUTHZ, List.of("serverCredential"), List.of("authContext"),
                List.of(NodeOutcome.ACCEPTED), List.of(NodeOutcome.REJECTED_BY_POLICY),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, "suggestedQuery")),
                "禁判定节点声明候选位应拒");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.CLASSIFY, List.of("symptomText"), List.of("ticketCategory"),
                List.of(NodeOutcome.ACCEPTED), List.of(NodeOutcome.DEGRADED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, null)),
                "边界位矛盾（CLASSIFY 枚举置可提案而 owner 填 WORKFLOW_ONLY）应拒");

        assertThrows(IllegalArgumentException.class, () -> rejects.add(new NodeContract(
                WorkflowNode.RISK, List.of("ticketCategory"), List.of("route"),
                List.of(NodeOutcome.ACCEPTED), List.of(NodeOutcome.ACCEPTED),
                RepeatPolicy.IDEMPOTENT_READ, DecisionOwner.WORKFLOW_ONLY, 1, null, null)),
                "非成功态含 ACCEPTED 应拒");

        assertEquals(0, rejects.size(), "上述构造全部应当抛，无一成功");
    }

    @Test
    @DisplayName("N-10 边集只引用在册节点、成链无汇合，除首节点外入度恰为 1")
    void edgesFormSingleLinearChainOverRegisteredNodes() {
        List<String[]> edges = NodeContracts.edges();
        assertEquals(5, edges.size(), "六节点线性链应有且仅有五条边");
        Set<String> names = new LinkedHashSet<>();
        for (WorkflowNode n : WorkflowNode.values()) {
            names.add(n.name());
        }
        Set<String> targets = new LinkedHashSet<>();
        for (String[] e : edges) {
            assertTrue(names.contains(e[0]), "边起点不在册: " + e[0]);
            assertTrue(names.contains(e[1]), "边终点不在册: " + e[1]);
            assertFalse(e[2].isBlank(), "边缺少条件说明: " + e[0] + "->" + e[1]);
            assertTrue(targets.add(e[1]), "节点入度大于 1，本代不做分支汇合: " + e[1]);
        }
        assertFalse(targets.contains(WorkflowNode.AUTHZ.name()), "首节点不得有入边");
        assertTrue(targets.contains(WorkflowNode.APPROVAL.name()), "末节点须有入边，否则审批永不可达");
    }

    @Test
    @DisplayName("N-11 后继表覆盖全部节点（含无后继者），与边集给出同一个图")
    void successorMapCoversEveryNode() {
        Map<WorkflowNode, List<WorkflowNode>> succ = NodeContracts.successors();
        assertEquals(6, succ.size(), "每个节点都须在后继表中登记（包括无后继者）");
        assertEquals(List.of(WorkflowNode.CLASSIFY), succ.get(WorkflowNode.AUTHZ));
        assertTrue(succ.get(WorkflowNode.APPROVAL).isEmpty(), "末节点无后继");
        int edgeCount = 0;
        for (List<WorkflowNode> v : succ.values()) {
            edgeCount += v.size();
        }
        assertEquals(NodeContracts.edges().size(), edgeCount, "后继表与边集须给出同一个图");
    }

    @Test
    @DisplayName("N-12 未登记节点不可解析；节点中文名与枚举同源且互不重名")
    void lookupAndLabelSourcesAreConsistent() {
        assertThrows(IllegalArgumentException.class, () -> NodeContracts.of(null));
        List<String> labels = new ArrayList<>();
        for (WorkflowNode n : WorkflowNode.values()) {
            assertFalse(n.label().isBlank(), n + " 缺中文名，工作流图将无法与代码同源生成");
            labels.add(n.label());
        }
        assertEquals(6, new LinkedHashSet<>(labels).size(), "节点中文名不得重名（图中会出现两个同名框）");
    }
}
