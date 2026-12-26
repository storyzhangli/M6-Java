package com.zl.d73.wftrace;

import com.zl.d73.access.AuthContext;
import com.zl.d73.access.AuthRole;
import com.zl.d73.access.PermissionScope;
import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * 观测层测试夹具（零 {@code @Test}）。
 *
 * <p>夹具里的每个「敏感哨兵值」都是刻意写成可搜索字符串的：
 * 一旦轨迹导出里出现其中任何一个，脱敏类用例立刻红。
 * 哨兵命名带 {@code SECRET} 段，是为了在排错时能一眼看出「这是泄漏，不是巧合」。</p>
 */
public final class WfTraceFixtures {

    /** 合法 traceId（形状过闸门）。 */
    public static final String TRACE = "d73-wftrace-0001";

    /** 合法实例锚。 */
    public static final String INSTANCE = "DEMO-D73-INST-01";

    public static final String USER_ID = "U-SECRET-77";
    public static final String TENANT_ID = "T-SECRET-T1";
    public static final String DEPT_ID = "D-SECRET-D9";
    public static final String DEVICE_SERIAL = "SN-SECRET-DEV-9";
    public static final String DRAFT_ID = "TD-SECRET-42";
    public static final String DRAFT_STATE = "DRAFTING";
    public static final String AUDIT_ID = "AS-SECRET-43";
    public static final String DOC_REF = "DOC-SECRET-9";
    public static final String QUERY_TEXT = "异响 冒烟 secret-query";

    /** 端口抛异常时携带的原文（含连接串与主体，绝不允许进轨迹）。 */
    public static final String LEAK_TEXT =
            "connect timed out jdbc:mysql://10.0.0.8:3306/one_ticket_draft?user=" + USER_ID;

    private WfTraceFixtures() {
    }

    public static AuthContext context() {
        return new AuthContext(USER_ID, TENANT_ID, DEPT_ID,
                Set.of(DEVICE_SERIAL, "SN-DEV-2"), AuthRole.ADMIN);
    }

    public static PermissionScope scope(int deviceCount, boolean admin) {
        java.util.Set<String> devices = new java.util.LinkedHashSet<>();
        for (int i = 0; i < deviceCount; i++) {
            devices.add(i == 0 ? DEVICE_SERIAL : "SN-DEV-" + i);
        }
        return new PermissionScope(TENANT_ID, DEPT_ID, devices, admin, "*");
    }

    public static WorkflowRequest request() {
        return new WorkflowRequest("FLOW|" + INSTANCE, DEVICE_SERIAL, "MX-100", "E-9",
                QUERY_TEXT, null, 1_700_000_000L);
    }

    public static FlowTraceRecorder recorder() {
        return new FlowTraceRecorder(TRACE, INSTANCE, WfTraceBudget.defaults());
    }

    public static FlowTraceRecorder recorder(int maxRecords) {
        return new FlowTraceRecorder(TRACE, INSTANCE, new WfTraceBudget(maxRecords, 0L));
    }

    /** 固定微秒序列时钟：取尽后停在末值（于是后续步耗时为 0，而不是负数）。 */
    public static LongSupplier clockOf(long... micros) {
        return new LongSupplier() {
            private int index;

            @Override
            public long getAsLong() {
                if (index >= micros.length) {
                    return micros.length == 0 ? 0L : micros[micros.length - 1];
                }
                return micros[index++];
            }
        };
    }

    public static TracingWorkflowPorts wrap(Scripted delegate, FlowTraceRecorder recorder, long... micros) {
        return new TracingWorkflowPorts(delegate, recorder, clockOf(micros));
    }

    /**
     * 可编排端口桩：结论、原值与抛错点全部可调，调用计数供「闸门是否真的没放行」断言。
     *
     * <p>{@code calls} 的键取 {@link TracedStep#portMethod()}，因此桩件的计数面与观测面的步骤名
     * 是同一套字符串——不存在「桩件按方法名计、轨迹按枚举计，两边对不上还各自为真」的空间。</p>
     */
    public static final class Scripted implements WorkflowPorts {

        public PrincipalStatus principalStatus = PrincipalStatus.RESOLVED;
        public String principalReason;
        public EvidenceStatus evidenceStatus = EvidenceStatus.HIT;
        public int hitCount = 3;
        public List<String> refs = List.of(DOC_REF, "DOC-10");
        public String evidenceNote;
        public WriteVerdict writeVerdict = WriteVerdict.CREATED;
        public String keySource = "DERIVED";
        public ApprovalVerdict approvalVerdict = ApprovalVerdict.ALLOWED;
        public String resultCode = "SUCCESS";

        /** 置为某端口方法名即在该端口抛 {@link IllegalStateException}（携带 {@link #LEAK_TEXT}）。 */
        public String throwOn;

        /** 置为 true 则各端口一律返回 null（模拟契约外形态）。 */
        public boolean nullResult;

        private final Map<String, Integer> calls = new LinkedHashMap<>();

        public int calls(TracedStep step) {
            return calls.getOrDefault(step.portMethod(), 0);
        }

        public int totalCalls() {
            int n = 0;
            for (Integer v : calls.values()) {
                n += v;
            }
            return n;
        }

        private void hit(String method) {
            calls.merge(method, 1, Integer::sum);
            if (method.equals(throwOn)) {
                throw new IllegalStateException(LEAK_TEXT);
            }
        }

        @Override
        public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
            hit(TracedStep.PRINCIPAL.portMethod());
            if (nullResult) {
                return null;
            }
            AuthContext ctx = principalStatus == PrincipalStatus.RESOLVED ? context() : null;
            return new PrincipalResolution(principalStatus, ctx, principalReason);
        }

        @Override
        public PermissionScope scopeOf(AuthContext context) {
            hit(TracedStep.SCOPE.portMethod());
            return nullResult ? null : scope(2, true);
        }

        @Override
        public EvidenceResolution retrieveEvidence(EvidenceQuery query, AuthContext context) {
            hit(TracedStep.EVIDENCE.portMethod());
            if (nullResult) {
                return null;
            }
            return new EvidenceResolution(evidenceStatus, evidenceStatus == EvidenceStatus.HIT ? hitCount : 0,
                    evidenceStatus == EvidenceStatus.HIT ? refs : List.of(), evidenceNote);
        }

        @Override
        public DraftResult writeDraft(DraftCommand command, AuthContext context) {
            hit(TracedStep.DRAFT.portMethod());
            if (nullResult) {
                return null;
            }
            return new DraftResult(writeVerdict, DRAFT_ID, DRAFT_STATE,
                    writeVerdict == WriteVerdict.DUPLICATE_HIT, keySource);
        }

        @Override
        public ApprovalResult decideApproval(ApprovalCommand command) {
            hit(TracedStep.APPROVAL.portMethod());
            if (nullResult) {
                return null;
            }
            return new ApprovalResult(approvalVerdict, resultCode, AUDIT_ID);
        }
    }
}
