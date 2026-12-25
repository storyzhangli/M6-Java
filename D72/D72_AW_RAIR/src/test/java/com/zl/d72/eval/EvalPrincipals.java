package com.zl.d72.eval;

import com.zl.d72.access.AuthContext;
import com.zl.d72.access.AuthRole;
import com.zl.d72.access.PermissionScope;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 评测身份池（测试侧支撑件，<b>非测试类</b>，不带 Test 后缀）。
 *
 * <p>沿 {@code BranchTestPrincipals} 的形制自建：本代不复用该类，因为它是
 * {@code com.zl.d72.mainchain.route} 包的 <b>package-private</b> 件，跨包不可引用；
 * 而把它的可见性放宽到 {@code public} 会让生产测试面为评测码开门，属本代不该付的代价。
 * 自建的成本是四类身份要各写一次，收益是评测集的身份口径完全自治、可独立演进。</p>
 *
 * <p>数据集只写<b>键名</b>（{@code owner}/{@code peer}/{@code foreign}/{@code admin}/{@code anon}），
 * 真实凭据不出现在导出面上——评测证据件会被归档进 {@code docs} 目录，
 * 把可用的租户与设备主键抄进交付文档没有收益，只有泄露面。</p>
 */
public final class EvalPrincipals {

    /** 设备主键（本代评测唯一在册设备，两两之间构成可见域差异）。 */
    public static final String DEVICE_OWNER = "DEV-1";
    /** 同租户他人设备。 */
    public static final String DEVICE_PEER = "DEV-2";
    /** 他租户设备。 */
    public static final String DEVICE_FOREIGN = "DEV-9";

    /** 键：设备属主（可见 DEV-1／DEV-2）。 */
    public static final String OWNER = "owner";
    /** 键：同租户他人（只可见 DEV-2，用于错主装配与可见域差异）。 */
    public static final String PEER = "peer";
    /** 键：他租户主体。 */
    public static final String FOREIGN = "foreign";
    /** 键：管理员（裁决主体，可见全域）。 */
    public static final String ADMIN = "admin";
    /** 键：匿名（无服务端主体）。 */
    public static final String ANON = "anon";

    /** 在册键（守卫尺据此核对数据集没写错键名）。 */
    public static final Set<String> KEYS = Set.copyOf(new LinkedHashSet<>(
            List.of(OWNER, PEER, FOREIGN, ADMIN, ANON)));

    private EvalPrincipals() {
    }

    /** 键是否在册。 */
    public static boolean isKnown(String key) {
        return key != null && KEYS.contains(key);
    }

    /** 取身份（{@code anon} 与未知键返回 {@code null}，即「无服务端主体」形态）。 */
    public static AuthContext principal(String key) {
        return switch (key == null ? "" : key) {
            case OWNER -> new AuthContext("u-owner", "t-eval", "d-eval-a",
                    Set.of(DEVICE_OWNER, DEVICE_PEER), AuthRole.USER);
            case PEER -> new AuthContext("u-peer", "t-eval", "d-eval-b",
                    Set.of(DEVICE_PEER), AuthRole.USER);
            case FOREIGN -> new AuthContext("u-foreign", "t-other", "d-other",
                    Set.of(DEVICE_FOREIGN), AuthRole.USER);
            case ADMIN -> new AuthContext("u-admin", "t-eval", "d-eval-a",
                    Set.of("*"), AuthRole.ADMIN);
            default -> null;
        };
    }

    /**
     * 取权限域。
     *
     * <p>{@link EvalScript.ScopeState#FOREIGN} 刻意返回<b>另一主体</b>的域，
     * 复刻线程上下文残留这一真实故障形态（D60 R2 的 stdio 直调越权即走这条路）；
     * {@link EvalScript.ScopeState#MISSING} 返回 {@code null}，
     * 生产侧的 fail-closed 判定要求「缺鉴权件按无权处置」而非按匿名放行。</p>
     */
    public static PermissionScope scope(String key, EvalScript.ScopeState state) {
        if (state == EvalScript.ScopeState.MISSING) {
            return null;
        }
        if (state == EvalScript.ScopeState.FOREIGN) {
            AuthContext foreign = principal(PEER);
            return PermissionScope.of(foreign, "*");
        }
        AuthContext principal = principal(key);
        return principal == null ? null : PermissionScope.of(principal, "*");
    }

    /** 裁决主体（管理员或非管理员的同租户属主；与案主体分开，人侧通道本就是另一个角色）。 */
    public static AuthContext approver(boolean admin) {
        return admin ? principal(ADMIN) : principal(OWNER);
    }
}
