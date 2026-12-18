package com.zl.d65.mcp;

import com.zl.d65.mcp.McpPrincipalBinding;
import com.zl.d65.mcp.McpPrincipalConsistency;
import com.zl.d65.tool.ToolExecutionService;
import com.zl.d65.tool.ToolOutcome;
import com.zl.d65.tool.meta.ToolDescriptor;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/**
 * 代际归属：M5-Java / 「MCP 工具与原生工具对照」（2026-12-15）。
 * 判据来源：用户本轮需求「将 MCP 接入主业务工具集；避免在 MCP Server 中再写一套工单/知识逻辑」
 * ＋ 裁决 B（单件泛化门面，既有 {@code DeviceStatusMcpTool} 改薄委托保签名）。
 *
 * <p><b>本件存在的唯一理由</b>：D61 终态的 MCP 侧只暴露 6 支业务工具中的 1 支
 * （{@code get_device_status}），其门面 {@code DeviceStatusMcpTool} 是逐工具手写的。若按
 * 「每支工具再抄一份门面」扩展到 T2–T6，就会在 {@code mcp} 包内出现五份稳定回包文案、
 * 五份 schema 装载代码、五份异常兜底分支——那正是需求禁止的「MCP Server 里再写一套」。
 * 本件把与工具无关的骨架收敛为<b>一处</b>，工具差异全部由 {@link ToolDescriptor} 提供。</p>
 *
 * <p><b>零业务逻辑（H16/DoD-1 的机检形态）</b>：本类不查询、不校验入参、不裁决权限、
 * 不剥离身份字段。协议入参 {@code Map} 序列化后原样交给既有公开委派入口
 * {@link ToolExecutionService#execute(String, String, Map, String, int)}，校验（networknt
 * draft 2020-12）→ 身份键剥离 → deadline → 幂等重试 → 审计的<b>全部治理</b>由该入口承担。
 * 守卫 G-16 断言本包内 {@code new ToolExecutionService} 命中恒为 0，G-17 断言本包内
 * schema 资源路径字面量命中恒为 0（路径一律经 {@link ToolDescriptor#schemaResource()} 间接取得）。</p>
 *
 * <p><b>身份来源封闭（承 D60 R2 P1-1）</b>：身份唯一入口是装配期绑定的 {@link McpPrincipalBinding}
 * （通道①）；{@code binding} 与 {@code scope} 不同源时在<b>进治理面之前</b>即拒（见
 * {@link #handle} 内 {@code isSelfConsistent} 闸），使「拒绝时业务查询未执行」可被测试直接
 * {@code verify(executionService, never())} 断言。{@code binding==null} 的演示形态不自造分支，
 * 交既有 fail-closed 自然产出拒绝。</p>
 *
 * <p><b>永不向协议层抛异常</b>：业务失败（含序列化自身失败、治理面不可预期异常）一律以
 * {@code isError=true} 的 result 帧表达——抛出即变 JSON-RPC error，Client 将无法区分
 * 「工具拒绝了我」与「工具炸了」。</p>
 *
 * <p><b>信道纪律</b>：诊断一律 {@code System.err} 且只打类别与摘要，参数原文不落日志
 * （继承 {@code ToolExecutionService} 的 argsDigest-only 纪律）。</p>
 */
public final class NativeToolMcpFacade {

