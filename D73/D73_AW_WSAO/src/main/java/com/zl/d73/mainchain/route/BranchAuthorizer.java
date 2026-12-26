package com.zl.d73.mainchain.route;

import com.zl.d73.access.AuthContext;
import com.zl.d73.access.PermissionScope;
import com.zl.d73.mainchain.route.BranchAuthRequirement;
import com.zl.d73.mainchain.route.BusinessBranch;
import com.zl.d73.mainchain.route.RouteFacts;

/**
 * 分支授权闸。
 *
 * <p><b>本类只做「该查哪一维」的编排，不写任何权限规则</b>：全部判定委托既有
 * {@link PermissionScope}（{@code derivedFrom}／{@code deviceVisible}），
 * 类内出现 {@code tenantId().equals(...)}／{@code deviceScopes.contains(...)} 即为守卫尺违规
 * （G-30 钉死）。这不是洁癖——D60 R2 的 P0-2 就是因为设备工具自抄了一遍三段式，
 * 与 {@code PermissionScope#matches} 分家，同一请求在两处可以得到不同结论。</p>
 *
 * <p><b>判定序与失败语义</b>：</p>
 * <ol>
 *   <li>{@link BranchAuthRequirement#NONE}：直接放行——注意这不是「放宽」，而是该分支
 *       不触达任何数据面（澄清与越界拒答），<b>无数据可越权</b>；</li>
 *   <li>身份或权限域缺席 → 拒（fail-closed）。缺鉴权件属配置缺陷，但对外一律给拒绝语义，
 *       不给「未配置」这类可被调用方探测的信息（沿 D66 R2 的 {@code ACCESS_POLICY_ABSENT} 一档）；</li>
 *   <li>权限域与身份不同源 → 拒（防「A 身份 ＋ B 权限域」的错主装配，即 stdio 直调可乘之面）；</li>
 *   <li>给了设备号但不在可见域 → 拒；<b>没给设备号不在这里拒</b>——那是入参缺失，
 *       由 {@code RouteTable} 转澄清，两种结论对外语义不同（一个是「无权」，一个是「请补充」），
 *       合并会让调用方误以为存在该设备。</li>
 * </ol>
 *
 * <p><b>本层不判写面把握度、不判审批</b>：写面门槛在路由表（只接受 {@code HIGH}），
 * 人工裁决在工作流节点（{@code RiskLevel.HIGH → 必审批}）。三层各管一段，任何一层都不越权改判。</p>
 */
public final class BranchAuthorizer {

    /** 身份或权限域缺席。 */
    public static final String REASON_AUTH_ABSENT = "ROUTE_AUTH_ABSENT";
    /** 权限域与身份不同源。 */
    public static final String REASON_NOT_SAME_ORIGIN = "ROUTE_AUTH_NOT_SAME_ORIGIN";
    /** 设备不在调用方可见域。 */
    public static final String REASON_DEVICE_NOT_VISIBLE = "ROUTE_DEVICE_NOT_VISIBLE";
    /** 授权通过。 */
    public static final String REASON_GRANTED = "ROUTE_AUTH_GRANTED";
    /** 无数据面，不需授权判定。 */
    public static final String REASON_NOT_REQUIRED = "ROUTE_AUTH_NOT_REQUIRED";

    /**
     * 授权判定。
     *
     * @param branch 待放行的分支（{@code null} 视为无结论，直接拒）
     * @param auth   服务端身份（{@code null}＝缺席）
     * @param scope  服务端权限域（{@code null}＝缺席）
     * @param facts  路由事实位（只读其设备号位）
     * @return 判定结果（恒非空）
     */
    public AuthorizationVerdict authorize(BusinessBranch branch, AuthContext auth,
                                          PermissionScope scope, RouteFacts facts) {
        if (branch == null) {
            return AuthorizationVerdict.denied(REASON_AUTH_ABSENT);
        }
        BranchAuthRequirement requirement = branch.auth();
        if (requirement == BranchAuthRequirement.NONE) {
            return AuthorizationVerdict.granted(REASON_NOT_REQUIRED);
        }
        if (auth == null || scope == null) {
            return AuthorizationVerdict.denied(REASON_AUTH_ABSENT);
        }
        if (!scope.derivedFrom(auth)) {
            return AuthorizationVerdict.denied(REASON_NOT_SAME_ORIGIN);
        }
        if (requirement.requiresDeviceSerial() && facts != null && facts.hasDeviceSerial()
                && !scope.deviceVisible(facts.deviceSerial())) {
            return AuthorizationVerdict.denied(REASON_DEVICE_NOT_VISIBLE);
        }
        return AuthorizationVerdict.granted(REASON_GRANTED);
    }

    /**
     * 授权判定结果。
     *
     * @param allowed    是否通过
     * @param reasonCode 封闭字面（进演示件与审计，禁自由文本）
     */
    public record AuthorizationVerdict(boolean allowed, String reasonCode) {

        public AuthorizationVerdict {
            if (reasonCode == null || reasonCode.isBlank()) {
                throw new IllegalArgumentException("授权结论必须带原因码");
            }
        }

        static AuthorizationVerdict granted(String reasonCode) {
            return new AuthorizationVerdict(true, reasonCode);
        }

        static AuthorizationVerdict denied(String reasonCode) {
            return new AuthorizationVerdict(false, reasonCode);
        }
    }
}
