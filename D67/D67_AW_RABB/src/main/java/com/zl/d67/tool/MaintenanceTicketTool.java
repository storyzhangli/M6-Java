package com.zl.d67.tool;

import com.zl.d67.access.AccessProperties;
import com.zl.d67.access.AuthContext;
import com.zl.d67.device.dto.FaultTicketCandidate;
import com.zl.d67.history.ChatHistoryService;
import com.zl.d67.tool.TicketCandidateStore;
import com.zl.d67.tool.ToolContextKeys;
import com.zl.d67.tool.ToolOutcome;
import com.zl.d67.tool.meta.ToolDescriptor;
import com.zl.d67.tool.meta.ToolRiskMetadata;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * T3 只读工单候选投影<b>执行体</b>（双视图，任务书 D1 主裁：单工具双视图）。
 *
 * <p><b>数据源</b>：{@link TicketCandidateStore} 会话候选投影（catalog T3「仅对话内 DTO、
 * 不落库」语义的运行面承载）。工单台账不存在（MySQL 实扫 0 表，D4/H7 禁 order_info 冒充、
 * 禁伪造 TK 编号）；本类任何路径零 SQL、零 Mapper、零建单 Port 触点。</p>
 *
 * <p><b>双视图分派（D1）</b>：T3 冻结 Schema 无 ticketRef 参数且
 * {@code additionalProperties:false}（H4 禁改契约），「会话候选标识」经既有
 * {@code deviceSerial} 字符串参数位承载——{@code CAND-<12hex>} 恰匹配其
 * {@code ^[A-Za-z0-9._-]{4,64}$} pattern（算术留痕协议）。前缀命中=详情视图；
 * 否则=列表视图（faultCode 过滤；deviceSerial/timeFrom/timeTo 在候选投影态
 * 按 schema description「台账化后生效」不谓词化，payload note 如实声明）。</p>
 *
 * <p><b>开关（D6/C-5）</b>：{@code app.tool.t3.enabled} 三态——false=DISABLED 显式回断
 * （禁静默 EMPTY），检查位于身份判型与任何读取<b>之前</b>；true 才进权限链。</p>
 *
 * <p><b>权限（D2/authzRule 逐字）</b>：候选仅取当前会话，sessionId 为服务端受控键
 * （H2 模型参数不含会话指针）；读取前过 {@code requireOwnedSession} 归属门禁
 * （与 T1-R03 同一规则源，跨用户/跨租户=B 身份读 A 会话被 4030 拒，非空非 5000）。</p>
 *
 * <p><b>出参</b>：catalog allowedFields 11 业务字段逐字 + 3 结构位
 * （ticketRef/ticketRefType=formalTicket 防冒充标记，裁决留痕——编号属投影寻址元数据，
 * 非业务白名单扩展）；symptomSummary/uncertaintyNote/observedSymptoms/missingInformation
 * 过内容模式脱敏（§Y-07 口径修正：LogMaskingUtils 实测为字段名掩码、无身份证/手机号
 * 内容 pattern 能力——工具层自持脱敏，串仓禁词与登记见协议）。</p>
 */
@Component
public class MaintenanceTicketTool {

    /** T3 入参（与冻结 Schema properties 同名同型）。 */
    public record TicketArgs(String deviceSerial, String faultCode, String timeFrom, String timeTo) {
    }

    /** 执行体业务结果（T1/T2 同型，边界层补审计）。 */
    public record ExecutionOutcome(ToolOutcome outcome, String errorCode, String payloadJson,
                                   Integer resultCount, Integer resultBytes, boolean contextFailure) {
    }

    static final String TICKET_REF_PREFIX = "CAND-";
    static final String ORIGIN = "CANDIDATE_PROJECTION";
    static final String REF_TYPE = "SESSION_PROJECTION";

    /** 列表视图出参上限（候选投影规模守卫；超限 truncated=true 显式声明）。 */
    static final int MAX_VIEW_ITEMS = 20;

    /** D10 子上限：T3 同回合执行次数（30000+3×8000+1×5000=59000≤60000 预算推导：T1 满额
     * 30000 + T3 三次×deadline 8000 + 表外名兜底 5000，余量 1000；任务书 §6.1/D10 裁决）。 */
    static final int MAX_TICKET_CALLS_PER_TURN = 3;

    /** ticketRef 后缀形态（sha256 前 12 hex，D4 公式派生；后缀比对按十六进制大小写等价放宽）。 */
    private static final Pattern REF_SUFFIX = Pattern.compile("^[0-9a-fA-F]{12}$");

    /** 内容模式脱敏（18 位身份证 / 11 位大陆手机号；先身份证后手机号防 17+1 交叉吞并）。 */
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");
    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    private final TicketCandidateStore store;
    private final ChatHistoryService historyService;
    private final AccessProperties accessProperties;
    private final boolean toolEnabled;
    private final ToolRiskMetadata metadata = ToolRiskMetadata.T3_MAINTENANCE_TICKET;

