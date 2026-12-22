package com.zl.d69.mcp;

import com.zl.d69.access.AccessTokenHasher;
import com.zl.d69.access.AuthContext;
import com.zl.d69.mcp.McpLocalProperties;
import com.zl.d69.mcp.McpPrincipalBinding;

/**
 * 绑定身份 ↔ 对话身份一致性比对器（需求①主增量 C11，修 D239）。
 *
 * <p><b>一句话职责</b>：只回答一个问题——「装配期声明的委派绑定身份」与「本轮对话上下文里
 * 的服务端受控身份」是否为同一主体。本件是<b>纯比对器</b>，不产生终态、不写审计、不做授权判定。</p>
 *
 * <p><b>为什么必须存在（D239 的缺口面）</b>：桥路径的身份在 P2 装配期由
 * {@link McpPrincipalBinding} 钉死（通道①），而 {@code ctx} 内另有一份对话侧受控身份。
 * 两者此前<b>无互证</b>——一旦装配声明的 bind 与实际会话身份错配（多租户宿主复用同一子进程、
 * 或绑定值配错），调用仍会成功，只是"以 A 的身份回答 B 的问题"。这属授权链上的静默错配，
 * 不是可用性缺陷，故既有全链测试全绿也照不出。</p>
 *
 * <p><b>判定形状的三个刻意之处</b>：</p>
 * <ol>
 *   <li><b>无源即跳过，禁自造拒绝</b>——{@code dialog} 或 {@code bound} 缺席、或 bind 三键
 *       仍为空白（默认值）时一律回 {@code null}。缺省恒等（H2）是本代全量零回归的前提：
 *       未声明绑定就谈不上「错配」，此时 P2 侧另有拒启闸在先。</li>
 *   <li><b>只回族别、不回值</b>——返回值仅 {@link #KIND_USER}/{@link #KIND_TENANT} 两个字面，
 *       绝不回身份原文。调用方据此拼诊断串，日志里出现的是摘要而非明文（H88）。</li>
 *       <li><b>判定逻辑不复读治理面</b>——本件不判租户隔离、不判设备可见集，那些仍在
 *       {@code PermissionScope}/{@code DeviceStatusTool} 单点完成（承 D183 装配外移纪律：
 *       同一判定出现两处读点，就是两套结论可以分家的开始）。</li>
 * </ol>
 *
 * <p>义务分布（R2 改判后）：{@code c4} 守运行模式恒等（bean 缺席／{@code enabled=false}
 * 仍跳过，Router 族 10 例零回归同因）；{@code c5/c6} 与 {@code f5/f6} 守生产态拒绝
 * （缺可信身份／缺必要绑定配置 → DENIED 且不进桥）——见测试侧
 * {@code McpPrincipalConsistencyGateTest} 的 c4/c5/c6。</p>
 *
 * <p>代际归属：M5-Java / 「MCP 身份、权限和信任边界」。判据来源：任务书 §6.1（C11 五条件表）、
 * §6.2（诊断双身份摘要）、H88（不落明文）、C16（禁新码，取码责任在调用方）。</p>
 */
public final class McpPrincipalConsistency {

    /** 错配维：用户位不等（只回族别，调用方据此拼诊断串）。 */
    public static final String KIND_USER = "user";

    /** 错配维：租户位不等。用户位全等时才轮到本判定（短路顺序与 §6.1 表逐条对应）。 */
    public static final String KIND_TENANT = "tenant";

    /**
     * 拒绝维（R2 P0-1）：生产安全模式（{@code app.access.enabled=true}）下<b>缺可信对话身份</b>——
     * 受控键不存在、键在而类型不符、或身份主键（userId／tenantId）为空白。
     * 与本类原「无源自跳」纪律分道：缺身份不再视为「无从比较」，而是「无从授权」。
     */
    public static final String KIND_MISSING_IDENTITY = "missing-identity";

    /**
     * 拒绝维（R2 P0-1）：生产安全模式下<b>缺必要绑定配置</b>——绑定段对象缺席，
     * 或 {@code bind-user-id}／{@code bind-tenant-id} 为空白。启用生产授权却未声明绑定主体，
     * 等同于把工具交给一个未指名的租户，必须 fail-closed。
     */
    public static final String KIND_MISSING_BINDING = "missing-binding-config";

    /** 摘要形态前缀，与审计行 {@code callerUser} 同族（u- + SHA-256 十六进制前 12 位）。 */
    public static final String DIGEST_PREFIX = "u-";

    /** 摘要截取长度——与 {@code ToolExecutionService} 审计侧同值，禁两处各自取数。 */
    public static final int DIGEST_LEN = 12;

    /** 无身份时的诊断占位（禁回 {@code null} 字面串，避免与"未脱敏"形态混淆）。 */
    public static final String DIGEST_NULL = "u-null";

    private McpPrincipalConsistency() {
        throw new AssertionError("静态比对器禁实例化");
    }

