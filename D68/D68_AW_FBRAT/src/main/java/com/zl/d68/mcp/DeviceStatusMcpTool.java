package com.zl.d68.mcp;

import com.zl.d68.mcp.McpPrincipalBinding;
import com.zl.d68.mcp.NativeToolMcpFacade;
import com.zl.d68.tool.ToolDefinitionFactory;
import com.zl.d68.tool.ToolExecutionService;
import com.zl.d68.tool.ToolOutcome;
import com.zl.d68.tool.meta.ToolDescriptor;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.Map;

/**
 * 代际归属：M5-Java /「暴露设备查询 MCP Tool」（2026-12）；<b>改为薄委托</b>（2026-12-15，裁决 B）。
 * 判据来源：任务书 §8.2 委派骨架、§8.3 schema 同源装载、§4.4 状态映射表（七值现态，见偏差 D182）、
 * §4.3 输出契约、DoD-1/DoD-3/DoD-4、KP99/KP101/KP102/KP103/KP105。
 *
 * <p><b>修订（本代）</b>：与工具无关的骨架（序列化、错主闸、ctx 构造、委派调用、
 * 异常兜底、七值映射、schema 装载、description 解析、traceId 摘要）已整体上收至
 * {@link NativeToolMcpFacade}，由 {@link ToolDescriptor#T1} 提供工具差异。本类<b>保留全部
 * 既有公开与包级签名</b>——构造器三参形态、{@code schemaJson()}/{@code toolDefinition()}/
 * {@code handle(Map)} 三个方法、{@code isErrorFor(ToolOutcome)} 静态尺，以及三支稳定回包
 * 常量（含中文文案逐字不变），使 D61/D60 已交付的断言面在本代<b>零改动成立</b>。
 * 之所以仍留本类而非直接删：T1 的回包文案是前代测试的匹配对象，泛化门面不拥有其字面真值。</p>
 *
 * <p><b>定位：纯门面，零业务逻辑</b>。本件不查询、不裁决、不剥离身份——协议入参 {@code Map}
 * 序列化后原样交给既有公开委派入口
 * {@link ToolExecutionService#execute(String, String, Map, String, int)}，
 * 校验（networknt draft 2020-12）→ 身份键剥离 → deadline → 幂等重试 → 审计的<b>全部治理</b>
 * 由该入口既有实现承担（DoD-1 可机检形态＝本包源码内零裁决原语，守卫 G-2/G-3/G-4）。</p>
 *
 * <p><b>schema 三点同源（DoD-3）</b>：装载路径常量<b>直接引用</b>
 * {@link ToolDefinitionFactory#T1_SCHEMA_RESOURCE}，与 {@code ToolCallback} 侧
 * （{@code ToolDefinitionFactory.rawT1Schema()}）和校验器侧
 * （{@code ToolInputValidator} 经同一工厂）读的是同一份 classpath 资源。
 * 本代<b>不得</b>照搬 D56 {@code McpLocalSpec} 的内联文本块形态——那在"只有一个自造工具"
 * 时是合理简化，暴露既有服务时再内联一份就是"同一工具两份契约"（§3.4）。</p>
 *
 * <p><b>description 同样逐字取 schema 文件</b>（§4.1 冻结）：既有 description 含身份禁字段的
 * 契约声明（H2 段），另写一句更短的话即丢约束。两侧描述不等价的实测差异登记为 D259，
 * 见 {@link NativeToolMcpFacade#resolveDescription} 注记。</p>
 *
 * <p><b>永不向协议层抛异常</b>（§4.3 冻结）：业务失败（含序列化自身失败、治理面不可预期异常）
 * 一律以 {@code isError=true} 的 result 帧表达；抛出即变 JSON-RPC error，Client 将无法区分
 * "工具拒绝了我"与"工具炸了"（与 D56 {@code OneLineRuntimeStatusTool#handle} 同纪律）。</p>
 *
 * <p><b>信道纪律（KP88）</b>：诊断一律 {@code System.err} 且只打类别，<b>参数原文不落日志</b>
 * （继承 {@code ToolExecutionService:403} 的 argsDigest-only 纪律）。</p>
 */
