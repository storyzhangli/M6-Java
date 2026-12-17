package com.zl.d64.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.zl.d64.tool.ToolDefinitionFactory;
import com.zl.d64.tool.ToolNames;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 工具入参校验器（KP3 裁决落地：networknt json-schema-validator 2.0.0 现役件、
 * draft 2020-12 meta 校验真跑，闭合 D45「v1.3 结构断言器未做 meta 校验」声明缺口，零新增依赖）。
 *
 * <p>离线保证：meta schema 与 D45 契约 Schema 均由本地资源/内嵌 dialect 解析，不发起网络请求。
 * 2.0.0 API 实测形态：{@code SchemaRegistry.withDefaultDialect(SpecificationVersion)} +
 * {@code getSchema(String, InputFormat)}（内容入口）+ {@code getSchema(SchemaLocation)}（URI 入口，
 * meta 专用；字符串单参入口是内容不是 URI，探针已证）。</p>
 *
 * <p><b>R01 H15 收敛</b>：原「5 个 {@code volatile} 字段 + 5 个私有懒加载 + 5 份内联
 * try/catch」改为<b>构造期一次装配的不可变登记表</b> + <b>唯一分派入口</b>
 * {@link #validate(String, String)}。要点三条：
 * ① 未登记工具名 <b>fail-closed 拒绝</b>，禁静默放行（原实现无此语义，靠调用方选对方法名，
 *    选错即校验错 Schema——这才是 H15 要消灭的真实风险，不只是样板数量）；
 * ② 5 个 {@code validateXxxInput} 公共签名<b>保留为薄委托</b>，实测 30 处调用/4 文件依赖它们，
 *    移除即破坏编译面（违反最小必要修改）；
 * ③ Schema 原文仍由 {@link ToolDefinitionFactory} 逐字节提供，本类不拼接、不改写（H5）。</p>
 *
 * <p>装配时机变更说明：懒加载改为构造期 eager，代价是「Schema 解析失败 → Bean 创建即失败」，
 * 收益是 fail-fast 且登记表不可变（无运行期改写面）。五件 Schema 均为冻结件且有 H6 逐字节断言，
 * 解析失败属于必须立刻暴露的构建期错误，不该推迟到首个请求。</p>
 */
@Component
public class ToolInputValidator {

    /** draft 2020-12 官方 meta schema URI（networknt 内嵌 dialect 离线解析，探针实证）。 */
    public static final String META_SCHEMA_URI = "https://json-schema.org/draft/2020-12/schema";

    private final ObjectMapper mapper = new ObjectMapper();

    private final SchemaRegistry registry =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    /**
     * H15 登记表：key={@link ToolNames} 常量值，value=对应冻结 Schema 解析产物。
     * 构造期装配完毕后以 {@code unmodifiableMap} 封死，<b>禁运行期改写</b>。
     * 用 {@link LinkedHashMap} 保序，使 {@link #registeredToolNames()} 输出稳定可读（T1→T5）。
     */
    private final Map<String, Schema> schemas;

    public ToolInputValidator() {
        Map<String, Schema> m = new LinkedHashMap<>();
        m.put(ToolNames.GET_DEVICE_STATUS,
                registry.getSchema(ToolDefinitionFactory.rawT1Schema(), InputFormat.JSON));
        m.put(ToolNames.SEARCH_FAULT_MANUAL,
                registry.getSchema(ToolDefinitionFactory.rawT2Schema(), InputFormat.JSON));
        m.put(ToolNames.QUERY_MAINTENANCE_TICKET,
                registry.getSchema(ToolDefinitionFactory.rawT3Schema(), InputFormat.JSON));
        m.put(ToolNames.QUERY_SPARE_PART,
                registry.getSchema(ToolDefinitionFactory.rawT4Schema(), InputFormat.JSON));
        m.put(ToolNames.QUERY_SPARE_STOCK,
                registry.getSchema(ToolDefinitionFactory.rawT5Schema(), InputFormat.JSON));
        m.put(ToolNames.CREATE_TICKET_DRAFT,
                registry.getSchema(ToolDefinitionFactory.rawT6Schema(), InputFormat.JSON));
        this.schemas = Collections.unmodifiableMap(m);
    }

    /**
     * 唯一分派入口（H15）：未登记工具名 fail-closed 拒绝，禁静默放行。
     * JSON 本身不可解析同样计为校验失败（INVALID_ARGS 前置，禁进执行体）。
     */
    public List<String> validate(String toolName, String inputJson) {
        Schema schema = toolName == null ? null : schemas.get(toolName);
        if (schema == null) {
            return List.of("未登记的工具名: " + toolName);
        }
        try {
            JsonNode node = mapper.readTree(inputJson);
            return schema.validate(node).stream().map(Error::toString).toList();
        } catch (Exception parseFailure) {
            return List.of("toolInput 不是合法 JSON: " + parseFailure.getClass().getSimpleName());
        }
    }

    /** 已登记工具名（只读视图，保序）：供装配自检与台账断言使用，非业务入口。 */
    public Set<String> registeredToolNames() {
        return schemas.keySet();
    }

    /**
     * 校验 toolInput 是否通过 T1 冻结 Schema；返回错误消息列表（空=通过）。
     *
     * <p>H15 后本方法与其余四个同类入口一律为<b>薄委托</b>：签名保留是因为迁移测试与契约测试
     * 共 30 处调用依赖具名入口（KP18 等价基线前提），故降级为委托而非移除。</p>
     */
    public List<String> validateDeviceStatusInput(String inputJson) {
        return validate(ToolNames.GET_DEVICE_STATUS, inputJson);
    }

    /**
     * T2 校验入口（R01）：D45 search_fault_manual 冻结 Schema（enum/pattern/minLength/
     * maxLength/topK 界/additionalProperties=false 全量生效），违规=4001 前置不进执行体（A3）。
     */
    public List<String> validateFaultManualInput(String inputJson) {
        return validate(ToolNames.SEARCH_FAULT_MANUAL, inputJson);
    }

    /**
     * T3 校验入口：D45 query_maintenance_ticket 冻结 Schema（KP3 逐字节 SHA 恒等；
     * pattern/additionalProperties=false/anyOf 至少一过滤条件全量生效），违规=4001 前置
     * 不进执行体（防全量枚举=LLM06 谓词约束的运行面强制）。
     */
    public List<String> validateMaintenanceTicketInput(String inputJson) {
        return validate(ToolNames.QUERY_MAINTENANCE_TICKET, inputJson);
    }

    /**
     * T4 校验入口（P2）：query_spare_part 冻结 Schema（partKeyword required+长度界、
     * faultCode pattern、additionalProperties=false 全量生效），违规=4001 前置不进执行体。
     */
    public List<String> validateSparePartInput(String inputJson) {
        return validate(ToolNames.QUERY_SPARE_PART, inputJson);
    }

    /**
     * T5 校验入口（P3）：query_spare_stock Schema——<b>oneOf 二选一</b>（partCode /
     * deviceModel 恰选其一）在本层即拒绝同缺同填（NEG 用例锚点），违规=4001 前置。
     */
    public List<String> validateSpareStockInput(String inputJson) {
        return validate(ToolNames.QUERY_SPARE_STOCK, inputJson);
    }

    /**
     * meta 校验（C05/C06 证据入口）：把任意 Schema 文本作为数据对照 2020-12 meta schema 校验。
     *
     * <p>语义禁动（§8.1）：本方法走 <b>URI 入口</b>{@code getSchema(SchemaLocation)}，
     * 与内容入口不可互换；URI 单参入口只此一处使用。</p>
     */
    /** T6 草稿创建入参校验入口（ 新增；Schema 原文仍由 ToolDefinitionFactory 逐字节提供）。 */
    public List<String> validateTicketDraftInput(String inputJson) {
        return validate(ToolNames.CREATE_TICKET_DRAFT, inputJson);
    }

    public List<String> validateSchemaAgainstMeta(String schemaJson) {
        try {
            JsonNode node = mapper.readTree(schemaJson);
            Schema meta = registry.getSchema(SchemaLocation.of(META_SCHEMA_URI));
            return meta.validate(node).stream().map(Error::toString).toList();
        } catch (Exception e) {
            return List.of("meta 校验执行失败: " + e);
        }
    }

    /**
     * toolInput 规范化（key 排序+去空白，Jackson 树重序列化）：digest 前的稳定形态。
     * 语义禁动（§8.1）——{@code argsDigest} 稳定形态前置依赖本方法。
     */
    public String canonicalize(String inputJson) {
        try {
            JsonNode root = mapper.readTree(inputJson);
            return mapper.writeValueAsString(sortedCopy(root));
        } catch (Exception e) {
            return inputJson;
        }
    }

    private Object sortedCopy(JsonNode node) {
        if (node.isObject()) {
            TreeMap<String, Object> map = new TreeMap<>();
            node.properties().forEach(p -> map.put(p.getKey(), sortedCopy(p.getValue())));
            return map;
        }
        if (node.isArray()) {
            List<Object> list = new java.util.ArrayList<>();
            node.forEach(child -> list.add(sortedCopy(child)));
            return list;
        }
        return node.isValueNode() ? mapper.convertValue(node, Object.class) : node.textValue();
    }
}
