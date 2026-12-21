package com.zl.d68.mainchain.route;

import com.zl.d68.mainchain.route.RouteCall;
import com.zl.d68.mainchain.route.RouteDecision;
import com.zl.d68.mainchain.route.RouteTarget;

/**
 * 分支执行面端口。
 *
 * <p><b>本接口是路由层与业务能力之间唯一的接触面</b>：路由内核不认识
 * {@code RagRetrievalService}、不认识 {@code ToolContext}、不认识工作流节点，
 * 它只把「已授权的分支结论＋服务端位」交给这里的对应方法，并回收一份可审计的报告。
 * 这样做换来三件可测的事：</p>
 * <ol>
 *   <li><b>拒绝零副作用可被直接断言</b>——替身实现记录每个方法的调用次数，
 *       任何拒绝/澄清/阻断结论都必须是「七路全零或仅澄清一路为 1」，而不是靠读日志猜；</li>
 *   <li><b>未接线可被看见</b>——{@link #supports(BusinessBranch)} 让实现方如实报告
 *       「工具在册但本轮被配置禁用」，路由层据此落 {@link RouteOutcome#BLOCKED_UNBOUND}，
 *       而不是悄悄换个面回答；</li>
 *   <li><b>生产适配件可独立验真</b>——{@code ServiceBackedBranchExecutors} 只做参数装配与
 *       结果归一，不含任何判定逻辑（判定全在内核），因此它可以被 gate 掉而不影响内核覆盖率。</li>
 * </ol>
 *
 * <p>方法粒度按分支而不是按面：设备状态与工单查询同属 {@link RouteTarget#NATIVE_TOOL}，
 * 但一个调 T1、一个调 T3，误路由的代价不同，合并成一个方法就等于放弃了「打到哪个工具」这一观测位。</p>
 */
public interface BranchExecutors {

    /**
     * 该执行面当前是否真能服务此分支（在册但被配置禁用时返回 {@code false}）。
     *
     * <p>默认全支持；生产适配件须如实回读既有禁用位（T3 的 {@code isToolEnabled} 等），
     * <b>禁</b>在此处做权限判断——那是 {@code BranchAuthorizer} 的职责。</p>
     */
    default boolean supports(BusinessBranch branch) {
        return branch != null;
    }

    /** 知识问答：交 D66 确定性主链（检索＋生成）。 */
    RouteExecutionReport knowledgeQa(RouteCall call);

    /** 设备状态（T1）。 */
    RouteExecutionReport deviceStatus(RouteCall call);

    /** 工单查询（T3）。 */
    RouteExecutionReport ticketQuery(RouteCall call);

    /** 备件手册摘录（T4）。 */
    RouteExecutionReport spareManual(RouteCall call);

    /** 备件库存（T5）。 */
    RouteExecutionReport spareStock(RouteCall call);

    /**
     * 工单草稿（写面，移交 D64 工作流）。
     *
     * <p>本方法是路由层<b>唯一</b>可能引发业务副作用的出口；实现方必须只启动工作流实例
     * 并落 {@code PENDING_APPROVAL} 草稿，禁直接触正式建单口（H23/H26 既有冻结语义），
     * 且必须如实回写 {@code sideEffectWritten}——「移交了」与「真写了草稿」不是一个布尔位。</p>
     */
    RouteExecutionReport ticketDraft(RouteCall call);

    /** 澄清追问（无数据触达；问题文本已在决策里定稿，本方法只负责投递与计数）。 */
    RouteExecutionReport clarify(RouteCall call);

    /**
     * 按结论分派（路由层唯一入口）。
     *
     * <p>判定序与内核一致：先分流澄清，再分发放行，其余一律不执行。
     * 澄清态的 {@code branch} 可能仍是业务分支（例如走 T1 却缺设备号），此时必须落
     * {@link #clarify(RouteCall)} 而不是 T1 方法——否则「缺参数」会退化成「带着空参数打工具」，
     * 那是越权面的另一种形态。这条顺序写进接口默认实现，而不是要求每个实现方各自记住。</p>
     */
    default RouteExecutionReport dispatch(RouteCall call) {
        RouteDecision decision = java.util.Objects.requireNonNull(call, "call").decision();
        if (decision.outcome() == RouteOutcome.CLARIFY_REQUIRED) {
            return clarify(call);
        }
        if (!decision.executesBusinessSide()) {
            return RouteExecutionReport.notExecuted(decision);
        }
        return switch (decision.branch()) {
            case KNOWLEDGE_QA -> knowledgeQa(call);
            case DEVICE_STATUS -> deviceStatus(call);
            case TICKET_QUERY -> ticketQuery(call);
            case SPARE_MANUAL -> spareManual(call);
            case SPARE_STOCK -> spareStock(call);
            case TICKET_DRAFT -> ticketDraft(call);
            case CLARIFY -> clarify(call);
            case OUT_OF_SCOPE_REJECT -> throw new IllegalStateException(
                    "越界分支不可能处于放行态: " + decision.reasonCode());
        };
    }
}
