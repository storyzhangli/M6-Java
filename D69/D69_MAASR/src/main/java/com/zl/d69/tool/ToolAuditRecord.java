package com.zl.d69.tool;

import com.zl.d69.tool.ToolOutcome;

import java.util.List;
import java.util.Map;

/**
 * TOOL_CALL 审计终态记录（D45 {@code tool-audit-schema.json} 20 键纪律的运行时载体，
 * {@code ModelCallRecord} 同族：白名单、有序 Map、缺失保留 null 不填 0、六不写）。
 *
 * <p>键序与契约 properties 声明序一致；扩展两键（{@code ignoredIdentityKeys}/{@code retryCount}）
 *
 * <p>outcome 封闭七值；errorCode 映射既有族字符串（4001/4030/5000/5002）或 null；
 * argsDigest=toolInput 规范化 SHA-256 前 12，禁原文入日志。</p>
 */
public record ToolAuditRecord(String traceId,
                              String requestId,
                              String toolName,
                              String riskLevel,
                              String authzMode,
                              String callerUser,
                              String callerTenant,
                              String effectiveScopeDigest,
                              String argsDigest,
                              List<String> argKeys,
                              ToolOutcome outcome,
                              String errorCode,
                              long durationMs,
                              Integer resultBytes,
                              Integer resultCount,
                              String dataOrigin,
                              String dataSource,
                              Long deadlineMs,
                              Integer attempt,
                              List<String> ignoredIdentityKeys,
                              Integer retryCount) {

    /** 事件类型标识，与 MODEL_CALL 同族纪律。 */
    public static final String EVENT_TYPE = "TOOL_CALL";

    /** 契约 required 九键在本实现中的非空保证见构造校验。 */
    public ToolAuditRecord {
        if (toolName == null || riskLevel == null || authzMode == null
                || outcome == null || dataOrigin == null || dataSource == null) {
            throw new IllegalArgumentException("TOOL_CALL required 键禁 null（契约 B 系 required 清单）");
        }
    }

    /** 有序 Map：契约 20 键声明序 + EXT 2 键追加。 */
    public Map<String, Object> toOrderedMap() {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("event", EVENT_TYPE);
        map.put("traceId", traceId);
        map.put("requestId", requestId);
        map.put("toolName", toolName);
        map.put("riskLevel", riskLevel);
        map.put("authzMode", authzMode);
        map.put("callerUser", callerUser);
        map.put("callerTenant", callerTenant);
        map.put("effectiveScopeDigest", effectiveScopeDigest);
        map.put("argsDigest", argsDigest);
        map.put("argKeys", argKeys);
        map.put("outcome", outcome.name());
        map.put("errorCode", errorCode);
        map.put("durationMs", durationMs);
        map.put("resultBytes", resultBytes);
        map.put("resultCount", resultCount);
        map.put("dataOrigin", dataOrigin);
        map.put("dataSource", dataSource);
        map.put("deadlineMs", deadlineMs);
        map.put("attempt", attempt);
        map.put("ignoredIdentityKeys", ignoredIdentityKeys);
        map.put("retryCount", retryCount);
        return map;
    }
}
