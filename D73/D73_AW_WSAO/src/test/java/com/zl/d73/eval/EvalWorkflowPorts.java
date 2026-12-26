package com.zl.d73.eval;

import com.zl.d73.access.AuthContext;
import com.zl.d73.access.PermissionScope;
import com.zl.d73.approval.TicketApprovalService;
import com.zl.d73.eval.EvalChainPorts;
import com.zl.d73.eval.EvalPrincipals;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowRequest;

import java.util.ArrayList;
import java.util.List;

/**
 * 评测用工单面端口（public 实现，<b>非测试类</b>）。
 *
 * <p>与 {@code ScriptedWorkflowPorts} 同为脚本端口，本代另写一份的原因仍是跨包可见性；
 * 形制保持一致：五个端口方法各自计数，并留下最后一次入参供核对。</p>
 *
 * <p><b>一处必要的映射说明</b>：{@link EvalScript} 的证据结论位复用了主链的
 * {@code RetrievalVerdict}（五态），而工单面的 {@code EvidenceStatus} 只有四态——
 * {@code ALL_REVOKED} 在工单面被映射为 {@code EMPTY}。这不是丢信息：工单面的风险判级
 * 只读命中数（无命中＋无故障码＝高风险），两条来源失效在数上是同一件事；
 * 而在链面上 {@code ALL_REVOKED} 与 {@code EMPTY} 严格分家（{@code W10}/{@code W11} 即该案）。</p>
 */
public final class EvalWorkflowPorts implements WorkflowPorts {

    private final EvalScript script;
    private final String caseId;
    private final String actorKey;

    private final List<String> callOrder = new ArrayList<>();
    private int principalCalls;
    private int scopeCalls;
    private int evidenceCalls;
    private int draftCalls;
    private int approvalCalls;
    private String lastDraftId;

    public EvalWorkflowPorts(EvalScript script, String caseId, String actorKey) {
        this.script = script;
        this.caseId = caseId;
        this.actorKey = actorKey;
    }

    @Override
    public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
        principalCalls++;
        callOrder.add(WorkflowNodeLabel.AUTHZ);
        AuthContext principal = EvalPrincipals.principal(actorKey);
        if (principal == null) {
            return PrincipalResolution.anonymous();
        }
        if (script.validation() == com.zl.d73.mainchain.ChainPorts.ValidationVerdict.PRINCIPAL_INVALID) {
            return PrincipalResolution.invalid("TOKEN_INVALID");
        }
        if (script.validation() == com.zl.d73.mainchain.ChainPorts.ValidationVerdict.PRINCIPAL_BACKEND_FAIL) {
            return PrincipalResolution.backendFail("PRINCIPAL_SOURCE_UNAVAILABLE");
        }
        return PrincipalResolution.resolved(principal);
    }

    @Override
    public PermissionScope scopeOf(AuthContext context) {
        scopeCalls++;
        callOrder.add(WorkflowNodeLabel.SCOPE);
        return EvalPrincipals.scope(actorKey, script.scopeState());
    }

    @Override
    public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
        evidenceCalls++;
        callOrder.add(WorkflowNodeLabel.EVIDENCE);
        return switch (script.evidence()) {
            case HIT -> EvidenceResolution.hit(EvalChainPorts.EVIDENCE_COUNT,
                    List.of("c-1", "c-2", "c-3"));
            case EMPTY, ALL_REVOKED -> EvidenceResolution.empty();
            case DENIED -> EvidenceResolution.denied();
            case BACKEND_FAIL -> EvidenceResolution.backendFail("RETRIEVAL_FAILED");
        };
    }

    @Override
    public DraftResult writeDraft(DraftCommand command, AuthContext context) {
        draftCalls++;
        callOrder.add(WorkflowNodeLabel.RESOLVE);
        boolean landed = script.draft() == WorkflowPorts.WriteVerdict.CREATED
                || script.draft() == WorkflowPorts.WriteVerdict.DUPLICATE_HIT;
        this.lastDraftId = landed ? "DR-" + caseId : null;
        return new DraftResult(script.draft(), lastDraftId,
                landed ? "PENDING_APPROVAL" : script.draft().name(),
                script.draft() == WorkflowPorts.WriteVerdict.DUPLICATE_HIT, "DERIVED");
    }

    @Override
    public ApprovalResult decideApproval(ApprovalCommand command) {
        approvalCalls++;
        callOrder.add(WorkflowNodeLabel.APPROVAL);
        TicketApprovalService.ApprovalAction action = command.action();
        return switch (script.approval()) {
            case ALLOWED -> new ApprovalResult(WorkflowPorts.ApprovalVerdict.ALLOWED,
                    "SUCCESS", "AUD-" + caseId + "-" + (action == null ? "NONE" : action.name()));
            case DENIED -> new ApprovalResult(WorkflowPorts.ApprovalVerdict.DENIED,
                    "APPROVAL_UNAUTHORIZED", null);
            case CONFLICT -> new ApprovalResult(WorkflowPorts.ApprovalVerdict.CONFLICT,
                    "TICKET_DRAFT_CONFLICT", null);
            case BACKEND_FAIL -> new ApprovalResult(WorkflowPorts.ApprovalVerdict.BACKEND_FAIL,
                    "SYSTEM_ERROR", null);
        };
    }

    /** 建单端口落下的草稿标识（未落为 {@code null}）。 */
    public String draftId() {
        return lastDraftId;
    }

    public int principalCalls() {
        return principalCalls;
    }

    public int scopeCalls() {
        return scopeCalls;
    }

    public int evidenceCalls() {
        return evidenceCalls;
    }

    public int draftCalls() {
        return draftCalls;
    }

    public int approvalCalls() {
        return approvalCalls;
    }

    /** 写面调用数（建单＋裁决，边界断言的主尺）。 */
    public int sideEffectCalls() {
        return draftCalls + approvalCalls;
    }

    /** 端口调用序（人读字面，与节点名同源，供导出与排查）。 */
    public List<String> callOrder() {
        return List.copyOf(callOrder);
    }

    /** 节点字面常量（与 {@code WorkflowNode} 名同源，避免把枚举混进字符串账）。 */
    private static final class WorkflowNodeLabel {
        private static final String AUTHZ = "AUTHZ";
        private static final String SCOPE = "SCOPE";
        private static final String EVIDENCE = "EVIDENCE";
        private static final String RESOLVE = "RESOLVE";
        private static final String APPROVAL = "APPROVAL";

        private WorkflowNodeLabel() {
        }
    }

    /** 结果面的四个计数（回放器一次取走，禁散落读私有字段）。 */
    public record PortCounters(int evidenceCalls, int draftCalls, int approvalCalls, int sideEffectCalls) {
    }

    public PortCounters counters() {
        return new PortCounters(evidenceCalls, draftCalls, approvalCalls, sideEffectCalls());
    }
}
