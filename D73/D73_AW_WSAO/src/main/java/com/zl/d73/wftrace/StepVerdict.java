package com.zl.d73.wftrace;

/**
 * 步骤观测的<b>粗粒度结论轴</b>（五个取值，封闭）。
 *
 * <p><b>为什么不直接把端口枚举搬进来</b>：一次流程实例的五个端口各有各的结论词汇
 * （{@code PrincipalStatus} 四值、{@code EvidenceStatus} 四值、{@code WriteVerdict} 四值、
 * {@code ApprovalVerdict} 四值），共 16 个字面。观测面若逐值镜像，会得到两个后果：
 * 其一，告警与看板必须知道每个端口的词表，跨端口的「这一实例有没有出问题」无法一眼判定；
 * 其二，端口词表一旦扩展（本线规则禁止为测试擅自扩枚举），观测面就得跟着改，
 * 观测反过来锁住业务演进。</p>
 *
 * <p>因此本轴只做<b>投影</b>：把 16 个字面收敛为五类可跨端口比较的语义，
 * 同时保留原始字面（{@link FlowTraceRecord#outcomeCode()}，封闭形状），
 * 两者是「一条粗轴 ＋ 一根可回溯的细针」的关系，不是二选一。</p>
 *
 * <p>投影表唯一落在 {@link TracingWorkflowPorts}，别处不得再造第二张表——
 * 第二张表意味着同一事件在两条链路上可能被判成不同性质，那正是最难查的观测漂移。</p>
 */
public enum StepVerdict {

    /** 端口正常给出结论，链可继续推进。 */
    PROCEED,

    /** 合法空结果（空不等于失败，沿本线「空结果不等于失败」口径）。 */
    EMPTY,

    /** 被权限或前提拒绝：不是故障，是安全闸生效的证据。 */
    DENIED,

    /** 与既有状态冲突（重复提交、已终态）：属预期，禁按故障告警。 */
    CONFLICT,

    /** 后端故障或端口抛出异常：必须告警。 */
    FAILURE;

    /** 本结论是否要求人工关注（DENIED 单独看是好事，成串看是攻击面，故只把故障与冲突计入）。 */
    public boolean isAttentionNeeded() {
        return this == FAILURE || this == CONFLICT;
    }

    /** 本结论是否表示「这一步没能给出可用产出」。 */
    public boolean yieldsNothing() {
        return this == EMPTY || this == DENIED || this == FAILURE;
    }

    /** 词表规模尺（观测面口径一旦变动必须显式改动此处）。 */
    public static int vocabularySize() {
        return values().length;
    }
}
