package com.zl.d67.tool;

import com.zl.d67.tool.ToolOutcome;

/**
 * ToolContext 受控键常量（D45 toolContextContract 四键冻结 + 登记扩展两键）。
 *
 * <p>值类型纪律：仅 AuthContext / PermissionScope / String / Long 受控类型，禁业务集合裸入；
 * 读取即判型，类型不符 fail-closed（PERMISSION_DENIED 语义）；模型同名键一律忽略；
 * SSE/异步显式快照传递，禁 ThreadLocal。</p>
 *
 * <p><b>D67-CONTRACT-EXT-2 登记</b>：TOOL_CTX_SESSION_ID / TOOL_CTX_CURRENT_MESSAGE 两键为
 * 实现轮新增（均为受控 String 类型，不违反 valueTypes 纪律），理由：T1 数据源=DERIVED 对话投影，
 * 投影重建必须有当轮消息与会话标识输入；D45 四键不含该输入则投影无源。经状态文件与协议登记，
 * 不回改 D45 冻结件。</p>
 */
public final class ToolContextKeys {

    /** 服务端授权上下文（com.zl.d67.access.AuthContext，H2 唯一身份源）。 */
    public static final String TOOL_CTX_AUTH_CONTEXT = "TOOL_CTX_AUTH_CONTEXT";

    /** 链路追踪 ID（String，与 MODEL_CALL 同链）。 */
    public static final String TOOL_CTX_TRACE_ID = "TOOL_CTX_TRACE_ID";

    /** 本次工具执行预算毫秒（Long，来源单一=装配面，禁自造键）。 */
    public static final String TOOL_CTX_DEADLINE_MS = "TOOL_CTX_DEADLINE_MS";

    /**
     * H18 链级总耗时预算剩余毫秒（Long，<b> 新增登记键</b>）。
     *
     * <p>语义：本回合自链起点起<b>尚可消耗</b>的工具墙钟总额，由工具循环侧（{@code RemoteAiChatService}）
     * 每轮递减后下传；缺键=链级闸不启用（保持 D49 行为恒等，禁静默按 0 处理致全拒）。
     * 取值上限由 D45 冻结参数推导：{@code 30000 + 3*8000 + 1*5000 = 59000 <= 60000}（余 1000），
     * 禁改 {@code totalDeadline=60000} 与逐工具 deadlineMs（H18）。剩余≤0 时终态映射
     * {@link ToolOutcome#TIMEOUT} + 5002 族 + WARN {@code CHAIN_BUDGET}（H19，禁造新码）。
     * 经常量键传递，禁自造字符串键；D45 冻结四键与 EXT-2 两键均不回改。</p>
     */
    public static final String TOOL_CTX_CHAIN_DEADLINE_MS = "TOOL_CTX_CHAIN_DEADLINE_MS";

    /** 权限谓词代数（com.zl.d67.access.PermissionScope，第四消费点，R-G4 零新分支）。 */
    public static final String TOOL_CTX_PERMISSION_SCOPE = "TOOL_CTX_PERMISSION_SCOPE";

    /** EXT-2：会话 ID（String，投影重建输入之一）。 */
    public static final String TOOL_CTX_SESSION_ID = "TOOL_CTX_SESSION_ID";

    /** EXT-2：当轮用户消息原文（String，投影重建输入之二；不入审计，仅摘要）。 */
    public static final String TOOL_CTX_CURRENT_MESSAGE = "TOOL_CTX_CURRENT_MESSAGE";

    /**
     * H2 身份禁字段：出现在 toolInput 一律剥离忽略并记 ignoredIdentityKeys，绝不合并。
     *
     * <p><b>D67-CONTRACT-EXT-3 登记</b>：D45 冻结五禁之外追加 {@code ownerId}（R03 归属门禁
     * 语义的模型侧禁入位）与 {@code sessionId}（T3 authzRule「模型参数不含会话指针」的
     * 剥离面强制）——两键均为身份/寻址语义，剥离=忽略纪律不变；不回改 D45 冻结件，
     * <p>原注释指向的 ``d67-protocol.json`` 在本仓从未存在，且其前身 (M4/D54) ``d54-protocol.json`` 内亦无
     * ``schemaSha256`` 键（实测 0 命中）——偏差 D135，2026-12-08 用户裁决后改注释面闭合。</p>
     */
    public static final String[] FORBIDDEN_IDENTITY_FIELDS = {
            "tenantId", "deptId", "deviceScopes", "role", "userId", "ownerId", "sessionId"
    };

    private ToolContextKeys() {
    }
}
