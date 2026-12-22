package com.zl.d69.tool;

import com.zl.d69.tool.DeviceStatusTool;
import com.zl.d69.tool.FaultManualSearchTool;
import com.zl.d69.tool.MaintenanceTicketTool;
import com.zl.d69.tool.SparePartTool;
import com.zl.d69.tool.SpareStockTool;
import com.zl.d69.tool.TicketDraftTool;
import com.zl.d69.tool.ToolDefinitionFactory;
import com.zl.d69.tool.ToolExecutionService;
import com.zl.d69.tool.meta.ToolDescriptor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 工具装配面（H9/D45 R-G2：编程式手工 Schema，禁注解式与 victools 反射生成）。
 *
 * <p><b>选型裁决（KP6 复裁，路径禁动）</b>：{@code MethodToolCallback} 的形参名映射在本仓
 * 行为不可靠（探针实证：退化时输入被映射为 {@code null}），故采用任务书 §3.1 明示同样可用的
 * {@code FunctionToolCallback.builder(name, BiFunction).inputSchema(String).inputType(Type)}
 * ——{@code inputType} 仅作 Jackson 反序列化目标（record 组件名由 Jackson 原生处理），
 * {@code inputSchema} 为冻结件逐字节原文。</p>
 *
 * <p><b>注释更正（KP17/D32，2026-12-03 实测）</b>：本类历史注释称"本仓 pom 无
 * {@code -parameters}（§1.1 实扫）"，该论断<b>不成立</b>——{@code mvn -o help:effective-pom}
 * 实测 {@code <parameters>true</parameters>} 在册（原注释系 grep pom 推断所致，
 * "grep 查不到即未生效"的推理本身无效）。<b>但装配路径不改</b>：任务书 KP17 明令禁据该实测改路径，
 * 且形参映射失效已行为复现、与编译标志无因果（归因与标志无关）。此处只把注释改回事实。</p>
 *
 * <p><b>H16 收敛</b>：五个 {@code @Bean} 的名称、Schema 原文、描述、{@code deadlineMs}、
 * 开关键、入参类型一律取自 {@link ToolDescriptor}，本类<b>不再出现任何工具级字面量</b>。
 * Bean 具名方法保留是 Spring 装配面要求（薄委托），非字面量副本。</p>
 *
 * <p>本回调是装配面产物（交 {@code ToolCallingChatOptions.toolCallbacks} 供模型协议序列化）；
 * 运行主通道 = {@link ToolExecutionService#execute}（校验/剥离/审计全链），
 * 两者委托同一执行体（C12 双入口等价）。</p>
 */
@Configuration
public class ToolRegistry {

    @Bean
    public ToolCallback deviceStatusToolCallback(DeviceStatusTool deviceStatusTool) {
        ToolDescriptor d = ToolDescriptor.T1;
        return FunctionToolCallback
                .<DeviceStatusTool.DeviceStatusArgs, DeviceStatusTool.ExecutionOutcome>builder(
                        d.name(), (args, context) -> deviceStatusTool.query(args, context))
                .description(d.description())
                .inputSchema(ToolDefinitionFactory.rawT1Schema())
                .inputType(d.argsType())
                .build();
    }

    /**
     * T2 装配（R01）：与执行体委托<b>同一入口</b> {@link FaultManualSearchTool#search}
     * （C12 双入口等价的结构前提）；inputSchema=D45 T2 原文逐字节（C04）。
     */
    @Bean
    public ToolCallback faultManualSearchToolCallback(FaultManualSearchTool faultManualSearchTool) {
        ToolDescriptor d = ToolDescriptor.T2;
        return FunctionToolCallback
                .<FaultManualSearchTool.FaultManualArgs, FaultManualSearchTool.SearchOutcome>builder(
                        d.name(), (args, context) -> faultManualSearchTool.search(args, context))
                .description(d.description())
                .inputSchema(ToolDefinitionFactory.rawT2Schema())
                .inputType(d.argsType())
                .build();
    }

    /**
     * T3 装配：与执行体委托<b>同一入口</b> {@link MaintenanceTicketTool#query}
     * （C12 双入口等价）；inputSchema=D45 T3 原文逐字节（KP3 SHA-256 恒等冻结）。
     * 注意：装配 Bean 存在性 ≠ 启用——D6/C-5 三态开关由执行体承载
     * （键真值源 {@link ToolDescriptor#T3_ENABLED_KEY}，禁用态模型可见但执行层 DISABLED 显式回断）。
     */
    @Bean
    public ToolCallback maintenanceTicketToolCallback(MaintenanceTicketTool maintenanceTicketTool) {
        ToolDescriptor d = ToolDescriptor.T3;
        return FunctionToolCallback
                .<MaintenanceTicketTool.TicketArgs, MaintenanceTicketTool.ExecutionOutcome>builder(
                        d.name(), (args, context) -> maintenanceTicketTool.query(args, context))
                .description(d.description())
                .inputSchema(ToolDefinitionFactory.rawT3Schema())
                .inputType(d.argsType())
                .build();
    }

    /**
     * T4 装配（P2）：委托同一入口 {@link SparePartTool#search}（C12 双入口等价）；
     * inputSchema=冻结件逐字节迁入（KP3 SHA 恒等冻结，H5 断言对象）。
     * 三态开关键真值源 {@link ToolDescriptor#T4_ENABLED_KEY}。
     */
    @Bean
    public ToolCallback sparePartToolCallback(SparePartTool sparePartTool) {
        ToolDescriptor d = ToolDescriptor.T4;
        return FunctionToolCallback
                .<SparePartTool.SparePartArgs, SparePartTool.SearchOutcome>builder(
                        d.name(), (args, context) -> sparePartTool.search(args, context))
                .description(d.description())
                .inputSchema(ToolDefinitionFactory.rawT4Schema())
                .inputType(d.argsType())
                .build();
    }

    /**
     * T5 装配（P3）：委托同一入口 {@link SpareStockTool#search}；
     * inputSchema=T5 件（oneOf 二选一）；开关键真值源 {@link ToolDescriptor#T5_ENABLED_KEY}。
     *
     * 原指向件（probe 目录下的 d69-protocol 台账）在本仓从未生成，指针自始悬空——偏差 D135，
     */
    @Bean
    public ToolCallback spareStockToolCallback(SpareStockTool spareStockTool) {
        ToolDescriptor d = ToolDescriptor.T5;
        return FunctionToolCallback
                .<SpareStockTool.SpareStockArgs, SpareStockTool.StockOutcome>builder(
                        d.name(), (args, context) -> spareStockTool.search(args, context))
                .description(d.description())
                .inputSchema(ToolDefinitionFactory.rawT5Schema())
                .inputType(d.argsType())
                .build();
    }

    /**
     * T6 装配：与执行体委托同一入口 {@code TicketDraftTool#create}（C12 双入口等价）；
     * inputSchema=T6 件逐字节原文（本代净新增，SHA 登记 ``schema-sha256-r01.txt``）。
     * 开关键真值源 {@link ToolDescriptor#T6_ENABLED_KEY}；
     * 注意装配 Bean 存在性 ≠ 启用，禁用态模型可见但执行层 DISABLED 显式回断（H27 同族纪律）。
     */
    @Bean
    public ToolCallback ticketDraftToolCallback(TicketDraftTool ticketDraftTool) {
        ToolDescriptor d = ToolDescriptor.T6;
        return FunctionToolCallback
                .<TicketDraftTool.TicketDraftArgs, TicketDraftTool.DraftOutcome>builder(
                        d.name(), (args, context) -> ticketDraftTool.create(args, context))
                .description(d.description())
                .inputSchema(ToolDefinitionFactory.rawT6Schema())
                .inputType(d.argsType())
                .build();
    }
}
