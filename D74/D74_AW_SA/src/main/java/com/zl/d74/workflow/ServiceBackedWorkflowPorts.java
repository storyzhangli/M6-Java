package com.zl.d74.workflow;

import com.zl.d74.access.AccessDeniedException;
import com.zl.d74.access.AccessPolicyService;
import com.zl.d74.access.AuthContext;
import com.zl.d74.access.AuthContextHolder;
import com.zl.d74.access.PermissionScope;
import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.common.ResultCode;
import com.zl.d74.document.retrieval.dto.SimilarityMatchView;
import com.zl.d74.rag.retrieval.RagRetrievalQuery;
import com.zl.d74.rag.retrieval.RagRetrievalResult;
import com.zl.d74.rag.retrieval.RagRetrievalService;
import com.zl.d74.tool.draft.TicketDraftRecord;
import com.zl.d74.tool.draft.TicketDraftService;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowRequest;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 生产装配实现：把工作流四个端口直接委派给本仓<b>既有</b>服务，不新增任何业务判定。
 *
 * <p>本类存在的意义是给出一个可核对的证据：<b>工作流没有第二套鉴权/检索/建单/审批逻辑</b>。
 * 每个方法体只做三件事——调用既有服务、把既有返回映射成本链的封闭取值、把异常收敛为显式状态。
 * 若本类里出现了权限比较、幂等键拼装或状态流转，即属违规（由
 * {@code WorkflowReuseGuardTest} 以源码扫描锁定：本类禁出现
 * {@code deriveDraftKey}/{@code matches(}/{@code TicketDraftStatus.} 等判定形）。</p>
 *
 * <p><b>装配状态（D74-R1 对账更新）</b>：本类保持无 Spring 注解的普通构造注入形制，
 * 装配位收口在 {@code wfentry.WorkflowEntrySupport#productionPorts}（D73-R3 落地，
 * {@code WorkflowEntryConfiguration} 缺省开态挂 Bean），HTTP 六节点链经
 * {@code wfentry.WorkflowEntryController} 在场可达——即「接缝已上生产路径」而非待裁；
 * 本类不直接挂 {@code @Component} 是有意分层：Bean 生命周期与协作者取用归装配位管，
 * 本类只管映射语义（守卫测试以源码扫描锁定其零判定形）。</p>
 *
 * <p><b>一处必须说清的映射差异</b>：既有 {@code RetrievalStatus} 只有
 * {@code SUCCESS/EMPTY/FAILED} 三值，<b>没有</b>「越权」值——越权在既有面上表现为
 * 可见域过滤先于取数、结果落 {@code EMPTY}。因此本适配器的 {@link EvidenceStatus#DENIED}
 * <b>永不由检索面产生</b>，只保留给未来显式拒绝语义；工作流据此把「零命中」一律按
 * {@code EMPTY} 处理，禁把空集误标为拒绝（否则会把「没有资料」上报成「越权尝试」）。</p>
 */
public final class ServiceBackedWorkflowPorts implements WorkflowPorts {

    private final AccessPolicyService accessPolicy;
    private final RagRetrievalService retrievalService;
    private final TicketDraftService ticketDraftService;
    private final TicketApprovalService ticketApprovalService;

    public ServiceBackedWorkflowPorts(AccessPolicyService accessPolicy,
                                      RagRetrievalService retrievalService,
                                      TicketDraftService ticketDraftService,
                                      TicketApprovalService ticketApprovalService) {
        this.accessPolicy = Objects.requireNonNull(accessPolicy, "accessPolicy");
        this.retrievalService = Objects.requireNonNull(retrievalService, "retrievalService");
        this.ticketDraftService = Objects.requireNonNull(ticketDraftService, "ticketDraftService");
        this.ticketApprovalService = Objects.requireNonNull(ticketApprovalService, "ticketApprovalService");
    }

    /**
     * 身份源：线程上下文有无主体区分「未认证」与「认证但不可信」，
     * 主体字段不完整（无 userId 或无角色）按 {@link PrincipalStatus#INVALID} 处理——
     * 缺字段即拒，禁按最小权限放行。
     */
    @Override
    public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
        try {
            if (AuthContextHolder.currentOrNull() == null) {
                return PrincipalResolution.anonymous();
            }
            AuthContext context = accessPolicy.requireCurrent();
            if (context == null) {
                return PrincipalResolution.anonymous();
            }
            if (context.userId() == null || context.userId().isBlank() || context.role() == null) {
                return PrincipalResolution.invalid("PRINCIPAL_INCOMPLETE");
            }
            return PrincipalResolution.resolved(context);
        } catch (AccessDeniedException ex) {
            return PrincipalResolution.invalid("ACCESS_DENIED");
        } catch (RuntimeException ex) {
            return PrincipalResolution.backendFail("PRINCIPAL_SOURCE_UNAVAILABLE");
        }
    }

    /**
     * 权限域取源：回读既有 {@code AccessPolicyService.currentScope()}（线程绑定上下文派生），
     * 本代不在这里重算可见域，也不按 {@code context} 自造域——自造即同源自证，
     * 使引擎的同源性闸门恒真而成死码（见 {@link WorkflowPorts#scopeOf} 注记）。</p>
     */
    @Override
    public PermissionScope scopeOf(AuthContext context) {
        return context == null ? null : accessPolicy.currentScope();
    }

    /**
     * 证据源：直接调用既有 {@code RagRetrievalService.retrieve(query, authContext)}——
     * 权限过滤在该服务内部下推，本类不重复实现，也不得绕过 {@code authContext} 形参调用单参重载
     * （单参重载不带主体，等于放弃可见域过滤）。
     */
    @Override
    public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
        RagRetrievalResult result = retrievalService.retrieve(
                new RagRetrievalQuery(query.queryText(), query.topK(), null, null, null, null), context);
        if (result == null) {
            return EvidenceResolution.backendFail("RETRIEVAL_NULL_RESULT");
        }
        return switch (result.status()) {
            case SUCCESS -> EvidenceResolution.hit(result.retrievedCount(), refsOf(result));
            case EMPTY -> EvidenceResolution.empty();
            case FAILED -> EvidenceResolution.backendFail(
                    result.failureReason() == null ? "RETRIEVAL_FAILED" : "RETRIEVAL_FAILED");
        };
    }

    /**
     * 草稿落键：整段幂等规则（显式键优先、派生键三段、故障码折叠 NA、窗口桶）
     * 全部由既有 {@code TicketDraftService} 承担，本类只传参并读回结果。
     *
     * <p>去重命中与新建必须可分辨（{@code idempotentHit}），否则审计面看不出幂等是否真的生效。</p>
     */
    @Override
    public DraftResult writeDraft(DraftCommand command, AuthContext context) {
        try {
            TicketDraftRecord record = ticketDraftService.createOrHit(
                    command.userId(),
                    command.rawFaultCode(),
                    command.deviceModel(),
                    command.symptomSummary(),
                    command.ticketCategory(),
                    command.requestKey(),
                    command.epochSecond());
            if (record == null) {
                return new DraftResult(WriteVerdict.BACKEND_FAIL, null, null, false, null);
            }
            return new DraftResult(
                    record.idempotentHit() ? WriteVerdict.DUPLICATE_HIT : WriteVerdict.CREATED,
                    record.draftId(),
                    record.status() == null ? null : record.status().name(),
                    record.idempotentHit(),
                    record.keySource());
        } catch (AccessDeniedException ex) {
            return new DraftResult(WriteVerdict.REJECTED, null, null, false, null);
        } catch (IllegalArgumentException ex) {
            // 入参违反既有校验（如 userId 含控制符、显式键非法）属调用方缺陷，禁伪装成数据源故障。
            return new DraftResult(WriteVerdict.REJECTED, null, null, false, "INVALID_COMMAND");
        } catch (RuntimeException ex) {
            return new DraftResult(WriteVerdict.BACKEND_FAIL, null, null, false, null);
        }
    }

    /**
     * 人工裁决：调用既有 {@code TicketApprovalService.decide(draftId, action, actor, now)}，
     * 时钟由实例注入（非系统当前时间），使时限边界可复现。
     *
     * <p>既有返回是 {@code (allowed, ResultCode, receipt)}；本方法把既有码映射为链层封闭取值，
     * <b>不新增错误码</b>（映射表见方法体，逐字取 {@code ResultCode} 既有常量名）：</p>
     * <ul>
     *   <li>{@code APPROVAL_UNAUTHORIZED} → {@link ApprovalVerdict#DENIED}；</li>
     *   <li>{@code TICKET_DRAFT_CONFLICT / TICKET_DRAFT_EXPIRED / TICKET_DRAFT_NOT_FOUND}
     *       → {@link ApprovalVerdict#CONFLICT}（重复裁决与非法流转同族，既有裁决已定意不分码）；</li>
     *   <li>{@code APPROVAL_AUDIT_UNAVAILABLE} → {@link ApprovalVerdict#BACKEND_FAIL}
     *       （审计写失败即裁决作废，禁回落成功）；</li>
     *   <li>其余非成功码 → {@link ApprovalVerdict#BACKEND_FAIL}（未知即按不可用处理，禁猜成功）。</li>
     * </ul>
     */
    @Override
    public ApprovalResult decideApproval(ApprovalCommand command) {
        try {
            TicketApprovalService.ApprovalOutcome outcome = ticketApprovalService.decide(
                    command.draftId(), command.action(), command.actor(),
                    Instant.ofEpochSecond(command.epochSecond()));
            if (outcome == null) {
                return new ApprovalResult(ApprovalVerdict.BACKEND_FAIL, "NO_OUTCOME", null);
            }
            String codeName = outcome.code() == null ? null : outcome.code().name();
            String auditId = outcome.receipt() == null ? null : outcome.receipt().auditId();
            if (outcome.allowed()) {
                return new ApprovalResult(ApprovalVerdict.ALLOWED, codeName, auditId);
            }
            return new ApprovalResult(verdictOfFailure(outcome.code()), codeName, auditId);
        } catch (AccessDeniedException ex) {
            return new ApprovalResult(ApprovalVerdict.DENIED, ResultCode.APPROVAL_UNAUTHORIZED.name(), null);
        } catch (RuntimeException ex) {
            return new ApprovalResult(ApprovalVerdict.BACKEND_FAIL, null, null);
        }
    }

    private static ApprovalVerdict verdictOfFailure(ResultCode code) {
        if (code == null) {
            return ApprovalVerdict.BACKEND_FAIL;
        }
        return switch (code) {
            case APPROVAL_UNAUTHORIZED -> ApprovalVerdict.DENIED;
            case TICKET_DRAFT_CONFLICT, TICKET_DRAFT_EXPIRED, TICKET_DRAFT_NOT_FOUND -> ApprovalVerdict.CONFLICT;
            case APPROVAL_AUDIT_UNAVAILABLE, SYSTEM_ERROR, DATA_SOURCE_UNAVAILABLE,
                 AI_UNAVAILABLE, AI_CONFIG_ERROR, PARAM_INVALID -> ApprovalVerdict.BACKEND_FAIL;
            case SUCCESS -> ApprovalVerdict.BACKEND_FAIL;
        };
    }

    /** 证据引用标识：取既有命中视图的 chunkId（缺失即不编造，跳过该条）。 */
    private static List<String> refsOf(RagRetrievalResult result) {
        if (result.matches() == null) {
            return List.of();
        }
        return result.matches().stream()
                .filter(Objects::nonNull)
                .map(SimilarityMatchView::getChunkId)
                .filter(Objects::nonNull)
                .filter(v -> !v.isBlank())
                .toList();
    }
}
