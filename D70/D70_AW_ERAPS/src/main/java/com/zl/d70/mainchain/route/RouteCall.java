package com.zl.d70.mainchain.route;

import com.zl.d70.access.AuthContext;
import com.zl.d70.access.PermissionScope;
import com.zl.d70.mainchain.route.RouteDecision;
import com.zl.d70.mainchain.route.RouteFacts;

import java.util.Objects;

/**
 * 一次派发所需的全部服务端位。
 *
 * <p>把 {@link RouteDecision}／{@link RouteFacts}／{@link AuthContext}／{@link PermissionScope}
 * 打成一个不可变载体，是为了让「身份只从服务端来」这一件事<b>在构造期就能被检查</b>：</p>
 * <ul>
 *   <li>放行态（{@code decision.executesBusinessSide()}）必须同时携带身份与权限域，缺一即抛——
 *       这一条把 D60 R2 的 P0-1「缺可信身份或必要配置时 fail-closed」从「运行时会拒」提升到
 *       「根本造不出一个要执行的调用」；</li>
 *   <li>拒绝/澄清态允许身份缺席（本来就不触达数据面），但同样<b>不接受</b>调用方塞进来的
 *       自证字段——{@link AuthContext} 只能由服务端 {@code AccessPolicyService} 产出，
 *       本 record 的字段类型就把这一点钉死（不是 {@code String userId}，不是 {@code Map}）。</li>
 * </ul>
 *
 * <p>身份与权限域在此只是<b>透传位</b>：路由层的授权判定已经在上游完成，
 * 这里带下去是给执行体（原生工具需要 D45 受控 {@code ToolContext} 七键）使用的，
 * 执行体内部的二次判定沿各工具既有实现，路由层不代答、不放宽。</p>
 */
public record RouteCall(RouteDecision decision,
                        RouteFacts facts,
                        AuthContext auth,
                        PermissionScope scope) {

    public RouteCall {
        Objects.requireNonNull(decision, "decision");
        Objects.requireNonNull(facts, "facts");
        if (decision.executesBusinessSide() && (auth == null || scope == null)) {
            throw new IllegalArgumentException("放行态必须携带服务端身份与权限域（fail-closed）: branch="
                    + decision.branch());
        }
        if (scope != null && auth != null && !scope.derivedFrom(auth)) {
            throw new IllegalArgumentException("权限域与身份不同源，禁构造调用（错主装配）: branch="
                    + decision.branch());
        }
    }

    /** 拒绝/澄清态调用（身份可缺席）。 */
    public static RouteCall ofRefusal(RouteDecision decision, RouteFacts facts,
                                      AuthContext auth, PermissionScope scope) {
        return new RouteCall(decision, facts, auth, scope);
    }

    /** 放行态调用（身份与权限域强制在场）。 */
    public static RouteCall ofDispatch(RouteDecision decision, RouteFacts facts,
                                       AuthContext auth, PermissionScope scope) {
        return new RouteCall(decision, facts, auth, scope);
    }

    /** 单行导出（演示与审计同源）。 */
    public String line() {
        return decision.line() + "|user=" + (auth == null ? "-" : auth.userId())
                + "|tenant=" + (scope == null ? "-" : scope.tenantId());
    }
}