    /**
     * 同一主体判定——{@link #mismatch} 的布尔视图，供只关心放行/拦截的调用点使用。
     *
     * @param dialog 对话侧服务端受控身份（来自 {@code ctx} 的 {@code TOOL_CTX_AUTH_CONTEXT}）
     * @param bound  装配期声明的绑定段（{@code app.mcp.device-tool.*}）
     * @return 可比对且全等，或无对比源（跳过）时为 {@code true}；仅"确有错配"时为 {@code false}
     */
    public static boolean sameSubject(AuthContext dialog, McpLocalProperties.DeviceTool bound) {
        return mismatch(dialog, bound) == null;
    }

    /**
     * 错配维判定（§6.1 条件表的直接实现）。
     *
     * @return {@link #KIND_USER}／{@link #KIND_TENANT}；<b>无错配或无对比源（须跳过）时回 {@code null}</b>
     */
    public static String mismatch(AuthContext dialog, McpLocalProperties.DeviceTool bound) {
        if (dialog == null || bound == null) {
            // 无源＝跳过，禁自造拒绝（DoD-1：本代不得让原本能通的调用变红）。
            return null;
        }
        String bindUserId = bound.getBindUserId();
        String bindTenantId = bound.getBindTenantId();
        if (bindUserId == null || bindUserId.isBlank()
                || bindTenantId == null || bindTenantId.isBlank()) {
            // 未声明绑定即无「错配」可言；空白值不在此加严（D244 仅登记，加严需另行授权）。
            return null;
        }
        if (!bindUserId.equals(dialog.userId())) {
            return KIND_USER;
        }
        if (!bindTenantId.equals(dialog.tenantId())) {
            return KIND_TENANT;
        }
        return null;
    }

    /**
     * 生产安全模式下的拒绝维判定（R2 P0-1 主尺，fail-closed 语义）。
     *
     * <p>调用前置条件：{@code app.access.enabled=true} 且 {@code AccessProperties}／
     * {@code McpLocalProperties} 两个 bean 均在位——<b>该前置由调用方负责</b>（授权体系整体
     * 未启用/未装配属运行模式，与 HTTP 侧同源不判，见 §6.1 与 R2 补修说明）。本方法只在
     * 「已声明启用生产授权」的域内回答：这一轮有没有可信身份、有没有必要的绑定配置、
     * 两者是否同一主体。</p>
     *
     * <p>判定顺序（短路）：身份 → 配置 → 用户位 → 租户位。任一命中即回对应维，
     * <b>只回族别不回原文</b>（H88）。</p>
     *
     * @param dialog 对话侧服务端受控身份；{@code null} 表示无受控身份源
     * @param bound  装配期声明的绑定段；{@code null} 表示无绑定配置
     * @return {@link #KIND_MISSING_IDENTITY}／{@link #KIND_MISSING_BINDING}／
     *         {@link #KIND_USER}／{@link #KIND_TENANT}；三者齐备且同一主体时回 {@code null}
     */
    public static String refusalKind(AuthContext dialog, McpLocalProperties.DeviceTool bound) {
        if (dialog == null || isBlank(dialog.userId()) || isBlank(dialog.tenantId())) {
            return KIND_MISSING_IDENTITY;
        }
        if (bound == null || isBlank(bound.getBindUserId()) || isBlank(bound.getBindTenantId())) {
            return KIND_MISSING_BINDING;
        }
        if (!bound.getBindUserId().equals(dialog.userId())) {
            return KIND_USER;
        }
        if (!bound.getBindTenantId().equals(dialog.tenantId())) {
            return KIND_TENANT;
        }
        return null;
    }

    /**
     * 对话侧身份摘要（诊断面专用，R2 增）——{@code dialog} 缺席时回 {@link #DIGEST_NULL}，
     * <b>不得</b>让调用方直接 {@code dialog.userId()}（生产态缺身份是合法入参，非异常）。
     */
    public static String dialogDigest(AuthContext dialog) {
        return dialog == null ? DIGEST_NULL : subjectDigest(dialog.userId());
    }

    /** 空白判定与 {@code PermissionScope#isBlank} 同语义（null 或全空格），本件自持以免跨包反向依赖。 */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
    /**
     * 身份摘要（诊断面专用）：{@code u-} + SHA-256(userId) 前 12 位十六进制；无身份回 {@code u-null}。
     *
     * <p>刻意不回原文也不回长度——诊断串要能在多份日志间对齐同一主体，又要满足
     * 「不落明文」（H88）。摘要长度取 12 与既有审计位同值，便于人工串联取证。</p>
     */
    public static String subjectDigest(String userId) {
        if (userId == null) {
            return DIGEST_NULL;
        }
        return DIGEST_PREFIX + AccessTokenHasher.sha256Hex(userId).substring(0, DIGEST_LEN);
    }
}
