package com.zl.d69.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.zl.d69.mcp.McpLocalSpec;
import com.zl.d69.tool.ToolInputValidator;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 唯一工具 {@code one_line_runtime_status} 的定义体：Schema 装载、<b>服务端自校验</b>、只读快照组装。
 *
 * <p><b>本类存在的核心理由是 D149</b>：MCP Java SDK 0.18.3 在 {@code inputSchema} 声明后
 * <b>不会拦截</b>三类非法入参（类型错 / 缺 required / 未知字段），四组开关矩阵下全部
 * {@code isError=false} 原样穿透进 handler。所以"声明了 schema"绝不等于"校验发生了"——
 * 若本代照直觉只写 schema 不写校验，会得到"参数没校验但测试全绿"的假绿。
 * 校验必须在服务端自己做。</p>
 *
 * <p><b>校验器复用既有体系</b>：沿用项目已在册的 {@code com.networknt:json-schema-validator:2.0.0}
 * 与 {@link ToolInputValidator} 完全相同的 API 形态
 * （{@code SchemaRegistry.withDefaultDialect(DRAFT_2020_12)} +
 * {@code getSchema(String, InputFormat)} 内容入口）。零新增依赖——该件经
 * {@code mcp-json-jackson2} 传递进入 compile 作用域，且根 pom 已受管版本。</p>
 *
 * <p><b>注意 2.0.0 的 API 与 1.x 不通用</b>：任务书 §8.4 示例写的
 * {@code JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V2020-12)} 是 1.x 形态，
 * 在 2.0.0 下不存在，照抄即编译失败（本代实测登记）。</p>
 *
 * <p><b>两种失败表达严格分开</b>（本代最易写错处，§9.2）：
 * 非法参数 → 本类返回 {@code CallToolResult(isError=true)}，Client 侧<b>正常返回</b>；
 * 未知工具 → SDK 抛 {@code McpError}，Client 侧<b>捕获异常</b>。
 * 二者不可混用断言：T-D 写 {@code assertThrows} 必红，T-C 写 {@code isError==true} 必红。</p>
 *
 * <p><b>信道纪律（KP88）</b>：Stdio 模式下 stdout 是 JSON-RPC 协议信道，
 * 本类及本包所有诊断输出<b>一律走 {@code System.err}</b>，出现任何
 * {@code System.out} 都会污染协议流导致 Client 解析失败。</p>
 *
 * 判据来源：任务书 §4 契约冻结、§8.3/§8.4；KP87/KP88/KP89。</p>
 */
public final class OneLineRuntimeStatusTool {

    /** 与既有 ToolInputValidator 同一 dialect、同一入口形态（内容入口，非 URI 入口）。 */
    private static final SchemaRegistry REGISTRY =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    /** 仅用于 Map→JsonNode 转换与结果序列化；协议层 JSON 映射仍走 {@link McpJsonMapper}。 */
    private final ObjectMapper json = new ObjectMapper();

    /** 由 {@link McpLocalSpec#INPUT_SCHEMA_JSON} 解析出的校验源（构造期一次，fail-fast）。 */
    private final Schema inputSchema;

    private final McpJsonMapper mapper;

    public OneLineRuntimeStatusTool(McpJsonMapper mapper) {
        this.mapper = mapper;
        // 构造期解析 schema：schema 文本本身写坏属构建期错误，必须立刻暴露，不推迟到首次调用。
        this.inputSchema = REGISTRY.getSchema(McpLocalSpec.INPUT_SCHEMA_JSON, InputFormat.JSON);
    }

    /**
     * 构造 {@code McpSchema.Tool} 定义（不含 handler）。
     *
     * <p>{@code inputSchema(McpJsonMapper, String)} 是 SDK 提供的字符串入口，
     * 内部即用它解析为 {@code JsonSchema} record。本代<b>不</b>调 {@code outputSchema(...)}
     * （A-52 裁决：留待下代），故 Client 侧不应期望拿到 structuredContent。</p>
     */
    public McpSchema.Tool toolDefinition() {
        return McpSchema.Tool.builder()
                .name(McpLocalSpec.TOOL_NAME)
                .description(McpLocalSpec.TOOL_DESCRIPTION)
                .inputSchema(mapper, McpLocalSpec.INPUT_SCHEMA_JSON)
                .build();
    }

