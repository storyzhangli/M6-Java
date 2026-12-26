package com.zl.d73.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.zl.d73.observability.ModelObservabilityProperties;
import com.zl.d73.tool.ToolAuditRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * TOOL_CALL 审计记录器（{@code ModelCallRecorder} 同族纪律：独立 logger 名 {@code TOOL_CALL}、
 * 单行 JSON（天然防日志注入）、序列化异常兜底不影响主流程、复用 {@code app.model-observability.enabled}
 * 总开关，H5 禁新配置键；logback 沿用 root appender，与 MODEL_CALL 同先例）。
 */
@Component
public class ToolAuditRecorder {

    /** 独立 logger 名称（D45 audit schema「落点=独立事件」裁决）。 */
    public static final String CALL_LOGGER_NAME = "TOOL_CALL";

    private final Logger callLogger = LoggerFactory.getLogger(CALL_LOGGER_NAME);

    private final ObjectMapper mapper = new ObjectMapper()
            .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);

    private final ModelObservabilityProperties properties;

    public ToolAuditRecorder(ModelObservabilityProperties properties) {
        this.properties = properties;
    }

    /**
     * 输出终态记录；任何序列化异常兜底为最小摘要行，绝不抛出影响工具主流程。
     */
    public void emit(ToolAuditRecord record) {
        if (!isEnabled()) {
            return;
        }
        try {
            callLogger.info(mapper.writeValueAsString(record.toOrderedMap()));
        } catch (Exception serializeError) {
            callLogger.info("{\"event\":\"TOOL_CALL\",\"toolName\":\"" + record.toolName()
                    + "\",\"outcome\":\"" + record.outcome() + "\",\"error\":\"LOG_SERIALIZE_ERROR\"}");
        }
    }

    /** 观测开关（复用 MODEL_CALL 同一 properties，无新键）。 */
    public boolean isEnabled() {
        return properties.isEnabled();
    }
}
