package com.zl.d72.tool.meta;

import com.zl.d72.tool.ToolNames;

import java.util.List;

/**
 * 工具扩展风险元数据（D45 frameworkFact 偏差 D3 裁决落码：框架 {@code ToolMetadata} 只有
 * returnDirect()，riskLevel/sideEffect/dataOrigin/deadlineMs/allowedFields 属<b>本项目扩展
 * 元数据</b>，以自建 record 承载，禁塞框架接口签名）。
 *
 * <p>取值逐字来自 D45 {@code tool-catalog.json} T1 条目（H4 只读消费），本常量即运行面唯一载体。</p>
 *
 * @param toolName      工具名（ToolNames 常量）
 * @param riskLevel     风险级（R1/R2）
 * @param sideEffect    副作用声明（T1=NONE，全链零写库为 H3 可证事实）
 * @param dataOrigin    数据源类型（AVAILABLE/DERIVED/MISSING）
 * @param dataSource    审计数据源标签（封闭枚举字面值；T1=conversation_projection，
 *                      catalog 原文 dataSource 长句属叙事注记，机读值从 audit schema 枚举，裁决留痕协议）
 * @param deadlineMs    单工具 deadline（catalog T1=5000，≤ R1 上限 30000）
 * @param allowedFields 出参白名单（catalog 七字段，含 sourceType/origin 派生位）
 * @param authzRule     授权规则叙事（审计/文档引用用）
 */
