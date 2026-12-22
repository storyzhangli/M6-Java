package com.zl.d69.statemachine;

/**
 * 状态机侧的<b>失败原因类别</b>（封闭枚举，链层专用）。
 *
 * <p><b>本枚举不新增错误码</b>（{@code AGENTS §6.3}：未经逐项授权禁新增 {@code ResultCode} 码位）。
 * 每个类别经 {@link #resultCodeName()} 指向既有 {@code com.zl.d69.common.ResultCode} 的
 * <b>字面名</b>，只在状态记录里存「既有码的名字」，由观测面按需回读原码；
 * 本代不复制码值，也不参与任何对外契约拼装。</p>
 *
 * <p>之所以还要再造一层类别：{@code ResultCode} 是「给调用方看的结论」，粒度按 HTTP／业务出参切；
 * 状态记录要回答的是「这条链为什么停在这里、运维该查哪一处」，粒度按<b>故障位置</b>切。
 * 二者混用会让「同一码位在不同位置的语义」互相污染（例如 4031 既可能是裁决人非管理员，
 * 也可能是链首身份不可信），故分层登记、只读回名字。</p>
 */
public enum StateErrorKind {

    /** 事实不足（无故障码／无症状文本），对应入参中止。 */
    INPUT_INSUFFICIENT("事实不足", "PARAM_INVALID"),

    /** 无凭据或凭据不可信，链首即止。 */
    PRINCIPAL_UNTRUSTED("身份不可信", "APPROVAL_UNAUTHORIZED"),

    /** 可见域与主体不同主（绕过入口或线程上下文复用）。 */
    SCOPE_NOT_DERIVED("可见域错主", "APPROVAL_UNAUTHORIZED"),

    /** 检索面不可用。 */
    EVIDENCE_SOURCE_DOWN("证据源不可用", "DATA_SOURCE_UNAVAILABLE"),

    /** 建单写入失败。 */
    DRAFT_WRITE_FAILED("草稿写入失败", "DATA_SOURCE_UNAVAILABLE"),

    /** 草稿不存在（裁决指向的关联位失效）。 */
    DRAFT_NOT_FOUND("草稿不存在", "TICKET_DRAFT_NOT_FOUND"),

    /** 草稿已终态或同键冲突（重复裁决落此，属预期不是故障）。 */
    APPROVAL_CONFLICT("裁决冲突", "TICKET_DRAFT_CONFLICT"),

    /** 裁决时限已过。 */
    APPROVAL_EXPIRED("裁决超时", "TICKET_DRAFT_EXPIRED"),

    /** 审计写入失败（此时裁决必须作废）。 */
    APPROVAL_AUDIT_FAILED("审计写入失败", "APPROVAL_AUDIT_UNAVAILABLE"),

    /** 模型面不可用（仅影响候选质量，不改变路由判定）。 */
    MODEL_UNAVAILABLE("模型不可用", "AI_UNAVAILABLE"),

    /** 系统级故障（无法归入上述任何一处时使用，禁拿它当兜底掩盖分类缺失）。 */
    SYSTEM_FAILURE("系统故障", "SYSTEM_ERROR");

    private final String label;
    private final String resultCodeName;

    StateErrorKind(String label, String resultCodeName) {
        this.label = label;
        this.resultCodeName = resultCodeName;
    }

    /** 中文类别名。 */
    public String label() {
        return label;
    }

    /** 既有 {@code ResultCode} 的字面名（只读回，本代不新增码位、不复制码值）。 */
    public String resultCodeName() {
        return resultCodeName;
    }
}
