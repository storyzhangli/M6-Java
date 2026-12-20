package com.zl.d67.mcp;

import com.zl.d67.access.AccessProperties;
import com.zl.d67.access.AuthContext;
import com.zl.d67.access.PermissionScope;

/**
 * 代际归属：M5-Java /「暴露设备查询 MCP Tool」（2026-12）。
 * 判据来源：任务书 §3.3 通道①（装配时绑定）、§8.1（值容器，无逻辑/无读取/无判定）、DoD-4/KP105。
 *
 * <p><b>本容器存在的唯一理由</b>：MCP handler 运行在 SDK 的 Reactor/调度线程，而本仓
 * {@code AuthContextHolder} 的载体是 <b>Servlet 请求属性</b>（非 ThreadLocal），在 MCP 线程上
 * 调用它必然取不到上下文（F-17/D56 实证同族）。因此身份必须由<b>宿主在装配时带外给出</b>，
 * handler 只闭包持有本快照——模型传入的任何身份一律不在此列（那是 {@code arguments}，
 * 由既有 {@code ToolExecutionService} 的七禁剥离面处理，本容器绝不参与）。</p>
 *
 * <p><b>为什么是 record</b>：跨线程传递的前提是不可变（AuthContext 类注释同口径：
 * 「可在请求线程内捕获快照后显式传递给异步闭包」）。可变载体等于给下代留一个
 * "装配后被改写身份"的口子。</p>
 *
 * <p><b>字段可空语义（与 {@code ToolExecutionService#controlledContext} 完全对齐）</b>：
 * {@code auth}/{@code scope} 为 null 时对应键<b>不落</b>受控上下文；在
 * {@code app.access.enabled=true} 下由执行体既有 fail-closed（DeviceStatusTool:74-77）
 * 自然产出 DENIED 4030——本代<b>禁止</b>在 MCP 侧另写"缺身份即拒绝"分支（DoD-1）。</p>
 *
 * @param auth           服务端授权上下文（null=无绑定，走既有 fail-closed）
 * @param scope          权限谓词代数（只应由 {@link #of} 从 auth 推导；null 同上）
 * @param traceId        审计链标识（装配路径必给值；null 时委派件按 mcp-摘要回落，禁拼身份明文）
 * @param deadlineMs     单工具预算毫秒（null=回落 catalog 冻结 5000，禁自造默认）
 * @param sessionId      投影重建输入之一（EXT-2 受控键；null 不落键）
 * @param currentMessage 当轮用户消息原文（EXT-2 受控键；null 不落键）
 */
public record McpPrincipalBinding(AuthContext auth,
                                  PermissionScope scope,
                                  String traceId,
                                  Long deadlineMs,
                                  String sessionId,
                                  String currentMessage) {

    /**
     * 绑定唯一推导工厂：{@code PermissionScope} 一律经既有代数工厂 {@code PermissionScope.of}
     * 从 {@code AuthContext} 派生（身份源单一，H2/R-G4 零新写代数分支）——
     * 任务书 §4.5 明令 MCP 侧禁手拼 scope 字面构造。
     *
     * @param auth            服务端解析出的身份（可为 null=无绑定演示）
     * @param accessProperties 既有授权配置（wildcardSentinel 唯一来源，禁字面 '*'）
     */
    public static McpPrincipalBinding of(AuthContext auth, AccessProperties accessProperties,
                                         String traceId, Long deadlineMs,
                                         String sessionId, String currentMessage) {
        PermissionScope scope = auth == null ? null
                : PermissionScope.of(auth, accessProperties.getWildcardSentinel());
        return new McpPrincipalBinding(auth, scope, traceId, deadlineMs, sessionId, currentMessage);
    }

    /**
     * 装配自洽性判定（R2 P1-1 的 stdio 侧尺）：{@code auth} 与 {@code scope} 是否同一主体。
     *
     * <p>经 {@link #of} 装配的实例恒自洽（scope 由同一 auth 派生），故本判定<b>不改变正常路径</b>；
     * 它拦的是绕过 {@code #of} 直接构造 record 的两类错配形态——有身份无权限域（{@code auth!=null
     * & & scope==null}），以及「A 的身份 ＋ B 的权限域」。后者一旦放行，工具就会以 B 的可见集
     * 回答 A 的请求，属静默越权（D239 同族，但发生在通道①）。</p>
     *
     * <p>{@code auth==null}（无绑定演示形态）回 {@code true} 而非拒绝：该形态交由既有执行体
     * fail-closed（{@code DeviceStatusTool:74-77}）产出 DENIED，本容器不重复判定、不在此造分支。</p>
     *
     * <p>比对规则<b>不落在本件</b>——委托 {@code PermissionScope#derivedFrom}，保持谓词代数单源。</p>
     */
    public boolean isSelfConsistent() {
        if (auth == null) {
            return true;
        }
        return scope != null && scope.derivedFrom(auth);
    }
}
