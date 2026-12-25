package com.zl.d72.workflow;

import com.zl.d72.access.AuthContext;
import com.zl.d72.access.PermissionScope;
import com.zl.d72.approval.TicketApprovalService;
import com.zl.d72.workflow.AgentProposal;
import com.zl.d72.workflow.ServiceBackedWorkflowPorts;
import com.zl.d72.workflow.WorkflowRequest;

import java.util.List;

/**
 * 工作流依赖的外部能力端口（鉴权源 / 权限域源 / 证据源 / 草稿落键 / 审批裁决）。
 *
 * <p><b>本接口不是「又一套业务逻辑」</b>：五个方法在生产装配下全部委派给本仓既有实现
 * （见 {@link ServiceBackedWorkflowPorts}：{@code AccessPolicyService} /
 * {@code RagRetrievalService} / {@code TicketDraftService} / {@code TicketApprovalService}），
 * 端口层只做三件事——调用、把结果映射成本链可判定的封闭取值、把异常收敛为显式状态而不外溢。
 * 工作流因此不需要复制权限判定、幂等派生或终态机。</p>
 *
 * <p><b>身份与权限域只能从端口进来，不能从提案进来</b>：凡需要主体的方法都把
 * {@link AuthContext} 作为独立形参，且该实参由 {@link #resolvePrincipal} 的产出提供。
 * {@link AgentProposal} 里没有主体字段，所以「模型自称是管理员」在类型层面不可表达。</p>
 *
 * <p>各方法返回均为<b>封闭枚举 ＋ 原因码</b>形式，禁以 {@code null}/异常表达业务态：
 * 「没查到」「不能查」「查不了」是三种不同结论，混成一个 null 就再也分不出来
 * （沿本线既有「空结果不等于失败」的口径）。</p>
 */
public interface WorkflowPorts {

    // ───────────────────────────── 鉴权端口 ─────────────────────────────

    /** 身份解析结论（禁折叠：缺失 / 无效 / 后端故障是三种可分别计数的结果）。 */
    enum PrincipalStatus {
        /** 解析出完整主体。 */
        RESOLVED,
        /** 完全无凭据（未认证）。 */
        ANONYMOUS,
        /** 有凭据但不可信：主体字段缺失、过期或角色不可识别。 */
        INVALID,
        /** 身份源不可用（依赖故障，须报警，禁按匿名降级放行）。 */
        BACKEND_FAIL
    }

    /**
     * @param status     解析结论
     * @param context    仅 {@link PrincipalStatus#RESOLVED} 时非空
     * @param reasonCode 审计用原因码（仅入内部审计列，<b>禁外泄为对外新错误码</b>）
     */
    record PrincipalResolution(PrincipalStatus status, AuthContext context, String reasonCode) {

        public static PrincipalResolution resolved(AuthContext context) {
            return new PrincipalResolution(PrincipalStatus.RESOLVED, context, null);
        }

        public static PrincipalResolution anonymous() {
            return new PrincipalResolution(PrincipalStatus.ANONYMOUS, null, "NO_CREDENTIAL");
        }

        public static PrincipalResolution invalid(String reason) {
            return new PrincipalResolution(PrincipalStatus.INVALID, null, reason);
        }

        public static PrincipalResolution backendFail(String reason) {
            return new PrincipalResolution(PrincipalStatus.BACKEND_FAIL, null, reason);
        }

        /** 是否可信主体（唯一可继续推进链的形态）。 */
        public boolean isTrusted() {
            return status == PrincipalStatus.RESOLVED && context != null;
        }
    }

    /**
     * 权限域取源。
     *
     * <p><b>为什么把权限域做成端口方法，而不是让引擎自己 {@code PermissionScope.of(ctx)} 现造</b>：
     * 引擎自造再自验会形成<b>同源自证</b>——{@code of(ctx)} 的产物对同一 {@code ctx} 恒满足
     * {@code derivedFrom}，那条「错主绑定」断言永远为真、永远测不到，属于最危险的一类假绿
     * （看起来有安全闸，实际是死代码）。本方法的产出在生产装配下来自
     * {@code AccessPolicyService.currentScope()}，即<b>线程绑定上下文</b>：
     * 线程池复用或直调绕过 Router 时，它可能与刚解析出的主体不同主
     * （正是 D60 R2「stdio 直调身份隔离」那条信任边界在链路的再现），
     * 于是 {@code derivedFrom} 判定具备了真实的拒绝对象。</p>
     */
    // 方法声明统一置于文件末「端口方法」段，此处不重复声明（重复声明即编译失败）。

    // ───────────────────────────── 证据端口 ─────────────────────────────

    /**
     * @param faultCodeNorm 归一后故障码（{@code NA} 表示未知）
     * @param ticketCategory 收敛后类别
     * @param queryText     实际检索词（可为模型候选，但可见域过滤在其后由服务端下推）
     * @param topK          取数上限
     */
    record EvidenceQuery(String faultCodeNorm, String ticketCategory, String queryText, int topK) {
    }

