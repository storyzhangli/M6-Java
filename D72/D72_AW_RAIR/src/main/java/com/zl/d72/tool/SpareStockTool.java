package com.zl.d72.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d72.access.AccessProperties;
import com.zl.d72.access.AuthContext;
import com.zl.d72.access.PermissionScope;
import com.zl.d72.common.ResultCode;
import com.zl.d72.one.spare.OneSpareStockService;
import com.zl.d72.one.spare.po.OneSpareStockPO;
import com.zl.d72.tool.MaintenanceTicketTool;
import com.zl.d72.tool.ToolContextKeys;
import com.zl.d72.tool.ToolOutcome;
import com.zl.d72.tool.meta.ToolDescriptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T5 备件<b>库存</b>查询执行体（P3；双轨架构库存轨，H13 与 T4 物理分离）。
 *
 * <p><b>数据源唯一性</b>：{@code one_spare_stock} 表（{@link OneSpareStockService}，
 * 租户/部门谓词下推先于截断 S-07）；<b>禁</b>语料摘录、工单候选、诱饵历史表等
 * 非台账来源充当库存答案（任务书 §8 禁令）。</p>
 *
 * <p><b>语义红线（KP10/S-02/S-03/S-04）</b>：{@code quantity} 的 null（未知）与 0
 * （无库存）经 {@link Map} 显式键位原样序列化，<b>禁任何归一折叠</b>；单位与数量成对
 * 输出，缺单位行如实 unit=null；STALE=「曾有过库存，当前时效不明」的<b>成功态</b>
 * （200/EMPTY 之外的正常命中），判定= {@code stockUpdatedAt + freshnessTtlMs < now}，
 * 输出必带 stockUpdatedAt，三时间列禁互替。</p>
 *
 * <p><b>错误码分辨（S-08/D15）</b>：数据源故障（{@link DataAccessException}）=
 * BACKEND_FAIL + {@code 5030}；其余内部异常= BACKEND_FAIL + {@code 5000}——两类审计
 * 记录可分辨，源故障禁伪装 5000，5030 禁进权限矩阵（H9-②）。</p>
 */
@Component
public class SpareStockTool {

    private static final Logger log = LoggerFactory.getLogger(SpareStockTool.class);

    /** 载荷封顶（T2/T4 同口径，保头裁尾显式 truncated）。 */
    static final int RESULT_BYTES_CAP = 6000;

    /** catalog outputInvariant 逐字（H7：库存记录来源，非手册摘录反冒充位）。 */
    static final String ORIGIN_SPARE_STOCK_RECORD = "SPARE_STOCK_RECORD";

    static final String AVAIL_IN_STOCK = "IN_STOCK";
    static final String AVAIL_OUT_OF_STOCK = "OUT_OF_STOCK";
    static final String AVAIL_UNKNOWN = "UNKNOWN";
    static final String AVAIL_STALE = "STALE";

    /** T5 入参（Schema oneOf 二选一在服务端边界层先验，执行体二重校验）。 */
    public record SpareStockArgs(String partCode, String deviceModel) {
    }

    /** 执行体业务结果（T4 同型）。 */
    public record StockOutcome(ToolOutcome outcome, String errorCode, String payloadJson,
                               Integer resultCount, Integer resultBytes, boolean contextFailure) {
    }

    private final OneSpareStockService stockService;
    private final AccessProperties accessProperties;
    private final boolean toolEnabled;
    private final ObjectMapper mapper = new ObjectMapper();

    public SpareStockTool(OneSpareStockService stockService,
                          AccessProperties accessProperties,
                          @Value("${" + ToolDescriptor.T5_ENABLED_KEY + ":false}") boolean toolEnabled) {
        this.stockService = stockService;
        this.accessProperties = accessProperties;
        this.toolEnabled = toolEnabled;
    }

    /**
     * 开关只读位（三态探测/测试用；true/false 语义=执行体启用与否，与装配面存在性正交）。
     *
     * <p>裁决 W-6 补入，与 {@link MaintenanceTicketTool#isToolEnabled()} 同型：
     * 只读不改语义，禁用判定仍在 {@link #search} 的开关位。</p>
     */
    public boolean isToolEnabled() {
        return toolEnabled;
    }

    /** 业务执行入口（ToolRegistry 装配面与 ToolExecutionService 委托同一方法，C12）。 */
    public StockOutcome search(SpareStockArgs args, ToolContext toolContext) {
        Map<String, Object> ctx = toolContext == null ? Map.of() : toolContext.getContext();

        // ① C-5 开关位（H12 键 TOOL_T5_ENABLED）：DISABLED 先于身份检查与一切 DB 访问
        if (!toolEnabled) {
            String payload = "{\"error\":\"TOOL_DISABLED\",\"outcome\":\"DISABLED\","
                    + "\"message\":\"query_spare_stock 执行体处于默认禁用态（app.tool.t5.enabled=false，"
                    + "C-5）；启用须用户授权\"}";
            return new StockOutcome(ToolOutcome.DISABLED, null, payload, null,
                    payload.getBytes(StandardCharsets.UTF_8).length, false);
        }

        // ② 判型 fail-closed（H3/S-06 受控臂）：enabled=true 时缺上下文=DENIED，禁降级匿名放行
        Object rawAuth = ctx.get(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT);
        Object rawScope = ctx.get(ToolContextKeys.TOOL_CTX_PERMISSION_SCOPE);
        PermissionScope scope = null;
        if (accessProperties.isEnabled()) {
            if (!(rawAuth instanceof AuthContext) || !(rawScope instanceof PermissionScope)) {
                return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                        "缺少或非法的服务端授权上下文（fail-closed）", true);
            }
            scope = (PermissionScope) rawScope;
        }

