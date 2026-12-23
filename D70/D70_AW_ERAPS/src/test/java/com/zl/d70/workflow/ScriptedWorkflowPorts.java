package com.zl.d70.workflow;

import com.zl.d70.access.AuthContext;
import com.zl.d70.access.AuthRole;
import com.zl.d70.access.PermissionScope;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 可编程端口实现（<b>非测试类</b>，不带 Test 后缀，surefire 不当用例）。
 *
 * <p>本件只负责「按脚本给出既有服务的返回」并<b>记录调用序列</b>。记录序列是关键：
 * 边界断言（「缺身份时检索与建单一次都不该发生」）不能靠肉眼看代码，必须数得出来。
 * 业务判定本身不在这里——引擎走的仍是真实的 {@code TicketCategory} 收敛、
 * 真实的 {@code IdempotencyKeyFactory} 归一与真实的 {@code PermissionScope.derivedFrom}。</p>
 */
final class ScriptedWorkflowPorts implements WorkflowPorts {

    static final AuthContext USER =
            new AuthContext("d70wUser", "D70W", "D70-DEPT-A", Set.of("DEV-A1"), AuthRole.USER);
    static final AuthContext ADMIN =
            new AuthContext("d70wAdmin", "D70W", "D70-DEPT-A", Set.of("*"), AuthRole.ADMIN);
    static final AuthContext OTHER_PRINCIPAL =
            new AuthContext("d70wOther", "D70W-OTHER", "D70-DEPT-B", Set.of("DEV-B9"), AuthRole.USER);

    /** 调用序列（节点名按推进顺序记录，供「未达即零调用」断言）。 */
    final List<String> callOrder = new ArrayList<>();

    WorkflowPorts.PrincipalStatus principalStatus = WorkflowPorts.PrincipalStatus.RESOLVED;
    AuthContext principalContext = USER;
    boolean scopeMatchesPrincipal = true;
    boolean scopeNull = false;
    WorkflowPorts.EvidenceResolution evidence = WorkflowPorts.EvidenceResolution.hit(3, List.of("CHUNK-1"));
    WorkflowPorts.DraftResult draft = new WorkflowPorts.DraftResult(
            WorkflowPorts.WriteVerdict.CREATED, "DR-1", "PENDING_APPROVAL", false, "DERIVED");
    WorkflowPorts.ApprovalResult approval = new WorkflowPorts.ApprovalResult(
            WorkflowPorts.ApprovalVerdict.ALLOWED, "SUCCESS", "AUD-1");

    int principalCalls;
    int scopeCalls;
    int evidenceCalls;
    int draftCalls;
    int approvalCalls;

    WorkflowPorts.EvidenceQuery lastEvidenceQuery;
    WorkflowPorts.DraftCommand lastDraftCommand;
    WorkflowPorts.ApprovalCommand lastApprovalCommand;
    AuthContext lastEvidencePrincipal;
    AuthContext lastDraftPrincipal;

    @Override
    public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
        principalCalls++;
        callOrder.add("AUTHZ");
        return switch (principalStatus) {
            case RESOLVED -> PrincipalResolution.resolved(principalContext);
            case ANONYMOUS -> PrincipalResolution.anonymous();
            case INVALID -> PrincipalResolution.invalid("TOKEN_EXPIRED");
            case BACKEND_FAIL -> PrincipalResolution.backendFail("PRINCIPAL_SOURCE_UNAVAILABLE");
        };
    }

    @Override
    public PermissionScope scopeOf(AuthContext context) {
        scopeCalls++;
        callOrder.add("SCOPE");
        if (scopeNull) {
            return null;
        }
        // 同主路径复用既有 of()；错主路径刻意用另一主体的域，模拟线程绑定上下文残留。
        return scopeMatchesPrincipal
                ? PermissionScope.of(context, "*")
                : PermissionScope.of(OTHER_PRINCIPAL, "*");
    }

    @Override
    public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
        evidenceCalls++;
        callOrder.add("EVIDENCE");
        this.lastEvidenceQuery = query;
        this.lastEvidencePrincipal = context;
        return evidence;
    }

    @Override
    public DraftResult writeDraft(DraftCommand command, AuthContext context) {
        draftCalls++;
        callOrder.add("RESOLVE");
        this.lastDraftCommand = command;
        this.lastDraftPrincipal = context;
        return draft;
    }

    @Override
    public ApprovalResult decideApproval(ApprovalCommand command) {
        approvalCalls++;
        callOrder.add("APPROVAL");
        this.lastApprovalCommand = command;
        return approval;
    }

    /** 已发生的写副作用调用数（建单＋裁决，边界断言的主尺）。 */
    int sideEffectCalls() {
        return draftCalls + approvalCalls;
    }

    DeviceIssueWorkflow workflow() {
        return new DeviceIssueWorkflow(this, 3600L, 5);
    }

    static WorkflowRequest request(String runId, String faultCode, String requestKey, long epochSecond) {
        return new WorkflowRequest(runId, "DEV-A1", "MODEL-X", faultCode,
                "设备启动后主轴异响，伴随报警码闪烁", requestKey, epochSecond);
    }
}