public final class DeviceStatusMcpTool {

    /** 入参不可序列化时的稳定回包（与治理层 4001 形态同构：error/code/message）。 */
    static final String SERIALIZATION_FAILURE_PAYLOAD =
            "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"入参无法序列化\"}";

    /** 治理面不可预期异常时的稳定回包（与执行体 fail-closed 文案同族，码恒 5000）。 */
    static final String DELEGATION_FAILURE_PAYLOAD =
            "{\"error\":\"BACKEND_FAIL\",\"code\":\"5000\",\"message\":\"设备信息投影暂不可用\"}";

    /**
     * 绑定段错主（R2 P1-1）的稳定回包。<b>刻意不带 code 字段</b>——本形态不属治理层错误码族，
     * 另造 4 位码即违 C16；{@code error=DENIED} 与 §4.4 映射表的拒绝档同形，{@code isError=true}。
     */
    static final String CROSS_BINDING_PAYLOAD =
            "{\"error\":\"DENIED\",\"message\":\"绑定身份与权限域不同源（fail-closed）\"}";

    /** schema 单一来源：引用既有常量，禁在本类重复书写资源路径字符串（DoD-3 的源头钉子）。 */
    static final String SCHEMA_RESOURCE = ToolDefinitionFactory.T1_SCHEMA_RESOURCE;

    /** 骨架实现唯一持有者（ 薄委托后的本类全部状态）。 */
    private final NativeToolMcpFacade facade;

    public DeviceStatusMcpTool(McpJsonMapper mapper, ToolExecutionService executionService,
                               McpPrincipalBinding binding) {
        if (executionService == null) {
            throw new IllegalStateException(
                    "DeviceStatusMcpTool 需要既有治理面实例（null=装配错误，禁降级为直查形态）");
        }
        this.facade = new NativeToolMcpFacade(ToolDescriptor.T1, mapper, executionService, binding,
                SERIALIZATION_FAILURE_PAYLOAD, DELEGATION_FAILURE_PAYLOAD, CROSS_BINDING_PAYLOAD);
    }

    /** 供装配与守卫交叉核对：本类装载的 schema 文本（与 classpath 资源逐字等，不另立一份）。 */
    public String schemaJson() {
        return facade.schemaJson();
    }

    /** MCP 工具定义（不含 handler）；name/description/inputSchema 全部同源（§4.1）。 */
    public McpSchema.Tool toolDefinition() {
        return facade.toolDefinition();
    }

    /**
     * 协议入口：委派既有治理面，再按 §4.4 映射表落 {@code isError} 分档。
     *
     * @param arguments SDK 透传的入参 Map（<b>未</b>经 SDK 校验，D149——防线在委派面自校验）
     * @return 永远正常返回；SUCCESS/EMPTY 为 {@code isError=false}，其余为 {@code true}
     */
    public McpSchema.CallToolResult handle(Map<String, Object> arguments) {
        return facade.handle(arguments);
    }

    /**
     * 映射表唯一可读位（守卫按七值逐态断言方向，KP103 的纯函数形态）。
     *
     * <p>枚举现态为七值（含 DISABLED，D182 实测修正任务书 F-19 的六值记载）。<b> 起本方法
     * 为纯转调</b>：真值实现上收至 {@link NativeToolMcpFacade#isErrorFor}，本类保留签名是为了
     * 前代守卫的既有引用点不改。禁在两处各写一份 switch——那会让新增枚举值只在一处编译失败。</p>
     */
    static boolean isErrorFor(ToolOutcome outcome) {
        return NativeToolMcpFacade.isErrorFor(outcome);
    }
}
