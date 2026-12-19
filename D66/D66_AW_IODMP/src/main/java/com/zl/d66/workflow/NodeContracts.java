package com.zl.d66.workflow;

import com.zl.d66.workflow.DecisionOwner;
import com.zl.d66.workflow.NodeContract;
import com.zl.d66.workflow.RepeatPolicy;
import com.zl.d66.workflow.WorkflowNode;
import com.zl.d66.workflow.WorkflowStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 六节点契约表（本代交付物「节点契约」的机读源）。
 *
 * <p>本类是三件交付物的共同上游：工作流图（{@link #edges()}）、节点契约（{@link #all()}）、
 * 状态枚举草案（{@link NodeOutcome} / {@link WorkflowStatus} / {@link RepeatPolicy}）。
 * 文档里的表格与 Mermaid 图必须由本表现生成或与之逐字核对，<b>禁两处各写一套</b>——
 * 否则图改了契约没改，正是本代要防的「文档与实现漂移」。{@code WorkflowGraphConsistencyTest} 即锁此。</p>
 *
 * <p>键来源一列直接复用既有实现，不在本代新造：</p>
 * <ul>
 *   <li>草稿幂等键：{@code IdempotencyKeyFactory.deriveDraftKey(userId, faultCode, epochSecond, window)}
 *       三段派生，或调用方自持 {@code requestKey}（显式键优先级更高，H24）；</li>
 *   <li>审批单次性：{@code one_ticket_draft} 的 {@code uk_draft_key} 唯一约束 ＋ 终态 CAS
 *       （H28/H34），本代不改该机制，只声明工作流必须经它。</li>
 * </ul>
 */
public final class NodeContracts {

    /** 鉴权：身份与权限域只能由服务端产出，模型入参无此位。 */
    public static final NodeContract AUTHZ = new NodeContract(
            WorkflowNode.AUTHZ,
            List.of("serverCredential", "tokenSource"),
            List.of("authContext", "permissionScope"),
            List.of(NodeOutcome.ACCEPTED),
            List.of(NodeOutcome.REJECTED_BY_POLICY, NodeOutcome.INPUT_REJECTED, NodeOutcome.BACKEND_UNAVAILABLE),
            RepeatPolicy.IDEMPOTENT_READ,
            DecisionOwner.WORKFLOW_ONLY,
            1,
            null,
            null);

    /** 问题分类：Agent 给候选，工作流用 {@code TicketCategory.fromValue} 收敛到封闭七值。 */
    public static final NodeContract CLASSIFY = new NodeContract(
            WorkflowNode.CLASSIFY,
            List.of("symptomText", "deviceModel", "rawFaultCode"),
            List.of("ticketCategory", "faultCodeNorm"),
            List.of(NodeOutcome.ACCEPTED),
            List.of(NodeOutcome.DEGRADED, NodeOutcome.INPUT_REJECTED),
            RepeatPolicy.IDEMPOTENT_READ,
            DecisionOwner.WORKFLOW_VALIDATED_AGENT,
            1,
            null,
            "suggestedCategory");

    /** 证据检索：Agent 可改写检索词，可见域过滤由服务端下推且先于取数；结果禁作幂等锚。 */
    public static final NodeContract EVIDENCE = new NodeContract(
            WorkflowNode.EVIDENCE,
            List.of("permissionScope", "faultCodeNorm", "ticketCategory"),
            List.of("evidenceRefs", "hitCount"),
            List.of(NodeOutcome.ACCEPTED),
            List.of(NodeOutcome.EMPTY, NodeOutcome.REJECTED_BY_POLICY, NodeOutcome.BACKEND_UNAVAILABLE),
            RepeatPolicy.REPEATABLE_NON_ANCHORING,
            DecisionOwner.WORKFLOW_VALIDATED_AGENT,
            2,
            null,
            "suggestedQuery");

    /** 风险判断：确定性纯函数，禁止模型自评风险（否则可自降风险绕过审批位）。 */
    public static final NodeContract RISK = new NodeContract(
            WorkflowNode.RISK,
            List.of("ticketCategory", "hitCount", "faultCodeNorm"),
            List.of("riskLevel", "route"),
            List.of(NodeOutcome.ACCEPTED),
            List.of(NodeOutcome.INPUT_REJECTED),
            RepeatPolicy.IDEMPOTENT_READ,
            DecisionOwner.WORKFLOW_ONLY,
            1,
            null,
            null);

    /** 回答 / 工单草稿：两条合法出口；建单分支的键来源必须显式声明。 */
    public static final NodeContract RESOLVE = new NodeContract(
            WorkflowNode.RESOLVE,
            List.of("route", "riskLevel", "ticketCategory", "epochSecond"),
            List.of("answerText", "draftId", "keySource", "idempotentHit"),
            List.of(NodeOutcome.ACCEPTED, NodeOutcome.SUSPENDED),
            List.of(NodeOutcome.INPUT_REJECTED, NodeOutcome.BACKEND_UNAVAILABLE),
            RepeatPolicy.KEY_GUARDED_WRITE,
            DecisionOwner.WORKFLOW_VALIDATED_AGENT,
            1,
            "IdempotencyKeyFactory.deriveDraftKey(userId, faultCodeNorm, epochSecond, windowSeconds) 或调用方自持 requestKey（显式键优先，H24）",
            "answerDraft");

    /** 审批：判定权在人，单次执行；重复提交按冲突处理而非重新裁决。 */
    public static final NodeContract APPROVAL = new NodeContract(
            WorkflowNode.APPROVAL,
            List.of("draftId", "approvalAction", "actorAuthContext", "epochSecond"),
            List.of("approvalAllowed", "resultCodeName", "auditId"),
            List.of(NodeOutcome.ACCEPTED),
            List.of(NodeOutcome.REJECTED_BY_POLICY, NodeOutcome.INPUT_REJECTED, NodeOutcome.BACKEND_UNAVAILABLE),
            RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT,
            DecisionOwner.HUMAN_ONLY,
            1,
            "one_ticket_draft 终态 CAS + uk_draft_key 唯一约束（H28/H34：终态不可逆，重复裁决必然落冲突码）",
            null);

    /** 契约表全序（顺序即执行序，与本类声明顺序、{@code WorkflowNode.values()} 三处同源）。 */
    public static List<NodeContract> all() {
        return List.of(AUTHZ, CLASSIFY, EVIDENCE, RISK, RESOLVE, APPROVAL);
    }

    /** 按节点取契约。 */
    public static NodeContract of(WorkflowNode node) {
        for (NodeContract c : all()) {
            if (c.node() == node) {
                return c;
            }
        }
        throw new IllegalArgumentException("契约表缺节点: " + node);
    }

    /**
     * 工作流图的边（{@code from, to, condition}）。
     *
     * <p>刻意<b>不含</b>额外的伪节点（如 END/SINK）：节点集合恒等于 {@code WorkflowNode.values()}，
     * 终点由 {@link WorkflowStatus} 表达而非图节点表达。理由：一旦引入伪节点，
     * 「六节点」这条需求就再也无法被机器核对（图里 7 个框、枚举 6 个值，文档与实现必然漂移）。</p>
     */
    public static List<String[]> edges() {
        return List.of(
                new String[] {"AUTHZ", "CLASSIFY", "身份成立且可见域已派生"},
                new String[] {"CLASSIFY", "EVIDENCE", "类别收敛为封闭值（不可识别即 UNKNOWN）"},
                new String[] {"EVIDENCE", "RISK", "证据命中或合法空集"},
                new String[] {"RISK", "RESOLVE", "确定性路由（风险级不由模型给出）"},
                new String[] {"RESOLVE", "APPROVAL", "高风险：草稿已落，转人工裁决"});
    }

    /** 节点 → 其后继（供图校验与引擎推进共用）。 */
    public static Map<WorkflowNode, List<WorkflowNode>> successors() {
        Map<WorkflowNode, List<WorkflowNode>> m = new LinkedHashMap<>();
        for (WorkflowNode n : WorkflowNode.values()) {
            m.put(n, List.of());
        }
        for (String[] e : edges()) {
            WorkflowNode from = WorkflowNode.valueOf(e[0]);
            WorkflowNode to = WorkflowNode.valueOf(e[1]);
            m.put(from, concat(m.get(from), to));
        }
        return m;
    }

    private static List<WorkflowNode> concat(List<WorkflowNode> base, WorkflowNode add) {
        return java.util.stream.Stream.concat(base.stream(), java.util.stream.Stream.of(add)).toList();
    }

    private NodeContracts() {
    }
}