    public MaintenanceTicketTool(TicketCandidateStore store,
                                 ChatHistoryService historyService,
                                 AccessProperties accessProperties,
                                 @Value("${" + ToolDescriptor.T3_ENABLED_KEY + ":false}") boolean toolEnabled) {
        this.store = store;
        this.historyService = historyService;
        this.accessProperties = accessProperties;
        this.toolEnabled = toolEnabled;
    }

    /**
     * 执行入口（ToolRegistry FunctionToolCallback 与 ToolExecutionService 分派委托同一方法，
     * C12 双入口等价）。
     */
    public ExecutionOutcome query(TicketArgs args, ToolContext toolContext) {
        Map<String, Object> ctx = toolContext == null ? Map.of() : toolContext.getContext();

        // ① D6/C-5 开关：DISABLED 显式回断，位于一切身份检查与读取之前（禁静默空、禁先读后拒）
        if (!toolEnabled) {
            String payload = "{\"error\":\"TOOL_DISABLED\",\"outcome\":\"DISABLED\","
                    + "\"message\":\"query_maintenance_ticket 执行体处于默认禁用态（app.tool.t3.enabled=false，"
                    + "C-5）；启用须用户授权\"}";
            return new ExecutionOutcome(ToolOutcome.DISABLED, null, payload, null,
                    bytes(payload), false);
        }

        // ② 判型 fail-closed（H2，T1 同型）：受控键缺失/型不符=DENIED，禁降级匿名放行
        Object rawAuth = ctx.get(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT);
        boolean enabled = accessProperties.isEnabled();
        AuthContext auth = rawAuth instanceof AuthContext a ? a : null;
        if (enabled && auth == null) {
            return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                    "缺少或非法的服务端授权上下文（fail-closed）", true);
        }

        Object rawSessionId = ctx.get(ToolContextKeys.TOOL_CTX_SESSION_ID);
        String sessionId = rawSessionId instanceof String s && !s.isBlank() ? s : null;
        if (sessionId == null) {
            // 无服务端会话键=候选投影不可得；EMPTY 非异常（authzRule「conversationId 服务端上下文绑定」）
            String payload = "{\"origin\":\"" + ORIGIN + "\",\"resultCount\":0,"
                    + "\"reason\":\"NO_SESSION_CONTEXT\","
                    + "\"note\":\"缺少服务端会话上下文，候选投影不可得（禁伪造工单语义）\"}";
            return new ExecutionOutcome(ToolOutcome.EMPTY, null, payload, 0, bytes(payload), false);
        }

