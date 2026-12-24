package com.zl.d71.mainchain.route;

import com.zl.d71.mainchain.route.BranchAuthRequirement;
import com.zl.d71.mainchain.route.RouteTarget;

/**
 * 路由判定终态封闭集（<b>新轴</b>）。
 *
 * <p>层级归属（线规 §6.3，禁合并计数）：本集既不是工具终态 {@code ToolOutcome}（7 值，冻结）、
 * 不是链结论 {@code ChainVerdict}（19 值，D66）、不是业务码 {@code ResultCode}，也不是 HTTP 状态。
 * 它只回答「路由层此刻做了什么决定」，与上述各轴一一对应关系写在
 * {@code RouteTable#rows()} 的导出里，由测试件交叉核对，<b>不在枚举里互相引用</b>。</p>
 *
 * <p>判定序（自上而下短路，见 {@code BranchRouter#decide}）：
 * 主链前置 → 越界 → 授权 → 执行面接线 → 把握度/入参 → 放行。
 * 这个顺序不是审美选择：<b>越权与越界必须先于澄清被看见</b>——
 * 若把一个跨租户请求判成「信息不足请补充设备号」，等于向调用方证实了该设备存在于系统内，
 * 这是 D60/D62 一路钉死的「不泄漏存在性」口径。</p>
 */
public enum RouteOutcome {

    /**
     * 已放行执行：路由层把请求交给 {@code RouteDecision#target()} 所指执行面，且<b>只交一次</b>。
     * 本值是唯一允许业务副作用的终态。
     */
    DISPATCHED("已放行执行", "ROUTE_DISPATCHED", true, false),

    /**
     * 需澄清：把握度为 LOW、粗/细两轴冲突、写面把握不足或关键入参缺失。
     * 只走 {@link RouteTarget#CLARIFICATION}，数据面调用数必须为 0。
     */
    CLARIFY_REQUIRED("需澄清", "ROUTE_CLARIFY", false, false),

    /**
     * 未授权拒绝：{@link BranchAuthRequirement} 不满足（缺身份、权限域不同源、设备不在可见域）。
     * 拒绝原因是「权限」，但对外语义与既有 {@code denyCode} 一致，本轮不改拒绝码取值。
     */
    DENIED_UNAUTHORIZED("未授权拒绝", "ROUTE_DENIED_UNAUTHORIZED", false, true),

    /**
     * 越界拒绝：命中越界词面或粗轴为 {@code OUT_OF_SCOPE}，落 {@link RouteTarget#NONE}，零触达。
     */
    DENIED_OUT_OF_SCOPE("越界拒答", "ROUTE_DENIED_OUT_OF_SCOPE", false, true),

    /**
     * 执行面未接线阻断：分支在册但对应执行体缺席（未装配、工具被关闭位禁用等）。
     *
     * <p><b>本值存在的理由是禁止静默降级</b>：若把「备件库存面没接线」悄悄改判成「走问答面猜一个」，
     * 用户拿到的是无来源的库存说法，且线上再也看不见接线缺失。沿用 D66 R2-⑥
     * {@code VALIDATION_UNWIRED} 的同一手法：未接线必须是可观测的独立终态。</p>
     */
    BLOCKED_UNBOUND("执行面未接线阻断", "ROUTE_BLOCKED_UNBOUND", false, true),

    /**
     * 主链前置未通过：{@code ChainRun} 已落在入参违规、身份不可信、配置缺失、
     * 可见域拒绝、端口异常、无证据或运维故障类结论上。
     *
     * <p>不变量：<b>路由层永远不能把主链已拒的请求救活</b>。主链是身份与配置的判定现场，
     * 路由只是它的下游分流器；下游越权改判上游结论，等价于绕过鉴权。</p>
     */
    BLOCKED_CHAIN_PRECONDITION("主链前置未通过", "ROUTE_BLOCKED_CHAIN_PRECONDITION", false, true);

    private final String label;
    private final String code;
    private final boolean executesBusinessSide;
    private final boolean refusal;

    RouteOutcome(String label, String code, boolean executesBusinessSide, boolean refusal) {
        this.label = label;
        this.code = code;
        this.executesBusinessSide = executesBusinessSide;
        this.refusal = refusal;
    }

    /** 中文终态名（路由表同源取值位）。 */
    public String label() {
        return label;
    }

    /** 证据用字面码（形如 {@code ROUTE_*}，与既有 reasonCode 字面形状同构，不入任何错误码册）。 */
    public String code() {
        return code;
    }

    /** 是否允许触达业务执行面（仅 {@link #DISPATCHED} 为真）。 */
    public boolean executesBusinessSide() {
        return executesBusinessSide;
    }

    /** 是否属拒绝/阻断族（守卫用：本族成立时执行面调用数必须为 0）。 */
    public boolean isRefusal() {
        return refusal;
    }
}
