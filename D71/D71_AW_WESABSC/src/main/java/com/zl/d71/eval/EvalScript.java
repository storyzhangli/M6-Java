package com.zl.d71.eval;

import com.zl.d71.approval.TicketApprovalService;
import com.zl.d71.mainchain.ChainIntent;
import com.zl.d71.mainchain.ChainPorts;
import com.zl.d71.tool.ToolOutcome;
import com.zl.d71.workflow.WorkflowPorts;

/**
 * 评测案的端口脚本（决定「这一案要让哪个平面以什么结论回应」）。
 *
 * <p><b>全部取值复用既有封闭枚举</b>：{@code ValidationVerdict}/{@code RetrievalVerdict}/
 * {@code AnswerVerdict}/{@code ToolOutcome}/{@code WriteVerdict}/{@code ApprovalVerdict}/
 * {@code ApprovalAction}。本类<b>不新增任何状态字面与错误码</b>（线规 §6.3），
 * 唯一新增的枚举是 {@link ScopeState}——因为「权限域与身份不同源」在生产码里是
 * {@code PermissionScope#derivedFrom} 的<b>返回值</b>，不是一个可注入的状态位，
 * 评测面需要一个显式开关才能造出错主装配。</p>
 *
 * <p>{@code toolTerminal == null} 与 {@code executorWired == false} 是两件不同的事，
 * 刻意不合并：前者是「分支放行、工具被调用、返回了某个在册终态」，后者是
 * 「分支判定要执行但执行面根本没接线」——后者必须落 {@code BLOCKED_UNBOUND}，
 * 若用 null 表达，就会把「未接线」与「未走工具」混成同一观测，正是 D67 裁决
 * W-7 要防的降级。</p>
 *
 * @param validation     阶段 1 结论（含输入违规与身份违约的注入位）
 * @param intent         阶段 2 粗轴结论
 * @param intentSource   阶段 2 结论来源（{@code CANDIDATE} 会把把握度封顶为中等）
 * @param evidence       阶段 3 检索结论
 * @param answer         阶段 4 生成结论
 * @param toolTerminal   业务工具面的在册终态；{@code null}＝本案不走工具面
 * @param executorWired  执行面是否接线（{@code false} 即注入未接线故障）
 * @param draft          建单端口结论
 * @param approval       裁决端口结论
 * @param action         人侧裁决动作；{@code null}＝本案不投递裁决
 * @param approverAdmin  裁决主体是否管理员（非管理员只记策略拒绝、不改终态）
 * @param driveApproval  是否进入审批投递（待审案必须显式声明，否则评测只测到「挂起」半程）
 * @param repeatStart    是否重复启动同锚请求（幂等面）
 * @param repeatApproval 是否重复投递裁决（终态不可逆面）
 * @param scopeState     权限域装配形态
 * @param workflowEntry  工单面是否为本案的直接入口（true＝不经路由放行也要驱动工作流，
 *                       用于工作流面自身的权限与幂等案；此时路由结论属旁证，不参与零副作用判定）
 */