        // ③ 归属门禁（读取之前，KP7 真臂判据/X2 同型 never() 可锁）：跨用户/跨租户=DENIED 4030
        if (enabled) {
            try {
                historyService.requireOwnedSession(auth.userId(), sessionId);
            } catch (IllegalArgumentException ownershipDenied) {
                return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                        "会话不存在或无权访问", false);
            }
        }

        // ④ 视图分派（前缀匹配大小写不敏感：模型侧输出 "cand-"/"Cand-" 变体若走列表视图，
        //    会被静默吞成整表投影=误答；编号本体 sha12 亦按大小写等价解析，无歧义合并风险）
        try {
            String serial = args == null ? null : args.deviceSerial();
            if (serial != null
                    && serial.regionMatches(true, 0, TICKET_REF_PREFIX, 0, TICKET_REF_PREFIX.length())) {
                return detailsView(sessionId, serial);
            }
            return listView(sessionId, args);
        } catch (Exception ex) {
            // ⑤ fail-closed（D8）：投影链异常=BACKEND_FAIL 5000 族，禁冒充 EMPTY
            return failure(ToolOutcome.BACKEND_FAIL, "5000", "工单候选投影暂不可用", false);
        }
    }

    /**
     * 详情视图（D1）：ticketRef 会话内精确寻址（前缀与 12hex 后缀均按大小写等价判定）。
     * 后缀非 12hex=4001（Y-03，schema 宽 pattern
     * 放行的格式违规在此兜底，H9 既有码不新增）；未命中=EMPTY+TICKET_REF_NOT_FOUND
     * （Y-02，与 Y-01 无候选可区分，不与存储异常混淆）。
     */
    private ExecutionOutcome detailsView(String sessionId, String ticketRef) {
        String suffix = ticketRef.substring(TICKET_REF_PREFIX.length());
        if (!REF_SUFFIX.matcher(suffix).matches()) {
            String payload = "{\"error\":\"INVALID_ARGS\",\"code\":\"4001\","
                    + "\"message\":\"工单候选引用格式非法（应为 CAND-<12位十六进制>）\"}";
            return new ExecutionOutcome(ToolOutcome.INVALID_ARGS, "4001", payload, null,
                    bytes(payload), false);
        }
        List<TicketCandidateStore.Entry> entries = store.entriesOf(sessionId);
        for (TicketCandidateStore.Entry entry : entries) {
            // 大小写等价命中；出参 ticketRef 恒回显规范形（CAND-+小写 hex），禁回显输入变体
            if (ticketRef.equalsIgnoreCase(ticketRefOf(entry.candidate()))) {
                String payload = projectOne(ticketRefOf(entry.candidate()), entry);
                return new ExecutionOutcome(ToolOutcome.SUCCESS, null, payload, 1,
                        bytes(payload), false);
            }
        }
        String payload = "{\"origin\":\"" + ORIGIN + "\",\"resultCount\":0,"
                + "\"reason\":\"TICKET_REF_NOT_FOUND\",\"ticketRef\":" + quote(ticketRef) + ","
                + "\"note\":\"引用不属于当前会话候选集（会话内寻址，跨会话不承诺稳定，D4）\"}";
        return new ExecutionOutcome(ToolOutcome.EMPTY, null, payload, 0, bytes(payload), false);
    }

    /**
     * 列表视图（D1/D2）：当前会话候选集 + faultCode 过滤（deviceSerial/timeFrom/timeTo
     * 按 schema description「台账化后生效」在候选态不谓词化，note 声明）。
     */
    private ExecutionOutcome listView(String sessionId, TicketArgs args) {
        List<TicketCandidateStore.Entry> entries = store.entriesOf(sessionId);
        if (entries.isEmpty()) {
            String payload = "{\"origin\":\"" + ORIGIN + "\",\"resultCount\":0,"
                    + "\"reason\":\"NO_CANDIDATES_IN_SESSION\","
                    + "\"note\":\"当前会话尚未生成工单候选投影（空结果≠失败，非正式工单，D4/H7）\"}";
            return new ExecutionOutcome(ToolOutcome.EMPTY, null, payload, 0, bytes(payload), false);
        }
        String faultCode = args == null ? null : args.faultCode();
        List<TicketCandidateStore.Entry> matched = new ArrayList<>();
        for (TicketCandidateStore.Entry entry : entries) {
            if (faultCode == null || faultCode.equalsIgnoreCase(entry.candidate().faultCode())) {
                matched.add(entry);
            }
        }
        if (matched.isEmpty()) {
            String payload = "{\"origin\":\"" + ORIGIN + "\",\"resultCount\":0,"
                    + "\"reason\":\"NO_MATCH\",\"faultCode\":" + quote(faultCode) + ","
                    + "\"note\":\"候选集中无 faultCode 匹配项（空结果≠失败）\"}";
            return new ExecutionOutcome(ToolOutcome.EMPTY, null, payload, 0, bytes(payload), false);
        }
        boolean truncated = matched.size() > MAX_VIEW_ITEMS;
        List<TicketCandidateStore.Entry> view = truncated
                ? matched.subList(matched.size() - MAX_VIEW_ITEMS, matched.size()) : matched;
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < view.size(); i++) {
            if (i > 0) {
                items.append(',');
            }
            items.append(projectSummary(ticketRefOf(view.get(i).candidate()), view.get(i)));
        }
        String payload = "{\"origin\":\"" + ORIGIN + "\",\"projectionType\":\"SESSION_CANDIDATES\","
                + "\"resultCount\":" + view.size() + ",\"truncated\":" + truncated
                + ",\"note\":\"候选投影仅含当前会话；faultCode 之外参数在本代不谓词化（台账化后生效）\""
                + ",\"items\":[" + items + "]}";
        return new ExecutionOutcome(ToolOutcome.SUCCESS, null, payload, view.size(),
                bytes(payload), false);
    }

    /**
     * 单候选完整投影视图（详情）：白名单 11 业务字段逐字 + 3 结构位 + confidenceLevel 双源（D5）。
     */
    private String projectOne(String ticketRef, TicketCandidateStore.Entry entry) {
        FaultTicketCandidate c = entry.candidate();
        StringBuilder sb = new StringBuilder();
        sb.append("{\"origin\":\"").append(ORIGIN)
                .append("\",\"projectionType\":\"TICKET_REF\"")
                .append(",\"ticketRef\":").append(quote(ticketRef))
                .append(",\"ticketRefType\":\"").append(REF_TYPE).append("\"")
                .append(",\"formalTicket\":false");
        appendBusinessFields(sb, c, entry);
        return sb.append('}').toString();
    }

    /** 列表条目视图（summary 形态 = 同白名单全量；候选投影无字段分级依据，从严给全 11 项）。 */
    private String projectSummary(String ticketRef, TicketCandidateStore.Entry entry) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ticketRef\":").append(quote(ticketRef))
                .append(",\"ticketRefType\":\"").append(REF_TYPE).append("\"")
                .append(",\"formalTicket\":false")
                .append(",\"origin\":\"").append(ORIGIN).append("\"");
        appendBusinessFields(sb, entry.candidate(), entry);
        return sb.append('}').toString();
    }

    /** 11 业务字段追加（catalog allowedFields 逐字序；confidenceLevel 缺省禁假 HIGH，D5）。 */
    private void appendBusinessFields(StringBuilder sb, FaultTicketCandidate c,
                                      TicketCandidateStore.Entry entry) {
        sb.append(",\"symptomSummary\":").append(quote(mask(c.symptomSummary())))
                .append(",\"ticketCategory\":").append(quote(c.ticketCategory() == null
                        ? null : c.ticketCategory().name()))
                .append(",\"deviceModel\":").append(quote(c.deviceModel()))
                .append(",\"faultCode\":").append(quote(c.faultCode()))
                .append(",\"observedSymptoms\":").append(quoteList(maskList(c.observedSymptoms())))
                .append(",\"missingInformation\":").append(
                        quoteList(maskList(withConfidenceGap(c.missingInformation(), entry))))
                .append(",\"uncertaintyNote\":").append(quote(mask(c.uncertaintyNote())))
                .append(",\"candidateStatus\":").append(quote(c.candidateStatus() == null
                        ? null : c.candidateStatus().name()))
                .append(",\"sourceType\":").append(c.sourceType() == null
                        ? "null" : quote(c.sourceType().name()));
        if (entry.confidenceLevel() != null) {
            sb.append(",\"confidenceLevel\":").append(quote(entry.confidenceLevel()));
        }
        // D5 缺省语义：无澄清结果=字段显式缺失（禁假 HIGH），缺口已并入 missingInformation
    }

    /** confidenceLevel 不可得时的显式缺口声明（D5「禁假 HIGH」）。 */
    private static List<String> withConfidenceGap(List<String> missing,
                                                  TicketCandidateStore.Entry entry) {
        List<String> base = missing == null ? new ArrayList<>() : new ArrayList<>(missing);
        if (entry.confidenceLevel() == null) {
            base.add("confidenceLevel（澄清置信度不可得，禁默认 HIGH，D5）");
        }
        return base;
    }

    /**
     * ticketRef 派生（D4 公式）：{@code "CAND-" + sha256Hex(规范化 symptomSummary|deviceModel|faultCode)[0..12)}。
     * 纯函数确定性：同候选恒等编号；不落库、不伪造正式 TK 序列（笔记 §七 TK[0-9]{12} 禁令沿袭）。
     */
    static String ticketRefOf(FaultTicketCandidate c) {
        String canonical = norm(c.symptomSummary()) + "|" + norm(c.deviceModel())
                + "|" + norm(c.faultCode());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(24);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
                if (hex.length() >= 12) {
                    break;
                }
            }
            return TICKET_REF_PREFIX + hex.substring(0, Math.min(12, hex.length()));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用（JVM 必备算法）", e);
        }
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim();
    }

    /** 内容模式脱敏（Y-07；LogMaskingUtils 无此能力之口径修正登记协议）。 */
    static String mask(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        String masked = ID_CARD.matcher(value).replaceAll("**********");
        return MOBILE.matcher(masked).replaceAll("1**********");
    }

    private static List<String> maskList(List<String> values) {
        if (values == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>(values.size());
        for (String v : values) {
            out.add(mask(v));
        }
        return out;
    }

    private ExecutionOutcome failure(ToolOutcome outcome, String code, String message,
                                     boolean contextFailure) {
        String payload = "{\"error\":\"" + outcome.name() + "\",\"code\":\"" + code
                + "\",\"message\":\"" + message + "\"}";
        return new ExecutionOutcome(outcome, code, payload, null, bytes(payload), contextFailure);
    }

    private static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    /** 装配面元数据（deadline/白名单单源引用）。 */
    public ToolRiskMetadata metadata() {
        return metadata;
    }

    /**
     * 开关只读位（三态探测/测试用；true/false 语义=执行体启用与否，与装配面存在性正交）。
     */
    public boolean isToolEnabled() {
        return toolEnabled;
    }

    // ==== JSON 工具（T1 quote 同型：完整转义防注入；第三复制位统一收编列 台账）====
    private static String quote(String v) {
        if (v == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(v.length() + 2).append('"');
        for (int i = 0; i < v.length(); i++) {
            char ch = v.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    private static String quoteList(List<String> values) {
        StringBuilder sb = new StringBuilder(values.size() * 8 + 2).append('[');
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(quote(values.get(i)));
        }
        return sb.append(']').toString();
    }
}