    /**
     * 工具调用入口：先自校验，再组装只读快照。
     *
     * @param arguments SDK 透传的入参 Map（<b>未</b>经 SDK 校验，见 D149）
     * @return 永远正常返回；不合法走 {@code isError=true}，合法走 {@code isError=false}
     */
    public McpSchema.CallToolResult handle(Map<String, Object> arguments) {
        List<String> violations = validate(arguments);
        if (!violations.isEmpty()) {
            return errorResult(violations);
        }
        try {
            String scope = String.valueOf(arguments.get("scope"));
            boolean verbose = readVerbose(arguments);
            Map<String, Object> snapshot = buildSnapshot(scope, verbose);
            return new McpSchema.CallToolResult(mapper.writeValueAsString(snapshot), Boolean.FALSE);
        } catch (Exception internal) {
            // 组装自身异常也走 isError 通道，绝不向协议层抛——抛出去会变成 JSON-RPC error，
            // 与"业务失败"混为一类，Client 侧就无法区分"工具拒了我"和"工具炸了"。
            System.err.println("[d69-mcp] snapshot assembly failed: " + internal);
            return new McpSchema.CallToolResult(
                    "{\"error\":\"internal-assembly\",\"detail\":\"" + internal.getClass().getName() + "\"}",
                    Boolean.TRUE);
        }
    }

    /**
     * 服务端自校验。返回违规说明列表，空列表=通过。
     *
     * <p>覆盖 T-D 要求的三类，逐类可定位：</p>
     * <ol>
     *   <li>类型错（如 {@code verbose="not-a-boolean"}）——由 schema 的 type 检出；</li>
     *   <li>缺 required（不传 scope）——由 schema 的 required 检出；</li>
     *   <li>未知字段（多传 foo）——由 schema 的 additionalProperties:false 检出；</li>
     *   <li>枚举越界（{@code scope=all}）——由 schema 的 enum 检出 + 下方具名复核兜底。</li>
     * </ol>
     */
    public List<String> validate(Map<String, Object> arguments) {
        if (arguments == null) {
            // null 入参不交给校验器（valueToTree(null) 产 NullNode，对象级校验语义不稳定），直接判缺必填。
            return List.of("required property 'scope' is missing: arguments is null");
        }
        JsonNode node = json.valueToTree(arguments);
        List<String> out = new ArrayList<>();
        for (Error e : inputSchema.validate(node)) {
            out.add(e.toString());
        }
        // enum 的具名复核：schema 已含 enum，但若将来有人改 schema 漏掉它，
        // 封闭枚举语义会静默消失。此处显式再判一次，把"作用域可扩展"这一决策牢牢钉在代码里。
        if (out.isEmpty() && arguments.containsKey("scope")) {
            Object scope = arguments.get("scope");
            if (!(McpLocalSpec.SCOPE_APP.equals(scope) || McpLocalSpec.SCOPE_DB.equals(scope))) {
                out.add("scope must be one of [app, db], got: " + scope);
            }
        }
        return out;
    }

    /** 组装只读快照。允许调用 Runtime/ProcessHandle 与一条 {@code SELECT COUNT(*)}，此外零副作用。 */
    private Map<String, Object> buildSnapshot(String scope, boolean verbose) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tool", McpLocalSpec.TOOL_NAME);
        m.put("scope", scope);
        m.put("readOnly", Boolean.TRUE);
        m.put("sideEffectFree", Boolean.TRUE);
        m.put("transport", McpLocalSpec.TRANSPORT_STDIO);
        m.put("generatedAt", Instant.now().toString());

        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("pid", ProcessHandle.current().pid());
        runtime.put("javaVersion", System.getProperty("java.version", "unknown"));
        runtime.put("jvmName", System.getProperty("jvm.name",
                System.getProperty("java.vm.name", "unknown")));
        runtime.put("osName", System.getProperty("os.name", "unknown"));
        long uptimeMs = Duration.ofNanos(System.nanoTime() - START_NANOS).toMillis();
        runtime.put("uptimeMs", uptimeMs);
        m.put("runtime", runtime);

        if (verbose) {
            // 派生量，非敏感：只给条目数与属性名，绝不输出 classpath 全串或命令行参数值。
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("classpathEntries", System.getProperty("java.class.path", "").split(";").length);
            v.put("argCount", ProcessHandle.current().info().arguments().map(a -> a.length).orElse(0));
            v.put("cpuCores", Runtime.getRuntime().availableProcessors());
            m.put("verbose", v);
        }