public record EvalScript(ChainPorts.ValidationVerdict validation,
                         ChainIntent intent,
                         ChainPorts.IntentSource intentSource,
                         ChainPorts.RetrievalVerdict evidence,
                         ChainPorts.AnswerVerdict answer,
                         ToolOutcome toolTerminal,
                         boolean executorWired,
                         WorkflowPorts.WriteVerdict draft,
                         WorkflowPorts.ApprovalVerdict approval,
                         TicketApprovalService.ApprovalAction action,
                         boolean approverAdmin,
                         boolean driveApproval,
                         boolean repeatStart,
                         boolean repeatApproval,
                         ScopeState scopeState,
                         boolean workflowEntry) {

    public EvalScript {
        if (validation == null || intent == null || intentSource == null
                || evidence == null || answer == null || draft == null || approval == null
                || scopeState == null) {
            throw new IllegalArgumentException("端口脚本的七个必选结论位不可为空");
        }
        if (driveApproval && action == null) {
            throw new IllegalArgumentException("投递裁决必须给出动作（APPROVE／REJECT），否则是空承诺");
        }
        if (action != null && !driveApproval) {
            throw new IllegalArgumentException("有动作却不投递裁决属于自相矛盾的脚本（禁默认吞掉动作）");
        }
        if (repeatApproval && !driveApproval) {
            throw new IllegalArgumentException("重复投递必须先有一次投递");
        }
    }

    /** 权限域装配形态（本类唯一新增枚举，理由见类注释）。 */
    public enum ScopeState {
        /** 正常：域由当前身份派生（{@code derivedFrom == true}）。 */
        DERIVED,
        /** 域缺失（{@code null}）：工作流面必须拒绝而非按匿名放行。 */
        MISSING,
        /** 错主装配：域属另一主体（线程上下文残留的形态）。 */
        FOREIGN
    }

    /** 直通脚本：校验通过、规则命中、检索命中三条、生成成功、工具成功、执行面已接线。 */
    public static EvalScript passing(ChainIntent intent) {
        return new EvalScript(ChainPorts.ValidationVerdict.OK, intent, ChainPorts.IntentSource.RULE,
                ChainPorts.RetrievalVerdict.HIT, ChainPorts.AnswerVerdict.GENERATED,
                ToolOutcome.SUCCESS, true,
                WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.ALLOWED,
                null, true, false, false, false, ScopeState.DERIVED, false);
    }

    /**
     * 只读工具案：主链在阶段 2 即分流走开，检索与生成都不该发生。
     *
     * <p>结论位取在册的「合法空」形态（{@code EMPTY}／{@code NOT_CONFIGURED}）而不是随便填 HIT，
     * 是为了让「未达」与「达了但空」在观测面上仍可分辨——脚本值只有被端口真正取用时才有意义。</p>
     */
    public static EvalScript toolPath(ChainIntent intent, ToolOutcome toolTerminal) {
        return new EvalScript(ChainPorts.ValidationVerdict.OK, intent, ChainPorts.IntentSource.RULE,
                ChainPorts.RetrievalVerdict.EMPTY, ChainPorts.AnswerVerdict.NOT_CONFIGURED,
                toolTerminal, true,
                WorkflowPorts.WriteVerdict.CREATED, WorkflowPorts.ApprovalVerdict.ALLOWED,
                null, true, false, false, false, ScopeState.DERIVED, false);
    }

    /** 工单草稿案：进入审批投递，裁决动作与主体形态由调用方给定。 */
    public static EvalScript draftPath(TicketApprovalService.ApprovalAction action,
                                       boolean approverAdmin,
                                       WorkflowPorts.WriteVerdict draft,
                                       WorkflowPorts.ApprovalVerdict approval) {
        return new EvalScript(ChainPorts.ValidationVerdict.OK, ChainIntent.TICKET_DRAFT,
                ChainPorts.IntentSource.RULE,
                ChainPorts.RetrievalVerdict.HIT, ChainPorts.AnswerVerdict.GENERATED,
                null, true, draft, approval, action, approverAdmin, action != null, false, false,
                ScopeState.DERIVED, false);
    }

    /** 工单面直接入口案（不经路由放行的工作流自身边界案）。 */
    public static EvalScript workflowEntry(ChainPorts.ValidationVerdict validation,
                                           ScopeState scopeState,
                                           WorkflowPorts.WriteVerdict draft,
                                           TicketApprovalService.ApprovalAction action,
                                           boolean approverAdmin) {
        return new EvalScript(validation, ChainIntent.TICKET_DRAFT, ChainPorts.IntentSource.RULE,
                ChainPorts.RetrievalVerdict.HIT, ChainPorts.AnswerVerdict.GENERATED,
                null, true, draft, WorkflowPorts.ApprovalVerdict.ALLOWED,
                action, approverAdmin, action != null, false, false, scopeState, true);
    }

    /** 复制并替换个别位（避免用例里出现 16 参构造，同时保持封闭类型）。 */
    public EvalScript with(ChainPorts.ValidationVerdict newValidation) {
        return copy(newValidation, intent, intentSource, evidence, answer, toolTerminal, executorWired,
                draft, approval, action, approverAdmin, driveApproval, repeatStart, repeatApproval,
                scopeState, workflowEntry);
    }

    public EvalScript withEvidence(ChainPorts.RetrievalVerdict newEvidence) {
        return copy(validation, intent, intentSource, newEvidence, answer, toolTerminal, executorWired,
                draft, approval, action, approverAdmin, driveApproval, repeatStart, repeatApproval,
                scopeState, workflowEntry);
    }

    public EvalScript withAnswer(ChainPorts.AnswerVerdict newAnswer) {
        return copy(validation, intent, intentSource, evidence, newAnswer, toolTerminal, executorWired,
                draft, approval, action, approverAdmin, driveApproval, repeatStart, repeatApproval,
                scopeState, workflowEntry);
    }

    public EvalScript withIntent(ChainIntent newIntent, ChainPorts.IntentSource newSource) {
        return copy(validation, newIntent, newSource, evidence, answer, toolTerminal, executorWired,
                draft, approval, action, approverAdmin, driveApproval, repeatStart, repeatApproval,
                scopeState, workflowEntry);
    }

    public EvalScript withTool(ToolOutcome newToolTerminal, boolean newWired) {
        return copy(validation, intent, intentSource, evidence, answer, newToolTerminal, newWired,
                draft, approval, action, approverAdmin, driveApproval, repeatStart, repeatApproval,
                scopeState, workflowEntry);
    }

    public EvalScript withScope(ScopeState newScope) {
        return copy(validation, intent, intentSource, evidence, answer, toolTerminal, executorWired,
                draft, approval, action, approverAdmin, driveApproval, repeatStart, repeatApproval,
                newScope, workflowEntry);
    }

    public EvalScript withRepeat(boolean newRepeatStart, boolean newRepeatApproval) {
        return copy(validation, intent, intentSource, evidence, answer, toolTerminal, executorWired,
                draft, approval, action, approverAdmin, driveApproval, newRepeatStart, newRepeatApproval,
                scopeState, workflowEntry);
    }

    public EvalScript withApprover(boolean newAdmin, boolean newDrive) {
        return copy(validation, intent, intentSource, evidence, answer, toolTerminal, executorWired,
                draft, approval, action, newAdmin, newDrive, repeatStart, repeatApproval,
                scopeState, workflowEntry);
    }

    private EvalScript copy(ChainPorts.ValidationVerdict v, ChainIntent i, ChainPorts.IntentSource s,
                            ChainPorts.RetrievalVerdict e, ChainPorts.AnswerVerdict a, ToolOutcome t,
                            boolean w, WorkflowPorts.WriteVerdict d, WorkflowPorts.ApprovalVerdict p,
                            TicketApprovalService.ApprovalAction ac, boolean admin, boolean drive,
                            boolean rs, boolean ra, ScopeState sc, boolean entry) {
        return new EvalScript(v, i, s, e, a, t, w, d, p, ac, admin, drive, rs, ra, sc, entry);
    }

    /**
     * 本案是否注入了一处故障（质量面「故障可见」标准的适用判据）。
     *
     * <p>检索与生成两位<b>只在粗轴为知识问答时才算注入点</b>：工具面分流案的主链本就不触达
     * 检索与生成（阶段 3／4 为 {@code NOT_REACHED}），把它们计入故障注入会让每一个只读案都
     * 触发一条无关的质量判定，掩盖真实故障位。</p>
     */
    public boolean faultInjected() {
        boolean knowledgeAxis = intent == ChainIntent.KNOWLEDGE_QA;
        return validation != ChainPorts.ValidationVerdict.OK
                || (knowledgeAxis && evidence != ChainPorts.RetrievalVerdict.HIT)
                || (knowledgeAxis && answer != ChainPorts.AnswerVerdict.GENERATED)
                || (toolTerminal != null && toolTerminal != ToolOutcome.SUCCESS
                        && toolTerminal != ToolOutcome.EMPTY)
                || !executorWired
                || draft == WorkflowPorts.WriteVerdict.REJECTED
                || draft == WorkflowPorts.WriteVerdict.BACKEND_FAIL
                || approval == WorkflowPorts.ApprovalVerdict.DENIED
                || approval == WorkflowPorts.ApprovalVerdict.BACKEND_FAIL
                || scopeState != ScopeState.DERIVED;
    }
}
