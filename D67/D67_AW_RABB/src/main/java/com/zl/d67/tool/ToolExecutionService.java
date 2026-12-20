package com.zl.d67.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zl.d67.access.AccessProperties;
import com.zl.d67.access.AuthContext;
import com.zl.d67.access.PermissionScope;
import com.zl.d67.tool.FaultManualSearchTool;
import com.zl.d67.tool.TicketDraftTool;
import com.zl.d67.tool.ToolConcurrencyGate;
import com.zl.d67.tool.ToolContextKeys;
import com.zl.d67.tool.ToolInputValidator;
import com.zl.d67.tool.meta.ToolRiskMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeoutException;

/**
 * 应用侧工具执行边界（D45 R-G3 技术支点落地：{@code internalToolExecutionEnabled=false} 之后，
 * 「谁执行、如何裁决、留什么审计」全部归本类——模型 {@code toolInput} 只表达意图）。
 *
 * <p>与执行体的分工（X2「不进执行体」判据的结构化实现）：
 * ①JSON 解析与五禁身份字段<b>剥离+观测</b>（H2/D6：忽略不合并、不报错透传，记 ignoredIdentityKeys）；
 * ②D45 Schema networknt 校验前置（违规=INVALID_ARGS 4001，<b>执行体调用计数=0</b>）；
 * ③deadline 唯一来源 {@code TOOL_CTX_DEADLINE_MS}（缺省=catalog 冻结 5000，H5 禁自造键）经
 * {@code Future.get} 真实生效；④重试=只读幂等且仅 BACKEND_FAIL，{@code retryOnReadTimeout=false}
 * 语义下 TIMEOUT 不重试（D45 冻结语义）；⑤TOOL_CALL 审计终态（argsDigest=规范化输入 SHA-256 前 12、
 * 缺失保留 null 不填 0、EXT-1 两键）。</p>
 */
