package com.zl.d64.tool;

import com.zl.d64.tool.ToolNames;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StreamUtils;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * 契约原样装配工厂（H9/D45 R-G2：手工 inputSchema，禁 victools 反射生成，禁手抄改写）。
 *
 * <p>D45 冻结 Schema（{@code docs\evidence\D45\r01\schemas\} 四件 T1/T2/T3/T4，T4 由
 * KP3 迁入）以 <b>逐字节副本</b>形式置于 classpath {@code tools/}（骨架代际扁平化目录，
 * 常量路径与磁盘实况一致——R03 扫描 D7 口径纠偏：旧注释误写 {@code d64/tools/}），
 * 本工厂读入原文直接喂给
 * {@link DefaultToolDefinition.Builder#inputSchema(String)}——运行时
 * {@code ToolDefinition.inputSchema()} 与 D45 原文逐字节相等（C04 断言对象）。</p>
 *
 * <p>注意：Schema 内的 {@code $id=https://zl.d45/...} 与描述文本属 D45 契约原文，
 * 按 H4「只读禁重写」保留，<b>不得</b>做代际字样替换；其历史标识语义以双文档说明。</p>
 */
public final class ToolDefinitionFactory {

    /** T1 Schema 的 classpath 资源路径（构建期逐字节复制自 D45，SHA 见协议 schemaSha256）。 */
    public static final String T1_SCHEMA_RESOURCE = "tools/get_device_status.schema.json";

    /** T1 description（R2-⑤ 对齐：真值源=classpath get_device_status.schema.json 顶层 description，两侧同源；T1–T5 逐字取文件原文，禁手抄与改写）。 */
    public static final String T1_DESCRIPTION =
            "T1 R1 只读。查询当前会话内已重建的设备信息投影（DeviceInformation，服务不持有不落库）。身份与可见域不在此声明——由服务端 ToolContext→AuthContext→PermissionScope 裁决（H2）：本 Schema 禁出现 tenantId/deptId/deviceScopes/role/userId 字段。";

    /**
     * 组装 T1 ToolDefinition：name/description/inputSchema 三要素全部原样，无任何字段级重拼。
     */
    public static ToolDefinition forDeviceStatus() {
        return DefaultToolDefinition.builder()
                .name(ToolNames.GET_DEVICE_STATUS)
                .description(T1_DESCRIPTION)
                .inputSchema(rawT1Schema())
                .build();
    }

    /**
     * 读取 classpath Schema 原文（UTF-8，逐字节）。供装配与校验器共用；每次读取，无缓存副作用。
     */
    public static String rawT1Schema() {
        return readRaw(T1_SCHEMA_RESOURCE);
    }

    public static final String T2_SCHEMA_RESOURCE = "tools/search_fault_manual.schema.json";

    /** T2 description（R2-⑤ 对齐：真值源=classpath search_fault_manual.schema.json 顶层 description，两侧同源；T1–T5 逐字取文件原文，禁手抄与改写）。 */
    public static final String T2_DESCRIPTION =
            "T2 R1 只读，唯一 AVAILABLE 数据源（knowledge/equipment-fault-corpus.json 实测 3 文档 8 chunk + d45_vector_store RAG 检索链路）。检索范围仍受 PermissionScope 过滤（chunk 级 tenant/dept/device 代数，第四消费点）。禁身份字段（H2）。topK 服务端封顶 5（LLM06）。";

    /**
     * 组装 T2 ToolDefinition：三要素全部原样（KP6 裁决=FunctionToolCallback 唯一装配路径的
     * 定义面，与 T1 同法禁字段级重拼）。
     */
    public static ToolDefinition forFaultManualSearch() {
        return DefaultToolDefinition.builder()
                .name(ToolNames.SEARCH_FAULT_MANUAL)
                .description(T2_DESCRIPTION)
                .inputSchema(rawT2Schema())
                .build();
    }

    /** 读取 T2 classpath Schema 原文（UTF-8，逐字节）。 */
    public static String rawT2Schema() {
        return readRaw(T2_SCHEMA_RESOURCE);
    }

    /**
     * T3 Schema 的 classpath 资源路径（D48 R01 KP3 逐字节迁入自 D45，
     */
    public static final String T3_SCHEMA_RESOURCE = "tools/query_maintenance_ticket.schema.json";

    /** T3 description（R2-⑤ 对齐：真值源=classpath query_maintenance_ticket.schema.json 顶层 description，两侧同源；T1–T5 逐字取文件原文，禁手抄与改写）。 */
    public static final String T3_DESCRIPTION =
            "T3 R2 只读候选投影。数据源 MISSING（无工单表；FaultTicketCandidate 仅对话内不落库；FormalTicketPort 结构级禁用）。执行体后轮且默认禁用；本轮交付契约。禁身份字段（H2）；禁建单/派单参数。谓词约束：至少一个过滤条件（防全量枚举，LLM06）。";

    /**
     * 组装 T3 ToolDefinition：三要素全部原样（与 T1/T2 同法禁字段级重拼；
     * H5=FunctionToolCallback+手工 inputSchema 唯一装配路径）。
     */
    public static ToolDefinition forMaintenanceTicketQuery() {
        return DefaultToolDefinition.builder()
                .name(ToolNames.QUERY_MAINTENANCE_TICKET)
                .description(T3_DESCRIPTION)
                .inputSchema(rawT3Schema())
                .build();
    }

    /** 读取 T3 classpath Schema 原文（UTF-8，逐字节）。 */
    public static String rawT3Schema() {
        return readRaw(T3_SCHEMA_RESOURCE);
    }

    /**
     * T4 Schema 的 classpath 资源路径（KP3 逐字节迁入自 D45，
     * SHA-256=AB7AE9F3…64EA2（1017B）登记于 ``schema-sha256-r01.txt``；H5 恒等断言对象（同方法锚）。
     * 旧注释「禁顺手迁入」属 D1 放大表述，已按契约原文纠偏。
     */
    public static final String T4_SCHEMA_RESOURCE = "tools/query_spare_part.schema.json";

    /** T4 description（R2-⑤ 对齐：真值源=classpath query_spare_part.schema.json 顶层 description，两侧同源；T1–T5 逐字取文件原文，禁手抄与改写）。 */
    public static final String T4_DESCRIPTION =
            "T4 R2（REJECT 后收缩形态）：原议「备件名/适配型号/建议动作+库存/价格」中库存与价格字段被评审 REJECT（无数据源且模型会据此生成生产性结论），收缩为「手册提及的备件条目文本检索」。数据源 MISSING（无 spare/inventory 表，仅 corpus 文本提及）。partKeyword 必填防全库枚举（LLM06）。禁身份字段（H2）。";

    /**
     * 组装 T4 ToolDefinition：三要素全部原样（与 T1/T2/T3 同法禁字段级重拼）。
     */
    public static ToolDefinition forSparePartSearch() {
        return DefaultToolDefinition.builder()
                .name(ToolNames.QUERY_SPARE_PART)
                .description(T4_DESCRIPTION)
                .inputSchema(rawT4Schema())
                .build();
    }

    /** 读取 T4 classpath Schema 原文（UTF-8，逐字节）。 */
    public static String rawT4Schema() {
        return readRaw(T4_SCHEMA_RESOURCE);
    }

    /**
     * T5 Schema 的 classpath 资源路径（P1 新件，oneOf 二选一结构件）。
     *
     * <p><b>SHA 锚更正（R01 缺陷扫描，P-1 结案）</b>：本注释原记 {@code D78D384D…CB6E8D
     * （1310B）}，该值是 <b>D49 件的哈希</b>，被代际迁移原样带入而对  件恒不成立——
     * 不是 D45 冻结件回灌问题（T5 本就不在 D45 四件套内，{@code d45ByteCompare=ABSENT} 属正常）。
     *  件实测 {@code FF26FBF2…95481（1306B）}，与 D49 件<b>仅两行不同</b>（逐行比对留痕见
     * <ol>
     *   <li>{@code $id}：{@code https://zl.d49/…} → {@code https://zl.d64/…}——代际迁移<b>应然</b>；</li>
     *   <li>{@code description} 内 {@code （D49 授权②建模）} → {@code （授权②建模）}——
     *       迁移 token 替换的<b>副损</b>（删 4 字节 ASCII），属注释性文本，
     *       不参与任何 validation 关键字。</li>
     * </ol>
     *
     * <p>{@code $id}/{@code description} 均为 annotation 关键字，<b>校验语义零变化</b>；
     * 故  侧改锚为  实测值是正确处置，回灌 D49 字节反而会把 {@code zl.d49} 的 {@code $id}
     * 留在  模块内。
     * 忽略 {@code $id}/{@code description} 深度相等断言持续锁定。</p>
     */
    public static final String T5_SCHEMA_RESOURCE = "tools/query_spare_stock.schema.json";

    /** T5 description（R2-⑤ 对齐：真值源=classpath query_spare_stock.schema.json 顶层 description，两侧同源；T1–T5 逐字取文件原文，禁手抄与改写）。 */
    public static final String T5_DESCRIPTION =
            "T5 R2（授权②建模）：备件库存台账只读查询。partCode 与 deviceModel 二者必居其一（防全表枚举，LLM06 过度代理同闸）；数据源=one_spare_stock（H12 前缀令建表，KP9 快照实证）。availability 四态封闭 IN_STOCK/OUT_OF_STOCK/UNKNOWN/STALE；quantity NULL=未知与 0=零库存语义不同禁折叠（KP10）；STALE 是成功态非失败态（§8.3）。禁身份字段入出参（H3）；本工具出参禁含手册摘录语义（H13 双轨互斥）。数据源不可达走 5030 DATA_SOURCE_UNAVAILABLE（映射 BACKEND_FAIL，D15，禁进权限矩阵）。";

    /** 组装 T5 ToolDefinition：三要素全部原样（与 T1–T4 同法禁字段级重拼）。 */
    public static ToolDefinition forSpareStockSearch() {
        return DefaultToolDefinition.builder()
                .name(ToolNames.QUERY_SPARE_STOCK)
                .description(T5_DESCRIPTION)
                .inputSchema(rawT5Schema())
                .build();
    }

    /** 读取 T5 classpath Schema 原文（UTF-8，逐字节）。 */
    public static String rawT5Schema() {
        return readRaw(T5_SCHEMA_RESOURCE);
    }

    /**
     * T6 Schema 的 classpath 资源路径（ 净新增第 6 件，非 D45 冻结件，无逐字节旁证）。
     */
    public static final String T6_SCHEMA_RESOURCE = "tools/create_ticket_draft.schema.json";

    /**
     * T6 description（ 新增工具，无 D45 catalog 条目可逐字引用，故本串即唯一真值源）。
     * 措辞刻意写明「草稿」「不建正式工单」「重复调用不重复生成」三点，
     * 使模型侧无法把本工具误读为建单动作（H23/H26 的模型可见面防线）。
     */
    public static final String T6_DESCRIPTION =
            "创建维修工单草稿（待人工审批，不创建正式工单）；同一用户同一故障码在同一去重窗口内重复调用不会重复生成草稿。";



    /** 读取 T6 classpath Schema 原文（UTF-8，逐字节）。 */
    public static String rawT6Schema() {
        return readRaw(T6_SCHEMA_RESOURCE);
    }


    private static String readRaw(String resource) {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("D45 冻结 Schema 资源读取失败: " + resource, e);
        }
    }

    private ToolDefinitionFactory() {
    }
}