        // ③ 二选一入参二重校验（Schema oneOf 之外，防装配面旁路）
        boolean hasPart = args.partCode() != null && !args.partCode().isBlank();
        boolean hasModel = args.deviceModel() != null && !args.deviceModel().isBlank();
        if (hasPart == hasModel) {
            return failure(ToolOutcome.INVALID_ARGS, "4001",
                    "partCode 与 deviceModel 恰选其一（oneOf），不得同缺同填", false);
        }

        try {
            List<OneSpareStockPO> rows = stockService.query(
                    hasPart ? args.partCode() : null, hasModel ? args.deviceModel() : null, scope);
            return succeed(rows);
        } catch (DataAccessException dbEx) {
            // S-08：库存源故障=5030，与 5000（代码缺陷族）可分辨；禁折叠为 EMPTY
            log.warn("库存数据源故障 :: {}", dbEx.getClass().getSimpleName());
            return failure(ToolOutcome.BACKEND_FAIL,
                    String.valueOf(ResultCode.DATA_SOURCE_UNAVAILABLE.getCode()),
                    "库存数据源暂不可用，无法确认备件库存", false);
        } catch (Exception ex) {
            log.warn("库存查询执行异常 :: {}", ex.getClass().getSimpleName());
            return failure(ToolOutcome.BACKEND_FAIL, "5000", "库存查询服务暂不可用", false);
        }
    }

    /**
     * 视图映射 + 载荷封顶。键序=catalog allowedFields 十字段白名单（S-01）；
     * tenantId/deptId/contentHash/stockRecordId 之外的管理列<b>禁出</b>；
     * quantity null/0 原样（KP10——本方法内无任何 quantity 归一化语句，S-02 断言对象）。
     */
    private StockOutcome succeed(List<OneSpareStockPO> rows) {
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> kept = new ArrayList<>(rows.size());
        for (OneSpareStockPO po : rows) {
            kept.add(view(po, now));
        }
        boolean truncated = false;
        String payload = envelope(kept, false);
        while (!kept.isEmpty() && payload.getBytes(StandardCharsets.UTF_8).length > RESULT_BYTES_CAP) {
            kept.remove(kept.size() - 1); // 时效序保头裁尾（S-07 越权/超额不静默，显式声明）
            truncated = true;
            payload = envelope(kept, truncated);
        }
        if (kept.isEmpty()) {
            // S-05：无库存记录=EMPTY 成功态（200 语义），禁业务错误码；空表首跑同型
            String empty = envelope(List.of(), false);
            return new StockOutcome(ToolOutcome.EMPTY, null, empty, 0,
                    empty.getBytes(StandardCharsets.UTF_8).length, false);
        }
        return new StockOutcome(ToolOutcome.SUCCESS, null, payload, kept.size(),
                payload.getBytes(StandardCharsets.UTF_8).length, false);
    }

    /** 单行十字段视图（S-04：STALE 判定基于 stock_updated_at+ttl，判定源与展示源同列）。 */
    private Map<String, Object> view(OneSpareStockPO po, LocalDateTime now) {
        boolean missingTs = po.getStockUpdatedAt() == null || po.getFreshnessTtlMs() == null;
        boolean expired = !missingTs
                && Duration.between(po.getStockUpdatedAt(), now).toMillis() > po.getFreshnessTtlMs();
        String availability = expired || AVAIL_STALE.equals(po.getAvailability())
                ? AVAIL_STALE : po.getAvailability();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("partCode", po.getPartCode());
        m.put("partName", po.getPartName());
        m.put("deviceModel", po.getDeviceModel());
        m.put("availability", availability);
        m.put("quantity", po.getQuantity());               // null=未知 与 0=无库存 原样（S-02）
        m.put("quantityUnit", po.getQuantityUnit());        // 成对输出；缺单位行如实 null（S-03）
        m.put("stockUpdatedAt", po.getStockUpdatedAt() == null ? null
                : po.getStockUpdatedAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        m.put("isStale", expired || AVAIL_STALE.equals(po.getAvailability())
                || missingTs);                             // 时效不明保守判 STALE（S-04 fail-safe）
        m.put("sourceSystem", po.getSourceSystem());
        m.put("origin", ORIGIN_SPARE_STOCK_RECORD);
        return m;
    }

    private String envelope(List<Map<String, Object>> results, boolean truncated) {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("origin", ORIGIN_SPARE_STOCK_RECORD);
        env.put("results", results);
        env.put("resultCount", results.size());
        env.put("truncated", truncated);
        env.put("note", "台账查询结果；quantity=null 表示未记载、0 表示无库存，二者语义不同（KP10）");
        try {
            return mapper.writeValueAsString(env);
        } catch (Exception e) {
            throw new IllegalStateException("payload serialization failure", e);
        }
    }

    private StockOutcome failure(ToolOutcome outcome, String code, String message,
                                 boolean contextFailure) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", outcome.name());
        m.put("code", code);
        m.put("message", message);
        String payload;
        try {
            payload = mapper.writeValueAsString(m);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return new StockOutcome(outcome, code, payload, null,
                payload.getBytes(StandardCharsets.UTF_8).length, contextFailure);
    }
}