    /**
     * description 取值优先级（实测后定案，非臆测）：
     * <ol>
     *   <li>schema 文件内的顶层 {@code description} 字段——T1–T5 五件实测存在
     *       （长度 147/177/184/202/328 字），沿用 D61 {@code DeviceStatusMcpTool} 的既有纪律，
     *       保证 T1 行为零变化；</li>
     *   <li>回落 {@link ToolDescriptor#description()}——实测 {@code create_ticket_draft.schema.json}
     *       顶层<b>无</b> {@code description} 字段（只有 {@code $schema/$id/title/type/properties/
     *       required/additionalProperties/anyOf}），而 {@code ToolDefinitionFactory.T6_DESCRIPTION}
     *       的注释本身即声明「无 D45 catalog 条目可逐字引用，故本串即唯一真值源」，回落有据。</li>
     * </ol>
     * 两源皆空属契约被改坏，构造期即抛（fail-fast，禁静默注册一支无描述的工具）。
     *
     * <p><b>D259 已于本代 R2-⑤ 结案</b>：原状态是两侧描述不等价（原生侧用常量 T1=52 字、MCP 侧用文件
     * 字段 T1=177 字，六支全不一致）。按用户裁决改为<b>常量向文件对齐</b>——{@code T1–T5_DESCRIPTION}
     * 逐字取 classpath schema 顶层 {@code description}，两侧同源，由 {@code n3} 逐字断言锁定；
     * {@code T6} 因文件顶层<b>无</b>该字段而保持常量为唯一真值源。副作用登记：文件原文含内部契约代号
     * （H2/LLM06/KP9 等）与一处跨代向量库名（字面量不在本注释复述，见 temp_docs 的 schema 原文），对齐后这些字样进入<b>原生链的模型可见面</b>
     * （此前只在 MCP 侧暴露），故 {@code T?_SCHEMA} 资源文件本身仍逐字节未动（C04/D45 锚不受影响）。</p>
     */
    private static String resolveDescription(ToolDescriptor descriptor, String schemaText,
                                             McpJsonMapper mapper) {
        String fromFile;
        try {
            // 统一 JSON 入口（KP86）：只取顶层 description，经 Map 视图取值；本类不再持有 Jackson 类型。
            Map<?, ?> root = mapper.readValue(schemaText, Map.class);
            Object raw = root == null ? null : root.get("description");
            fromFile = raw instanceof String s ? s : "";
        } catch (Exception malformed) {
            throw new IllegalStateException("schema resource malformed: " + descriptor.schemaResource(), malformed);
        }
        if (!fromFile.isBlank()) {
            return fromFile;
        }
        String fromDescriptor = descriptor.description();
        if (fromDescriptor == null || fromDescriptor.isBlank()) {
            throw new IllegalStateException("schema description missing on both sources: "
                    + descriptor.schemaResource());
        }
        return fromDescriptor;
    }


    private final ToolDescriptor descriptor;
    private final McpJsonMapper mapper;
    private final ToolExecutionService executionService;
    private final McpPrincipalBinding binding;
    private final String schemaJson;
    private final McpSchema.Tool toolDefinition;
    private final String serializationFailurePayload;
    private final String delegationFailurePayload;
    private final String crossBindingPayload;

    /**
     * @param descriptor      工具描述符（名／schema 资源／常量描述的唯一来源，T1–T6 之一）
     * @param mapper          协议 JSON 映射器（{@code McpJsonDefaults.getMapper()} 唯一入口）
     * @param executionService 既有治理面；传 null 即装配错误，<b>构造期拒</b>（禁降级为直查形态）
     * @param binding         装配期身份绑定；null＝演示无绑定形态（交既有 fail-closed，本类不自造分支）
     */
    public NativeToolMcpFacade(ToolDescriptor descriptor, McpJsonMapper mapper,
                               ToolExecutionService executionService, McpPrincipalBinding binding) {
        this(descriptor, mapper, executionService, binding,
                defaultSerializationPayload(), defaultDelegationPayload(descriptor),
                defaultCrossBindingPayload());
    }

