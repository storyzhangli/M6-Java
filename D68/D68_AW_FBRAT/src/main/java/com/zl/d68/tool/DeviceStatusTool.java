package com.zl.d68.tool;

import com.zl.d68.access.AccessProperties;
import com.zl.d68.access.AuthContext;
import com.zl.d68.access.PermissionScope;
import com.zl.d68.device.DeviceInformationExtractor;
import com.zl.d68.device.model.DeviceInformation;
import com.zl.d68.device.model.InformationSource;
import com.zl.d68.history.ChatHistoryService;
import com.zl.d68.history.model.HistoryMessage;
import com.zl.d68.tool.DeviceStatusResult;
import com.zl.d68.tool.ToolContextKeys;
import com.zl.d68.tool.ToolExecutionService;
import com.zl.d68.tool.ToolOutcome;
import com.zl.d68.tool.ToolRegistry;
import com.zl.d68.tool.meta.ToolRiskMetadata;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * T1 只读设备状态投影<b>执行体</b>（首个 Spring AI 工具实现，D45 契约原样消费）。
 *
 * <p>职责边界（X2「不进执行体」裁决）：Schema 校验/身份剥离/摘要审计属<b>边界层</b>
 * {@link ToolExecutionService}；本类只做②权限裁决→②b会话归属校验（R03 追加，读取历史前，
 * 复用 {@code requireOwnedSession} 单一规则源）→③投影重建→④白名单出参→⑤EMPTY/⑥fail-closed。
 * 违规输入在到达本类之前已被拒（spy 计数=0 可证）。</p>
 *
 * <p><b>装配（H9）</b>：无 {@code @Tool} 注解（注解式退化 arg0，§3.6 禁用）；由
 * {@link ToolRegistry} 手工 {@code FunctionToolCallback} 绑定——inputType=DeviceStatusArgs
 * 仅用于反序列化（Jackson 原生 record 支持，不依赖 {@code -parameters}），inputSchema=D45 原文。</p>
 *
 * <p><b>身份（H2/§3.2）</b>：身份一律 {@code ToolContext} 受控键；本类对判型失败的调用
 * 直接 fail-closed（PERMISSION_DENIED 语义），绝不降级匿名放行。</p>
 */
@Component
public class DeviceStatusTool {

    /** T1 入参（与 Schema properties 同名同型；Jackson record 反序列化，无参数名依赖）。 */
    public record DeviceStatusArgs(String deviceSerial, String deviceModel) {
    }

    /** 执行体业务结果：outcome + 序列化载荷（EMPTY/SUCCESS 均非异常，审计由边界补全）。 */
    public record ExecutionOutcome(ToolOutcome outcome, String errorCode, String payloadJson,
                                   Integer resultCount, Integer resultBytes, boolean contextFailure) {
    }

    private final ChatHistoryService historyService;
    private final DeviceInformationExtractor extractor;
    private final AccessProperties accessProperties;
    private final ToolRiskMetadata metadata = ToolRiskMetadata.T1_DEVICE_STATUS;

    public DeviceStatusTool(ChatHistoryService historyService,
                            DeviceInformationExtractor extractor,
                            AccessProperties accessProperties) {
        this.historyService = historyService;
        this.extractor = extractor;
        this.accessProperties = accessProperties;
    }

    /**
     * 业务执行入口（被 ToolRegistry 的 Function lambda 调用）。
     */
    public ExecutionOutcome query(DeviceStatusArgs args, ToolContext toolContext) {
        Map<String, Object> ctx = toolContext == null ? Map.of() : toolContext.getContext();

        // §3.2 判型 fail-closed：受控键类型不符=PERMISSION_DENIED 语义，禁静默降级
        Object rawAuth = ctx.get(ToolContextKeys.TOOL_CTX_AUTH_CONTEXT);
        Object rawScope = ctx.get(ToolContextKeys.TOOL_CTX_PERMISSION_SCOPE);
        boolean enabled = accessProperties.isEnabled();
        if (enabled && (!(rawAuth instanceof AuthContext) || !(rawScope instanceof PermissionScope))) {
            return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                    "缺少或非法的服务端授权上下文（fail-closed）", true);
        }
        AuthContext auth = rawAuth instanceof AuthContext a ? a : null;
        PermissionScope scope = rawScope instanceof PermissionScope s ? s : null;

