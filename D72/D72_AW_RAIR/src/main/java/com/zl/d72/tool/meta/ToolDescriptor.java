package com.zl.d72.tool.meta;

import com.zl.d72.tool.DeviceStatusTool;
import com.zl.d72.tool.FaultManualSearchTool;
import com.zl.d72.tool.MaintenanceTicketTool;
import com.zl.d72.tool.SparePartTool;
import com.zl.d72.tool.SpareStockTool;
import com.zl.d72.tool.TicketDraftTool;
import com.zl.d72.tool.ToolDefinitionFactory;
import com.zl.d72.tool.ToolNames;
import com.zl.d72.tool.meta.ToolRiskMetadata;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 工具注册描述符（R01 <b>H16</b> 落地，任务书 §8.2 原样目标形态）。
 *
 * <p>要收口的分裂事实（实测，非推断）：同一工具的六个属性此前分散在四处独立书写——
 * 名称在 {@link ToolNames}、Schema 资源路径与描述在 {@link ToolDefinitionFactory}、
 * 风险元数据（含 {@code deadlineMs}）在 {@link ToolRiskMetadata}、开关键在三个执行体的
 * {@code @Value} 里。且 {@code ToolRiskMetadata} 的 {@code toolName} 是<b>重复字面量</b>
 * （写 "get_device_status" 而非引用 {@code ToolNames.GET_DEVICE_STATUS}）——
 * 改名时编译器不会提醒你四处都改了，这正是 D19/D20 型漂移的成因。</p>
 *
 * <p>本 record 是<b>聚合视图</b>而非新真值源：六个字段全部取自既有具名常量，
 * <b>禁</b>在此重新抄写任何字面量（否则只是把第四份副本加进来）。
 * 消费方（{@code ToolRegistry} 装配、台账断言、探针）改为读描述符即可一处对齐。</p>
 *
 * <p>{@link #enabledKey} 特例：Spring {@code @Value} 注解值必须是编译期常量，
 * record 访问器不满足，故开关键另以 {@code public static final String} 形式在本类声明，
 * 执行体侧写 {@code @Value("${" + ToolDescriptor.T3_ENABLED_KEY + ":false}")}——
 * 拼接常量表达式合法，且真值源仍是本类唯一一处。</p>
 *
 * @param name           工具名（= {@link ToolNames} 常量值，注册表键）
 * @param schemaResource classpath Schema 原文路径（逐字节冻结件，禁字段级重拼）
 * @param description    模型可见描述（逐字取 D45 tool-catalog 条目）
 * @param meta           扩展风险元数据（含 {@code deadlineMs} 唯一真值源）
 * @param enabledKey     三态开关键；空串=无开关恒启用（T1/T2）
 * @param argsType       入参类型（装配面 {@code inputType(...)} 用）
 */
public record ToolDescriptor(String name,
                             String schemaResource,
                             String description,
                             ToolRiskMetadata meta,
                             String enabledKey,
                             Class<?> argsType) {

    /** 无三态开关（T1/T2 恒启用）的显式占位值，禁写成 {@code null} 以免调用方漏判。 */
    public static final String ENABLED_KEY_NONE = "";

    // 开关键唯一真值源（供执行体 @Value 常量拼接引用，H16 禁第二份字面量）。
    public static final String T3_ENABLED_KEY = "app.tool.t3.enabled";
    public static final String T4_ENABLED_KEY = "app.tool.t4.enabled";
    public static final String T5_ENABLED_KEY = "app.tool.t5.enabled";
    /**
     * T6 开关键。命名走<b>无代际号</b>形态（app.ticket.draft.enabled）——
     * 原指向的 `d72-protocol.json` 在本仓不存在（偏差 D135，2026-12-08 用户裁决后改注释面闭合）。
     */
    public static final String T6_ENABLED_KEY = "app.ticket.draft.enabled";
    /** T6 去重窗口秒键（<b>H25</b> 全仓唯一读取点，默认值只写在 application.yml）。 */
    public static final String T6_WINDOW_SECONDS_KEY = "app.ticket.draft.window-seconds";

    /** T1：只读设备状态投影。 */
    public static final ToolDescriptor T1 = new ToolDescriptor(
            ToolNames.GET_DEVICE_STATUS,
            ToolDefinitionFactory.T1_SCHEMA_RESOURCE,
            ToolDefinitionFactory.T1_DESCRIPTION,
            ToolRiskMetadata.T1_DEVICE_STATUS,
            ENABLED_KEY_NONE,
            DeviceStatusTool.DeviceStatusArgs.class);

    /** T2：故障手册检索。 */
    public static final ToolDescriptor T2 = new ToolDescriptor(
            ToolNames.SEARCH_FAULT_MANUAL,
            ToolDefinitionFactory.T2_SCHEMA_RESOURCE,
            ToolDefinitionFactory.T2_DESCRIPTION,
            ToolRiskMetadata.T2_FAULT_MANUAL,
            ENABLED_KEY_NONE,
            FaultManualSearchTool.FaultManualArgs.class);

    /** T3：维修工单候选投影。 */
    public static final ToolDescriptor T3 = new ToolDescriptor(
            ToolNames.QUERY_MAINTENANCE_TICKET,
            ToolDefinitionFactory.T3_SCHEMA_RESOURCE,
            ToolDefinitionFactory.T3_DESCRIPTION,
            ToolRiskMetadata.T3_MAINTENANCE_TICKET,
            T3_ENABLED_KEY,
            MaintenanceTicketTool.TicketArgs.class);

    /** T4：备件手册摘录检索。 */
    public static final ToolDescriptor T4 = new ToolDescriptor(
            ToolNames.QUERY_SPARE_PART,
            ToolDefinitionFactory.T4_SCHEMA_RESOURCE,
            ToolDefinitionFactory.T4_DESCRIPTION,
            ToolRiskMetadata.T4_SPARE_PART,
            T4_ENABLED_KEY,
            SparePartTool.SparePartArgs.class);

    /** T5：备件库存只读查询。 */
    public static final ToolDescriptor T5 = new ToolDescriptor(
            ToolNames.QUERY_SPARE_STOCK,
            ToolDefinitionFactory.T5_SCHEMA_RESOURCE,
            ToolDefinitionFactory.T5_DESCRIPTION,
            ToolRiskMetadata.T5_SPARE_STOCK,
            T5_ENABLED_KEY,
            SpareStockTool.SpareStockArgs.class);

    /** T6：工单草稿创建（ 新增，唯一业务写面）。 */
    public static final ToolDescriptor T6 = new ToolDescriptor(
            ToolNames.CREATE_TICKET_DRAFT,
            ToolDefinitionFactory.T6_SCHEMA_RESOURCE,
            ToolDefinitionFactory.T6_DESCRIPTION,
            ToolRiskMetadata.T6_TICKET_DRAFT,
            T6_ENABLED_KEY,
            TicketDraftTool.TicketDraftArgs.class);

    /** 按 {@link #name()} 索引的不可变登记表（构造期一次装配，禁运行期改写）。 */
    private static final Map<String, ToolDescriptor> BY_NAME;

    static {
        Map<String, ToolDescriptor> m = new LinkedHashMap<>();
        for (ToolDescriptor d : java.util.List.of(T1, T2, T3, T4, T5, T6)) {
            ToolDescriptor prev = m.put(d.name(), d);
            if (prev != null) {
                throw new IllegalStateException("描述符登记表工具名重复: " + d.name());
            }
        }
        BY_NAME = java.util.Collections.unmodifiableMap(m);
    }

    /** 全部在册描述符（保序 T1→T6）。 */
    public static Collection<ToolDescriptor> all() {
        return BY_NAME.values();
    }

    /** 按名取描述符；未登记返回 {@code null}（调用方须显式处理，禁静默兜底）。 */
    public static ToolDescriptor of(String toolName) {
        return toolName == null ? null : BY_NAME.get(toolName);
    }

    /** 在册工具名只读视图（台账与装配自检用）。 */
    public static Set<String> names() {
        return BY_NAME.keySet();
    }

    /** 该工具是否有三态开关（T1/T2 返回 false）。 */
    public boolean hasEnabledKey() {
        return !ENABLED_KEY_NONE.equals(enabledKey);
    }
}
