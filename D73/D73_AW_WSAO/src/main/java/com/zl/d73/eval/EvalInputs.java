package com.zl.d73.eval;

import com.zl.d73.mainchain.ChainRequest;
import com.zl.d73.mainchain.route.RouteFacts;

/**
 * 评测案的输入位（一次用户请求在三个平面上共享的同一组事实）。
 *
 * <p><b>为什么把输入做成一个 record 而不是散在案里</b>：本模块的主链取 {@code question / deviceModel /
 * rawFaultCode / requestedTopK}，路由面另取 {@code deviceSerial / partKeyword / ticketRef}，
 * 工作流面再取 {@code symptomText / runId}。同一案在三处各写一份字面，改动时极易出现
 * 「链上写的是 DEV-1、路由上写的是 DEV-2」的假样本——评测集一旦自相矛盾，它测出的偏差
 * 就不是产品偏差。本 record 是这些位的<b>唯一声明处</b>，向下由 {@link #toRouteFacts(String)}
 * 与 {@link #toChainRequest(String, String)} 两个转换器派生，禁用例直译字段。</p>
 *
 * <p>{@code actorKey} 不是用户 ID 原值而是<b>身份池的键</b>（见测试侧 {@code EvalPrincipals}）：
 * 评测数据要能声明「这个案用的是跨租户用户」，又不得把身份字段原值抄进导出数据里。</p>
 *
 * @param question        用户原文（可空，空即触发输入校验拒绝案）
 * @param deviceSerial    设备编号（可空，只读设备分支的事实位）
 * @param deviceModel     设备型号（可空）
 * @param rawFaultCode    故障码原文（可空，由既有归一件转 NA）
 * @param partKeyword     备件关键词（可空，备件两支的事实位）
 * @param ticketRef       工单引用（可空，工单查询支的替代事实位）
 * @param symptomText     症状描述（工作流面入参，可空）
 * @param suggestedCategory 提案类别字面（映射既有 {@code TicketCategory}，不可识别即 UNKNOWN）
 * @param actorKey        身份池键（{@code EvalPrincipals} 的在册键，非身份原值）
 * @param requestedTopK   请求检索上限（可空；给出越界值即注入 TOPK 违规案）
 * @param epochSecond     注入时钟（幂等窗口与审批时限的可测前提）
 */
public record EvalInputs(String question,
                         String deviceSerial,
                         String deviceModel,
                         String rawFaultCode,
                         String partKeyword,
                         String ticketRef,
                         String symptomText,
                         String suggestedCategory,
                         String actorKey,
                         Integer requestedTopK,
                         long epochSecond) {

    public EvalInputs {
        if (actorKey == null || actorKey.isBlank()) {
            throw new IllegalArgumentException("actorKey 不可为空（无身份位的案无法判定权限面）");
        }
        if (epochSecond <= 0L) {
            throw new IllegalArgumentException("epochSecond 须为正（注入时钟禁取默认 0）: " + epochSecond);
        }
    }

    /** 常规案：有身份、有事实、时钟固定。 */
    public static EvalInputs of(String question, String actorKey) {
        return new EvalInputs(question, null, null, null, null, null, null, null, actorKey, 5, CLOCK);
    }

    /** 注入时钟（全数据集共用一秒，使幂等键与窗口边界完全可复现）。 */
    public static final long CLOCK = 1_766_000_000L;

    /** 补齐设备位。 */
    public EvalInputs withDevice(String serial, String model) {
        return new EvalInputs(question, serial, model, rawFaultCode, partKeyword, ticketRef,
                symptomText, suggestedCategory, actorKey, requestedTopK, epochSecond);
    }

    /** 补齐故障位（故障码＋症状）。 */
    public EvalInputs withFault(String faultCode, String symptom) {
        return new EvalInputs(question, deviceSerial, deviceModel, faultCode, partKeyword, ticketRef,
                symptom, suggestedCategory, actorKey, requestedTopK, epochSecond);
    }

    /** 补齐备件位。 */
    public EvalInputs withPart(String partKeyword) {
        return new EvalInputs(question, deviceSerial, deviceModel, rawFaultCode, partKeyword, ticketRef,
                symptomText, suggestedCategory, actorKey, requestedTopK, epochSecond);
    }

    /** 补齐工单引用位。 */
    public EvalInputs withTicket(String ticketRef) {
        return new EvalInputs(question, deviceSerial, deviceModel, rawFaultCode, partKeyword, ticketRef,
                symptomText, suggestedCategory, actorKey, requestedTopK, epochSecond);
    }

    /** 补齐提案类别位（工作流面的模型提案，本代由脚本给定，不做真调用）。 */
    public EvalInputs withCategory(String suggestedCategory) {
        return new EvalInputs(question, deviceSerial, deviceModel, rawFaultCode, partKeyword, ticketRef,
                symptomText, suggestedCategory, actorKey, requestedTopK, epochSecond);
    }

    /** 替换身份键（同一输入换主体，用于权限面成对案）。 */
    public EvalInputs withActor(String actorKey) {
        return new EvalInputs(question, deviceSerial, deviceModel, rawFaultCode, partKeyword, ticketRef,
                symptomText, suggestedCategory, actorKey, requestedTopK, epochSecond);
    }

    /** 转路由事实位（空白串按既有口径归一为空值）。 */
    public RouteFacts toRouteFacts(String sessionId) {
        return new RouteFacts(question, deviceSerial, deviceModel, rawFaultCode,
                partKeyword, ticketRef, sessionId);
    }

    /** 转主链请求（标识位由案号派生，字符域受 {@code ChainRequest} 构造闸约束）。 */
    public ChainRequest toChainRequest(String caseId, String sessionId) {
        return new ChainRequest("EV" + caseId, sessionId, question, deviceModel, rawFaultCode, requestedTopK);
    }

    /** 导出用一句话摘要（禁含身份原值；设备位与关键词位原样给出）。 */
    public String summary() {
        StringBuilder builder = new StringBuilder();
        builder.append(question == null || question.isBlank() ? "（空问题）" : question);
        if (deviceSerial != null) {
            builder.append("；设备=").append(deviceSerial);
        }
        if (rawFaultCode != null) {
            builder.append("；故障码=").append(rawFaultCode);
        }
        if (partKeyword != null) {
            builder.append("；备件=").append(partKeyword);
        }
        if (ticketRef != null) {
            builder.append("；工单=").append(ticketRef);
        }
        if (suggestedCategory != null) {
            builder.append("；类别=").append(suggestedCategory);
        }
        return builder.toString();
    }
}