    /**
     * 全参构造：供既有 {@code DeviceStatusMcpTool} 注入其<b>逐字保留</b>的三支稳定回包文案，
     * 使 D61 已交付的断言面（含中文文案匹配）在本代零改动成立。
     */
    public NativeToolMcpFacade(ToolDescriptor descriptor, McpJsonMapper mapper,
                               ToolExecutionService executionService, McpPrincipalBinding binding,
                               String serializationFailurePayload, String delegationFailurePayload,
                               String crossBindingPayload) {
        if (descriptor == null) {
            throw new IllegalStateException("NativeToolMcpFacade 需要 ToolDescriptor（null=装配错误）");
        }
        if (executionService == null) {
            throw new IllegalStateException("NativeToolMcpFacade 需要既有治理面实例（null=装配错误，"
                    + "禁降级为直查形态）: tool=" + descriptor.name());
        }
        if (serializationFailurePayload == null || delegationFailurePayload == null
                || crossBindingPayload == null) {
            throw new IllegalStateException("稳定回包不得为 null（三态回包是协议层不变量）");
        }
        this.descriptor = descriptor;
        this.mapper = mapper;
        this.executionService = executionService;
        this.binding = binding;
        this.serializationFailurePayload = serializationFailurePayload;
        this.delegationFailurePayload = delegationFailurePayload;
        this.crossBindingPayload = crossBindingPayload;
        this.schemaJson = loadSchemaResource(descriptor.schemaResource());
        this.toolDefinition = McpSchema.Tool.builder()
                .name(descriptor.name())
                .description(resolveDescription(descriptor, this.schemaJson, mapper))
                .inputSchema(mapper, this.schemaJson)
                .build();
    }

    /** 在册工具名（守卫 G-18 的集合尺消费点）。 */
    public String toolName() {
        return descriptor.name();
    }

    /** 描述符视图（装配自检与台账用，禁据此改写注册表）。 */
    public ToolDescriptor descriptor() {
        return descriptor;
    }

    /** 供守卫交叉核对：本件装载的 schema 文本（与 classpath 资源逐字等，不另立一份）。 */
    public String schemaJson() {
        return this.schemaJson;
    }

    /** MCP 工具定义（不含 handler）；name/description/inputSchema 全部同源。 */
    public McpSchema.Tool toolDefinition() {
        return this.toolDefinition;
    }

    /**
     * 协议入口：三道前置闸（序列化 → 错主 → 治理面委派），再按七值映射表落 {@code isError} 分档。
     *
     * @param arguments SDK 透传的入参 Map（<b>未</b>经 SDK 校验，D149——防线在治理面自校验）
     * @return 永远正常返回；SUCCESS/EMPTY 为 {@code isError=false}，其余五态为 {@code true}
     */
    public McpSchema.CallToolResult handle(Map<String, Object> arguments) {
        String rawInputJson;
        try {
            rawInputJson = mapper.writeValueAsString(arguments == null ? Map.of() : arguments);
        } catch (Exception serializationFailure) {
            // 序列化自身失败＝业务层失败，仍走 isError 通道；只打类别，不打参数原文。
            System.err.println("[d65-mcp] arguments serialization failed tool="
                    + descriptor.name() + " ex=" + serializationFailure.getClass().getName());
            return new McpSchema.CallToolResult(serializationFailurePayload, Boolean.TRUE);
        }
        try {
            // stdio 信任边界（承 D60 R2 P1-1）：错主绑定在进治理面之前即拒。本行置于
            // traceId/execute 之上，是「拒绝时业务查询未执行」可直接断言的前提。
            if (binding != null && !binding.isSelfConsistent()) {
                System.err.println("[d65-mcp] stdio route=DENIED reason=principal-cross-binding tool="
                        + descriptor.name() + " bound="
                        + McpPrincipalConsistency.subjectDigest(
                                binding.auth() == null ? null : binding.auth().userId()));
                return new McpSchema.CallToolResult(crossBindingPayload, Boolean.TRUE);
            }
            String traceId = resolveTraceId(rawInputJson);
            Map<String, Object> ctx = ToolExecutionService.controlledContext(
                    binding == null ? null : binding.auth(),
                    binding == null ? null : binding.scope(),
                    traceId,
                    binding == null ? null : binding.deadlineMs(),
                    binding == null ? null : binding.sessionId(),
                    binding == null ? null : binding.currentMessage());
            ToolExecutionService.ToolInvocationResult result = executionService.execute(
                    descriptor.name(), rawInputJson, ctx, traceId, 0);
            return map(result);
        } catch (Exception unexpected) {
            // 治理面理论不外抛（record 注释：payload 永不 null）；真外抛＝不可预期异常，
            // 按 BACKEND_FAIL 分档回包，绝不升级为协议层异常。
            System.err.println("[d65-mcp] delegation unexpected failure tool="
                    + descriptor.name() + " ex=" + unexpected.getClass().getName());
            return new McpSchema.CallToolResult(delegationFailurePayload, Boolean.TRUE);
        }
    }