        // ② 权限裁决（R-G4 第四消费点=PermissionScope 代数，零新写分支；不在域=DENIED 4030）
        if (enabled && auth != null && scope != null) {
            // R2 P0-2 闸①：主体同源性——防「A 身份 ＋ B 权限域」错主装配（stdio 直调可乘之面）。
            // 正常装配（McpPrincipalBinding.of 同一 auth 派生）下恒真，不构成收紧。
            if (!scope.derivedFrom(auth)) {
                return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                        "授权域与身份主体不同源（fail-closed）", false);
            }
            // R2 P0-2 闸②：可见域判定委托 PermissionScope 代数本体（四消费点共用规则源，
            // 禁本件自抄三段式）。部门维在设备投影无判定对象，见 PermissionScope#deviceVisible。
            if (!scope.deviceVisible(args.deviceSerial())) {
                return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                        "设备不在调用方可见域", false);
            }
        }

        // R03-P0（R03-01）：读取历史窗口<b>之前</b>校验会话归属——身份只取服务端 AuthContext
        // （H2，enabled 态上方判型已保证 auth 非空），owner 校验复用 ChatHistoryService
        // 既有 requireOwnedSession（单一归属规则源，禁另写一套）；不存在/非归属同一异常
        // 同一拒绝语义，天然不泄漏会话存在性。授权拒绝在此直接落 DENIED，<b>绝不</b>落
        // 下方 catch(Exception)→BACKEND_FAIL 或被冒充 EMPTY（任务书 R03§4.2 第 7 条）。
        if (enabled) {
            Object rawSessionId = ctx.get(ToolContextKeys.TOOL_CTX_SESSION_ID);
            String ownedProbe = rawSessionId instanceof String s && !s.isBlank() ? s : null;
            if (ownedProbe != null) {
                try {
                    historyService.requireOwnedSession(auth.userId(), ownedProbe);
                } catch (IllegalArgumentException ownershipDenied) {
                    return failure(ToolOutcome.DENIED, String.valueOf(accessProperties.getDenyCode()),
                            "会话不存在或无权访问", false);
                }
            }
        }

        // ③④⑤ 会话投影重建→白名单出参→无匹配 EMPTY（200 成功空集，空结果≠失败）
        try {
            DeviceInformation info = rebuildProjection(ctx, args);
            boolean hit = info != null && args.deviceSerial() != null
                    && args.deviceSerial().equalsIgnoreCase(info.getDeviceSerial());
            if (hit && args.deviceModel() != null && info.getDeviceModel() != null
                    && !args.deviceModel().equalsIgnoreCase(info.getDeviceModel())) {
                hit = false; // 可选型号缩小匹配面；投影无型号时不据此否决（裁决留痕双文档）
            }
            if (!hit) {
                String payload = "{\"origin\":\"" + DeviceStatusResult.ORIGIN
                        + "\",\"resultCount\":0,\"matched\":false,"
                        + "\"note\":\"会话内无该设备信息投影（空结果≠失败，D5）\"}";
                return new ExecutionOutcome(ToolOutcome.EMPTY, null, payload, 0,
                        payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length, false);
            }
            DeviceStatusResult result = project(info, ctx, args);
            String payload = serialize(result);
            return new ExecutionOutcome(ToolOutcome.SUCCESS, null, payload, 1,
                    payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length, false);
        } catch (Exception ex) {
            // ⑥ fail-closed：投影链异常=BACKEND_FAIL 5000 族，禁 catch-all 冒充空结果（D8）
            return failure(ToolOutcome.BACKEND_FAIL, "5000", "设备信息投影暂不可用", false);
        }
    }

    /**
     * 投影重建：历史窗口 + 当轮消息（EXT-2 受控 String 键），无任何持久层设备查询（D1/D2 实测无台账）。
     */
    private DeviceInformation rebuildProjection(Map<String, Object> ctx, DeviceStatusArgs args) {
        String sessionId = ctx.get(ToolContextKeys.TOOL_CTX_SESSION_ID) instanceof String s ? s : null;
        String currentMessage = ctx.get(ToolContextKeys.TOOL_CTX_CURRENT_MESSAGE) instanceof String m ? m : null;
        if (sessionId == null || sessionId.isBlank()) {
            return null; // 无会话上下文=投影不可得 → EMPTY（禁伪造台账语义）
        }
        List<HistoryMessage> window = historyService.getContextWindow(sessionId);
        DeviceInformation merged = extractor.build(currentMessage, window);
        // 命中判据唯一=投影自身 deviceSerial；禁用入参 serial 回填投影自证命中（伪造台账语义，D1/H3④）
        return merged;
    }

    /**
     * 白名单投影（catalog allowedFields 七字段；未实证字段——状态枚举/最后更新时间——绝不出现，T1-COND-1/D2）。
     */
    private DeviceStatusResult project(DeviceInformation info, Map<String, Object> ctx, DeviceStatusArgs args) {
        String currentMessage = ctx.get(ToolContextKeys.TOOL_CTX_CURRENT_MESSAGE) instanceof String m ? m : null;
        DeviceInformation curOnly = extractor.build(currentMessage, List.of());
        String sourceType = curOnly != null && curOnly.getDeviceSerial() != null
                && curOnly.getDeviceSerial().equalsIgnoreCase(args.deviceSerial())
                ? InformationSource.USER_STATED.name()
                : InformationSource.SESSION_INFERRED.name();
        return new DeviceStatusResult(
                info.getDeviceSerial(),
                info.getDeviceModel(),
                info.getFaultCode(),
                info.getOccurrenceInfo(),
                new ArrayList<>(info.getObservedSymptoms()),
                sourceType,
                DeviceStatusResult.ORIGIN);
    }

    private ExecutionOutcome failure(ToolOutcome outcome, String code, String message, boolean contextFailure) {
        String payload = "{\"error\":\"" + outcome.name() + "\",\"code\":\"" + code
                + "\",\"message\":\"" + message + "\"}";
        return new ExecutionOutcome(outcome, code, payload, null,
                payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length, contextFailure);
    }

    private String serialize(DeviceStatusResult r) {
        StringBuilder symptoms = new StringBuilder();
        for (int i = 0; i < r.observedSymptoms().size(); i++) {
            if (i > 0) {
                symptoms.append(',');
            }
            symptoms.append(quote(r.observedSymptoms().get(i)));
        }
        return "{\"origin\":" + quote(r.origin())
                + ",\"sourceType\":" + quote(r.sourceType())
                + ",\"deviceSerial\":" + quote(r.deviceSerial())
                + ",\"deviceModel\":" + quote(r.deviceModel())
                + ",\"faultCode\":" + quote(r.faultCode())
                + ",\"occurrenceInfo\":" + quote(r.occurrenceInfo())
                + ",\"observedSymptoms\":[" + symptoms + "]}";
    }

    /**
     * null=尚未提供（DeviceInformation 词汇纪律），禁空串冒充。
     * R03-FIX3：完整 JSON 字符串转义——投影字段源自用户消息抽取（多行粘贴/日志片段含控制字符），
     * 旧实现仅转义引号/反斜杠，含 \n 的字段会产出<b>非法 JSON</b> 直接回注模型并令 resultBytes 失真。
     */
    private static String quote(String v) {
        if (v == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(v.length() + 2).append('"');
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    /** 装配面元数据（deadline/白名单校验单源引用）。 */
    public ToolRiskMetadata metadata() {
        return metadata;
    }
}
