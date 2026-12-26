package com.zl.d73.mainchain.route;

import com.zl.d73.mainchain.route.RouteOutcome;
import com.zl.d73.mainchain.route.RouteTarget;

/**
 * 分支授权要求封闭集——「走这条分支需要先证明什么」。
 *
 * <p><b>本集是要求，不是结果</b>。判定结果在 {@link RouteOutcome}，判定实现在
 * {@code BranchAuthorizer}，而真正的规则源仍是既有 {@code PermissionScope}——
 * 本集只做一件事：<b>声明每个分支该调 {@code PermissionScope} 的哪一个既有方法</b>。
 * 这样做的唯一理由是 D60 R2 的 P0-2 教训：同一权限规则在设备工具里自抄了一遍三段式，
 * 与 {@code PermissionScope#matches} 分家，两侧结论可以各说各话。路由层若再写一份布尔式，
 * 就是第三个消费点、第三套结论。</p>
 *
 * <p><b>禁与既有权限矩阵合并计数</b>（线规 §6.3）：本集不新增权限位、不改 {@code AuthRole}、
 * 不改 {@code DocumentScope}/{@code PermissionScope} 字段语义，也不引入新拒绝码
 * （拒绝码仍取 {@code AccessProperties#getDenyCode()} 既有配置值）。</p>
 */
public enum BranchAuthRequirement {

    /**
     * 无授权判定：该分支不触达任何业务数据（澄清面、越界拒答），
     * 因此<b>不需要</b>身份即可执行——这不是放宽，而是「本来就无数据可越权」。
     */
    NONE("无（不触达数据面）", false, false),

    /**
     * 身份与权限域同源：要求服务端 {@code AuthContext} 与 {@code PermissionScope} 同时在场且同源
     * （调 {@code PermissionScope#derivedFrom}），等价于既有租户维硬边界。
     */
    TENANT_SCOPED("需身份与权限域同源", true, false),

    /**
     * 设备可见域：在 {@link #TENANT_SCOPED} 之上追加「目标设备在调用方可见域内」
     * （调 {@code PermissionScope#deviceVisible}，含哨兵语义与请求串不得自证通配的既有约束）。
     */
    DEVICE_VISIBLE("需设备在可见域", true, true),

    /**
     * 写面：本线唯一业务写路径的门槛。判定仍是 {@code derivedFrom}＋非跨租户，
     * <b>额外</b>要求把握度为 {@code HIGH}（见 {@code RouteTable} 的写面行），
     * 且路由层自身绝不落笔——只移交 {@link RouteTarget#WORKFLOW}，由工作流持有草稿与人工裁决。
     */
    WRITE_APPROVAL("需同源身份与人工裁决路径", true, true);

    private final String label;
    private final boolean requiresPrincipal;
    private final boolean requiresDeviceSerial;

    BranchAuthRequirement(String label, boolean requiresPrincipal, boolean requiresDeviceSerial) {
        this.label = label;
        this.requiresPrincipal = requiresPrincipal;
        this.requiresDeviceSerial = requiresDeviceSerial;
    }

    /** 中文要求名（路由表同源取值位）。 */
    public String label() {
        return label;
    }

    /** 是否必须存在服务端身份与权限域（缺席即 fail-closed，禁匿名放行）。 */
    public boolean requiresPrincipal() {
        return requiresPrincipal;
    }

    /** 是否必须给出设备编号（缺失即事实不足，转澄清而不是猜一个设备）。 */
    public boolean requiresDeviceSerial() {
        return requiresDeviceSerial;
    }
}
