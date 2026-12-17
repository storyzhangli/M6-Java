package com.zl.d64.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zl.d64.approval.TicketApprovalService;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 可重复执行条件（节点契约第四栏）的实测。
 *
 * <p>「可重复」在本链上有<b>四层</b>不同含义，必须分开验，否则会用一种口径掩盖另一种错误：</p>
 * <ol>
 *   <li><b>链级</b>：同一幂等锚（runId ＋ 窗口桶）重放复用同一实例，不再产生第二张草稿；</li>
 *   <li><b>读节点</b>：鉴权／分类／风险可任意重放，检索可重放但结果不得作锚；</li>
 *   <li><b>写节点</b>：换锚但同业务键时，重复保护由服务层键承接（第二次是命中不是新写）；</li>
 *   <li><b>生效节点</b>：裁决只在<b>已生效</b>后封死，未生效的拒绝不占名额。</li>
 * </ol>
 */
class WorkflowRepeatExecutionTest {

    private static final long T0 = 1_700_100_000L;

    @Test
    @DisplayName("R-01 鉴权为幂等读：同请求两次推进各调一次身份源，结果一致")
    void authzIsRepeatableRead() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w = ports.workflow();
        WorkflowRun first = w.start(ScriptedWorkflowPorts.request("r-01", "E-401", null, T0), null);
        WorkflowRun second = w.start(ScriptedWorkflowPorts.request("r-01x", "E-401", null, T0), null);
        assertEquals(2, ports.principalCalls, "鉴权可重复执行（只读，不产生写）");
        assertEquals(first.status(), second.status());
        assertEquals(first.outcomeOf(WorkflowNode.AUTHZ), second.outcomeOf(WorkflowNode.AUTHZ));
    }

    @Test
    @DisplayName("R-02 分类候选可重放且容错：同输入两次收敛同值")
    void classifyIsRepeatable() {
        AgentProposal p = new AgentProposal("safety", "  ", null);
        assertEquals(p.categoryOrUnknown(), p.categoryOrUnknown());
        assertEquals(com.zl.d64.device.model.TicketCategory.SAFETY, p.categoryOrUnknown(),
                "候选值收敛须容错（大小写／空白）但不改变语义");
        assertFalse(p.isEmpty());
        assertTrue(AgentProposal.empty().isEmpty());
        assertEquals(com.zl.d64.device.model.TicketCategory.UNKNOWN,
                AgentProposal.empty().categoryOrUnknown());
    }

    @Test
    @DisplayName("R-03 证据检索可重放：两次取数都发生，且写副作用恒 0")
    void evidenceIsRepeatableRead() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w = ports.workflow();
        w.start(ScriptedWorkflowPorts.request("r-03a", "E-401", null, T0), null);
        int firstTopK = ports.lastEvidenceQuery.topK();
        w.start(ScriptedWorkflowPorts.request("r-03b", "E-401", null, T0), null);
        assertEquals(2, ports.evidenceCalls);
        assertEquals(firstTopK, ports.lastEvidenceQuery.topK());
        assertEquals(0, ports.draftCalls, "低风险分支两次取数都不该写");
        assertEquals(0, ports.approvalCalls);
    }

    @Test
    @DisplayName("R-04 风险判级是纯函数：同输入恒同值，且与模型措辞无关")
    void riskGateIsPure() {
        assertEquals(RiskLevel.HIGH, DeviceIssueWorkflow.assessRisk("SAFETY", 9, "S-1"));
        assertEquals(RiskLevel.HIGH, DeviceIssueWorkflow.assessRisk("SAFETY", 0, "NA"));
        assertEquals(RiskLevel.HIGH, DeviceIssueWorkflow.assessRisk("SENSOR", 0, "NA"));
        assertEquals(RiskLevel.MEDIUM, DeviceIssueWorkflow.assessRisk("SENSOR", 0, "E-401"));
        assertEquals(RiskLevel.MEDIUM, DeviceIssueWorkflow.assessRisk("UNKNOWN", 3, "E-401"));
        assertEquals(RiskLevel.LOW, DeviceIssueWorkflow.assessRisk("SENSOR", 3, "E-401"));
        for (int i = 0; i < 20; i++) {
            // 模型只能改候选类别，改不了「命中数＋故障码」两项服务端事实：加命中也翻不了级。
            assertEquals(RiskLevel.HIGH, DeviceIssueWorkflow.assessRisk("SAFETY", i, "E-1"));
        }
    }

    @Test
    @DisplayName("R-05 链级幂等：同锚重放复用同一实例，写端口不被调用第二次")
    void sameAnchorReplayReusesInstance() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        DeviceIssueWorkflow w = ports.workflow();
        WorkflowRequest req = ScriptedWorkflowPorts.request("r-05", null, "RK-DUP-1", T0);
        WorkflowRun first = w.start(req, null);
        WorkflowRun replay = w.start(req, null);
        assertSame(first, replay, "同锚必须复用同一实例，否则前一条的审批入口就丢了");
        assertEquals(1, ports.draftCalls, "同锚重放不得产生第二张草稿");
        assertEquals(1, w.liveRunCount());
        assertEquals(1, w.replayReused());
    }

    @Test
    @DisplayName("R-05b 服务层键幂等：换锚同业务键仍推进，第二次落为命中态")
    void differentAnchorSameBusinessKeyHitsServiceDedup() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        DeviceIssueWorkflow w = ports.workflow();
        w.start(ScriptedWorkflowPorts.request("r-05b-1", null, "RK-DUP-2", T0), null);
        ports.draft = new WorkflowPorts.DraftResult(WorkflowPorts.WriteVerdict.DUPLICATE_HIT,
                "DR-1", "PENDING_APPROVAL", true, "EXPLICIT");
        WorkflowRun second = w.start(ScriptedWorkflowPorts.request("r-05b-2", null, "RK-DUP-2", T0), null);
        assertEquals(2, ports.draftCalls, "不同锚各自推进，重复保护由服务层键承接");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, second.status());
        assertEquals(NodeOutcome.SUSPENDED, second.outcomeOf(WorkflowNode.RESOLVE));
        assertTrue(second.trace().contains("IDEMPOTENT_HIT"), "留痕须能区分新建与命中");
    }

    @Test
    @DisplayName("R-05c 后端故障不占锚位（可重开），业务结论一律复用")
    void backendFailureMayReopenSameAnchor() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w = ports.workflow();
        ports.evidence = WorkflowPorts.EvidenceResolution.backendFail("PG_DOWN");
        WorkflowRequest req = ScriptedWorkflowPorts.request("r-05c", null, null, T0);
        assertEquals(WorkflowStatus.ABORTED_BACKEND, w.start(req, null).status());
        assertEquals(0, ports.draftCalls, "故障轮不得留下写副作用");
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        WorkflowRun retry = w.start(req, null);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, retry.status(),
                "瞬时故障后同锚应可重开，否则一次库抖动就永久占住该 runId");
        assertEquals(1, w.replayReplaced());
    }

    @Test
    @DisplayName("R-06 同实例内写效果已提交：复用既有结果，端口不被调用第二次")
    void committedEffectIsNotRewrittenWithinInstance() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        WorkflowRun run = ports.workflow().start(ScriptedWorkflowPorts.request("r-06", null, "RK-1", T0), null);
        assertEquals(1, ports.draftCalls);
        assertFalse(run.commitEffect(WorkflowNode.RESOLVE, "EXPLICIT|RK-1"),
                "同键复用必须返回 false（已提交）");
        assertTrue(run.hasEffectCommitted(WorkflowNode.RESOLVE));
        assertEquals(1, ports.draftCalls, "同实例重放不产生第二次写");
    }

    @Test
    @DisplayName("R-07 生效节点执行一次即封：已生效后端口不再被调用")
    void approvalIsSingleShotAfterEffect() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        DeviceIssueWorkflow w = ports.workflow();
        WorkflowRun run = w.start(ScriptedWorkflowPorts.request("r-07", null, null, T0), null);
        w.submitApproval(run.instanceId(), "DR-1", TicketApprovalService.ApprovalAction.APPROVE,
                ScriptedWorkflowPorts.ADMIN, T0 + 30);
        assertEquals(1, ports.approvalCalls);
        assertThrows(WorkflowRun.ReplayMismatchException.class, () -> w.submitApproval(
                run.instanceId(), "DR-1", TicketApprovalService.ApprovalAction.APPROVE,
                ScriptedWorkflowPorts.ADMIN, T0 + 60));
        assertEquals(1, ports.approvalCalls);
        assertEquals(RepeatPolicy.SINGLE_SHOT_AFTER_EFFECT,
                NodeContracts.of(WorkflowNode.APPROVAL).repeatPolicy());
    }

    @Test
    @DisplayName("R-08 未生效的拒绝不占名额：换管理员仍可裁决")
    void refusedApprovalIsReplayableUntilItTakesEffect() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        DeviceIssueWorkflow w = ports.workflow();
        WorkflowRun run = w.start(ScriptedWorkflowPorts.request("r-08", null, null, T0), null);
        w.submitApproval(run.instanceId(), "DR-1", TicketApprovalService.ApprovalAction.APPROVE,
                ScriptedWorkflowPorts.USER, T0 + 30);
        assertEquals(0, ports.approvalCalls, "非管理员裁决不该触库");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, run.status());
        w.submitApproval(run.instanceId(), "DR-1", TicketApprovalService.ApprovalAction.APPROVE,
                ScriptedWorkflowPorts.ADMIN, T0 + 40);
        assertEquals(1, ports.approvalCalls, "误操作不得把待办永久封死");
        assertEquals(WorkflowStatus.APPROVED, run.status());
    }

    @Test
    @DisplayName("R-09 装配值直达端口：窗口与取数上限不是硬编码")
    void configurationReachesPorts() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w = new DeviceIssueWorkflow(ports, 900L, 3);
        w.start(ScriptedWorkflowPorts.request("r-09", "E-401", null, 123L), null);
        assertEquals(3, ports.lastEvidenceQuery.topK());
        assertEquals(900L, w.windowSeconds());
        assertEquals(3600L, ports.workflow().windowSeconds(), "另一装配实例互不影响");
    }

    @Test
    @DisplayName("R-10 契约表齐备：六节点各一条契约，四栏非空")
    void contractTableIsComplete() {
        List<NodeContract> all = NodeContracts.all();
        assertEquals(WorkflowNode.values().length, all.size());
        for (NodeContract c : all) {
            assertFalse(c.requiredInputs().isEmpty(), c.node() + " 输入位缺失");
            assertFalse(c.declaredOutputs().isEmpty(), c.node() + " 输出位缺失");
            assertFalse(c.acceptedOutcomes().isEmpty(), c.node() + " 无合法成功出口");
            assertFalse(c.altOutcomes().isEmpty(), c.node() + " 无失败出口");
            assertTrue(c.maxAttempts() > 0, c.node() + " 执行上限须为正");
        }
        assertEquals(5, NodeContracts.edges().size(), "六节点链的边数恒为 5");
        // 写与生效两个位必须有键来源，读位不得声明键来源。
        assertTrue(NodeContracts.of(WorkflowNode.RESOLVE).keySource() != null);
        assertTrue(NodeContracts.of(WorkflowNode.APPROVAL).keySource() != null);
        assertFalse(NodeContracts.of(WorkflowNode.EVIDENCE).repeatPolicy().hasWriteEffect());
        assertTrue(NodeContracts.of(WorkflowNode.APPROVAL).repeatPolicy().hasWriteEffect());
    }

    @Test
    @DisplayName("R-11 并发推进不串线：每线程身份只影响自己那条链")
    void concurrentRunsDoNotMixIdentities() throws Exception {
        Map<String, String> observed = new ConcurrentHashMap<>();
        AtomicInteger draftCalls = new AtomicInteger();
        AtomicBoolean mismatch = new AtomicBoolean(false);
        ThreadLocal<String> current = new ThreadLocal<>();
        WorkflowPorts ports = new WorkflowPorts() {
            @Override
            public PrincipalResolution resolvePrincipal(WorkflowRequest request) {
                return PrincipalResolution.resolved(new com.zl.d64.access.AuthContext(
                        current.get(), "T-" + current.get(), "DEP-" + current.get(),
                        java.util.Set.of("DEV-" + current.get()), com.zl.d64.access.AuthRole.USER));
            }

            @Override
            public com.zl.d64.access.PermissionScope scopeOf(com.zl.d64.access.AuthContext context) {
                return com.zl.d64.access.PermissionScope.of(context, "*");
            }

            @Override
            public EvidenceResolution retrieveEvidence(EvidenceQuery query,
                                                       com.zl.d64.access.AuthContext context) {
                return EvidenceResolution.empty();
            }

            @Override
            public DraftResult writeDraft(DraftCommand command,
                                          com.zl.d64.access.AuthContext context) {
                draftCalls.incrementAndGet();
                observed.put(command.userId(), context.userId());
                if (!command.userId().equals(context.userId())) {
                    mismatch.set(true);
                }
                return new DraftResult(WriteVerdict.CREATED, "DR-" + command.userId(),
                        "PENDING_APPROVAL", false, "DERIVED");
            }

            @Override
            public ApprovalResult decideApproval(ApprovalCommand command) {
                return new ApprovalResult(ApprovalVerdict.ALLOWED, "SUCCESS", "A");
            }
        };
        DeviceIssueWorkflow w = new DeviceIssueWorkflow(ports, 3600L, 5);
        int threads = 16;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> pool = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final String uid = "user-" + i;
            Thread t = new Thread(() -> {
                current.set(uid);
                ready.countDown();
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                w.start(ScriptedWorkflowPorts.request("r-11-" + uid, null, null, T0), null);
                current.remove();
            });
            pool.add(t);
            t.start();
        }
        ready.await();
        go.countDown();
        for (Thread t : pool) {
            t.join(5000L);
        }
        assertFalse(mismatch.get(), "命令里的去重主体必须与当次解析的主体同一");
        assertEquals(threads, draftCalls.get());
        assertEquals(threads, observed.size());
        for (Map.Entry<String, String> e : observed.entrySet()) {
            assertEquals(e.getKey(), e.getValue(), "身份串线：" + e);
        }
        assertEquals(threads, w.liveRunCount(), "并发下实例登记不得互相覆盖");
    }
}
