package com.zl.d67.mainchain.route;

import com.zl.d67.access.AuthContext;
import com.zl.d67.access.AuthRole;
import com.zl.d67.access.PermissionScope;

import java.util.Set;

/**
 * 身份与权限域替身池（测试支撑件）。
 *
 * <p>所有组合都<b>显式命名并集中在一处</b>，是为了让越权测试的每一条断言都能说清
 * 「谁的哪一格权限」——散在各测试类里各造一份 {@code AuthContext} 是本线历史上
 * 「同一动作两套结论」的常见起点（跨租户、跨部门、错主装配这三类只有放在一起才看得出没漏）。</p>
 *
 * <p>哨兵位统一取 {@code "*"}，与既有 {@code AccessProperties.wildcardSentinel} 默认值一致；
 * 本代不新增权限位，也不改 {@code PermissionScope} 的代数（线规 §6.3）。</p>
 */
final class BranchTestPrincipals {

    /** 通配哨兵（既有配置默认值）。 */
    static final String SENTINEL = "*";

    private BranchTestPrincipals() {
    }

    /** 普通用户 u-1：租户 t-1／部门 d-1／可见 DEV-1、DEV-2。 */
    static AuthContext user() {
        return new AuthContext("u-1", "t-1", "d-1", Set.of("DEV-1", "DEV-2"), AuthRole.USER);
    }

    /** u-1 的权限域（同源）。 */
    static PermissionScope userScope() {
        return PermissionScope.of(user(), SENTINEL);
    }

    /** 同租户不同用户 u-2：部门 d-2、设备 DEV-3（用于「同租户不同用户」与跨部门拒绝）。 */
    static AuthContext other() {
        return new AuthContext("u-2", "t-1", "d-2", Set.of("DEV-3"), AuthRole.USER);
    }

    /** u-2 的权限域。 */
    static PermissionScope otherScope() {
        return PermissionScope.of(other(), SENTINEL);
    }

    /**
     * 跨租户用户 u-3：租户 t-2，自有可见设备 DEV-7。
     *
     * <p>可见集合<b>不含</b> DEV-1——这正是要测的形态：设备号是否可谈由<b>权限域里的设备集合</b>决定，
     * 路由层不另建「设备↔租户」归属表（那是数据层与 T1 工具既有 {@code WHERE tenant} 过滤的职责）。
     * 若把 DEV-1 放进 u-3 的集合，等于替它预先授予了跨租户可见性，测试就失去意义。</p>
     */
    static AuthContext foreignTenant() {
        return new AuthContext("u-3", "t-2", "d-1", Set.of("DEV-7"), AuthRole.USER);
    }

    /** u-3 的权限域。 */
    static PermissionScope foreignTenantScope() {
        return PermissionScope.of(foreignTenant(), SENTINEL);
    }

    /** 管理员 u-9：租户 t-1 内 bypass 部门与设备（既有代数，不改）。 */
    static AuthContext admin() {
        return new AuthContext("u-9", "t-1", "d-1", Set.of(), AuthRole.ADMIN);
    }

    /** 管理员权限域。 */
    static PermissionScope adminScope() {
        return PermissionScope.of(admin(), SENTINEL);
    }

    /** 设备全可见用户 u-4：授权集合含哨兵字面（既有「集合含 {@code *} ＝全设备可见」语义）。 */
    static AuthContext wide() {
        return new AuthContext("u-4", "t-1", "d-1", Set.of(SENTINEL), AuthRole.USER);
    }

    /** u-4 的权限域。 */
    static PermissionScope wideScope() {
        return PermissionScope.of(wide(), SENTINEL);
    }

    /** 错主装配：身份取 u-1、权限域取 u-2（防「A 身份＋B 权限域」的 stdio 直调面）。 */
    static AuthContext mismatchedAuth() {
        return user();
    }

    /** 与 {@link #mismatchedAuth()} 不同源的权限域。 */
    static PermissionScope mismatchedScope() {
        return otherScope();
    }
}
