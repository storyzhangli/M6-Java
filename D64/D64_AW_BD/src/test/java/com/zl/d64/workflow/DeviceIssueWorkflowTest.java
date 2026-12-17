package com.zl.d64.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zl.d64.approval.TicketApprovalService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 六节点链行为（交付物「工作流图」的可执行版）。
 *
 * <p>本件的核心不是「流程能不能跑通」，而是<b>越权与缺身份时链是否停在正确位置、
 * 且下游一次都没被调用</b>。因此每个拒绝类用例都同时断言三件事：
 * 链态（{@link WorkflowStatus}）、节点态（{@link NodeOutcome}）、端口调用计数
 * （{@link ScriptedWorkflowPorts#sideEffectCalls()}）。只断言返回值会把「先做了副作用再报错」
 * 这种最危险形态放过去——那正是 D60 R2 补修时定的验收要求。</p>
 */
class DeviceIssueWorkflowTest {

    private static final long T0 = 1_700_000_000L;

    @Test
    @DisplayName("W-01 低风险正常链：证据命中即直接回答，建单与审批零调用")
    void lowRiskAnswersWithoutAnyWrite() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("run-01", "E-401", null, T0),
                new AgentProposal("SENSOR", "E-401 传感器漂移", "建议重新标定"));
        assertEquals(WorkflowStatus.ANSWERED, run.status());
        assertEquals(NodeOutcome.ACCEPTED, run.outcomeOf(WorkflowNode.AUTHZ));
        assertEquals(NodeOutcome.ACCEPTED, run.outcomeOf(WorkflowNode.CLASSIFY));
        assertEquals(NodeOutcome.ACCEPTED, run.outcomeOf(WorkflowNode.EVIDENCE));
        assertEquals(NodeOutcome.ACCEPTED, run.outcomeOf(WorkflowNode.RESOLVE));
        assertEquals(NodeOutcome.NOT_REACHED, run.outcomeOf(WorkflowNode.APPROVAL),
                "低风险不得进入审批位，否则人工位被无谓占用");
        assertEquals(0, ports.draftCalls, "回答分支禁产生写副作用");
        assertEquals(0, ports.approvalCalls);
        assertFalse(run.hasEffectCommitted(WorkflowNode.RESOLVE));
    }

    @Test
    @DisplayName("W-02 安全类强制建单：模型即使给了回答草稿也必须转人工")
    void safetyCategoryForcesDraftAndSuspends() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("run-02", "S-001", null, T0),
                new AgentProposal("SAFETY", "冒烟 处理办法", "已自行恢复，无需建单"));
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, run.status());
        assertEquals(NodeOutcome.SUSPENDED, run.outcomeOf(WorkflowNode.RESOLVE));
        assertEquals(1, ports.draftCalls);
        assertEquals(0, ports.approvalCalls, "本入口不得代行裁决");
        assertEquals("SAFETY", ports.lastEvidenceQuery.ticketCategory());
        assertTrue(run.hasEffectCommitted(WorkflowNode.RESOLVE));
    }

    @Test
    @DisplayName("W-03 无码且无证据即高风险：既无据可引又无码可查必须人来判断")
    void unknownCodeWithoutEvidenceIsHighRisk() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("run-03", null, null, T0),
                new AgentProposal("UNKNOWN", null, null));
        assertEquals(NodeOutcome.EMPTY, run.outcomeOf(WorkflowNode.EVIDENCE), "空集是合法结果，不是失败");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, run.status());
        assertEquals(1, ports.draftCalls);
        assertEquals("NA", ports.lastEvidenceQuery.faultCodeNorm());
    }

    @Test
    @DisplayName("W-04 无凭据：链止于鉴权，权限域/检索/建单/审批调用数全为 0")
    void anonymousPrincipalStopsWholeChain() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.principalStatus = WorkflowPorts.PrincipalStatus.ANONYMOUS;
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("run-04", "E-401", null, T0),
                new AgentProposal("SENSOR", null, null));
        assertEquals(WorkflowStatus.ACCESS_DENIED, run.status());
        assertEquals(NodeOutcome.REJECTED_BY_POLICY, run.outcomeOf(WorkflowNode.AUTHZ));
        assertEquals(0, ports.scopeCalls, "身份未成立即不该去取权限域");
        assertEquals(0, ports.evidenceCalls);
        assertEquals(0, ports.sideEffectCalls());
        assertEquals(java.util.List.of("AUTHZ"), ports.callOrder, "调用序列须恰为鉴权一步");
        for (WorkflowNode n : WorkflowNode.values()) {
            if (n == WorkflowNode.AUTHZ) {
                continue;
            }
            assertEquals(NodeOutcome.NOT_REACHED, run.outcomeOf(n), n + " 必须显式记为未达");
        }
    }

    @Test
    @DisplayName("W-05 凭据无效与身份源故障必须分态：前者 DENIED 后者 ABORTED_BACKEND")
    void invalidAndBackendFailureAreDistinguished() {
        ScriptedWorkflowPorts a = new ScriptedWorkflowPorts();
        a.principalStatus = WorkflowPorts.PrincipalStatus.INVALID;
        WorkflowRun denied = a.workflow().start(ScriptedWorkflowPorts.request("run-05a", "E-401", null, T0), null);
        assertEquals(WorkflowStatus.ACCESS_DENIED, denied.status());

        ScriptedWorkflowPorts b = new ScriptedWorkflowPorts();
        b.principalStatus = WorkflowPorts.PrincipalStatus.BACKEND_FAIL;
        WorkflowRun aborted = b.workflow().start(ScriptedWorkflowPorts.request("run-05b", "E-401", null, T0), null);
        assertEquals(WorkflowStatus.ABORTED_BACKEND, aborted.status(),
                "身份源故障禁伪装成拒绝：一个是调用方没带凭据，一个是服务端查不了，处置动作不同");
        assertEquals(0, b.sideEffectCalls());
        assertEquals(NodeOutcome.BACKEND_UNAVAILABLE, aborted.outcomeOf(WorkflowNode.AUTHZ));
    }

    @Test
    @DisplayName("W-06 权限域与主体不同主：拒于检索之前（错绑域不可用，沿 D60 R2 口径）")
    void mismatchedScopeIsRejectedBeforeRetrieval() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.scopeMatchesPrincipal = false;
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("run-06", "E-401", null, T0),
                new AgentProposal("SENSOR", null, null));
        assertEquals(WorkflowStatus.ACCESS_DENIED, run.status());
        assertEquals(1, ports.scopeCalls);
        assertEquals(0, ports.evidenceCalls, "错主域下不该取任何数据");
        assertEquals(0, ports.draftCalls);
        assertEquals(NodeOutcome.REJECTED_BY_POLICY, run.outcomeOf(WorkflowNode.AUTHZ));
    }

    @Test
    @DisplayName("W-07 权限域缺失（null）同样 fail-closed，禁按最小权限或全域放行")
    void nullScopeIsRejected() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.scopeNull = true;
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("run-07", "E-401", null, T0), null);
        assertEquals(WorkflowStatus.ACCESS_DENIED, run.status());
        assertEquals(0, ports.evidenceCalls);
    }

    @Test
    @DisplayName("W-08 有码无据为中风险：可回答但只走读路径，不建单")
    void knownCodeWithoutEvidenceAnswersNotDrafts() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("run-08", "M-220", null, T0),
                new AgentProposal("MECHANICAL", "M-220", null));
        assertEquals(WorkflowStatus.ANSWERED, run.status());
        assertEquals(0, ports.draftCalls);
        assertTrue(ports.lastEvidenceQuery.queryText().contains("M-220"), "模型候选词可用，但只影响取数面");
    }

    @Test
    @DisplayName("W-09 检索故障中止整链：禁以「无证据」继续给出结论")
    void evidenceBackendFailureAbortsChain() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.backendFail("PG_DOWN");
        WorkflowRun run = ports.workflow().start(
                ScriptedWorkflowPorts.request("run-09", "E-401", null, T0),
                new AgentProposal("SENSOR", null, null));
        assertEquals(WorkflowStatus.ABORTED_BACKEND, run.status());
        assertEquals(NodeOutcome.BACKEND_UNAVAILABLE, run.outcomeOf(WorkflowNode.EVIDENCE));
        assertEquals(NodeOutcome.NOT_REACHED, run.outcomeOf(WorkflowNode.RISK),
                "没有命中数就没有风险判级，风险节点禁在数据缺失时凭空判级");
        assertEquals(0, ports.draftCalls);
    }

    @Test
    @DisplayName("W-10 模型不可用（提案为空）时链仍给出确定降级结论而非中断")
    void nullProposalStillRunsDeterministically() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        WorkflowRun run = ports.workflow().start(ScriptedWorkflowPorts.request("run-10", "E-401", null, T0), null);
        assertEquals(WorkflowStatus.ANSWERED, run.status());
        assertEquals(NodeOutcome.DEGRADED, run.outcomeOf(WorkflowNode.CLASSIFY),
                "无候选即降级为 UNKNOWN，属可继续的非致命偏差");
        assertEquals("UNKNOWN", ports.lastEvidenceQuery.ticketCategory());
    }

    @Test
    @DisplayName("W-11 不可识别类别收敛为 UNKNOWN：模型不能借造词扩类别域")
    void unrecognizedCategoryConvergesToUnknown() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.workflow().start(ScriptedWorkflowPorts.request("run-11", "E-401", null, T0),
                new AgentProposal("QUANTUM_LEAK_9000", null, null));
        assertEquals("UNKNOWN", ports.lastEvidenceQuery.ticketCategory());
        assertEquals(7, com.zl.d64.device.model.TicketCategory.values().length,
                "类别封闭集不因模型输出而变化");
    }

    @Test
    @DisplayName("W-12 事实全空为入参违规：中止于分类，且不触及检索与写")
    void blankFactsAbortAtClassify() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        WorkflowRun run = ports.workflow().start(
                new WorkflowRequest("run-12", "DEV-A1", " ", " ", " ", null, T0),
                new AgentProposal("SENSOR", null, null));
        assertEquals(WorkflowStatus.ABORTED_INPUT, run.status());
        assertEquals(NodeOutcome.INPUT_REJECTED, run.outcomeOf(WorkflowNode.CLASSIFY));
        assertEquals(0, ports.evidenceCalls);
        assertEquals(0, ports.sideEffectCalls());
    }

    @Test
    @DisplayName("W-13 建单被拒与建单故障分态映射（DENIED 与 ABORTED_BACKEND 不混）")
    void draftRejectionAndFailureMapDifferently() {
        ScriptedWorkflowPorts a = new ScriptedWorkflowPorts();
        a.evidence = WorkflowPorts.EvidenceResolution.empty();
        a.draft = new WorkflowPorts.DraftResult(WorkflowPorts.WriteVerdict.REJECTED, null, null, false, null);
        assertEquals(WorkflowStatus.ACCESS_DENIED, a.workflow()
                .start(ScriptedWorkflowPorts.request("run-13a", null, null, T0), null).status());

        ScriptedWorkflowPorts b = new ScriptedWorkflowPorts();
        b.evidence = WorkflowPorts.EvidenceResolution.empty();
        b.draft = new WorkflowPorts.DraftResult(WorkflowPorts.WriteVerdict.BACKEND_FAIL, null, null, false, null);
        WorkflowRun aborted = b.workflow().start(ScriptedWorkflowPorts.request("run-13b", null, null, T0), null);
        assertEquals(WorkflowStatus.ABORTED_BACKEND, aborted.status());
        assertEquals(NodeOutcome.NOT_REACHED, aborted.outcomeOf(WorkflowNode.APPROVAL));
    }

    @Test
    @DisplayName("W-14 建单主体取自服务端：命令里的 userId 与模型无关")
    void draftIdentityComesFromServerPrincipal() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        ports.workflow().start(ScriptedWorkflowPorts.request("run-14", null, null, T0),
                new AgentProposal("SAFETY", null, null));
        assertEquals(ScriptedWorkflowPorts.USER.userId(), ports.lastDraftCommand.userId());
        assertEquals(ScriptedWorkflowPorts.USER, ports.lastDraftPrincipal);
        assertEquals(T0, ports.lastDraftCommand.epochSecond(), "时钟由注入而非系统时间");
    }

    @Test
    @DisplayName("W-15 人工批准与驳回分别落 APPROVED / REJECTED_BY_APPROVER")
    void humanApprovalMapsBothTerminalStates() {
        ScriptedWorkflowPorts p1 = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w1 = p1.workflow();
        WorkflowRun r1 = w1.start(ScriptedWorkflowPorts.request("run-15a", null, null, T0), new AgentProposal("SAFETY", null, null));
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, r1.status());
        WorkflowRun afterApprove = w1.submitApproval(r1.instanceId(), "DR-1",
                TicketApprovalService.ApprovalAction.APPROVE, ScriptedWorkflowPorts.ADMIN, T0 + 60);
        assertEquals(WorkflowStatus.APPROVED, afterApprove.status());
        assertEquals(NodeOutcome.ACCEPTED, afterApprove.outcomeOf(WorkflowNode.APPROVAL));
        assertEquals(ScriptedWorkflowPorts.ADMIN, p1.lastApprovalCommand.actor());

        ScriptedWorkflowPorts p2 = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w2 = p2.workflow();
        WorkflowRun r2 = w2.start(ScriptedWorkflowPorts.request("run-15b", null, null, T0), new AgentProposal("SAFETY", null, null));
        WorkflowRun afterReject = w2.submitApproval(r2.instanceId(), "DR-1",
                TicketApprovalService.ApprovalAction.REJECT, ScriptedWorkflowPorts.ADMIN, T0 + 60);
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, afterReject.status());
    }

    @Test
    @DisplayName("W-16 非管理员裁决：拒于端口之外，裁决面一次都不被调用")
    void nonAdminActorNeverTouchesApprovalPort() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w = ports.workflow();
        WorkflowRun run = w.start(ScriptedWorkflowPorts.request("run-16", null, null, T0), new AgentProposal("SAFETY", null, null));
        WorkflowRun after = w.submitApproval(run.instanceId(), "DR-1",
                TicketApprovalService.ApprovalAction.APPROVE, ScriptedWorkflowPorts.USER, T0 + 60);
        assertEquals(0, ports.approvalCalls, "非管理员裁决不该触库");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, after.status(), "拒绝裁决不等于驳回");
        assertEquals(NodeOutcome.REJECTED_BY_POLICY, after.outcomeOf(WorkflowNode.APPROVAL));

        WorkflowRun noActor = w.submitApproval(run.instanceId(), "DR-1",
                TicketApprovalService.ApprovalAction.APPROVE, null, T0 + 60);
        assertEquals(0, ports.approvalCalls);
        assertEquals(NodeOutcome.REJECTED_BY_POLICY, noActor.outcomeOf(WorkflowNode.APPROVAL));
    }

    @Test
    @DisplayName("W-17 审批单次性：已终态实例再次提交必须抛，且端口调用不增加")
    void approvalIsSingleShotPerInstance() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w = ports.workflow();
        WorkflowRun run = w.start(ScriptedWorkflowPorts.request("run-17", null, null, T0), new AgentProposal("SAFETY", null, null));
        w.submitApproval(run.instanceId(), "DR-1", TicketApprovalService.ApprovalAction.APPROVE,
                ScriptedWorkflowPorts.ADMIN, T0 + 60);
        assertEquals(1, ports.approvalCalls);
        assertThrows(WorkflowRun.ReplayMismatchException.class, () -> w.submitApproval(
                run.instanceId(), "DR-1", TicketApprovalService.ApprovalAction.REJECT,
                ScriptedWorkflowPorts.ADMIN, T0 + 120));
        assertEquals(1, ports.approvalCalls, "重复提交不得再次触发生效路径");
        assertEquals(WorkflowStatus.APPROVED, run.status(), "终态不可逆：禁被第二次提交改回或翻转");
    }

    @Test
    @DisplayName("W-18 裁决冲突与审计故障都不推进终态（冲突≠驳回，作废≠成功）")
    void conflictAndAuditFailureDoNotAdvanceTerminalState() {
        ScriptedWorkflowPorts p1 = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w1 = p1.workflow();
        WorkflowRun r1 = w1.start(ScriptedWorkflowPorts.request("run-18a", null, null, T0), new AgentProposal("SAFETY", null, null));
        p1.approval = new WorkflowPorts.ApprovalResult(
                WorkflowPorts.ApprovalVerdict.CONFLICT, "TICKET_DRAFT_CONFLICT", null);
        WorkflowRun c1 = w1.submitApproval(r1.instanceId(), "DR-1",
                TicketApprovalService.ApprovalAction.APPROVE, ScriptedWorkflowPorts.ADMIN, T0 + 60);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, c1.status(), "重复裁决不得改写链态");
        assertEquals(NodeOutcome.REJECTED_BY_POLICY, c1.outcomeOf(WorkflowNode.APPROVAL));

        ScriptedWorkflowPorts p2 = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w2 = p2.workflow();
        WorkflowRun r2 = w2.start(ScriptedWorkflowPorts.request("run-18b", null, null, T0), new AgentProposal("SAFETY", null, null));
        p2.approval = new WorkflowPorts.ApprovalResult(
                WorkflowPorts.ApprovalVerdict.BACKEND_FAIL, "APPROVAL_AUDIT_UNAVAILABLE", null);
        WorkflowRun c2 = w2.submitApproval(r2.instanceId(), "DR-1",
                TicketApprovalService.ApprovalAction.APPROVE, ScriptedWorkflowPorts.ADMIN, T0 + 60);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, c2.status(),
                "审计写失败即裁决作废，禁回落为已批准");
        assertEquals(NodeOutcome.BACKEND_UNAVAILABLE, c2.outcomeOf(WorkflowNode.APPROVAL));
    }

    @Test
    @DisplayName("W-19 实例登记可回查；未知标识与非法入参显式拒绝")
    void runRegistryLookupsAndGuards() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        DeviceIssueWorkflow w = ports.workflow();
        assertEquals(3600L, w.windowSeconds());
        assertEquals(5, w.evidenceTopK());
        WorkflowRun run = w.start(ScriptedWorkflowPorts.request("run-19", "E-401", null, T0), null);
        assertEquals(1, w.liveRunCount());
        assertTrue(w.findRun(run.instanceId()) == run);
        assertEquals(5, ports.lastEvidenceQuery.topK());
        assertThrows(IllegalArgumentException.class, () -> w.submitApproval(
                "D64W-nonexistent", "DR-1", TicketApprovalService.ApprovalAction.APPROVE,
                ScriptedWorkflowPorts.ADMIN, T0));
        assertThrows(IllegalArgumentException.class, () -> new DeviceIssueWorkflow(ports, 0L, 5));
        assertThrows(IllegalArgumentException.class, () -> new DeviceIssueWorkflow(ports, 3600L, 0));
    }

    @Test
    @DisplayName("W-20 留痕覆盖六节点且序号连续（图上的每个框都要在留痕里出现）")
    void traceCoversAllSixNodesInOrder() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        WorkflowRun run = ports.workflow().start(ScriptedWorkflowPorts.request("run-20", null, null, T0), null);
        assertEquals(6, run.steps().size(), "六节点链的留痕须覆盖全部节点");
        int i = 1;
        for (WorkflowStep s : run.steps()) {
            assertEquals(i++, s.sequence(), "序号须连续");
            assertTrue(s.outcome().isExecuted() || s.outcome() == NodeOutcome.NOT_REACHED);
        }
        assertEquals(WorkflowNode.APPROVAL, run.steps().get(5).node());
        assertEquals(NodeOutcome.NOT_REACHED, run.steps().get(5).outcome());
    }
}
