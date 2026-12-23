package com.zl.d70.tool;

import com.zl.d70.access.AccessProperties;
import com.zl.d70.device.dto.FaultTicketCandidate;
import com.zl.d70.access.AuthContext;
import com.zl.d70.tool.MaintenanceTicketTool;
import com.zl.d70.tool.TicketCandidateStore;
import com.zl.d70.tool.ToolContextKeys;
import com.zl.d70.tool.ToolOutcome;
import com.zl.d70.tool.draft.TicketDraftRecord;
import com.zl.d70.tool.draft.TicketDraftService;
import com.zl.d70.tool.meta.ToolDescriptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * T6 工单<b>草稿</b>创建执行体（ R1；<b>H23</b> 草稿面与正式面物理分离）。
 *
 * <p><b>本类全链禁引用正式建单面（D45 期 D18 契约，本代恒禁用）</b>：不 import、不调用、不获知，
 * {@code createFormalTicket}，也不产出任何工单台账行。草稿只落 {@code one_ticket_draft}
 * 并恒置 {@code PENDING_APPROVAL}（<b>H26</b>），转正式工单属后续迭代的显式授权面。</p>
 *
 * <p><b>去重主体来自服务端上下文</b>：{@code userId} 取
 * {@link AuthContext#userId()}，<b>模型入参里没有 userId 位</b>——若让模型自报身份，
 * 幂等键就成了可被模型随意更换的参数，去重语义当场失效（同 {@code ToolContextKeys}
 * 剥离会话指针的既有裁决）。</p>
 *
 * <p><b>回包语义（H27）</b>：首次与命中均返回 {@code SUCCESS}，差异由载荷字段
 * {@code idempotentHit} 表达；<b>禁</b>为「重复调用」新增终态码（{@code ToolOutcome}
 * 恒 7 值，D45 期封闭契约）。命中时 {@code draftId} 回<b>既有</b>值而非本次提议值。</p>
 *
 * <p><b>错误码分辨（与既有 5030/5000 分辨纪律同族）</b>：数据源故障={@code 5030}，内部缺陷={@code 5000}，
 * 身份缺失={@code 4030}，入参非法={@code 4001}，开关关闭=DISABLED。</p>
 */
@Component
public class TicketDraftTool {

    private static final Logger log = LoggerFactory.getLogger(TicketDraftTool.class);

    /** 载荷封顶（T2/T4/T5 同口径，保头裁尾显式 truncated）。 */
    static final int RESULT_BYTES_CAP = 6000;

    /** 症状摘要校验位——列宽 1000 不构成放宽理由（任务书 §8.2 括注）。 */
    static final int SYMPTOM_SUMMARY_MAX = 500;

    /** 幂等键字面量（H27 字段位，先例 {@code VectorIndexResultView#idempotent}）。 */
    static final String FIELD_IDEMPOTENT_HIT = "idempotentHit";

    /** T6 入参：模型可见五字段（无 userId / 无 sessionId 位）。 */
    public record TicketDraftArgs(String faultCode,
                                  String deviceModel,
                                  String symptomSummary,
                                  String ticketCategory,
                                  String requestKey) {
    }

    /** 执行体业务结果（T4/T5 同型，另带草稿锚位供审计与测试直读）。 */
    public record DraftOutcome(ToolOutcome outcome, String errorCode, String payloadJson,
                               String draftId, Boolean idempotentHit,
                               Integer resultBytes, boolean contextFailure) {
    }

    private final TicketDraftService draftService;
    private final AccessProperties accessProperties;
    private final TicketCandidateStore candidateStore;
    private final boolean toolEnabled;

    public TicketDraftTool(TicketDraftService draftService,
                           AccessProperties accessProperties,
                           TicketCandidateStore candidateStore,
                           @Value("${" + ToolDescriptor.T6_ENABLED_KEY + ":false}") boolean toolEnabled) {
        this.draftService = draftService;
        this.accessProperties = accessProperties;
        this.candidateStore = candidateStore;
        this.toolEnabled = toolEnabled;
    }

    /**
     * 开关只读位（三态探测/测试用；true/false 语义=执行体启用与否，与装配面存在性正交）。
     *
     * <p>裁决 W-6 补入，与 {@link MaintenanceTicketTool#isToolEnabled()} 同型。写面尤其需要
     * 一个公开读点：路由层的 {@code supports()} 若猜错禁用态，会把「未接线」写成放行，
     * 而 {@link #create} 内部又会 fail-closed 返禁用串，两处语义就对不上了。
     * 只读不改语义，禁用判定仍在 {@link #create} 的开关位。</p>
     */
    public boolean isToolEnabled() {
        return toolEnabled;
    }

    /** 业务执行入口（装配面与 {@code ToolExecutionService} 委托同一方法，C12 双入口等价）。 */
    public DraftOutcome create(TicketDraftArgs args, ToolContext toolContext) {
        Map<String, Object> ctx = toolContext == null ? Map.of() : toolContext.getContext();

        // ① 开关位先于身份检查与一切 DB 访问（T3/T4/T5 同序，DISABLED 不触库）
        if (!toolEnabled) {
            String payload = "{\"error\":\"TOOL_DISABLED\",\"outcome\":\"DISABLED\","
                    + "\"message\":\"create_ticket_draft 执行体处于默认禁用态（"
                    + ToolDescriptor.T6_ENABLED_KEY + "=false）；启用须用户授权\"}";
            return new DraftOutcome(ToolOutcome.DISABLED, null, payload, null, null,
                    payload.getBytes(StandardCharsets.UTF_8).length, false);
        }

        // ② 身份 fail-closed：enabled 态缺授权上下文=DENIED，禁降级匿名建单
        Object rawAuth = ctx.get(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT);
        if (!(rawAuth instanceof AuthContext auth) || auth.userId() == null || auth.userId().isBlank()) {
            return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                    "缺少服务端注入的 userId（幂等主体不可由模型自报）", null);
        }

        // ③ 入参二重校验（Schema 之外，防装配面旁路）：全字段皆空 = 无信息草稿，禁落库
        if (isAllBlank(args)) {
            return failure(ToolOutcome.INVALID_ARGS, "4001",
                    "faultCode/symptomSummary/deviceModel 至少一项须有值", null);
        }
        String summary = args.symptomSummary();
        if (summary != null && summary.trim().length() > SYMPTOM_SUMMARY_MAX) {
            // 禁静默截断：截断会让「同摘要不同全文」的两条记录看起来一样
            return failure(ToolOutcome.INVALID_ARGS, "4001",
                    "symptomSummary 超长（&gt;" + SYMPTOM_SUMMARY_MAX + "），须由调用方先做摘要", null);
        }
        String requestKey = null;
        if (args.requestKey() != null && !args.requestKey().isBlank()) {
            try {
                requestKey = args.requestKey().trim();
            } catch (RuntimeException badKey) {
                return failure(ToolOutcome.INVALID_ARGS, "4001", "requestKey 非法", null);
            }
        }

        // ④ 会话投影仅补内容（L3），不参与去重裁决
        // L3：会话投影只补「内容」，不补「键」——faultCode 与 symptomSummary 双缺时才回捞。
        //     回捞值随后仍会进入 L2 派生键，这是有意的：同一次故障在会话内被反复描述时，
        //     补全后的键应与补全后一致；但会话标识本身绝不作为去重维度（会话易失，D45 期 H7）。
        Object rawSession = ctx.get(ToolContextKeys.TOOL_CTX_SESSION_ID);
        String sessionFault = null;
        String sessionSummary = null;
        if (isBlank(args.faultCode()) || isBlank(summary)) {
            FaultTicketCandidate latest = latestCandidate(rawSession);
            if (latest != null) {
                sessionFault = latest.faultCode();
                sessionSummary = latest.symptomSummary();
            }
        }

        try {
            TicketDraftRecord draft = draftService.createOrHit(
                    auth.userId(),
                    isBlank(args.faultCode()) ? sessionFault : args.faultCode(),
                    args.deviceModel(),
                    isBlank(summary) ? sessionSummary : summary,
                    args.ticketCategory(), requestKey,
                    System.currentTimeMillis() / 1000L);
            return succeed(draft);
        } catch (IllegalArgumentException badInput) {
            // 键构成层拒绝（userId 含分隔符、requestKey 非法字符等）= 客户端问题，非 5000
            log.info("INVALID_ARGS tool=create_ticket_draft 键构成拒绝（原文不落日志）");
            return failure(ToolOutcome.INVALID_ARGS, "4001", badInput.getMessage(), null);
        } catch (DataAccessException dbEx) {
            // S-08：数据源故障=5030，与代码缺陷族 5000 可分辨
            log.warn("BACKEND_FAIL tool=create_ticket_draft 数据源故障（5030）");
            return failure(ToolOutcome.BACKEND_FAIL, String.valueOf(
                    com.zl.d70.common.ResultCode.DATA_SOURCE_UNAVAILABLE.getCode()),
                    "草稿存储暂不可用", null);
        }
    }

    private DraftOutcome succeed(TicketDraftRecord draft) {
        Map<String, Object> m = new LinkedHashMap<>();   // 键序稳定（禁 Map.of）
        m.put("draftId", draft.draftId());
        m.put("draftStatus", draft.status().name());
        m.put("faultCode", draft.faultCodeNorm());
        m.put("windowBucket", draft.windowBucket());
        m.put("deviceModel", draft.deviceModel());
        m.put("symptomSummary", draft.symptomSummary());
        m.put("ticketCategory", draft.ticketCategory());
        m.put("keySource", draft.keySource());
        m.put(FIELD_IDEMPOTENT_HIT, draft.idempotentHit());   // H27：命中用字段表达
        m.put("origin", "TICKET_DRAFT_RECORD");
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(e.getKey()).append("\":");
            Object v = e.getValue();
            if (v == null) {
                sb.append("null");
            } else if (v instanceof Number || v instanceof Boolean) {
                sb.append(v);
            } else {
                sb.append('"').append(String.valueOf(v).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
            }
        }
        sb.append('}');
        String payload = sb.toString();
        int bytes = payload.getBytes(StandardCharsets.UTF_8).length;
        return new DraftOutcome(ToolOutcome.SUCCESS, null, payload, draft.draftId(),
                draft.idempotentHit(), bytes, false);
    }

    private DraftOutcome failure(ToolOutcome outcome, String code, String message, String draftId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", outcome.name());
        m.put("code", code);
        m.put("message", message);
        m.put("outcome", outcome.name());
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(e.getKey()).append("\":\"")
                    .append(String.valueOf(e.getValue()).replace("\\", "\\\\").replace("\"", "\\\""))
                    .append('"');
        }
        sb.append('}');
        String payload = sb.toString();
        return new DraftOutcome(outcome, code, payload, draftId, null,
                payload.getBytes(StandardCharsets.UTF_8).length, false);
    }

    private static boolean isAllBlank(TicketDraftArgs args) {
        return args == null
                || (isBlank(args.faultCode()) && isBlank(args.symptomSummary()) && isBlank(args.deviceModel()));
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    /**
     * 取当前会话最近一条故障候选（L3 兜底源）。
     *
     * <p>{@link TicketCandidateStore} 的会话内投影是<b>内存态</b>且按会话分片，
     * 跨会话不承诺稳定（D45 期 H7）——正因如此它只能充当内容补全源；
     * 一旦用作去重锚，「同一用户换个会话」就会重复建单。</p>
     */
    private FaultTicketCandidate latestCandidate(Object rawSession) {
        if (candidateStore == null || !(rawSession instanceof String sid) || sid.isBlank()) {
            return null;
        }
        java.util.List<TicketCandidateStore.Entry> entries = candidateStore.entriesOf(sid);
        if (entries.isEmpty()) {
            return null;
        }
        return entries.get(entries.size() - 1).candidate();
    }
}