package com.zl.d66.tool;

import java.util.List;

/**
 * T1 出参投影（白名单=catalog allowedFields 七字段；D2 裁决：运行状态枚举与最后更新时间
 * <b>本轮不出</b>——无代码符号支撑，凭空补字段=虚构台账语义，H3④/T1-COND-1 防线）。
 *
 * <p>字符串字段为 null 表示「尚未提供」（沿用 {@code DeviceInformation} 词汇纪律）；
 * {@code origin=CONVERSATION_PROFILE} 为强制不变式（T1-COND-1 关闭断言对象）。</p>
 *
 * @param deviceSerial    设备编号
 * @param deviceModel     设备型号
 * @param faultCode       故障码
 * @param occurrenceInfo  发生场景描述
 * @param observedSymptoms 观察症状（保序）
 * @param sourceType      编号信息来源（USER_STATED=当轮陈述 / SESSION_INFERRED=会话归纳）
 * @param origin          数据出处标记（恒 CONVERSATION_PROFILE，禁台账语义）
 */
public record DeviceStatusResult(String deviceSerial,
                                 String deviceModel,
                                 String faultCode,
                                 String occurrenceInfo,
                                 List<String> observedSymptoms,
                                 String sourceType,
                                 String origin) {

    /** 出参不变式值（catalog outputInvariant 逐字）。 */
    public static final String ORIGIN = "CONVERSATION_PROFILE";
}
