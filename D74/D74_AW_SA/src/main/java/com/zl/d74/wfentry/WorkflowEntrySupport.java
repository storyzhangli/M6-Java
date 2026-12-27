package com.zl.d74.wfentry;

import com.zl.d74.access.AccessPolicyService;
import com.zl.d74.access.AuthContext;
import com.zl.d74.access.PermissionScope;
import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.rag.retrieval.RagRetrievalService;
import com.zl.d74.tool.draft.TicketDraftService;
import com.zl.d74.workflow.ServiceBackedWorkflowPorts;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowRequest;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;

/**
 * 工作流入口层的构造单点（配置键唯一声明位 ＋ 生产端口唯一构造位）。
 *
 * <p><b>R3 的责任迁移（决策 D-R3-3）</b>：R2 把「工作流生产端口」的构造放在观测装配层
 * （{@code WfTraceAssemblySupport.productionPorts}）。后果是致命的——观测开关一关，
 * 业务链路连端口都没有，于是「观测关闭时业务必须与接入前一致」这一条根本无法成立。
 * 本件把端口的构造权收回业务侧：<b>端口由入口层给出，观测层只负责包它</b>。</p>
 *
 * <p><b>唯一性仍被尺锁定</b>：全仓 main 侧 {@code new ServiceBackedWorkflowPorts(}
 * 的命中位只有本件（守卫 AS-04），所以「工作流生产端口有几个构造点」这个问题
 * 依然有唯一答案，只是答案换成了业务层的文件。</p>
 *
 * <p><b>缺席即 fail-closed</b>：{@code AccessPolicyService} 带
 * {@code @ConditionalOnProperty(app.access.enabled)}，开发 profile 下本就缺席；
 * 协作者缺席时本件给出显式拒绝端口（五个方法一律 {@code BACKEND_FAIL} ＋ 封闭原因码），
 * 沿用既有「起得来但每次拒」纪律——既不因缺件启动失败，也绝不静默降级成「无鉴权的链路」。</p>
 */
public final class WorkflowEntrySupport {

    /** 配置键前缀（本包唯一声明位，测试与配置件一律引用常量）。 */
    public static final String CONFIG_PREFIX = "app.workflow-entry";

    /** 入口总开关键（缺省装载，见 {@link WorkflowEntryProperties#isDefaultEnabled()}）。 */
    public static final String ENABLED_KEY = CONFIG_PREFIX + ".enabled";

    /** 幂等窗口秒键。 */
    public static final String WINDOW_SECONDS_KEY = CONFIG_PREFIX + ".window-seconds";

    /** 证据取数上限键。 */
    public static final String EVIDENCE_TOP_K_KEY = CONFIG_PREFIX + ".evidence-top-k";

    /** 审计容量键。 */
    public static final String AUDIT_CAPACITY_KEY = CONFIG_PREFIX + ".audit-capacity";

    /** 审计是否落盘键。 */
    public static final String AUDIT_EXPORT_ENABLED_KEY = CONFIG_PREFIX + ".audit-export-enabled";

    /** 审计导出目录键。 */
    public static final String AUDIT_EXPORT_DIR_KEY = CONFIG_PREFIX + ".audit-export-dir";

    /** 审计导出缺省目录（与轨迹导出分目录，避免两类证据互相覆盖同名件）。 */
    public static final String DEFAULT_AUDIT_EXPORT_DIR = "./logs/d74-audit";

    /** 协作者缺席时的封闭原因码（不是业务错误码，不参与 {@code ResultCode} 计数）。 */
    public static final String ACCESS_POLICY_ABSENT = "ACCESS_POLICY_ABSENT";

    /** 其余协作者缺席时的封闭原因码。 */
    public static final String COLLABORATOR_ABSENT = "COLLABORATOR_ABSENT";

    /** 生产端口的 Bean 名（观测层按名注入，禁按类型猜——类型有两个候选：本体与观测壳）。 */
    public static final String PRODUCTION_PORTS_BEAN = "workflowProductionPorts";

    private WorkflowEntrySupport() {
    }

    /**
     * 生产端口构造单点。
     *
     * <p>四个协作者任一缺席即返回 {@link #unavailablePorts(String)}，不猜、不放行。</p>
     */
    public static WorkflowPorts productionPorts(AccessPolicyService accessPolicy,
                                                RagRetrievalService retrievalService,
                                                TicketDraftService ticketDraftService,
                                                TicketApprovalService ticketApprovalService) {
        if (accessPolicy == null) {
            return unavailablePorts(ACCESS_POLICY_ABSENT);
        }
        if (retrievalService == null || ticketDraftService == null || ticketApprovalService == null) {
            return unavailablePorts(COLLABORATOR_ABSENT);
        }
        return new ServiceBackedWorkflowPorts(accessPolicy, retrievalService,
                ticketDraftService, ticketApprovalService);
    }

    /**
     * 缺席形态的端口（五个方法全部显式拒绝）。
     *
     * <p>唯一调用位是 {@link #productionPorts}，因此「谁能造一个拒绝端口」的答案仍是装配层。
     * 由守卫 AS-10 锁定调用点，不靠注释维持。</p>
     */
    public static WorkflowPorts unavailablePorts(String reason) {
        return new UnavailableWorkflowPorts(reason);
    }

    /** 端口是否处于缺席拒绝形态（自证与告警用）。 */
    public static boolean isUnavailable(WorkflowPorts ports) {
        return ports instanceof UnavailableWorkflowPorts;
    }

    /** 导出目录取值（空串回落缺省目录，绝不回落 {@code null}）。 */
    public static Path exportDir(String configured) {
        return Path.of(configured == null || configured.isBlank()
                ? DEFAULT_AUDIT_EXPORT_DIR : configured.trim());
    }

    /** 入口层时钟（唯一时间源；观测层的微秒时钟在 {@code WfTraceAssemblySupport}，两者不混用）。 */
    public static Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * 缺席端口的实现（刻意公开类型、私有语义：类型可见是为了 {@link #isUnavailable} 能判定，
     * 而构造入口只有 {@link #unavailablePorts} 一处）。
     */
    static final class UnavailableWorkflowPorts implements WorkflowPorts {

        private final String reason;

        UnavailableWorkflowPorts(String reason) {
            this.reason = Objects.requireNonNull(reason, "reason");
        }

        /** 缺席原因码（日志与审计用）。 */
        String reason() {
            return reason;
        }

        @Override
        public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
            return PrincipalResolution.backendFail(reason);
        }

        @Override
        public PermissionScope scopeOf(AuthContext context) {
            return null;
        }

        @Override
        public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
            return EvidenceResolution.backendFail(reason);
        }

        @Override
        public DraftResult writeDraft(DraftCommand command, AuthContext context) {
            return new DraftResult(WriteVerdict.BACKEND_FAIL, null, null, false, reason);
        }

        @Override
        public ApprovalResult decideApproval(ApprovalCommand command) {
            return new ApprovalResult(ApprovalVerdict.BACKEND_FAIL, reason, null);
        }
    }
}
