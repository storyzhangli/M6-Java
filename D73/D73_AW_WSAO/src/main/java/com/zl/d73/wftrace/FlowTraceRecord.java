package com.zl.d73.wftrace;

import com.zl.d73.workflow.WorkflowPorts;
import com.zl.d73.workflow.WorkflowStatus;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一条流程步骤观测记录（本代「为每个流程实例记录 TraceId／步骤名称／耗时／状态／安全审计字段」的落点）。
 *
 * <p><b>形制沿 D66 的 {@code StageTrace}：带构造期闸门的 record，而不是 Map</b>。
 * 理由不是风格，而是这条记录要进日志与证据件——一旦它能自相矛盾
 * （拒绝却带产出、无主体却带可见域、写步却自称只读），
 * 后面所有「越权时数据访问为 0」之类的验收都变成对噪声的断言。</p>
 *
 * <p><b>观测面没有自由文本位</b>：{@code outcomeCode}／{@code reasonCode} 只接受封闭字面形状
 * （大写字母开头的 {@code [A-Z][A-Z0-9_]}，上界 32 字符），{@code principalKind} 必须是
 * {@link WorkflowPorts.PrincipalStatus} 的取值名，{@code status} 直接是枚举本身。
 * 因此异常原文、Prompt、身份原值、密钥<b>在类型层面就写不进来</b>——
 * 这比「先收下再脱敏」硬：没有自由文本位，就没有漏脱敏的可能。
 * 副作用是导出行可直接拼成 JSON 而无需转义（字符集不含引号、反斜杠、竖线、换行），
 * 这是 {@link #jsonLine()} 与 {@link #tableRow()} 成立的前提，由 WF 守卫逐位钉住。</p>
 *
 * <p>构造期六道闸（任一不过即抛 {@link IllegalArgumentException}）：</p>
 * <ol>
 *   <li>{@code traceId} 必须是合法形状（缺失即记录不可关联，等于白记）；</li>
 *   <li>{@code dataAccess} 必须等于 {@code step} 声明的性质（防写步自称只读）；</li>
 *   <li>{@code verdict} 为 {@code EMPTY／DENIED／FAILURE} 时 {@code signalCount} 必须为 0
 *       （拒绝与故障不得声称有产出）；</li>
 *   <li>{@code principalKind} 非 {@code RESOLVED} 时可见域计数必须为 0 且 {@code scopeAdmin} 必须为假
 *       （无主体即无域，杜绝「匿名却带 ADMIN」的假陈述）；</li>
 *   <li>{@code verdict} 为 {@code DENIED／FAILURE} 时 {@code redacted} 必须为真
 *       （这两类现场必然伴随身份或原文，采集端必须声明已丢弃）；</li>
 *   <li>耗时与计数禁为负。</li>
 * </ol>
 *
 * @param sequence         实例内序号（1 起，由 {@link FlowTraceRecorder} 写入）
 * @param traceId          请求关联标识（跨请求同一值）
 * @param instanceRef      流程实例／执行记录锚（可空；封闭形状，禁含用户身份）
 * @param step             步骤（封闭五值）
 * @param verdict          粗粒度结论轴
 * @param outcomeCode      源端口结论字面（封闭形状，可空）
 * @param status           记录时实例态（复用链层状态枚举，不另造）
 * @param elapsedMicros    该步耗时（微秒）
 * @param dataAccess       数据访问性质
 * @param principalKind    主体解析结论名（可空；须为 {@code PrincipalStatus} 取值名）
 * @param scopeCardinality 可见域内设备条数（只记数量，禁记标识）
 * @param scopeAdmin       可见域是否管理员域
 * @param signalCount      该步产出计数（命中条数／影响行数）
 * @param redacted         采集端是否已丢弃原文（见闸门 5）
 * @param reasonCode       封闭原因码（可空）
 */
public record FlowTraceRecord(int sequence,
                              String traceId,
                              String instanceRef,
                              TracedStep step,
                              StepVerdict verdict,
                              String outcomeCode,
                              WorkflowStatus status,
                              long elapsedMicros,
                              DataAccessKind dataAccess,
                              String principalKind,
                              int scopeCardinality,
                              boolean scopeAdmin,
                              int signalCount,
                              boolean redacted,
                              String reasonCode) {

    /** 原因码／结论字面的封闭形状（沿本线既有「原因码字符域」口径，上界 32）。 */
    public static final Pattern CODE_SHAPE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    /** 导出表列数（守卫尺与表头一致性判据；与 {@link #tableRow()}、{@link #header()} 逐列对应）。 */
    public static final int EXPORT_COLUMNS = 17;

    /** 导出表头（与 {@link #tableRow()} 列序一一对应）。 */
    public static String header() {
        return "seq|traceId|instanceRef|step|portMethod|node|verdict|outcome|status|elapsedMicros"
                + "|dataAccess|principal|scopeCount|scopeAdmin|signals|redacted|reason";
    }

    public FlowTraceRecord {
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(verdict, "verdict");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(dataAccess, "dataAccess");
        if (sequence < 1) {
            throw new IllegalArgumentException("sequence 须为正：" + sequence);
        }
        if (!TraceIds.isValid(traceId)) {
            throw new IllegalArgumentException("traceId 形状非法，记录不可关联");
        }
        if (instanceRef != null && !TraceIds.isValid(instanceRef)) {
            throw new IllegalArgumentException("instanceRef 形状非法");
        }
        if (dataAccess != step.dataAccess()) {
            throw new IllegalArgumentException("访问性质与步骤声明不符：" + step + " 应为 " + step.dataAccess());
        }
        requireCode("outcomeCode", outcomeCode);
        requireCode("reasonCode", reasonCode);
        requirePrincipalKind(principalKind);
        if (elapsedMicros < 0) {
            throw new IllegalArgumentException("elapsedMicros 禁为负：" + elapsedMicros);
        }
        if (scopeCardinality < 0) {
            throw new IllegalArgumentException("scopeCardinality 禁为负：" + scopeCardinality);
        }
        if (signalCount < 0) {
            throw new IllegalArgumentException("signalCount 禁为负：" + signalCount);
        }
        if (verdict.yieldsNothing() && signalCount != 0) {
            throw new IllegalArgumentException("空/拒绝/故障结论禁带产出计数：" + verdict + "=" + signalCount);
        }
        // principalKind 为 null 表示本实例尚未记录身份（采集缺步），这与「主体已知且不可信」是两件事：
        // 前者只说明没记，后者才说明权限不该带上轨迹。若把两者混为一谈，「只记不拦」的可见域步会在
        // 链尚未解析身份时直接抛错，等于让观测件成为业务故障源。
        if (principalKind != null && !"RESOLVED".equals(principalKind)
                && (scopeCardinality != 0 || scopeAdmin)) {
            throw new IllegalArgumentException("非可信主体禁带可见域：" + principalKind
                    + " count=" + scopeCardinality + " admin=" + scopeAdmin);
        }
        if ((verdict == StepVerdict.DENIED || verdict == StepVerdict.FAILURE) && !redacted) {
            throw new IllegalArgumentException("拒绝/故障记录必须声明已丢弃原文：" + step);
        }
    }

    /** 本行是否需要人工关注（粗轴投影）。 */
    public boolean attentionNeeded() {
        return verdict.isAttentionNeeded();
    }

    /** 本行是否属于写副作用步。 */
    public boolean writeEffect() {
        return step.isWriteEffect();
    }

    /** 是否达到慢步阈值（阈值为 0 时不判慢）。 */
    public boolean isSlow(WfTraceBudget budget) {
        return budget.slowCheckEnabled() && elapsedMicros >= budget.slowStepMicros();
    }

    /** 导出行（竖线分隔；所有取值都是封闭字面或数字，故无需转义）。 */
    public String tableRow() {
        return sequence + "|" + traceId + "|" + dash(instanceRef) + "|" + step.name()
                + "|" + step.portMethod() + "|" + step.node().name() + "|" + verdict.name()
                + "|" + dash(outcomeCode) + "|" + status.name() + "|" + elapsedMicros
                + "|" + dataAccess.name() + "|" + dash(principalKind) + "|" + scopeCardinality
                + "|" + scopeAdmin + "|" + signalCount + "|" + redacted + "|" + dash(reasonCode);
    }

    /** 单行 JSON 日志事件（键序固定，值全为封闭字面或数字，天然免转义）。 */
    public String jsonLine() {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"traceId\":\"").append(traceId).append('"');
        sb.append(",\"seq\":").append(sequence);
        sb.append(",\"instanceRef\":\"").append(dash(instanceRef)).append('"');
        sb.append(",\"step\":\"").append(step.name()).append('"');
        sb.append(",\"portMethod\":\"").append(step.portMethod()).append('"');
        sb.append(",\"node\":\"").append(step.node().name()).append('"');
        sb.append(",\"verdict\":\"").append(verdict.name()).append('"');
        sb.append(",\"outcome\":\"").append(dash(outcomeCode)).append('"');
        sb.append(",\"status\":\"").append(status.name()).append('"');
        sb.append(",\"elapsedMicros\":").append(elapsedMicros);
        sb.append(",\"dataAccess\":\"").append(dataAccess.name()).append('"');
        sb.append(",\"principalKind\":\"").append(dash(principalKind)).append('"');
        sb.append(",\"scopeCount\":").append(scopeCardinality);
        sb.append(",\"scopeAdmin\":").append(scopeAdmin);
        sb.append(",\"signals\":").append(signalCount);
        sb.append(",\"redacted\":").append(redacted);
        sb.append(",\"reason\":\"").append(dash(reasonCode)).append("\"}");
        return sb.toString();
    }

    private static String dash(String value) {
        return value == null ? "-" : value;
    }

    private static void requireCode(String field, String value) {
        if (value != null && !CODE_SHAPE.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " 非封闭字面形状（禁原文入观测面）");
        }
    }

    private static void requirePrincipalKind(String value) {
        if (value == null) {
            return;
        }
        for (WorkflowPorts.PrincipalStatus s : WorkflowPorts.PrincipalStatus.values()) {
            if (s.name().equals(value)) {
                return;
            }
        }
        throw new IllegalArgumentException("principalKind 不是 PrincipalStatus 取值（禁把身份原值放此位）");
    }
}
