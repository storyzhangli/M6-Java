package com.zl.d72.mainchain;

import com.zl.d72.access.AuthContext;
import com.zl.d72.access.AuthRole;
import com.zl.d72.mainchain.ScriptedChainPorts;
import com.zl.d72.rag.context.ContextAssemblyResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 信任边界测试：缺可信身份与缺必要配置一律 fail-closed，且拒绝路径不留可用主体。
 *
 * <p>本件承接 D60 R2 的两条 P0 到主链上：
 * ①「缺少可信身份或必要配置时不进业务面」——主链的业务面即 RAG 检索与模型生成；
 * ②「统一授权判定」——主链不自造权限判定，身份只能从校验端口进来，
 * 且 {@link ChainPorts.ValidationTicket} 与 {@link ChainPorts.GenerateInput}
 * 的构造期闸门让「带主体但被拒」与「无主体却要生成」两种形态在类型层就装不出来。</p>
 */
class MainChainTrustBoundaryTest {

    private static DeterministicMainChain chain(ScriptedChainPorts ports) {
        AtomicLong counter = new AtomicLong();
        return new DeterministicMainChain(ports, () -> counter.getAndAdd(1_000_000L));
    }

    private static ChainRequest request() {
        return new ChainRequest("chain-t", "session-t", ScriptedChainPorts.QUESTION,
                null, null, null);
    }

    @Test
    @DisplayName("T-01 身份缺失时结论为身份不可信且不触达任何业务面")
    void missingPrincipalIsFailClosed() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .validation(ChainPorts.ValidationTicket.reject(
                        ChainPorts.ValidationVerdict.PRINCIPAL_MISSING, "NO_CREDENTIAL"));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.PRINCIPAL_UNTRUSTED, run.verdict());
        assertEquals("APPROVAL_UNAUTHORIZED", run.verdict().resultCodeName());
        assertFalse(ports.invoked(ChainStage.RAG_RETRIEVE));
        assertFalse(ports.invoked(ChainStage.ANSWER_GENERATE));
    }

    @Test
    @DisplayName("T-02 必要配置缺失同样拒绝，且原因可辨（与身份缺失分家）")
    void missingConfigIsRejectedAndDistinguishable() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .validation(ChainPorts.ValidationTicket.reject(
                        ChainPorts.ValidationVerdict.CONFIG_MISSING, "ACCESS_POLICY_ABSENT"));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.CONFIG_MISSING, run.verdict());
        assertEquals("ACCESS_POLICY_ABSENT", run.traces().get(0).reasonCode());
        assertEquals(1, run.portCallCount());
    }

    @Test
    @DisplayName("T-03 身份源故障按后端不可用记录（不伪装成匿名拒绝）")
    void principalSourceOutageIsBackendOutcome() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .validation(ChainPorts.ValidationTicket.reject(
                        ChainPorts.ValidationVerdict.PRINCIPAL_BACKEND_FAIL, "ACCESS_STORE_UNREACHABLE"));
        ChainRun run = chain(ports).run(request());

        assertEquals(StageOutcome.BACKEND_UNAVAILABLE, run.outcomeOf(ChainStage.INPUT_VALIDATE));
        assertEquals(ChainVerdict.PRINCIPAL_UNTRUSTED, run.verdict());
        assertTrue(run.verdict().isBusinessRejection());
    }

    @Test
    @DisplayName("T-04 服务端主体沿链传递到检索与生成两处")
    void principalFlowsToDownstreamPorts() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath();
        chain(ports).run(request());

        assertSame(ScriptedChainPorts.PRINCIPAL_U1, ports.principalSeenAt(ChainStage.RAG_RETRIEVE));
        assertSame(ScriptedChainPorts.PRINCIPAL_U1, ports.principalSeenAt(ChainStage.ANSWER_GENERATE));
    }

    @Test
    @DisplayName("T-05 OK 结论缺主体无法构造（校验产出的构造期闸门）")
    void okTicketRequiresPrincipal() {
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.ValidationTicket(
                ChainPorts.ValidationVerdict.OK, null, "问题", "NA", 5, null));
    }

    @Test
    @DisplayName("T-06 拒绝结论携带主体无法构造（拒绝路径不留可用身份）")
    void rejectedTicketCannotCarryPrincipal() {
        AuthContext context = new AuthContext("u-9", "t-9", "d-9", Set.of("DEV-9"), AuthRole.USER);
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.ValidationTicket(
                ChainPorts.ValidationVerdict.PRINCIPAL_INVALID, context, "问题", "NA", 5, "X"));
    }

    @Test
    @DisplayName("T-07 自称通过却缺关键字段的校验产出被引擎判为配置不一致")
    void inconsistentOkTicketIsCaughtByEngine() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .validation(new ChainPorts.ValidationTicket(ChainPorts.ValidationVerdict.OK,
                        ScriptedChainPorts.PRINCIPAL_U1, "  ", "NA", 5, null));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.CONFIG_MISSING, run.verdict());
        assertEquals("TICKET_INCONSISTENT", run.traces().get(0).reasonCode());
        assertFalse(ports.invoked(ChainStage.INTENT_CLASSIFY));
    }

    @Test
    @DisplayName("T-08 topK 非正的通过结论同样被拦下")
    void zeroTopKTicketIsCaughtByEngine() {
        ScriptedChainPorts ports = ScriptedChainPorts.happyPath()
                .validation(ChainPorts.ValidationTicket.ok(ScriptedChainPorts.PRINCIPAL_U1,
                        ScriptedChainPorts.QUESTION, "NA", 0));
        ChainRun run = chain(ports).run(request());

        assertEquals(ChainVerdict.CONFIG_MISSING, run.verdict());
        assertFalse(ports.invoked(ChainStage.RAG_RETRIEVE));
    }

    @Test
    @DisplayName("T-09 生成入参无证据上下文无法构造（无证据不调模型的类型化）")
    void generateInputRejectsEmptyContext() {
        ContextAssemblyResult empty = new ContextAssemblyResult();
        assertFalse(empty.hasEvidence());
        assertThrows(IllegalArgumentException.class, () -> new ChainPorts.GenerateInput(
                "问题", empty, ScriptedChainPorts.PRINCIPAL_U1));
        assertThrows(NullPointerException.class, () -> new ChainPorts.GenerateInput(
                "问题", ScriptedChainPorts.evidence(1), null));
    }

    @Test
    @DisplayName("T-10 检索入参 topK 非正无法构造")
    void retrieveInputRejectsNonPositiveTopK() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChainPorts.RetrieveInput("问题", "问题", 0));
    }

    @Test
    @DisplayName("T-11 链入参禁携带身份字段且标识字符域受限")
    void requestShapeIsRestricted() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChainRequest("chain", "sess ion", "问题", null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new ChainRequest("", "sess", "问题", null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new ChainRequest("chain", "sess", "问".repeat(4001), null, null, null));
        assertEquals(2, new ChainRequest("c-1", "s-1", "问题", null, null, null).questionCodePoints());
    }

    @Test
    @DisplayName("T-12 自由文本与身份原值进不了原因码位")
    void reasonCodeRejectsFreeText() {
        assertThrows(IllegalArgumentException.class, () -> ChainPorts.ValidationTicket.reject(
                ChainPorts.ValidationVerdict.CONFIG_MISSING, "身份缺失：u-1 的 tenantId=t-9"));
        assertThrows(IllegalArgumentException.class, () -> ChainPorts.AnswerSlice.of(
                ChainPorts.AnswerVerdict.BACKEND_FAIL, 1L, "read timed out after 30s"));
    }
}
