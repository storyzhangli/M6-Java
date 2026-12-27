package com.zl.d74.wftrace.audit;

import com.zl.d74.wftrace.FlowTraceRecord;
import com.zl.d74.wftrace.TraceIds;
import com.zl.d74.wftrace.lifecycle.WorkflowRunIds;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一条安全审计记录（D74-R3 整改任务单 P0-04 的字段面）。
 *
 * <p><b>与轨迹行的分工</b>：{@code FlowTraceRecord} 回答「这一步调了什么端口、结论是什么、
 * 有没有丢原文」；本件回答「<b>谁</b> 在 <b>什么时候</b> 对 <b>哪个资源</b> 做了
 * <b>什么动作</b>，<b>放不放行</b>，依据 <b>哪个原因码</b>」。追责需要主体与租户，
 * 而轨迹行刻意只记身份<b>结论名</b>（脱敏要求），所以两者不能互相替代——
 * 这也是任务单把审计字段单列一节的原因。</p>
 *
 * <p><b>三条硬闸门</b>（构造期即拒，不留到导出）：</p>
 * <ol>
 *   <li><b>标识形状</b>：{@code traceId}／{@code workflowRunId} 必须各自过自己的形状闸，
 *       两者值域不重叠（runId 带 {@value WorkflowRunIds#PREFIX} 前缀），
 *       传反了当场 {@code IllegalArgumentException}，而不是留下一条关联不上的审计；</li>
 *   <li><b>原因码封闭形状</b>：复用 {@link FlowTraceRecord#CODE_SHAPE}，不合形即退化为
 *       {@link #UNSPEAKABLE_REASON}——审计面最坏的情形是「原因写成了自由文本」，
 *       那等于把用户原话从后门抄进账本；</li>
 *   <li><b>资源位不得携带原文</b>：{@link #resourceRef(String)} 强制摘要化，
 *       长度与字符集都被收紧到不可能塞进症状描述、token 或堆栈。</li>
 * </ol>
 *
 * <p><b>刻意不做的字段</b>：token／密码／API Key／模型原始输出／工具完整入参／异常堆栈
 * 在本record 里<b>没有位置</b>（无字段可填，而非「填了但被过滤」）。
 * 这是 R1 起的口径：可放原文的字段位本身就该被守卫尺判负（WF-02）。</p>
 *
 * @param auditId        审计条目唯一标识（{@code AU-} 前缀，本件构造期生成规则由账本给出）
 * @param traceId        请求关联标识（非授权依据，见 P0-03 第 3 条）
 * @param workflowRunId  工作流执行标识
 * @param tenantId       租户标识，<b>只能来自服务端可信上下文</b>；缺席记 {@link #UNKNOWN}
 * @param actorId        主体标识，同上
 * @param action         封闭动作名
 * @param resourceType   封闭资源类型
 * @param resourceId     资源引用（摘要化或受形状约束的稳定标识，禁原值）
 * @param decision       {@link Decision#ALLOW}／{@link Decision#DENY}
 * @param reasonCode     封闭原因码（不合形退化为 {@link #UNSPEAKABLE_REASON}）
 * @param occurredAt     发生时刻（注入时钟，禁在件内读系统时间）
 */
public record SecurityAuditEntry(String auditId,
                                 String traceId,
                                 String workflowRunId,
                                 String tenantId,
                                 String actorId,
                                 AuditAction action,
                                 ResourceType resourceType,
                                 String resourceId,
                                 Decision decision,
                                 String reasonCode,
                                 Instant occurredAt) {

    /** 审计动作（封闭枚举，<b>不是</b>业务错误码，也不与 {@code ResultCode}/{@code ToolOutcome} 混用）。 */
    public enum AuditAction {
        /** 工作流执行起点。 */
        WORKFLOW_START,
        /** 工作流执行收口（含失败与异常）。 */
        WORKFLOW_FINISH,
        /** 人工裁决提交。 */
        APPROVAL_SUBMIT,
        /** 轨迹查询。 */
        TRACE_QUERY,
        /** 轨迹导出。 */
        TRACE_EXPORT,
        /** 执行标识被规整（非法入站值另发新号）。 */
        RUN_ID_REPLACED;

        /** 词汇规模（守卫尺与自证件用，禁散落字面量）。 */
        public static int vocabularySize() {
            return values().length;
        }
    }

    /** 资源类型（封闭枚举）。 */
    public enum ResourceType {
        /** 工作流执行实例。 */
        WORKFLOW_RUN,
        /** 设备。 */
        DEVICE,
        /** 工单草稿。 */
        TICKET_DRAFT,
        /** 轨迹记录集。 */
        TRACE_RECORDS,
        /** 审计账本。 */
        AUDIT_LEDGER;

        /** 词汇规模。 */
        public static int vocabularySize() {
            return values().length;
        }
    }

    /** 放行结论（封闭二态，刻意不给「部分放行」留位置）。 */
    public enum Decision {
        /** 放行。 */
        ALLOW,
        /** 拒绝。 */
        DENY
    }

    /** 主体／租户缺席时的占位值（可追责性的下界：至少要留下「有人试过」的痕迹）。 */
    public static final String UNKNOWN = "UNKNOWN";

    /** 不合原因码形状时的退化码（保证审计行永远可解析）。 */
    public static final String UNSPEAKABLE_REASON = "REASON_UNSHAPED";

    /** 审计条目标识前缀。 */
    public static final String AUDIT_ID_PREFIX = "AU-";

    /** 资源引用可接受的最长字符数（摘要位 16 位十六进制，或业务短标识）。 */
    public static final int RESOURCE_REF_MAX_LENGTH = 64;

    /** 资源引用形状：字母数字与 {@code -}／{@code _}，禁空格、禁中文、禁标点原文。 */
    public static final Pattern RESOURCE_REF_SHAPE = Pattern.compile("[A-Za-z0-9_-]{1," + RESOURCE_REF_MAX_LENGTH + "}");

    /** 字段数（守卫尺钉住任务单要求的 11 项，一项不得少）。 */
    public static final int FIELD_COUNT = 11;

    /** 导出列数（与 {@link #tableRow()}、{@link #header()} 对应）。 */
    public static final int EXPORT_COLUMNS = 11;

    public SecurityAuditEntry {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(resourceType, "resourceType");
        Objects.requireNonNull(decision, "decision");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (!TraceIds.isValid(auditId) || (auditId != null && !auditId.startsWith(AUDIT_ID_PREFIX))) {
            throw new IllegalArgumentException("auditId 形状非法或缺前缀，审计条目不可引用");
        }
        if (!TraceIds.isValid(traceId)) {
            throw new IllegalArgumentException("traceId 形状非法，审计无法与请求串链");
        }
        if (!WorkflowRunIds.isValid(workflowRunId)) {
            // 传成 TraceId（缺 WR- 前缀）是本改造最容易犯的一次错，这里给出可定位的文案。
            throw new IllegalArgumentException("workflowRunId 形状非法（须以 " + WorkflowRunIds.PREFIX
                    + " 开头且不超过 " + WorkflowRunIds.MAX_LENGTH + " 字符）：" + workflowRunId);
        }
        tenantId = blankToUnknown(tenantId);
        actorId = blankToUnknown(actorId);
        if (!FlowTraceRecord.CODE_SHAPE.matcher(safe(reasonCode)).matches()) {
            reasonCode = UNSPEAKABLE_REASON;
        }
        if (resourceId != null && !RESOURCE_REF_SHAPE.matcher(resourceId).matches()) {
            // 原值形状不合（含空格／中文／超长）即摘要化，绝不因为「调用方说这是 id」就放行。
            resourceId = resourceRef(resourceId);
        }
    }

    /** 表头（与 {@link #tableRow()} 列序一致）。 */
    public static String header() {
        return "auditId|traceId|workflowRunId|tenantId|actorId|action|resourceType|resourceId|decision|reasonCode|occurredAt";
    }

    /**
     * 资源引用摘要化：把任意原值压成 16 位十六进制并加 {@code R} 前缀。
     *
     * <p>用途是「同一个资源在两次审计里能被认出来」，而不是「从审计里还原资源」——
     * 后者不需要审计面提供，也不该由审计面提供。</p>
     */
    public static String resourceRef(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        return "R" + shortDigest(raw);
    }

    /** 一行表格导出。 */
    public String tableRow() {
        return String.join("|", auditId, traceId, workflowRunId, tenantId, actorId,
                action.name(), resourceType.name(), resourceId == null ? "-" : resourceId,
                decision.name(), reasonCode, occurredAt.toString());
    }

    /** 一行 JSON 导出（字段名与表头同序同名）。 */
    public String jsonLine() {
        return "{\"auditId\":\"" + auditId + "\",\"traceId\":\"" + traceId
                + "\",\"workflowRunId\":\"" + workflowRunId + "\",\"tenantId\":\"" + tenantId
                + "\",\"actorId\":\"" + actorId + "\",\"action\":\"" + action.name()
                + "\",\"resourceType\":\"" + resourceType.name() + "\",\"resourceId\":\""
                + (resourceId == null ? "" : resourceId) + "\",\"decision\":\"" + decision.name()
                + "\",\"reasonCode\":\"" + reasonCode + "\",\"occurredAt\":\"" + occurredAt + "\"}";
    }

    /** 是否拒绝条目（账本的 DENY 计数依据）。 */
    public boolean isDeny() {
        return decision == Decision.DENY;
    }

    /** 日志用摘要：只给结论与原因码，不含主体与资源。 */
    public String brief() {
        return action.name() + "/" + resourceType.name() + "=" + decision.name() + "(" + reasonCode + ")";
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String blankToUnknown(String value) {
        return value == null || value.isBlank() ? UNKNOWN : value;
    }

    private static String shortDigest(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(Character.forDigit((hash[i] >> 4) & 0xF, 16));
                sb.append(Character.forDigit(hash[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 必备；真缺失属于环境故障，此时宁可给出不可逆的占位值也不回显原值。
            return "0000000000000000";
        }
    }
}