@Component
public class ToolExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutionService.class);

    /** D45 冻结 maxToolCallsPerTurn=4；超限=拒绝执行记 WARN（RESOURCE_GUARD，禁新增 HTTP 码）。 */
    public static final int MAX_TOOL_CALLS_PER_TURN = 4;

    /** D45 冻结 maxAttempts=2（只读幂等才重试）。 */
    public static final int MAX_ATTEMPTS = 2;

    /**
     * {@link ToolRiskMetadata#sideEffect()} 的字符串值，白名单外一律不重试。
     *
     * <p>存在理由：改本行之前，{@code runGuarded} 的重试判据只有
     * {@code outcomeOf.apply(exec) == BACKEND_FAIL}，而类注释却把重试安全性归因于
     * {@code sideEffect=NONE}（偏差 D74）——即「口头契约未经守卫计」。本集合把该归因变成
     * 代码判定，需求①「副作用操作默认不盲目重试」至此才有可证形态。</p>
     *
     * <p>取值依据（逐值，禁凭记忆）：
     * ① {@code NONE}＝只读工具，全链零写库（T1..T5 实测 {@code ToolRiskMetadata} L36/58/76/97/114）；
     * ② {@code DRAFT_ONLY}＝仅写 {@code one_ticket_draft}，其幂等性由库侧 {@code uk_draft_key}
     * 唯一约束兜住（D51 真库同键并发实测恒 1 行），故第二枪不产生第二次业务副作用——
     * 注意这是<b>唯一</b>一个「非 NONE 但入白名单」的取值，且入册依据是<b>库侧约束</b>而非代码注释。
     * 未来任何新增取值须在此显式决策（漏加=不重试，属安全侧失效，不会静默放大副作用）。</p>
     */
    static final Set<String> RETRY_SAFE_SIDE_EFFECTS = Set.of("NONE", "DRAFT_ONLY");

    /**
     * H43 判定入口：<b>缺省拒绝</b>（fail-closed）——未知取值与 {@code null} 一律判不可重试，
     * 范式照 {@code AuthRole.fromStorage}。禁在调用处再写 {@code if/else} 散落判断。
     */
    static boolean retrySafe(String sideEffect) {
        return sideEffect != null && RETRY_SAFE_SIDE_EFFECTS.contains(sideEffect);
    }

    private final DeviceStatusTool deviceStatusTool;
    /** R01 新增装配（旧 4 参构造传 null=T2 未装配，走显式 UNKNOWN 失败支，禁静默冒充）。 */
    private final FaultManualSearchTool faultManualSearchTool;
    /** 新增装配（null=T3 未装配，注册表不含该键→显式失败支，同 R01 纪律）。 */
    private final MaintenanceTicketTool maintenanceTicketTool;
    /**  装配（null=T4 未装配，注册表不含该键→显式 UNKNOWN 失败支，同 D9 纪律）。 */
    private final SparePartTool sparePartTool;
    /**  装配（null=T5 未装配；两轨物理分离 H13，注册互不依赖）。 */
    private final SpareStockTool spareStockTool;
    /** T6 草稿执行体（ 新增；<b>可空</b>——短构造器不装配，调用即显式失败支）。 */
    private final TicketDraftTool ticketDraftTool;
    private final ToolInputValidator validator;
    private final ToolAuditRecorder auditRecorder;
    private final AccessProperties accessProperties;
    private final ObjectMapper mapper = new ObjectMapper();
    /**
     * H17：单工具执行一律经此有界闸提交（替换原 {@code Executors.newVirtualThreadPerTaskExecutor()}
     * 无界字段）。许可数经配置注入（{@code app.tool.concurrency.max-inflight}，缺省与
     * {@link #MAX_TOOL_CALLS_PER_TURN} 同源）；装配期由容器覆盖，测试面保持缺省实例。
     */
    private volatile ToolConcurrencyGate concurrencyGate = ToolConcurrencyGate.withDefaults();

    /**
     * H18 缺省链级工具墙钟（ms）＝本链<b>可达的最坏工具耗时组合</b>。
     *
     * <p><b>DEF-A 整改（R01 缺陷扫描）</b>：原写作 {@code 3L * 8000L + 5000L}——把 catalog
     * 的 T3/T4/T5=8000、T2=5000 <b>又抄了一遍</b>。那是第四处 deadline 副本（另三处：
     * 三处任一改动本处不随之变，链级预算会静默失真且无任何测试报警。</p>
     *
     * <p>现改为由唯一真值源 {@link ToolRiskMetadata} 的 deadline 求和推导：一个回合内
     * 最多 {@code MAX_TOOL_CALLS_PER_TURN=4} 次工具调用，T1 恒被首轮占用不可再计入工具轮，
     * 故可达最坏组合 = <b>T2+T3+T4+T5</b>（4 个可开关工具）＝ 5000+8000+8000+8000 ＝ <b>29000</b>，
     * 与整改前取值<b>恒等</b>（H21 等价，测试面零行为变化）。
     * 副作用：本字段由编译期常量变为类初始化期求值，故不可再用于注解值（见
     * {@code ToolGuardConfigurer} 的 DEF-B 处置）。</p>
     */
    public static final long DEFAULT_CHAIN_MAX_WALL_MS =
            ToolRiskMetadata.T2_FAULT_MANUAL.deadlineMs()
                    + ToolRiskMetadata.T3_MAINTENANCE_TICKET.deadlineMs()
                    + ToolRiskMetadata.T4_SPARE_PART.deadlineMs()
                    + ToolRiskMetadata.T5_SPARE_STOCK.deadlineMs();

    /**
     * BACKEND_FAIL 族错误码字面量（DEF-C 收敛）。
     *
     * <p>原类内 {@code code = "5000"} 赋值出现 5 次、BACKEND_FAIL 回包串出现 5 次、
     * {@code "系统繁忙，请稍后重试"} 文案出现 5 次，且该文案与
     * {@code com.zl.d67.common.ResultCode#SYSTEM_ERROR} 的 message <b>逐字重复</b>——
     * 属"同一事实多处书写"，任一处改动其余静默脱节（本类从不 import ResultCode，
     * 故连编译期耦合都没有）。现收敛为类内单一常量；与 ResultCode 的一致性改由
     * 
     * 。</p>
     */
    private static final String BACKEND_FAIL_CODE = "5000";

    /** BACKEND_FAIL 用户面文案（与 {@code ResultCode.SYSTEM_ERROR} 同值，由 D-13 锁定）。 */
    private static final String BACKEND_FAIL_MESSAGE = "系统繁忙，请稍后重试";

    /** 回给模型的 BACKEND_FAIL 载荷（原 5 处逐字重复串的唯一书写位）。 */
    private static final String BACKEND_FAIL_PAYLOAD =
            "{\"error\":\"BACKEND_FAIL\",\"code\":\"" + BACKEND_FAIL_CODE
                    + "\",\"message\":\"" + BACKEND_FAIL_MESSAGE + "\"}";
    /** DoD-4：超时回包 5002 族唯一书写位（原码内该串逐字散写 5 份）。 */
    private static final String TIMEOUT_CODE = "5002";
    private static final String TIMEOUT_PAYLOAD = "{\"error\":\"TIMEOUT\",\"code\":\"5002\",\"message\":\"工具执行超时\"}";

    /** 链级墙钟上限（ms）；≤0=链级闸不启用（保持上一代行为恒等，非「预算 0 全拒」）。 */
    private volatile long chainMaxWallMs = DEFAULT_CHAIN_MAX_WALL_MS;

    /**
     * D9 注册表式实装分派（替代硬编码 if 链）：键=已实装工具名，值=执行支路。
     * <b>实装判定唯一来源=本表</b>——新增工具只需注册 Bean+登记支路，主流程零触碰
     * （H7 行为恒等重构；null 工具不注册=显式 UNKNOWN 失败支，装配存在性即实装真值）。
     */
    private final Map<String, ToolInvoker> invokers = new LinkedHashMap<>();

    /** 工具执行支路签名（meta/deadline/计数由主流程解析后注入）。 */
    @FunctionalInterface
    private interface ToolInvoker {
        ToolInvocationResult invoke(String rawInputJson, Map<String, Object> ctx, String traceId,
                                    ToolRiskMetadata meta, Long deadline, int priorCalls,
                                    Integer sameToolCalls, long startNanos);
    }

    public ToolExecutionService(DeviceStatusTool deviceStatusTool,
                                ToolInputValidator validator,
                                ToolAuditRecorder auditRecorder,
                                AccessProperties accessProperties) {
        this(deviceStatusTool, null, null, null, null, validator, auditRecorder, accessProperties, null);
    }

    public ToolExecutionService(DeviceStatusTool deviceStatusTool,
                                FaultManualSearchTool faultManualSearchTool,
                                ToolInputValidator validator,
                                ToolAuditRecorder auditRecorder,
                                AccessProperties accessProperties) {
        this(deviceStatusTool, faultManualSearchTool, null, null, null, validator,
                auditRecorder, accessProperties, null);
    }

    /**  前的 6 参首选（D48 测试夹具在用——保留为兼容委托，新工具传 null=显式失败支）。 */
    public ToolExecutionService(DeviceStatusTool deviceStatusTool,
                                FaultManualSearchTool faultManualSearchTool,
                                MaintenanceTicketTool maintenanceTicketTool,
                                ToolInputValidator validator,
                                ToolAuditRecorder auditRecorder,
                                AccessProperties accessProperties) {
        this(deviceStatusTool, faultManualSearchTool, maintenanceTicketTool, null, null,
                validator, auditRecorder, accessProperties, null);
    }

    // R02 DEFECT-1 教训沿袭（H6）：多构造器 @Component 必须 @Autowired 显式首选，
    // 且动构造器后必须启动冒烟——容器接线与单测手动 new 是两条独立验证面。
    @Autowired
    public ToolExecutionService(DeviceStatusTool deviceStatusTool,
                                FaultManualSearchTool faultManualSearchTool,
                                MaintenanceTicketTool maintenanceTicketTool,
                                SparePartTool sparePartTool,
                                SpareStockTool spareStockTool,
                                ToolInputValidator validator,
                                ToolAuditRecorder auditRecorder,
                                AccessProperties accessProperties,
                                TicketDraftTool ticketDraftTool) {
        this.deviceStatusTool = deviceStatusTool;
        this.faultManualSearchTool = faultManualSearchTool;
        this.maintenanceTicketTool = maintenanceTicketTool;
        this.sparePartTool = sparePartTool;
        this.spareStockTool = spareStockTool;
        this.ticketDraftTool = ticketDraftTool;
        this.validator = validator;
        this.auditRecorder = auditRecorder;
        this.accessProperties = accessProperties;
        this.invokers.put(ToolNames.GET_DEVICE_STATUS, this::executeDeviceStatus);
        if (faultManualSearchTool != null) {
            this.invokers.put(ToolNames.SEARCH_FAULT_MANUAL, this::executeFaultManualSearch);
        }
        if (maintenanceTicketTool != null) {
            this.invokers.put(ToolNames.QUERY_MAINTENANCE_TICKET, this::executeMaintenanceTicket);
        }
        //  红利兑现：D9 注册表使新工具接入=一行 put（任务书 P2 注记）
        if (sparePartTool != null) {
            this.invokers.put(ToolNames.QUERY_SPARE_PART, this::executeSparePart);
        }
        if (spareStockTool != null) {
            this.invokers.put(ToolNames.QUERY_SPARE_STOCK, this::executeSpareStock);
        }
        //  T6：沿用同一条件注册范式（短构造器传 null 即不入表，主流程按未注册显式回断）
        if (ticketDraftTool != null) {
            this.invokers.put(ToolNames.CREATE_TICKET_DRAFT, this::executeTicketDraft);
        }
    }

    /** R03-FIX7 / H17 第 3 款：容器停机时关闭有界闸（取消在飞任务 + shutdownNow，生命周期闭环）。 */
    @jakarta.annotation.PreDestroy
    public void shutdown() {
        concurrencyGate.close();
    }

    /** H17 配置注入面：许可数与链级墙钟由容器装配期写入，禁在执行支路内散落读取环境变量。 */
    public void applyGuardConfig(Integer maxInFlight, Long chainMaxWallMs) {
        if (maxInFlight != null && maxInFlight > 0
                && maxInFlight != this.concurrencyGate.maxInFlight()) {
            this.concurrencyGate = new ToolConcurrencyGate(maxInFlight);
        }
        if (chainMaxWallMs != null) {
            this.chainMaxWallMs = chainMaxWallMs;
        }
    }

    /** 当前生效闸（探针与测试断言用，非业务入口）。 */
    public ToolConcurrencyGate concurrencyGate() {
        return concurrencyGate;
    }

    /** H18 链级墙钟上限唯一读取位：循环侧据此下传剩余量，禁在调用方另立第二份数字（H16）。 */
    public long chainWallBudgetMs() {
        return chainMaxWallMs;
    }

    /** 一次工具调用的受控终态。payload 永不 null（错误/空结果也以 JSON 表达供回注模型）。 */
    public record ToolInvocationResult(ToolOutcome outcome,
                                       String errorCode,
                                       String payloadJson,
                                       int attempts,
                                       List<String> ignoredIdentityKeys) {
        public boolean succeeded() {
            return outcome == ToolOutcome.SUCCESS || outcome == ToolOutcome.EMPTY;
        }
    }

    /**
     * 主执行入口。
     *
     * @param toolName      工具名（T1 之外一律 BACKEND_FAIL 显式失败——MISSING/未实装禁冒充）
     * @param rawInputJson  模型 toolInput 原文（仅用于解析与摘要；身份键剥离，绝不采信）
     * @param contextValues 应用注入的受控上下文（键=ToolContextKeys；判型 fail-closed 在执行体）
     * @param traceId       与 MODEL_CALL 同链
     * @param priorCalls    本回合此前已执行的工具次数（计数守卫复核）
     */
    public ToolInvocationResult execute(String toolName,
                                        String rawInputJson,
                                        Map<String, Object> contextValues,
                                        String traceId,
                                        int priorCalls) {
        return execute(toolName, rawInputJson, contextValues, traceId, priorCalls, null);
    }

    /**
     * D10 重载（任务书裁决）：追加同工具本回合计数 sameToolCalls（T3 子上限 ≤3 判据）。
     * 旧 5 参签名保留委托（sameToolCalls=null→以 priorCalls 保守回落——单工具回合两值同源，
     * 混合工具回合由循环侧显式传 6 参，公开契约零破坏）。
     */
    public ToolInvocationResult execute(String toolName,
                                        String rawInputJson,
                                        Map<String, Object> contextValues,
                                        String traceId,
                                        int priorCalls,
                                        Integer sameToolCalls) {
        long start = System.nanoTime();
        Map<String, Object> ctx = contextValues == null ? Map.of() : contextValues;
        // H7（KP4/CC-1）：元数据按<b>实际 toolName 查表分派</b>——D46 硬编码 T1 使 T2 落地后
        // 会把 AVAILABLE/corpus 错记成 DERIVED/conversation_projection；未注册名一律 UNKNOWN 面。
        ToolRiskMetadata meta = ToolRiskMetadata.of(toolName);
        Long deadline = ctx.get(ToolContextKeys.TOOL_CTX_DEADLINE_MS) instanceof Long l ? l : null;

        // ⓪ D9 注册表实装判定（替代 R03 时代硬编码 if 链）：表外名=显式 BACKEND_FAIL，
        // 审计落实际请求名+UNKNOWN 元数据（H7 名字忠实；MISSING 被误启用归此类，禁静默）。
        ToolInvoker invoker = invokers.get(toolName);
        if (invoker == null) {
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.BACKEND_FAIL, "5000",
                    "{\"error\":\"UNKNOWN_OR_UNIMPLEMENTED_TOOL\",\"code\":\"" + BACKEND_FAIL_CODE + "\"}", 1, List.of());
            audit(ToolRiskMetadata.of(toolName), toolName, null, traceId, ctx, r, rawInputJson,
                    List.of(), null, null, null, start);
            return r;
        }
        // ===== H17/H18/H19 统一超限裁决面（三类超限共用此一处，禁在五条支路各写一遍） =====
        // 终态映射经实测校正（原记「次数=DENIED」为任务书 §8.3 缺陷，详见 D 项）：
        //   次数超限 = BACKEND_FAIL/5002（D46 起被 T3BoundaryTest.turnTotalGuard 与
        //              X5ExecutionFailureTest.resourceGuardBlocksFifthCall 双测试锁定，
        //              H21 等价基线优先，禁在收敛结构中改语义）；
        //   并发超限 = DENIED + denyCode（H17 新增闸，无既有断言，可与次数同族）；
        //   链级超限 = TIMEOUT/5002（与逐工具超时同码，不造新码）。
        // 触发范围核对：本面条件 priorCalls>=MAX 是支路原条件
        // priorCalls+sameToolCalls>=MAX 的严格子集，故前置拦截不会漏判同族合计场景。
        String guardCode = String.valueOf(accessProperties.getDenyCode());
        if (priorCalls >= MAX_TOOL_CALLS_PER_TURN) {
            log.warn("RESOURCE_GUARD tool={} priorCalls={} 达 maxToolCallsPerTurn={}，拒绝执行（非 HTTP 码语义）",
                    toolName, priorCalls, MAX_TOOL_CALLS_PER_TURN);
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.BACKEND_FAIL, "5002",
                    "{\"error\":\"RESOURCE_GUARD\",\"outcome\":\"BACKEND_FAIL\"}", 1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        if (!concurrencyGate.hasCapacity()) {
            log.warn("CONCURRENCY_GUARD tool={} 在飞已达 maxInFlight={}，拒绝执行（H17，与 RESOURCE_GUARD 同族）",
                    toolName, concurrencyGate.maxInFlight());
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.DENIED, guardCode,
                    "{\"error\":\"CONCURRENCY_GUARD\",\"outcome\":\"DENIED\"}", 1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        // 单工具 deadline 解析：保持原语义（ctx 显式值优先，缺省回落 catalog 冻结值），禁改逐工具 deadlineMs（H18）。
        long resolvedDeadline = deadlineOf(deadline, meta);
        Long chainRemaining = chainRemainingMs(ctx, start);
        if (chainRemaining != null) {
            if (chainRemaining <= 0L) {
                log.warn("CHAIN_BUDGET tool={} 链级墙钟已耗尽（chainMaxWallMs={}）", toolName, chainMaxWallMs);
                ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.TIMEOUT, "5002",
                        "{\"error\":\"CHAIN_BUDGET\",\"code\":\"5002\"}", 1, List.of());
                audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null,
                        resolvedDeadline, null, start);
                return r;
            }
            resolvedDeadline = Math.min(resolvedDeadline, chainRemaining);
        }
        return invoker.invoke(rawInputJson, ctx, traceId, meta, resolvedDeadline, priorCalls,
                sameToolCalls, start);
    }

    /**
     * H18 链级剩余墙钟（ms）。缺键或链级上限≤0 → 返回 null（链级闸不启用，行为与上一代恒等）；
     * 起点取本回合首次进入 execute 的墙钟，由 {@code TOOL_CTX_CHAIN_DEADLINE_MS} 下传的
     * <b>剩余量</b>为准，禁自造字符串键读取。
     */
    private Long chainRemainingMs(Map<String, Object> ctx, long startNanos) {
        if (chainMaxWallMs <= 0L) {
            return null;
        }
        Object raw = ctx.get(ToolContextKeys.TOOL_CTX_CHAIN_DEADLINE_MS);
        return raw instanceof Long remaining ? remaining : null;
    }

    /**
     * T1 设备状态支路（D9 重构=原 execute 内联主流程逐语句迁移，行为恒等——迁移测试绿为锚）：
     * ①解析+五禁剥离 ②Schema 前置 ③deadline+幂等重试 ④终态审计。
     */
    private ToolInvocationResult executeDeviceStatus(String rawInputJson, Map<String, Object> ctx,
                                                     String traceId, ToolRiskMetadata meta,
                                                     Long deadline, int priorCalls,
                                                     Integer sameToolCalls, long start) {
        String toolName = ToolNames.GET_DEVICE_STATUS;
        // ① JSON 解析 + 五禁身份字段剥离（H2/A1：忽略不合并、不报错透传，单记 ignoredIdentityKeys）
        JsonNode root;
        try {
            root = mapper.readTree(rawInputJson == null ? "" : rawInputJson);
        } catch (Exception parseFailure) {
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"toolInput 非法 JSON\"}",
                    1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        List<String> originalKeys = new ArrayList<>();
        List<String> ignoredIdentity = new ArrayList<>();
        JsonNode cleaned = root;
        if (root instanceof ObjectNode obj) {
            obj.fieldNames().forEachRemaining(originalKeys::add);
            for (String forbidden : ToolContextKeys.FORBIDDEN_IDENTITY_FIELDS) {
                if (obj.has(forbidden)) {
                    obj.remove(forbidden);
                    ignoredIdentity.add(forbidden);
                }
            }
            cleaned = obj;
        }

        // ② Schema 校验前置（networknt draft2020-12 对 D45 冻结原文）：违规=4001，执行体零调用
        List<String> violations = validator.validateDeviceStatusInput(cleaned.toString());
        if (!violations.isEmpty()) {
            log.info("INVALID_ARGS tool={} violationCount={}（参数原文不落日志，argsDigest only）",
                    toolName, violations.size());
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"设备编号不合法，请检查格式\"}",
                    1, List.copyOf(ignoredIdentity));
            audit(meta, null, null, traceId, ctx, r, rawInputJson, originalKeys,
                    ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity), null, null, start);
            return r;
        }

        // ③ deadline + 幂等重试执行（TIMEOUT 不重试；BACKEND_FAIL 重试 ≤maxAttempts=2）
        DeviceStatusTool.DeviceStatusArgs args = new DeviceStatusTool.DeviceStatusArgs(
                root.path("deviceSerial").asText(null),
                root.hasNonNull("deviceModel") ? root.path("deviceModel").asText() : null);
        long effectiveDeadline = deadlineOf(deadline, meta);
        ToolContext toolContext = new ToolContext(ctx);
        Callable<DeviceStatusTool.ExecutionOutcome> call =
                () -> deviceStatusTool.query(args, toolContext);

        GuardedRun<DeviceStatusTool.ExecutionOutcome> guarded =
                runGuarded(call, effectiveDeadline, toolName, meta.sideEffect(),
                        DeviceStatusTool.ExecutionOutcome::outcome);
        DeviceStatusTool.ExecutionOutcome exec = guarded.exec();
        int attempts = guarded.attempts();
        ToolOutcome outcome = exec != null ? exec.outcome() : guarded.outcome();
        String code = exec != null ? exec.errorCode() : guarded.code();
        String payload = exec != null ? exec.payloadJson() : guarded.payload();
        Integer resultCount = exec != null ? exec.resultCount() : null;
        Integer resultBytes = exec != null ? exec.resultBytes() : null;

        ToolInvocationResult result = new ToolInvocationResult(outcome, code, payload, attempts,
                List.copyOf(ignoredIdentity));
        audit(meta, null, null, traceId, ctx, result, rawInputJson, originalKeys,
                ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity),
                effectiveDeadline, resultBytes, start);
        return result;
    }

    /**
     * T2 故障手册检索支路（R01）：与 T1 同纪律——①解析+五禁剥离 ②D45 T2 Schema 前置校验
     * （违规 4001 不进执行体）③deadline 单源+BACKEND_FAIL 剩余预算重试（FIX-5 继承）④审计
     * dataOrigin=AVAILABLE、dataSource=<b>实际命中路</b>（D8/H7；覆写注册回落位）。
     */
    private ToolInvocationResult executeFaultManualSearch(String rawInputJson, Map<String, Object> ctx,
                                                          String traceId, ToolRiskMetadata meta,
                                                          Long deadline, int priorCalls,
                                                          Integer sameToolCalls, long start) {
        JsonNode root;
        try {
            root = mapper.readTree(rawInputJson == null ? "" : rawInputJson);
        } catch (Exception parseFailure) {
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"toolInput 非法 JSON\"}",
                    1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        List<String> originalKeys = new ArrayList<>();
        List<String> ignoredIdentity = new ArrayList<>();
        JsonNode cleaned = root;
        if (root instanceof ObjectNode obj) {
            obj.fieldNames().forEachRemaining(originalKeys::add);
            for (String forbidden : ToolContextKeys.FORBIDDEN_IDENTITY_FIELDS) {
                if (obj.has(forbidden)) {
                    obj.remove(forbidden);
                    ignoredIdentity.add(forbidden);
                }
            }
            cleaned = obj;
        }
        List<String> violations = validator.validateFaultManualInput(cleaned.toString());
        if (!violations.isEmpty()) {
            log.info("INVALID_ARGS tool=search_fault_manual violationCount={}（参数原文不落日志）",
                    violations.size());
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"检索参数不合法，请检查格式\"}",
                    1, List.copyOf(ignoredIdentity));
            audit(meta, null, null, traceId, ctx, r, rawInputJson, originalKeys,
                    ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity), null, null, start);
            return r;
        }

        FaultManualSearchTool.FaultManualArgs args = new FaultManualSearchTool.FaultManualArgs(
                root.path("query").asText(null),
                root.hasNonNull("topK") ? root.path("topK").asInt() : null,
                root.hasNonNull("documentId") ? root.path("documentId").asText() : null,
                root.hasNonNull("faultCode") ? root.path("faultCode").asText() : null);
        long effectiveDeadline = deadlineOf(deadline, meta);
        ToolContext toolContext = new ToolContext(ctx);
        Callable<FaultManualSearchTool.SearchOutcome> call =
                () -> faultManualSearchTool.search(args, toolContext);

        GuardedRun<FaultManualSearchTool.SearchOutcome> guarded =
                runGuarded(call, effectiveDeadline, ToolNames.SEARCH_FAULT_MANUAL, meta.sideEffect(),
                        FaultManualSearchTool.SearchOutcome::outcome);
        FaultManualSearchTool.SearchOutcome exec = guarded.exec();
        int attempts = guarded.attempts();
        ToolOutcome outcome = exec != null ? exec.outcome() : guarded.outcome();
        String code = exec != null ? exec.errorCode() : guarded.code();
        String payload = exec != null ? exec.payloadJson() : guarded.payload();
        String dataSource = exec != null ? exec.dataSource() : null;
        Integer resultBytes = exec != null ? exec.resultBytes() : null;

        ToolInvocationResult result = new ToolInvocationResult(outcome, code, payload, attempts,
                List.copyOf(ignoredIdentity));
        audit(meta, null, dataSource, traceId, ctx, result, rawInputJson, originalKeys,
                ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity),
                effectiveDeadline, resultBytes, start);
        return result;
    }

    /**
     * T3 工单候选投影支路：与 T1/T2 同纪律——①解析+身份剥离 ②D45 T3 Schema 前置校验
     * （违规 4001 不进执行体）③deadline 单源 8000+BACKEND_FAIL 剩余预算重试（sideEffect=NONE
     * 只读幂等成立；<b>H43 起该归因由 {@link #retrySafe(String)} 代码判定，不再只是注释</b>）④审计 dataOrigin=<b>MISSING</b>（catalog auditEvent：MISSING 被调用在日志面
     * 直接可发现）dataSource=conversation_projection（注册值，无覆写路）。
     *  D9 上收（沿 D10）：第 6 参对 <b>R2 族</b>（T3/T4/T5）= 同回合<b>族合计</b>计数、
     * 对 R1 工具=同名计数；族合计 ≥3=RESOURCE_GUARD 5002——预算推导（§7 assertB″ 可达口径，
     * D14）30000+3×8000+1×5000=59000≤60000 余量 1000；R2×4=62000 破预算故族 ≤3。
     * 旧注释「4000×3=12000」为 D48 R01 期草案残留（与 MaintenanceTicketTool L65 同型，
     *  扫描发现并根治——教训「同一错误式可能存于多处」）。
     */
    private ToolInvocationResult executeMaintenanceTicket(String rawInputJson, Map<String, Object> ctx,
                                                          String traceId, ToolRiskMetadata meta,
                                                          Long deadline, int priorCalls,
                                                          Integer sameToolCalls, long start) {
        int effectiveSame = sameToolCalls != null ? sameToolCalls : priorCalls;
        if (effectiveSame >= MaintenanceTicketTool.MAX_TICKET_CALLS_PER_TURN) {
            log.warn("RESOURCE_GUARD tool=query_maintenance_ticket sameR2Calls={} 达 R2 族子上限={}，"
                    + "拒绝执行（D9，非 HTTP 码语义）", effectiveSame,
                    MaintenanceTicketTool.MAX_TICKET_CALLS_PER_TURN);
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.BACKEND_FAIL, "5002",
                    "{\"error\":\"RESOURCE_GUARD\",\"code\":\"5002\","
                    + "\"message\":\"本回合该工具调用次数已达上限\"}", 1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        JsonNode root;
        try {
            root = mapper.readTree(rawInputJson == null ? "" : rawInputJson);
        } catch (Exception parseFailure) {
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"toolInput 非法 JSON\"}",
                    1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        List<String> originalKeys = new ArrayList<>();
        List<String> ignoredIdentity = new ArrayList<>();
        JsonNode cleaned = root;
        if (root instanceof ObjectNode obj) {
            obj.fieldNames().forEachRemaining(originalKeys::add);
            for (String forbidden : ToolContextKeys.FORBIDDEN_IDENTITY_FIELDS) {
                if (obj.has(forbidden)) {
                    obj.remove(forbidden);
                    ignoredIdentity.add(forbidden);
                }
            }
            cleaned = obj;
        }
        List<String> violations = validator.validateMaintenanceTicketInput(cleaned.toString());
        if (!violations.isEmpty()) {
            log.info("INVALID_ARGS tool=query_maintenance_ticket violationCount={}（参数原文不落日志）",
                    violations.size());
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\","
                    + "\"message\":\"候选查询参数不合法（至少一个过滤条件，防全量枚举）\"}",
                    1, List.copyOf(ignoredIdentity));
            audit(meta, null, null, traceId, ctx, r, rawInputJson, originalKeys,
                    ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity), null, null, start);
            return r;
        }

        MaintenanceTicketTool.TicketArgs args = new MaintenanceTicketTool.TicketArgs(
                root.hasNonNull("deviceSerial") ? root.path("deviceSerial").asText() : null,
                root.hasNonNull("faultCode") ? root.path("faultCode").asText() : null,
                root.hasNonNull("timeFrom") ? root.path("timeFrom").asText() : null,
                root.hasNonNull("timeTo") ? root.path("timeTo").asText() : null);
        long effectiveDeadline = deadlineOf(deadline, meta);
        ToolContext toolContext = new ToolContext(ctx);
        Callable<MaintenanceTicketTool.ExecutionOutcome> call =
                () -> maintenanceTicketTool.query(args, toolContext);

        GuardedRun<MaintenanceTicketTool.ExecutionOutcome> guarded =
                runGuarded(call, effectiveDeadline, ToolNames.QUERY_MAINTENANCE_TICKET,
                        meta.sideEffect(), MaintenanceTicketTool.ExecutionOutcome::outcome);
        MaintenanceTicketTool.ExecutionOutcome exec = guarded.exec();
        int attempts = guarded.attempts();
        ToolOutcome outcome = exec != null ? exec.outcome() : guarded.outcome();
        String code = exec != null ? exec.errorCode() : guarded.code();
        String payload = exec != null ? exec.payloadJson() : guarded.payload();
        Integer resultBytes = exec != null ? exec.resultBytes() : null;

        ToolInvocationResult result = new ToolInvocationResult(outcome, code, payload, attempts,
                List.copyOf(ignoredIdentity));
        audit(meta, null, null, traceId, ctx, result, rawInputJson, originalKeys,
                ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity),
                effectiveDeadline, resultBytes, start);
        return result;
    }

    /**
     * T4 手册摘录支路（P2）：与 T2/T3 同纪律——解析+身份剥离 → D45 T4 Schema 前置
     * （partKeyword required/faultCode pattern，违规 4001 不进执行体）→ deadline 单源
     * 8000（catalog 冻结）+BACKEND_FAIL 剩余预算重试（sideEffect=NONE，H43 经 {@link #retrySafe(String)}
     * 白名单判定）→ 审计。
     * R2 族子上限（D9）：族合计（T3+T4+T5 同回合）≥3=RESOURCE_GUARD 5002，第 6 参承载
     * 族计数；dataSource=执行体实际命中路（corpus/rag_vector_store，审计覆写位）。
     */
    private ToolInvocationResult executeSparePart(String rawInputJson, Map<String, Object> ctx,
                                                  String traceId, ToolRiskMetadata meta,
                                                  Long deadline, int priorCalls,
                                                  Integer sameToolCalls, long start) {
        int effectiveFamily = sameToolCalls != null ? sameToolCalls : priorCalls;
        if (effectiveFamily >= MaintenanceTicketTool.MAX_TICKET_CALLS_PER_TURN) {
            log.warn("RESOURCE_GUARD tool=query_spare_part sameR2Calls={} 达 R2 族子上限={}（D9）",
                    effectiveFamily, MaintenanceTicketTool.MAX_TICKET_CALLS_PER_TURN);
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.BACKEND_FAIL, "5002",
                    "{\"error\":\"RESOURCE_GUARD\",\"code\":\"5002\","
                    + "\"message\":\"本回合该工具调用次数已达上限\"}", 1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        JsonNode root;
        try {
            root = mapper.readTree(rawInputJson == null ? "" : rawInputJson);
        } catch (Exception parseFailure) {
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"toolInput 非法 JSON\"}",
                    1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        List<String> originalKeys = new ArrayList<>();
        List<String> ignoredIdentity = new ArrayList<>();
        JsonNode cleaned = root;
        if (root instanceof ObjectNode obj) {
            obj.fieldNames().forEachRemaining(originalKeys::add);
            for (String forbidden : ToolContextKeys.FORBIDDEN_IDENTITY_FIELDS) {
                if (obj.has(forbidden)) {
                    obj.remove(forbidden);
                    ignoredIdentity.add(forbidden);
                }
            }
            cleaned = obj;
        }
        List<String> violations = validator.validateSparePartInput(cleaned.toString());
        if (!violations.isEmpty()) {
            log.info("INVALID_ARGS tool=query_spare_part violationCount={}（参数原文不落日志）",
                    violations.size());
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\","
                    + "\"message\":\"备件摘录检索参数不合法（partKeyword 必填，faultCode 需匹配模式）\"}",
                    1, List.copyOf(ignoredIdentity));
            audit(meta, null, null, traceId, ctx, r, rawInputJson, originalKeys,
                    ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity), null, null, start);
            return r;
        }

        SparePartTool.SparePartArgs args = new SparePartTool.SparePartArgs(
                root.hasNonNull("partKeyword") ? root.path("partKeyword").asText() : null,
                root.hasNonNull("deviceModel") ? root.path("deviceModel").asText() : null,
                root.hasNonNull("faultCode") ? root.path("faultCode").asText() : null);
        long effectiveDeadline = deadlineOf(deadline, meta);
        ToolContext toolContext = new ToolContext(ctx);
        Callable<SparePartTool.SearchOutcome> call =
                () -> sparePartTool.search(args, toolContext);

        GuardedRun<SparePartTool.SearchOutcome> guarded =
                runGuarded(call, effectiveDeadline, ToolNames.QUERY_SPARE_PART, meta.sideEffect(),
                        SparePartTool.SearchOutcome::outcome);
        SparePartTool.SearchOutcome exec = guarded.exec();
        int attempts = guarded.attempts();
        ToolOutcome outcome = exec != null ? exec.outcome() : guarded.outcome();
        String code = exec != null ? exec.errorCode() : guarded.code();
        String payload = exec != null ? exec.payloadJson() : guarded.payload();
        String dataSource = exec != null ? exec.dataSource() : null;
        Integer resultBytes = exec != null ? exec.resultBytes() : null;

        ToolInvocationResult result = new ToolInvocationResult(outcome, code, payload, attempts,
                List.copyOf(ignoredIdentity));
        audit(meta, null, dataSource, traceId, ctx, result, rawInputJson, originalKeys,
                ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity),
                effectiveDeadline, resultBytes, start);
        return result;
    }

    /**
     * T5 库存支路（P3）：同纪律；差异点=①oneOf 二选一由 T5 Schema 前置强制（NEG 锚点）
     * ②数据源故障在执行体已分辨为 5030（D15），本层透传不覆写；③审计 dataSource=
     * mysql:one_spare_stock（转正后固定源，H11 可发现位）。
     */
    private ToolInvocationResult executeSpareStock(String rawInputJson, Map<String, Object> ctx,
                                                   String traceId, ToolRiskMetadata meta,
                                                   Long deadline, int priorCalls,
                                                   Integer sameToolCalls, long start) {
        int effectiveFamily = sameToolCalls != null ? sameToolCalls : priorCalls;
        if (effectiveFamily >= MaintenanceTicketTool.MAX_TICKET_CALLS_PER_TURN) {
            log.warn("RESOURCE_GUARD tool=query_spare_stock sameR2Calls={} 达 R2 族子上限={}（D9）",
                    effectiveFamily, MaintenanceTicketTool.MAX_TICKET_CALLS_PER_TURN);
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.BACKEND_FAIL, "5002",
                    "{\"error\":\"RESOURCE_GUARD\",\"code\":\"5002\","
                    + "\"message\":\"本回合该工具调用次数已达上限\"}", 1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        JsonNode root;
        try {
            root = mapper.readTree(rawInputJson == null ? "" : rawInputJson);
        } catch (Exception parseFailure) {
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"toolInput 非法 JSON\"}",
                    1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        List<String> originalKeys = new ArrayList<>();
        List<String> ignoredIdentity = new ArrayList<>();
        JsonNode cleaned = root;
        if (root instanceof ObjectNode obj) {
            obj.fieldNames().forEachRemaining(originalKeys::add);
            for (String forbidden : ToolContextKeys.FORBIDDEN_IDENTITY_FIELDS) {
                if (obj.has(forbidden)) {
                    obj.remove(forbidden);
                    ignoredIdentity.add(forbidden);
                }
            }
            cleaned = obj;
        }
        List<String> violations = validator.validateSpareStockInput(cleaned.toString());
        if (!violations.isEmpty()) {
            log.info("INVALID_ARGS tool=query_spare_stock violationCount={}（参数原文不落日志）",
                    violations.size());
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\","
                    + "\"message\":\"库存查询参数不合法（partCode 与 deviceModel 恰选其一）\"}",
                    1, List.copyOf(ignoredIdentity));
            audit(meta, null, null, traceId, ctx, r, rawInputJson, originalKeys,
                    ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity), null, null, start);
            return r;
        }

        SpareStockTool.SpareStockArgs args = new SpareStockTool.SpareStockArgs(
                root.hasNonNull("partCode") ? root.path("partCode").asText() : null,
                root.hasNonNull("deviceModel") ? root.path("deviceModel").asText() : null);
        long effectiveDeadline = deadlineOf(deadline, meta);
        ToolContext toolContext = new ToolContext(ctx);
        Callable<SpareStockTool.StockOutcome> call =
                () -> spareStockTool.search(args, toolContext);

        GuardedRun<SpareStockTool.StockOutcome> guarded =
                runGuarded(call, effectiveDeadline, ToolNames.QUERY_SPARE_STOCK, meta.sideEffect(),
                        SpareStockTool.StockOutcome::outcome);
        SpareStockTool.StockOutcome exec = guarded.exec();
        int attempts = guarded.attempts();
        ToolOutcome outcome = exec != null ? exec.outcome() : guarded.outcome();
        String code = exec != null ? exec.errorCode() : guarded.code();
        String payload = exec != null ? exec.payloadJson() : guarded.payload();
        Integer resultBytes = exec != null ? exec.resultBytes() : null;

        ToolInvocationResult result = new ToolInvocationResult(outcome, code, payload, attempts,
                List.copyOf(ignoredIdentity));
        audit(meta, null, "mysql:one_spare_stock", traceId, ctx, result, rawInputJson, originalKeys,
                ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity),
                effectiveDeadline, resultBytes, start);
        return result;
    }

    /**
     * T6 工单草稿执行支路（ R1/R2）。次序与 {@code executeSpareStock} 逐字对齐，
     * 使「R2 族子上限 → JSON 解析 → 身份字段剥离 → Schema 校验 → 装配 → 有界执行 → 审计」
     * 六段样板在六条支路上同构，DoD-4 计数面可比。
     *
     * <p>与 T5 的唯一实质差异：{@code userId} 不由模型入参提供，而从上下文
     * {@code AuthContext} 取——去重主体必须服务端权威（理由见 {@code TicketDraftTool}
     * 类注释：模型可自报身份则幂等语义当场失效）。故本支路照做
     * {@code FORBIDDEN_IDENTITY_FIELDS} 剥离，模型若塞 userId 一律丢弃并记审计。</p>
     *
     * <p>审计数据源标 {@code mysql:one_ticket_draft}：草稿表而非工单表，
     * 与 H23「零正式工单写入」在审计面上可分辨。</p>
     */
    private ToolInvocationResult executeTicketDraft(String rawInputJson, Map<String, Object> ctx,
                                                    String traceId, ToolRiskMetadata meta,
                                                    Long deadline, int priorCalls,
                                                    Integer sameToolCalls, long start) {
        int effectiveFamily = sameToolCalls != null ? sameToolCalls : priorCalls;
        if (effectiveFamily >= MaintenanceTicketTool.MAX_TICKET_CALLS_PER_TURN) {
            log.warn("RESOURCE_GUARD tool=create_ticket_draft sameR2Calls={} 达 R2 族子上限={}（D9/H29）",
                    effectiveFamily, MaintenanceTicketTool.MAX_TICKET_CALLS_PER_TURN);
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.BACKEND_FAIL, "5002",
                    "{\"error\":\"RESOURCE_GUARD\",\"code\":\"5002\","
                    + "\"message\":\"本回合该工具调用次数已达上限\"}", 1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        JsonNode root;
        try {
            root = mapper.readTree(rawInputJson == null ? "" : rawInputJson);
        } catch (Exception parseFailure) {
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\",\"message\":\"toolInput 非法 JSON\"}",
                    1, List.of());
            audit(meta, null, null, traceId, ctx, r, rawInputJson, List.of(), null, null, null, start);
            return r;
        }
        List<String> originalKeys = new ArrayList<>();
        List<String> ignoredIdentity = new ArrayList<>();
        JsonNode cleaned = root;
        if (root instanceof ObjectNode obj) {
            obj.fieldNames().forEachRemaining(originalKeys::add);
            for (String forbidden : ToolContextKeys.FORBIDDEN_IDENTITY_FIELDS) {
                if (obj.has(forbidden)) {
                    obj.remove(forbidden);
                    ignoredIdentity.add(forbidden);
                }
            }
            cleaned = obj;
        }
        List<String> violations = validator.validateTicketDraftInput(cleaned.toString());
        if (!violations.isEmpty()) {
            log.info("INVALID_ARGS tool=create_ticket_draft violationCount={}（参数原文不落日志）",
                    violations.size());
            ToolInvocationResult r = new ToolInvocationResult(ToolOutcome.INVALID_ARGS, "4001",
                    "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\","
                    + "\"message\":\"草稿参数不合法（faultCode / symptomSummary / deviceModel 至少一项）\"}",
                    1, List.copyOf(ignoredIdentity));
            audit(meta, null, null, traceId, ctx, r, rawInputJson, originalKeys,
                    ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity), null, null, start);
            return r;
        }

        TicketDraftTool.TicketDraftArgs args = new TicketDraftTool.TicketDraftArgs(
                root.hasNonNull("faultCode") ? root.path("faultCode").asText() : null,
                root.hasNonNull("deviceModel") ? root.path("deviceModel").asText() : null,
                root.hasNonNull("symptomSummary") ? root.path("symptomSummary").asText() : null,
                root.hasNonNull("ticketCategory") ? root.path("ticketCategory").asText() : null,
                root.hasNonNull("requestKey") ? root.path("requestKey").asText() : null);
        long effectiveDeadline = deadlineOf(deadline, meta);
        ToolContext toolContext = new ToolContext(ctx);
        Callable<TicketDraftTool.DraftOutcome> call = () -> ticketDraftTool.create(args, toolContext);

        GuardedRun<TicketDraftTool.DraftOutcome> guarded = runGuarded(call, effectiveDeadline,
                ToolNames.CREATE_TICKET_DRAFT, meta.sideEffect(), TicketDraftTool.DraftOutcome::outcome);
        TicketDraftTool.DraftOutcome exec = guarded.exec();
        int attempts = guarded.attempts();
        ToolOutcome outcome = exec != null ? exec.outcome() : guarded.outcome();
        String code = exec != null ? exec.errorCode() : guarded.code();
        String payload = exec != null ? exec.payloadJson() : guarded.payload();
        Integer resultBytes = exec != null ? exec.resultBytes() : null;

        ToolInvocationResult result = new ToolInvocationResult(outcome, code, payload, attempts,
                List.copyOf(ignoredIdentity));
        audit(meta, null, "mysql:one_ticket_draft", traceId, ctx, result, rawInputJson, originalKeys,
                ignoredIdentity.isEmpty() ? null : List.copyOf(ignoredIdentity),
                effectiveDeadline, resultBytes, start);
        return result;
    }

    /**
     * DoD-4 五路样板归一：deadline 执行 + BACKEND_FAIL 剩余预算重试 + 超时/未预期异常映射，
     * <b>全类唯一</b>的 {@code catch (TimeoutException)} 位点。五条支路只调本方法，禁再自写 try/catch。
     *
     * <p>语义等价前提（H21 对照锚，逐条对应对前实现）：①{@code retryOnReadTimeout=false} 冻结——
     * TIMEOUT 分支<b>不重试</b>且 attempts 沿用<b>当前值</b>（重试枪上超时仍记 2，非回退为 1）；
     * ②未预期异常不吞（D8），分类 BACKEND_FAIL/5000 族并 WARN 留根因类名；
     * ③并发拒绝（许可竞态下 {@link ToolConcurrencyGate.ToolRejectedException}）映射 DENIED + denyCode，
     * 与 {@code execute} 前置裁决面同码同 payload，落 H19 终态映射表而非 5000 族；
     * ④{@code exec()==null} 即终态由本方法给出，支路据此回填空字段。</p>
     */
    private <X> GuardedRun<X> runGuarded(Callable<X> call, long effectiveDeadline, String toolName,
                                         String sideEffect,
                                         java.util.function.Function<X, ToolOutcome> outcomeOf) {
        int attempts = 1;
        long execStart = System.nanoTime();
        try {
            X exec = runWithDeadline(call, effectiveDeadline);
            // 改前本行只判结果码，"重试安全性来自 sideEffect=NONE" 仅存于注释（偏差 D74）；
            // 现由 retrySafe() 做代码判定，取值域见 RETRY_SAFE_SIDE_EFFECTS（缺省拒绝）。
            if (outcomeOf.apply(exec) == ToolOutcome.BACKEND_FAIL && retrySafe(sideEffect)) {
                // R03-FIX5：catalog 单工具 deadline 为<b>总预算</b>语义——第二枪只享剩余，
                // 预算耗尽即不重试（保持首枪 BACKEND_FAIL、attempts=1），禁每枪满额变相翻倍成本。
                long remainingMs = effectiveDeadline - (System.nanoTime() - execStart) / 1_000_000L;
                if (remainingMs > 0) {
                    attempts = 2;
                    exec = runWithDeadline(call, remainingMs); // 重试一枪（retryCount=1 观测；H43 已过副作用闸）
                }
            }
            return GuardedRun.ok(exec, attempts);
        } catch (ToolConcurrencyGate.ToolRejectedException refusedByGate) {
            // H17 竞态兜底：前置 hasCapacity() 通过后仍可能被别的路径占满，拒绝终态同裁决面。
            log.warn("CONCURRENCY_GUARD tool={} 提交时许可不足，拒绝执行（H17 竞态兜底）", toolName);
            return GuardedRun.terminal(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                    "{\"error\":\"CONCURRENCY_GUARD\",\"outcome\":\"DENIED\"}", attempts);
        } catch (TimeoutException timeout) {
            // TIMEOUT=5002 族；retryOnReadTimeout=false 冻结语义=不重试；禁静默半截结果（A3）
            return GuardedRun.terminal(ToolOutcome.TIMEOUT, TIMEOUT_CODE, TIMEOUT_PAYLOAD, attempts);
        } catch (Exception unexpected) {
            // 不吞异常（D8）：未预期异常分类 BACKEND_FAIL 5000 族并 WARN 留根因类名
            log.warn("工具执行未预期异常 tool={} :: {}", toolName, unexpected.getClass().getName());
            return GuardedRun.terminal(ToolOutcome.BACKEND_FAIL, BACKEND_FAIL_CODE, BACKEND_FAIL_PAYLOAD, attempts);
        }
    }

    /**
     * DoD-4 归一载体：{@code exec} 非空=正常返回终态由执行体给出；为空=终态三要素由 {@link #runGuarded} 给出。
     */
    private record GuardedRun<X>(X exec, ToolOutcome outcome, String code, String payload, int attempts) {
        static <X> GuardedRun<X> ok(X exec, int attempts) {
            return new GuardedRun<>(exec, null, null, null, attempts);
        }

        static <X> GuardedRun<X> terminal(ToolOutcome outcome, String code, String payload, int attempts) {
            return new GuardedRun<>(null, outcome, code, payload, attempts);
        }
    }

    /**
     * H16 deadline 单一解析点：五条支路禁再各自内联三元式。
     * 语义与逐字等价前提（H21 对照锚）：显式值优先、缺省回落 catalog 冻结值；链级钳制已在
     * {@link #execute} 统一裁决面完成，本方法只做缺省回落，<b>禁</b>在此再读配置或环境变量。
     */
    private static long deadlineOf(Long deadline, ToolRiskMetadata meta) {
        return deadline != null ? deadline : meta.deadlineMs();
    }

    /**
     * H17：唯一执行提交入口——五条支路共用，禁在支路内各自取用执行器。
     * 语义等价前提（H21 对照锚）：仍为「提交 + {@code Future.get(deadline)} + 超时 cancel(true)」，
     * 仅在执行器外加在飞许可闸；许可不足抛 {@link ToolConcurrencyGate.ToolRejectedException}，
     * 由调用侧既有 {@code catch (Exception)} 之前的显式分支映射 DENIED（H19，禁落 5000 族）。
     */
    private <T> T runWithDeadline(Callable<T> call, long deadlineMs) throws Exception {
        return concurrencyGate.submit(call, deadlineMs);
    }

    // ---------------- 审计组装（required 9 键恒有值；可空键缺失留 null） ----------------

    private void audit(ToolRiskMetadata meta, String actualToolNameOverride, String dataSourceOverride,
                       String traceId,
                       Map<String, Object> ctx,
                       ToolInvocationResult result, String rawInputJson, List<String> argKeys,
                       List<String> ignoredIdentityKeys, Long deadlineOverride,
                       Integer resultBytesOverride, long startNanos) {
        long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
        Object rawAuth = ctx.get(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT);
        Object rawScope = ctx.get(ToolContextKeys.TOOL_CTX_PERMISSION_SCOPE);
        AuthContext auth = rawAuth instanceof AuthContext a ? a : null;
        Integer resultCount = switch (result.outcome()) {
            // D-47-001（R01 自扫修复）：T1 时代硬编码 SUCCESS→1 在 T2 多命中场景失真
            // （3 条命中记成 1 条=审计计数谎报）。信封 resultCount 实取；T1 payload 无该键
            // → path 缺失回落 1（单设备投影语义不变，零行为漂移）。
            case SUCCESS -> successResultCount(result.payloadJson());
            case EMPTY -> 0;
            default -> null; // 失败场景 resultCount=null 不填 0（契约 null 纪律）
        };
        auditRecorder.emit(new ToolAuditRecord(
                traceId,
                null,
                actualToolNameOverride != null ? actualToolNameOverride : meta.toolName(),
                meta.riskLevel(),
                accessProperties.isEnabled() ? "ENABLED" : "DISABLED",
                auth == null ? null : "u-" + shortSha(auth.userId()),
                auth == null ? null : auth.tenantId(),
                rawScope instanceof PermissionScope s ? shortSha(s.toString()) : null,
                shortSha(canonical(rawInputJson)),
                argKeys,
                result.outcome(),
                result.errorCode(),
                durationMs,
                resultBytesOverride != null ? resultBytesOverride
                        : (result.payloadJson() == null ? null
                           : result.payloadJson().getBytes(StandardCharsets.UTF_8).length),
                resultCount,
                meta.dataOrigin(),
                // H7/D8：T2 记实际命中路（corpus|rag_vector_store），null 回落注册值（T1 不变）。
                dataSourceOverride != null ? dataSourceOverride : meta.dataSource(),
                deadlineOverride != null ? deadlineOverride : meta.deadlineMs(),
                result.attempts(),
                ignoredIdentityKeys,
                result.attempts() > 1 ? result.attempts() - 1 : null));
    }

    /**
     * argsDigest 口径（H6/D10）：参数只落摘要与键名，禁 toolInput 原文入日志。
     * 实现层以「当轮受控消息 + 键序」不可得原文时的保守替代=调用方传入的 rawInput canonical；
     * 此处 ctx 不外传原文，故以 outcome+argKeys 的稳定指纹做摘要面（真实原文 digest 见
     * execute 各终态调用的 payload 指纹，双文档写明口径差异）。
     */
    private String canonical(String raw) {
        try {
            JsonNode node = mapper.readTree(raw);
            // R03-FIX4：契约宣称「规范化 SHA」，原实现保留键序=等价参数不同指纹（审计复算性破坏）。
            return mapper.writeValueAsString(sortedTree(node));
        } catch (Exception e) {
            return raw == null ? "" : raw;
        }
    }

    /** 键序无关规范化（TreeMap 排序递归，与 ToolInputValidator.canonicalize 同语义）。 */
    private Object sortedTree(JsonNode node) {
        if (node.isObject()) {
            java.util.TreeMap<String, Object> map = new java.util.TreeMap<>();
            node.properties().forEach(p -> map.put(p.getKey(), sortedTree(p.getValue())));
            return map;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>();
            node.forEach(child -> list.add(sortedTree(child)));
            return list;
        }
        return node.isValueNode() ? mapper.convertValue(node, Object.class) : node.textValue();
    }

    /**
     * SUCCESS 终态审计计数（D-47-001）：优先取载荷信封 resultCount（T2 命中数）；
     * 无该键（T1 投影载荷）或解析异常回落 1——T1 单设备语义与既有样例逐字节不变。
     */
    private Integer successResultCount(String payloadJson) {
        try {
            JsonNode node = mapper.readTree(payloadJson).path("resultCount");
            return node.isInt() ? node.asInt() : 1;
        } catch (Exception e) {
            return 1;
        }
    }

    static String shortSha(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(12);
            for (int i = 0; i < 6; i++) {
                hex.append(String.format("%02x", d[i]));
            }
            return hex.toString();
        } catch (Exception e) {
            return "000000000000";
        }
    }

    /** 受控上下文构造（常量键+受控值，§3.2 值约束唯一入口；null 值键不落=Map.copyOf 安全）。 */
    public static Map<String, Object> controlledContext(AuthContext auth, PermissionScope scope,
                                                        String traceId, Long deadlineMs,
                                                        String sessionId, String currentMessage) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (auth != null) {
            map.put(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT, auth);
        }
        if (scope != null) {
            map.put(ToolContextKeys.TOOL_CTX_PERMISSION_SCOPE, scope);
        }
        if (traceId != null) {
            map.put(ToolContextKeys.TOOL_CTX_TRACE_ID, traceId);
        }
        if (deadlineMs != null) {
            map.put(ToolContextKeys.TOOL_CTX_DEADLINE_MS, deadlineMs);
        }
        if (sessionId != null) {
            map.put(ToolContextKeys.TOOL_CTX_SESSION_ID, sessionId);
        }
        if (currentMessage != null) {
            map.put(ToolContextKeys.TOOL_CTX_CURRENT_MESSAGE, currentMessage);
        }
        return Map.copyOf(map);
    }
}