    /**
     * 七值映射表的<b>唯一可读位</b>（本代由 {@code DeviceStatusMcpTool} 转调，禁两处并存）。
     *
     * <p>switch 穷尽 {@link ToolOutcome} 全部七值且<b>无 default</b>：将来任何新增枚举值都会让
     * 本方法编译失败——新增值必须在这里显式决策，不许被 default 静默吞掉。{@code DISABLED}
     * 属「显式回断」失败族，与 DENIED/TIMEOUT 同档 {@code true}。</p>
     */
    public static boolean isErrorFor(ToolOutcome outcome) {
        return switch (outcome) {
            case SUCCESS, EMPTY -> false;
            case DENIED, INVALID_ARGS, BACKEND_FAIL, TIMEOUT, DISABLED -> true;
        };
    }

    /** 终态 → 协议帧（载荷原样透传，不改写 code、不重排字段——R4「错误语义一致」的实现前提）。 */
    private McpSchema.CallToolResult map(ToolExecutionService.ToolInvocationResult r) {
        boolean error = isErrorFor(r.outcome());
        String payload = r.payloadJson() != null ? r.payloadJson() : delegationFailurePayload;
        return new McpSchema.CallToolResult(payload, error ? Boolean.TRUE : Boolean.FALSE);
    }

    /**
     * traceId 取值纪律（承 D61）：装配路径必须给值（{@code binding.traceId} 非空即用它）；
     * 无 binding 的演示形态用 {@code "mcp-" + SHA-256(rawInputJson)} 前 12 位——只含摘要，
     * 禁拼任何身份明文，也禁留 null 造成审计断链。
     */
    private String resolveTraceId(String rawInputJson) {
        if (binding != null && binding.traceId() != null && !binding.traceId().isBlank()) {
            return binding.traceId();
        }
        return "mcp-" + digest12(rawInputJson);
    }

    private static String digest12(String raw) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(12);
            for (byte b : d) {
                if (hex.length() == 12) {
                    break;
                }
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.substring(0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    /** 构造期装载 schema 原文（UTF-8 逐字节）；资源缺失属装配错误，必须立即暴露（fail-fast）。 */
    private static String loadSchemaResource(String resource) {
        try (InputStream in = NativeToolMcpFacade.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("schema resource missing: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("schema resource unreadable: " + resource, e);
        }
    }

    // ---- 默认回包（T2–T6 走这套；T1 由 DeviceStatusMcpTool 注入其既有逐字文案） ----

    private static String defaultSerializationPayload() {
        return "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"入参无法序列化\"}";
    }

    /**
     * 委派失败回包。<b>不复写工具语义文案</b>——本串只在治理面自身不可用时出现，
     * 工具级失败一律由 {@code payloadJson} 原样透传（见 {@link #map}）。
     */
    private static String defaultDelegationPayload(ToolDescriptor descriptor) {
        return "{\"error\":\"BACKEND_FAIL\",\"code\":\"5000\",\"message\":\"工具委派面不可用:"
                + descriptor.name() + "\"}";
    }

    /**
     * 错主绑定回包。<b>刻意不带 code 字段</b>——本形态不属治理层错误码族，
     * 另造 4 位码即违 C16；{@code error=DENIED} 与拒绝档同形，{@code isError=true}。
     */
    private static String defaultCrossBindingPayload() {
        return "{\"error\":\"DENIED\",\"message\":\"绑定身份与权限域不同源（fail-closed）\"}";
    }
}
