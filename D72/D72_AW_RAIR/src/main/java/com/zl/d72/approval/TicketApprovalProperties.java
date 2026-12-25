package com.zl.d72.approval;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 人工审批域配置（前缀 {@code app.ticket.approval}，本代 A-18 授权新增）。
 *
 * <p>由主类 {@code @ConfigurationPropertiesScan} 注册，无需 {@code @Component}。</p>
 *
 * <p><b>键名纪律</b>：两个键名均<b>不带代际号</b>（沿用前代偏差 D37 定的口径）。
 * 挂 {@code app.ticket} 之下新增 {@code approval} 子层，
 * 禁改动 {@code ticket:} 与 {@code pgvector:} 两个父键行本体——
 * 前代已发生过一次「新增段时把父键行改名」导致命名空间整体消失、启动即崩的事故（H40）。</p>
 *
 * <p><b>数字唯一落点在 {@code application.yml}</b>：本类不为时限保留第二份字面量副本
 * （沿用前代「窗口参数唯一读取点」纪律，注释内同样不写该数字）。
 * 时限缺键时字段为零值，由服务构造期的正数校验拒绝启动，禁静默回落到某个隐性默认值。</p>
 */
@Data
@ConfigurationProperties(prefix = "app.ticket.approval")
public class TicketApprovalProperties {

    /**
     * 裁决时限秒数。超期草稿不可再被裁决（过期为读时派生态，不落库）。
     *
     * <p><b>刻意不留字段初值</b>：默认数字的唯一落点是 {@code application.yml}，
     * 这里再写一份就构成第二副本（前代同类纪律：窗口参数在源码内禁数字副本，连注释都不写）。
     * 缺键时本字段取 long 零值，由服务构造期的正数校验直接拒绝启动——
     * 宁可乐观失败，也不要一个可能与 yml 漂移的隐性默认值。</p>
     */
    private long ttlSeconds;

    /**
     * 审计强制度。
     *
     * <p>{@code true}：审计写入失败即回滚业务流转并显式报错——这是需求③的硬保障。
     * {@code false}：<b>显式降级</b>路径，审计写失败仅 WARN 留痕、裁决继续。
     * 本开关存在的唯一理由是让「强制度真的在起作用」可被双向测到；
     * 生产禁置 false，置 false 即主动放弃权责可追溯性。</p>
     *
     * <p>初值 {@code true} 与本表唯一安全缺省一致，且 yml 缺键时仍以 true 为准
     * （此处允许布尔初值：它不携带任何业务数字，缺省方向就是安全方向）。</p>
     */
    private boolean auditRequired = true;
}
