package com.zl.d64.mcp;

import com.zl.d64.mcp.OneLineRuntimeStatusTool;
import java.util.Set;

/**
 * 本地 MCP 最小链路的冻结契约常量集中地（需求①/§4 契约冻结）。
 *
 * <p><b>为什么单开一个类</b>：本代契约里有 6 个"值本身即判据"的量（工具名、工具数、传输取值、
 * 作用域枚举、server 标识、超时默认）。若散落在装配代码里，测试断言就只能重复字面量，
 * 一旦某处改写，断言与实现会同时漂移而测试仍绿。集中后测试可直接引用本类常量做交叉核对，
 * 但注意——**断言仍须写明期望字面量**，否则实现错、断言跟着错，等于没断言。</p>
 *
 * <p><b>代际归属</b>：M5-Java / 「本地 MCP Server 最小实现收」（2026-12）。
 *
 * <p><b>命名纪律</b>：{@link #TOOL_NAME} 取 {@code one_line_runtime_status}，
 * 刻意<b>不带</b> d64_ 代际前缀——工具名是对外协议面（写进 MCP 报文、由第三方 Client 调用），
 * 代际号进协议面即把内部编号泄漏成外部契约，将来跨代改名即破坏兼容。
 * 代际归属由本类 Javadoc 与状态件偏差册承载（用户 2026-12-08 新规的同一口径）。</p>
 */
public final class McpLocalSpec {

    /** §4 冻结：本代有且仅有一个工具，工具名逐字为此。 */
    public static final String TOOL_NAME = "one_line_runtime_status";

    /** §4 冻结：工具描述（T-A 断言非空即锚在此）。 */
    public static final String TOOL_DESCRIPTION =
            "返回本进程运行时快照（JVM/进程/服务器元信息，或数据库只读探测结果）。"
                    + "纯只读：不建表、不写表、不写文件、不发外部 HTTP、不改缓存。";

    /** §4 冻结：注册工具数。KP87 的断言目标。 */
    public static final int TOOL_COUNT = 1;

    /** §4 冻结：作用域封闭枚举——仅 app / db 两个取值。 */
    public static final String SCOPE_APP = "app";
    public static final String SCOPE_DB = "db";

    /** §7 冻结：本代唯一合法传输取值。其它取值启动即 fail-fast。 */
    public static final String TRANSPORT_STDIO = "stdio";

    /** §4/§8.2 冻结：serverInfo 标识。 */
    public static final String SERVER_NAME = "d64-local-server";
    public static final String SERVER_VERSION = "1.0.0";
    public static final String CLIENT_NAME = "d64-local-client";
    public static final String CLIENT_VERSION = "1.0.0";

    /** 客户端桥接位：对话侧经 MCP 回环复用的既有工具名（H84 零扩大——名字来自 {@code ToolNames}，此处仅镜像引用）。 */
    public static final String DIALOG_BRIDGE_TOOL_NAME = "get_device_status";
    /** 客户端超时默认（毫秒）：既有 {@code McpLocalClient.CLIENT_TIMEOUT} 的键位化默认值（12 s < server 20 s，C3）。 */
    public static final long CLIENT_DEFAULT_TIMEOUT_MS = 12000L;
    /** 子进程就绪等待上限默认（毫秒）：C5 拒启形态快速暴露用。 */
    public static final long CLIENT_SPAWN_WAIT_MS = 5000L;

    /** §7 冻结：request-timeout 默认 20000ms（沿用官方 1.1 stateless 页 request-timeout 默认值）。 */
    public static final long DEFAULT_REQUEST_TIMEOUT_MS = 20000L;

    /**
     * §4 冻结：inputSchema 原文（JSON Schema draft 2020-12 文本形态）。
     *
     * <p>三条易错点，逐条对应探针实证：</p>
     * <ol>
     *   <li>{@code required} <b>必须真有值</b>——探针证 {@code required:[]} 或缺字段时，
     *       SDK 连"缺必填"都不报错（D149）；</li>
     *   <li>{@code enum} <b>必须显式写进 JSON</b>——不写则连枚举约束都不生效（§8.4 括注）；</li>
     *   <li>{@code additionalProperties:false} <b>必须写</b>——否则"未知字段"这一类非法入参
     *       在自校验层也检不出来（T-D 三类之一）。</li>
     * </ol>
     *
     * <p><b>但 schema 声明 ≠ 校验发生</b>：D149 实测 SDK 不拦截任何非法入参，
     * 本 schema 的真实作用是①给 Client 侧看的能力描述，②被本代
     * {@link OneLineRuntimeStatusTool} 自校验器当作校验源复用。二者缺一即假绿。</p>
     */
    public static final String INPUT_SCHEMA_JSON = """
            {
              "type": "object",
              "properties": {
                "scope": {
                  "type": "string",
                  "enum": ["app", "db"],
                  "description": "快照范围：app=进程与JVM运行时；db=数据源只读探测（未注入探测参数时返回 unavailable 并说明原因）"
                },
                "verbose": {
                  "type": "boolean",
                  "description": "是否附带附加字段（进程参数名、classpath 条目数等非敏感派生量）"
                }
              },
              "required": ["scope"],
              "additionalProperties": false
            }
            """;

    /** 自校验失败时回给 Client 的稳定错误码字面（T-D detail 断言锚点）。 */
    public static final String ERROR_CODE_INVALID_ARGUMENTS = "invalid-arguments";

    /** 未知工具名场景的 SDK 固定话术（D150：实测恒为此值，不回填入参名）。 */
    public static final String SDK_UNKNOWN_TOOL_MESSAGE = "Unknown tool: invalid_tool_name";

