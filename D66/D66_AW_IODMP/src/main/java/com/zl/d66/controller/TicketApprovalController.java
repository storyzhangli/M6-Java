package com.zl.d66.controller;

import com.zl.d66.access.AccessDeniedException;
import com.zl.d66.access.AccessPolicyService;
import com.zl.d66.access.AuthContext;
import com.zl.d66.approval.TicketApprovalService;
import com.zl.d66.approval.TicketApprovalService.ApprovalAction;
import com.zl.d66.approval.TicketApprovalService.ApprovalOutcome;
import com.zl.d66.approval.TicketApprovalService.ApprovalReceipt;
import com.zl.d66.common.Result;
import com.zl.d66.common.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工单人工裁决入口（本代需求①的唯一 HTTP 落点；端点台账 +2）。
 *
 * <p>两个端点各对应一个终态，语义显式、权限矩阵可逐条登记，
 * 无需在请求体里解析动作枚举（也就没有「动作拼错该按参数错误还是权限错误」的歧义）。</p>
 *
 * <h2>两处必须写明的刻意设计</h2>
 *
 * <p><b>其一：鉴权 fail-closed，与本仓另两个面的口径相反。</b>
 * 既有 {@code TableController} 的 ADMIN 守卫在权限体系未启用（{@code app.access.enabled=false}，
 * 即全仓缺省）时是「取不到策略 Bean 就直接返回、等于跳过校验」——
 * 对读面和表面那是对的：权限体系是渐进启用的设施，未启用时保持既有行为逐字节一致。
 * <b>本端点反向</b>：取不到策略 Bean 即拒绝。理由是需求①的原话是
 * 「审批入口由经过认证的用户触发」——权限体系关着的时候<b>不存在</b>任何已认证用户，
 * 此时放行等于允许匿名改终态，红线直接击穿。
 * 因此本端点在缺省配置下恒拒绝，<b>启用审批能力的前置条件是显式打开 {@code ACCESS_ENABLED=true}</b>；
 * 这是一条部署前提，不是缺陷。</p>
 *
 * <p><b>其二：零请求体。</b>
 * 裁决所需的三样东西全部来自服务端或路径：审批人身份来自认证上下文、
 * 目标草稿来自路径变量、动作来自端点本身。因此本端点<b>没有 DTO</b>，
 * 也就无从夹带 {@code actorId}/{@code userId}/{@code role}/{@code operator} 之类的身份声明字段
 * ——「禁客户端自报身份」这条约束由「根本没有请求体」构造性地满足，
 * 比写一个字段黑名单再靠测试兜要硬得多。裁决理由同样禁由客户端供自由文本：
 * 审计面的 {@code reason_code} 只接受服务端产出的封闭标识。</p>
 *
 * <p>鉴权失败的留痕走 {@link TicketApprovalService#recordAuthDenied}，
 * 独立成事务先提交，再把 {@link AccessDeniedException} 交给统一 advice 折叠成对外码——
 * 越权尝试也必须可归责，否则需求②的「无权审批」场景只能证明拦住了、证明不了记下过。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/ticket/drafts")
public class TicketApprovalController {

    private final ObjectProvider<AccessPolicyService> accessPolicyProvider;
    private final TicketApprovalService approvalService;

    public TicketApprovalController(ObjectProvider<AccessPolicyService> accessPolicyProvider,
                                    TicketApprovalService approvalService) {
        this.accessPolicyProvider = accessPolicyProvider;
        this.approvalService = approvalService;
    }

    /** 判为准：待裁决 → 终态之一（仅管理员，仅一次生效）。 */
    @PostMapping("/{draftId}/approve")
    public ResponseEntity<Result<ApprovalReceipt>> approve(@PathVariable("draftId") String draftId) {
        return decide(draftId, ApprovalAction.APPROVE);
    }

    /** 判为不予：待裁决 → 另一终态（仅管理员，仅一次生效）。 */
    @PostMapping("/{draftId}/reject")
    public ResponseEntity<Result<ApprovalReceipt>> reject(@PathVariable("draftId") String draftId) {
        return decide(draftId, ApprovalAction.REJECT);
    }

    /**
     * 统一受理链：先鉴权（拒绝即留痕上抛），再交服务层做 CAS 与同事务留痕。
     *
     * <p>响应遵循全仓既有契约：HTTP 层统一 200，业务结果由 {@code Result.code} 区分。
     * 唯一例外是审计不可用——它需要让调用方和监控系统一眼分辨，
     * 故由下方局部 handler 折叠为专用码（局部 handler 优先于全局 advice，
     * 否则会被 {@code GlobalExceptionHandler} 的兜底分支吞成通用系统错误码，
     * 使「审计面故障」混进「代码缺陷」，失去报警价值）。</p>
     */
    private ResponseEntity<Result<ApprovalReceipt>> decide(String draftId, ApprovalAction action) {
        if (draftId == null || draftId.isBlank()) {
            return ResponseEntity.ok(Result.fail(ResultCode.PARAM_INVALID.getCode(), "draftId 不可为空"));
        }
        AuthContext actor = requireAdminActor(draftId, action);
        ApprovalOutcome outcome = approvalService.decide(draftId, action, actor);
        if (outcome.allowed()) {
            return ResponseEntity.ok(Result.success(outcome.receipt()));
        }
        log.warn("裁决未生效 draftId={} action={} code={} reason={} actor={}",
                draftId, action.name(), outcome.codeValue(),
                outcome.receipt().reasonCode(), outcome.receipt().actorUserId());
        // 失败同样回传留痕快照：调用方可据 auditId 追查这次拒绝的服务端记录（拒绝也是有权可查的）
        return ResponseEntity.ok(new Result<>(outcome.codeValue(), outcome.code().getMsg(), outcome.receipt()));
    }

    /**
     * 管理员主体校验（fail-closed）：拒绝路径先落审计留痕，再原样上抛交统一 advice 折叠。
     *
     * <p>方法体首两行级即为「取当前主体 → 判管理员」的等价调用（H36 机器锁的判据形状）。</p>
     */
    private AuthContext requireAdminActor(String draftId, ApprovalAction action) {
        AccessPolicyService policy = accessPolicyProvider.getIfAvailable();
        if (policy == null) {
            // 与本仓读面/表面「未启用即跳过」相反的刻意分支：无权限体系即无认证主体，禁放行
            approvalService.recordAuthDenied(draftId, action, null,
                    TicketApprovalService.REASON_CONTEXT_MISSING);
            throw new AccessDeniedException(AccessDeniedException.Reason.CONTEXT_MISSING);
        }
        AuthContext context = null;
        try {
            context = policy.requireCurrent();
            policy.requireAdmin(context);
            return context;
        } catch (AccessDeniedException denied) {
            approvalService.recordAuthDenied(draftId, action, context, denied.reason().name());
            throw denied;
        }
    }

    /**
     * 审计不可用的局部折叠：返回专用码而非通用系统错误码。
     *
     * <p>此时业务流转已随事务回滚，草稿状态未变，故响应语义是「本次裁决作废」，
     * 调用方可安全重试。禁在此回落成功码——那正是需求③要堵死的静默路径。</p>
     */
    @ExceptionHandler(TicketApprovalService.ApprovalAuditUnavailableException.class)
    public ResponseEntity<Result<ApprovalReceipt>> handleAuditUnavailable(
            TicketApprovalService.ApprovalAuditUnavailableException ex) {
        log.error("裁决因审计不可用作废 :: {}", ex.getCause() == null ? "unknown" : ex.getCause().getClass().getName());
        return ResponseEntity.ok(Result.fail(ResultCode.APPROVAL_AUDIT_UNAVAILABLE));
    }
}