    /** 检索结论。 */
    enum EvidenceStatus {
        /** 有命中。 */
        HIT,
        /** 合法空集（空≠失败）。 */
        EMPTY,
        /** 权限判定显式拒绝（既有检索面无此值，保留给未来的显式拒绝语义，见适配器注记）。 */
        DENIED,
        /** 检索面不可用。 */
        BACKEND_FAIL
    }

    /**
     * @param status   结论
     * @param hitCount 命中条数（风险判定的确定性输入）
     * @param refs     证据引用标识（本代仅作追溯用，不参与路由判定）
     * @param note     降级/拒绝说明（禁含身份与权限域原值）
     */
    record EvidenceResolution(EvidenceStatus status, int hitCount, List<String> refs, String note) {

        public EvidenceResolution {
            refs = List.copyOf(refs);
        }

        public static EvidenceResolution hit(int count, List<String> refs) {
            return new EvidenceResolution(EvidenceStatus.HIT, count, refs, null);
        }

        public static EvidenceResolution empty() {
            return new EvidenceResolution(EvidenceStatus.EMPTY, 0, List.of(), "NO_EVIDENCE");
        }

        public static EvidenceResolution denied() {
            return new EvidenceResolution(EvidenceStatus.DENIED, 0, List.of(), "SCOPE_DENIED");
        }

        public static EvidenceResolution backendFail(String note) {
            return new EvidenceResolution(EvidenceStatus.BACKEND_FAIL, 0, List.of(), note);
        }
    }

    // ───────────────────────────── 草稿端口 ─────────────────────────────

    /**
     * 建单命令。
     *
     * <p>{@code userId} 由引擎从<b>服务端主体</b>填入，与 {@link AgentProposal} 无关；
     * {@code requestKey} 允许为空，为空时由服务端派生键兜住重复（H24）。</p>
     */
    record DraftCommand(String userId,
                        String rawFaultCode,
                        String deviceModel,
                        String symptomSummary,
                        String ticketCategory,
                        String requestKey,
                        long epochSecond) {
    }

    /** 落键结论（{@code DUPLICATE_HIT} 与 {@code CREATED} 必须可分辨：前者是幂等生效的证据）。 */
    enum WriteVerdict {
        /** 新草稿已落。 */
        CREATED,
        /** 同键命中既有草稿（未新建，属幂等生效）。 */
        DUPLICATE_HIT,
        /** 被拒绝：主体/入参不满足建单前提。 */
        REJECTED,
        /** 数据源不可用。 */
        BACKEND_FAIL
    }

    /**
     * @param verdict        落键结论
     * @param draftId        草稿标识（<b>不含</b> draftKey：锚值禁入出参，H24/出参白名单）
     * @param draftStateName 草稿状态字面（映射既有 {@code TicketDraftStatus}，本代不新增取值）
     * @param idempotentHit  是否命中既有键
     * @param keySource      键来源（{@code DERIVED}/{@code EXPLICIT}，取既有常量）
     */
    record DraftResult(WriteVerdict verdict,
                       String draftId,
                       String draftStateName,
                       boolean idempotentHit,
                       String keySource) {
    }

    // ───────────────────────────── 审批端口 ─────────────────────────────

    /**
     * 审批命令（人侧通道）。
     *
     * <p>{@code actor} 必须是服务端解析出的管理员主体；引擎在调用本端口<b>之前</b>
     * 先做 fail-closed 前置检查（无主体或非管理员即拒），使拒绝不产生任何库面副作用。</p>
     */
    record ApprovalCommand(String draftId,
                           TicketApprovalService.ApprovalAction action,
                           AuthContext actor,
                           long epochSecond) {
    }

    /** 裁决结论。 */
    enum ApprovalVerdict {
        /** 裁决受理并生效。 */
        ALLOWED,
        /** 裁决被拒：主体非管理员或不可信。 */
        DENIED,
        /** 状态冲突：已终态或已过期（重复裁决落此，属预期而非故障）。 */
        CONFLICT,
        /** 裁决面不可用（含审计写失败——此时裁决作废）。 */
        BACKEND_FAIL
    }

    /**
     * @param verdict        结论
     * @param resultCodeName 既有 {@code ResultCode} 的<b>字面名</b>（本代不新增码位，只回读既有码）
     * @param auditId        审计标识，可空
     */
    record ApprovalResult(ApprovalVerdict verdict, String resultCodeName, String auditId) {
    }

    // ───────────────────────────── 端口方法 ─────────────────────────────

    /** 解析服务端身份（唯一身份入口）。 */
    PrincipalResolution resolvePrincipal(WorkflowRequest request);

    /** 取该主体的可见域；产出须与 {@code context} 同主，否则引擎拒绝对话推进。 */
    PermissionScope scopeOf(AuthContext context);

    /** 取证据；实现须在取数前下推可见域过滤。 */
    EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context);

    /** 落草稿；重复必须由幂等键兜住，禁由本代新造去重逻辑。 */
    DraftResult writeDraft(DraftCommand command, AuthContext context);

    /** 人工裁决；终态不可逆，重复提交须落 {@link ApprovalVerdict#CONFLICT}。 */
    ApprovalResult decideApproval(ApprovalCommand command);
}