    // ===== 「MCP 资源/Prompt 与工具边界」封闭清单（任务书 §5 H80/H81/H83；守卫 G-3 唯一落点）=====

    /**
     * H80 冻结：资源 URI 前缀。scheme {@code d64:} + authority {@code equipment-manual}，
     * 后接且仅接三支 documentId 原文；命中判定=前缀+documentId 的<b>精确串相等</b>
     * （禁 trim/toLowerCase/normalize——规范化即攻击面，任务书 §5.1(b)）。
     */
    public static final String RESOURCE_URI_PREFIX = "d64://equipment-manual/";

    /**
     * H80 冻结：只读资源白名单（恰等于 {@code FaultManualSearchTool.DOCUMENT_ID_ENUM}，
     * 单测交叉互证；三支逐字来源=语料实测，零自造标识）。
     * 集合仅用于命中判定；{@code resources/list} 输出顺序=本集合的字典序（确定性，契约件注明）。
     */
    public static final Set<String> RESOURCE_DOCUMENT_IDS = Set.of(
            "DOC-CNC-COOLING-001", "DOC-SERVO-TROUBLE-002", "DOC-WORKORDER-SPEC-003");

    /** H80 冻结：三支资源 name 逐字=documentId 原文（H80 表 name 列）。 */
    public static final Set<String> RESOURCE_NAMES = RESOURCE_DOCUMENT_IDS;

    /** H80 冻结：资源 mimeType 唯一取值（正文为八字段 JSON 数组，见 H82）。 */
    public static final String RESOURCE_MIME_TYPE = "application/json";

    /**
     * H81 冻结：Prompt 白名单（两支，与 templateId/scene 三处同源，C3 裁决逐字取 templateId；
     * 顺序口径同 {@link #RESOURCE_DOCUMENT_IDS}）。
     */
    public static final Set<String> PROMPT_NAMES = Set.of(
            "technical_engineer", "device_customer_service");

    /**
     * H83 冻结：资源未命中的固定错误串。<b>不回显被请求 URI</b>（防路径探测反馈，
     * 对齐 {@code PromptTemplateService#render} "失败不回显输入全文"的既有纪律）；
     * 携带码由 SDK 静态工厂 {@code McpError.RESOURCE_NOT_FOUND} 决定（实测 -32002）。
     */
    public static final String RESOURCE_NOT_FOUND_MESSAGE = "Resource not found";

    /**
     * R2-②（本代新立）：资源面<b>身份门禁拒绝</b>的固定码与固定串。与
     * {@link #RESOURCE_NOT_FOUND_MESSAGE} 刻意分列——「未授权」与「不存在」语义不同，
     * 折叠会让排障者把权限失败误判成语料漂移；码取 JSON-RPC 实现自定义段 {@code -32003}
     * （-32002 已由 SDK {@code McpError.RESOURCE_NOT_FOUND} 占用，实测在册）。
     * 同样<b>不回显被请求 URI</b>（H83 纪律延伸）。
     */
    public static final int RESOURCE_DENIED_CODE = -32003;

    /** R2-②：资源面身份门禁的固定拒绝串（禁回显输入，禁与 NOT_FOUND 同串）。 */
    public static final String RESOURCE_DENIED_MESSAGE = "Resource access denied";

    /**
     * H83 扩展（本代新立，随实测在契约件定稿）：未知 Prompt name 的固定错误串。
     * SDK 0.18.3 <b>无 PROMPT_NOT_FOUND 常量</b>（D188），实现取
     * {@code ErrorCodes.INVALID_PARAMS}（JSON-RPC 标准"参数值不可解析"语义）——
     * 线路实际码待 t14 实测冻结，禁预填（A-70 裁决口径）。
     */
    public static final String PROMPT_NOT_FOUND_MESSAGE = "Prompt not found";

    /**
     * KP117 两口径之"默认关闭态常量"：默认态资源数/Prompt 数均为 0
     * （开关关闭不调用 {@code resources(...)}/{@code prompts(...)} 注册臂）。
     * 运行期开启态实测值（3/2）断言在测试侧写明，禁与本常量混用。
     */
    public static final int RESOURCE_COUNT_DEFAULT = 0;
    public static final int PROMPT_COUNT_DEFAULT = 0;

    /**
     * MCP 面注册工具白名单册（清单尺与终态尺共用同一集合，禁两份读点，§6.3/承 C13）。
     * 值域 == 运行时 {@code tools/list} 实测清单（默认态恰 1 支、开启态恰此 2 支）。
     */
    public static final Set<String> MCP_TOOL_ALLOWLIST = Set.of(TOOL_NAME, DIALOG_BRIDGE_TOOL_NAME);

    /**
     * invokers 表内六支中、MCP 面禁入的五支（对照尺用；{@code get_device_status} 已在 {@link #MCP_TOOL_ALLOWLIST}
     * 暴露面内故不重复列出，写类 {@code create_ticket_draft} 属禁入集）。互证等式取自实测口径：
     * 本集 ∪ {@code ToolNames.GET_DEVICE_STATUS} == {@code ToolNames} 六值（守卫 G-16，断言在测试侧）；
     * 此处禁 import tool 包以免常量类反向依赖业务包。
     */
    public static final Set<String> MCP_TOOL_FORBIDDEN_ON_MCP = Set.of(
            "search_fault_manual", "query_maintenance_ticket", "query_spare_part",
            "query_spare_stock", "create_ticket_draft");

    private McpLocalSpec() {
        throw new AssertionError("常量类禁实例化");
    }
}