        if (McpLocalSpec.SCOPE_DB.equals(scope)) {
            m.put("database", probeDatabase());
        }
        return m;
    }

    /**
     * 数据库只读探测：一条 {@code SELECT COUNT(*)}，不建表、不写行、不建缓存、不发外部 HTTP。
     *
     * <p><b>口径严格分治</b>（L0 真实性要求）："未注入连接参数" ≠ "库不可用" ≠ "表为空"。
     * 三种情形分别回 {@code not-configured} / {@code unreachable} / {@code ok}，
     * 绝不互相冒充。表存在、表中有行、行可查询同样是三层口径，禁互推（D156）。</p>
     */
    private Map<String, Object> probeDatabase() {
        Map<String, Object> db = new LinkedHashMap<>();
        String url = firstNonBlank(System.getProperty("d69.mcp.db.url"), System.getenv("D69_MCP_DB_URL"));
        String user = firstNonBlank(System.getProperty("d69.mcp.db.user"), System.getenv("D69_MCP_DB_USER"));
        String password = firstNonBlank(System.getProperty("d69.mcp.db.password"),
                System.getenv("D69_MCP_DB_PASSWORD"));
        String table = firstNonBlank(System.getProperty("d69.mcp.db.table"),
                System.getenv("D69_MCP_DB_TABLE"));
        db.put("table", table == null ? "one_ticket_draft" : table);

        if (url == null) {
            db.put("status", "not-configured");
            db.put("reason", "子进程未注入只读探测连接参数（d69.mcp.db.url / D69_MCP_DB_URL）");
            return db;
        }
        // table 名来自配置注入，不参与 SQL 拼接的白名单校验则属注入面；本代走显式标识符校验。
        String safeTable = table == null ? "one_ticket_draft" : table;
        if (!safeTable.matches("[A-Za-z_][A-Za-z0-9_]{0,63}")) {
            db.put("status", "rejected");
            db.put("reason", "table 名不符合标识符白名单，拒绝拼接（防注入）");
            return db;
        }
        try (Connection c = DriverManager.getConnection(url, user, password)) {
            try (Statement s = c.createStatement()) {
                s.setQueryTimeout(5);
                s.setMaxRows(1);
                try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + safeTable)) {
                    if (rs.next()) {
                        db.put("status", "ok");
                        db.put("rowCount", rs.getLong(1));
                        db.put("query", "SELECT COUNT(*) FROM " + safeTable);
                    } else {
                        db.put("status", "empty-result");
                        db.put("reason", "COUNT 查询无返回行（理论上不应发生，如实记录）");
                    }
                }
            }
        } catch (Exception e) {
            db.put("status", "unreachable");
            db.put("reason", e.getClass().getName());
        }
        return db;
    }

    /** 非法参数统一出口：isError=true，detail 逐条指明违规项（T-D 断言锚点）。 */
    private McpSchema.CallToolResult errorResult(List<String> violations) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", McpLocalSpec.ERROR_CODE_INVALID_ARGUMENTS);
        payload.put("violationCount", violations.size());
        payload.put("detail", violations);
        payload.put("hint", "scope 必填且只能为 app 或 db；不接受任何未声明字段");
        String text;
        try {
            text = mapper.writeValueAsString(payload);
        } catch (Exception serialization) {
            text = "{\"error\":\"invalid-arguments\",\"detail\":[\"serialization failed\"]}";
        }
        return new McpSchema.CallToolResult(text, Boolean.TRUE);
    }

    /**
     * verbose 的宽容读取：<b>仅</b>在类型已是 Boolean 时取值，字符串一律按 schema 层已拦下处理。
     * 这里绝不做 "true".equals 式的隐式转换——那等于在自校验之外再造一套类型规则。
     */
    private boolean readVerbose(Map<String, Object> arguments) {
        Object raw = arguments.get("verbose");
        return raw instanceof Boolean b ? b : false;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return (b != null && !b.isBlank()) ? b : null;
    }

    private static final long START_NANOS = System.nanoTime();

    /** 供装配与守卫交叉核对：本类持有的 schema 文本（与常量同源，不另立一份）。 */
    public String schemaJson() {
        return McpLocalSpec.INPUT_SCHEMA_JSON;
    }
}
