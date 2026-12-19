package com.zl.d66.tool;

import com.zl.d66.tool.FaultManualSearchTool;

/**
 * 工具名常量（D45 tool-catalog 冻结名，禁字面量散落）。
 *
 * <p>在册执行面：T1（D46 实装）、T2（D47 R01 实装）、T3（D48 实装）、
 * T4（D49 实装——手册摘录检索身份）、T5（D49 实装——备件库存只读，授权②建模）、
 * T6（ 实装——工单草稿与幂等键；全仓唯一业务写面，作用域限 {@code one_ticket_draft}）。</p>
 *
 * <p><b>D1 纠偏留痕</b>：本文件旧注释把 D45 C-6 契约「库存/价格语义永久不入
 * {@code query_spare_part} 出参」<b>放大</b>成「T4 执行体禁止出现（T4-COND-6）」，
 * 并把 {@code query_maintenance_ticket} 误标为「本轮不实装」（T3 实际 D48 已实装）。
 * C-6 原文禁的是<b>字段语义</b>而非执行体。元规则（任务书 §3 D1）：
 * <b>注释与契约原文冲突时以契约原文为准，禁以注释覆盖契约</b>。</p>
 */
public final class ToolNames {

    /** T1 只读设备状态投影查询（R1/NONE/DERIVED）。 */
    public static final String GET_DEVICE_STATUS = "get_device_status";

    /** T2 故障手册检索（R01 实装，见 {@link FaultManualSearchTool}）。 */
    public static final String SEARCH_FAULT_MANUAL = "search_fault_manual";

    /** T3 维修工单候选投影查询（D48 实装，见 {@code MaintenanceTicketTool}）。 */
    public static final String QUERY_MAINTENANCE_TICKET = "query_maintenance_ticket";

    /**
     * T4 备件<b>手册摘录</b>检索（D49 实装，见 {@code SparePartTool}）。
     * 身份=catalog 冻结的「手册提及的备件条目文本检索」：<b>非库存查询、非价格查询</b>；
     * 库存/价格语义永久禁入本工具出参（C-6/H2），库存面由 T5 承接（H13 双轨物理分离）。
     */
    public static final String QUERY_SPARE_PART = "query_spare_part";

    /**
     * T5 备件库存只读查询（D49 授权②新增工具名，见 {@code SpareStockTool}）。
     * 数据源=本轮新建 {@code one_spare_stock} 表（H12 前缀令）；只读零业务写（H1），
     * 四态可用量+数量/单位/库存时刻+新鲜度，{@code STALE} 属成功态（§8.3）。
     */
    public static final String QUERY_SPARE_STOCK = "query_spare_stock";

    /**
     * T6 工单草稿创建（ R1 新增，见 {@code TicketDraftTool}）。
     * 身份=草稿面：只产 PENDING_APPROVAL 草稿（H26），禁触正式建单口（H23）；
     * 重复调用由幂等键去重并回既有 draftId（H24/H27/H28），不重复生成有效工单。
     */
    public static final String CREATE_TICKET_DRAFT = "create_ticket_draft";

    private ToolNames() {
    }
}