public record ToolRiskMetadata(String toolName,
                               String riskLevel,
                               String sideEffect,
                               String dataOrigin,
                               String dataSource,
                               long deadlineMs,
                               List<String> allowedFields,
                               String authzRule) {

    /** T1 实例：D45 catalog 逐字冻结值。 */
    public static final ToolRiskMetadata T1_DEVICE_STATUS = new ToolRiskMetadata(
            ToolNames.GET_DEVICE_STATUS,
            "R1",
            "NONE",
            "DERIVED",
            "conversation_projection",
            5000L,
            List.of("deviceSerial", "deviceModel", "faultCode", "occurrenceInfo",
                    "observedSymptoms", "sourceType", "origin"),
            "PermissionScope.of(AuthContext)：deviceSerial ∈ deviceScopes OR '*'，否则 DENY 4030；"
                    + "ANON/expired 在 enabled 态 Filter 层已 fail-closed");

    /** 出参白名单判定（T1-COND-1/D2：未实证字段——运行状态枚举、最后更新时间——绝不出现）。 */
    public boolean isAllowedField(String field) {
        return allowedFields.contains(field);
    }

    /**
     * T2 实例：D45 catalog search_fault_manual 逐字冻结值（R1/NONE/AVAILABLE/5000/六字段）。
     * dataSource 常量为审计回落位——H7/D8 裁决：实际命中路（corpus|rag_vector_store）
     * 由执行体结果覆写（audit dataSourceOverride），禁串 T1 值。
     */
    public static final ToolRiskMetadata T2_FAULT_MANUAL = new ToolRiskMetadata(
            ToolNames.SEARCH_FAULT_MANUAL,
            "R1",
            "NONE",
            "AVAILABLE",
            "corpus",
            5000L,
            List.of("chunkId", "documentId", "section", "page", "excerpt", "similarity"),
            "检索结果逐 chunk PermissionScope.matches(chunkTenant, chunkDept, chunkDevice) 过滤"
                    + "（第三→第四消费点同代数）");

    /**
     * T3 实例：D45 catalog query_maintenance_ticket 逐字冻结值（R2/NONE/MISSING/8000/11 字段）。
     * 取值源=docs/evidence/D45/r01/tool-catalog.json T3 条目（H4 只读消费；协议登记逐字对照）。
     * dataOrigin=MISSING（auditEvent 叙事：MISSING 被调用在日志面直接可发现——C-3 可观测性锚）；
     * dataSource 机读值=conversation_projection（候选=对话内投影，audit schema 封闭枚举内取值，
     * 同 T1 裁决范式「catalog 长句属叙事注记」）。
     */
    public static final ToolRiskMetadata T3_MAINTENANCE_TICKET = new ToolRiskMetadata(
            ToolNames.QUERY_MAINTENANCE_TICKET,
            "R2",
            "NONE",
            "MISSING",
            "conversation_projection",
            8000L,
            List.of("symptomSummary", "ticketCategory", "deviceModel", "faultCode",
                    "observedSymptoms", "missingInformation", "uncertaintyNote",
                    "candidateStatus", "confidenceLevel", "sourceType", "origin"),
            "候选投影仅取当前会话（conversationId 服务端上下文绑定，模型参数不含会话指针）；"
                    + "跨租户 DENY 4030");

    /**
     * T4 实例：D45 catalog query_spare_part 逐字冻结值（R2/NONE/MISSING/8000/6 字段，
     * allowedFields 原序原样—— 授权①的时效三元组走 catalog 追加键
     *
     * 身份=手册摘录检索（非库存/非价格，C-6/H2）；dataSource 机读值=corpus（检索语义同
     * T2，audit schema 封闭枚举内取值，同「catalog 长句属叙事注记」裁决范式）；
     * dataOrigin=MISSING 为 catalog 逐字（库存台账语义无源——T5 上线不改变 T4 该值，H13）。
     */
    public static final ToolRiskMetadata T4_SPARE_PART = new ToolRiskMetadata(
            ToolNames.QUERY_SPARE_PART,
            "R2",
            "NONE",
            "MISSING",
            "corpus",
            8000L,
            List.of("chunkId", "documentId", "section", "page", "excerpt", "origin"),
            "同 T2：检索结果逐 chunk PermissionScope.matches(chunkTenant, chunkDept, chunkDevice)"
                    + " 过滤，Top-K 之前下推；跨租户 DENY 4030");

    /**
     * T5 实例： 授权②新增（catalog 追加条目逐字，任务书 §8.3）。
     * dataOrigin=AVAILABLE（建表后由 MISSING 转正，转正依据登记协议件——KP9 建表实证）；
     * origin=SPARE_STOCK_RECORD；权限键三件套（tenantId/deptId）与 freshness_ttl_ms
     * <b>禁入出参</b>（H3）；allowedFields=§8.2 出参白名单 10 项。
     */
    public static final ToolRiskMetadata T5_SPARE_STOCK = new ToolRiskMetadata(
            ToolNames.QUERY_SPARE_STOCK,
            "R2",
            "NONE",
            "AVAILABLE",
            "spare_stock_table",
            8000L,
            List.of("partCode", "partName", "deviceModel", "availability", "quantity",
                    "quantityUnit", "stockUpdatedAt", "isStale", "sourceSystem", "origin"),
            "权限按 tenant_id/dept_id 服务端下推且先于分页与 limit（S-07）；"
                    + "越权 DENY 4030；数据源不可达 BACKEND_FAIL+5030（D15，禁进矩阵）");

    /**
     * T6 实例（ 新增）：riskLevel=R2（同 T3/T4/T5 族），sideEffect=<b>DRAFT_ONLY</b>——
     * 本值是本项目扩展字段的<b>新取值</b>（非 ToolOutcome，不触封闭枚举），
     * 语义=「仅写 one_ticket_draft 草稿表，零正式工单、零派单」，即 H23 的元数据表达。
     * deadlineMs=<b>5000</b>（H29 恒等条件：等于 max(T1,T2)，禁更高，否则链级 29000 破裂）。
     * allowedFields 显式白名单，{@code draftKey} 与 {@code userId} <b>禁入出参</b>——
     * 键值本身是幂等锚，回给模型等于让模型下一轮自报锚值，去重主体就此失守。
     */
    public static final ToolRiskMetadata T6_TICKET_DRAFT = new ToolRiskMetadata(
            ToolNames.CREATE_TICKET_DRAFT,
            "R2",
            "DRAFT_ONLY",
            "AVAILABLE",
            "ticket_draft_table",
            5000L,
            List.of("draftId", "draftStatus", "faultCode", "windowBucket", "deviceModel",
                    "symptomSummary", "ticketCategory", "keySource", "idempotentHit", "origin"),
            "去重主体 userId 取服务端 AuthContext，模型入参无此位（缺失即 DENIED 4030）；"
                    + "全链禁触正式建单端口（H23 物理分离），正式建单口实现类数恒 1");

    /**
     * 未注册/未实装工具名的审计元数据（§3.3/CC-1：元数据记 UNKNOWN，
     * <b>禁再默认取 T1 面</b>——D46 FIX-2 只修了名字忠实，本轮补元数据忠实）。
     */
    public static final ToolRiskMetadata UNKNOWN_METADATA = new ToolRiskMetadata(
            "unknown",
            "UNKNOWN",
            "UNKNOWN",
            "UNKNOWN",
            "UNKNOWN",
            5000L,
            List.of(),
            "未注册工具名：无授权元数据，显式 BACKEND_FAIL 5000，审计仅名字忠实");

    /**
     * 按实际 toolName 查表分派（H7 必修：替代 ToolExecutionService 的 T1 硬编码）。
     * T1/T2/T3/T4/T5 → 注册实例（C-07：禁回落 UNKNOWN）；其余 → {@link #UNKNOWN_METADATA}
     * （调用方负责把实际名记入审计）。
     */
    public static ToolRiskMetadata of(String toolName) {
        if (T1_DEVICE_STATUS.toolName().equals(toolName)) {
            return T1_DEVICE_STATUS;
        }
        if (T2_FAULT_MANUAL.toolName().equals(toolName)) {
            return T2_FAULT_MANUAL;
        }
        if (T3_MAINTENANCE_TICKET.toolName().equals(toolName)) {
            return T3_MAINTENANCE_TICKET;
        }
        if (T4_SPARE_PART.toolName().equals(toolName)) {
            return T4_SPARE_PART;
        }
        if (T5_SPARE_STOCK.toolName().equals(toolName)) {
            return T5_SPARE_STOCK;
        }
        if (T6_TICKET_DRAFT.toolName().equals(toolName)) {
            return T6_TICKET_DRAFT;
        }
        return UNKNOWN_METADATA;
    }
}
