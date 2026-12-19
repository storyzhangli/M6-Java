package com.zl.d66.mainchain;

/**
 * 单阶段执行结论（封闭枚举，本链专用）。
 *
 * <p><b>为什么不复用 {@code com.zl.d66.workflow.NodeOutcome}</b>：那条链的失败语义里没有
 * 「超时」这一位——它的注记明确把超时折叠进 {@code BACKEND_UNAVAILABLE}。而 D66 任务书要求
 * 「模型超时」是<b>可测、可分</b>的独立失败态（要与「检索不可用」区分，才能证明韧性层的
 * {@code RagErrorCode.GENERATION_TIMEOUT} 真的到了链上）。折叠会把两种运维处置完全不同的故障
 * 合成一个数，故本链另立封闭集；同时<b>不回改、不扩</b> {@code NodeOutcome}
 * （线规 §6.3：禁改封闭枚举、禁新增错误码）。两套结论的映射关系写在
 * {@code D66-确定性主流程} 文档的对照表里，只读回、不互相污染。</p>
 *
 * <p>{@link #EMPTY} 与 {@link #BACKEND_UNAVAILABLE} 必须分家：沿本线一贯口径
 * 「空结果不等于失败」。把合法空集记成故障，会让「知识库里没有」与「向量库挂了」
 * 在观测面上再也分不开，也会让主链在空库环境下被误判为不可用。</p>
 */
public enum StageOutcome {

    /** 通过：本阶段判定成立，允许按固定序推进到下一阶段。 */
    PASSED,

    /** 拒绝：入参形状、可信身份、必要配置或路由裁决不通过（属预期结论，非故障）。 */
    REJECTED,

    /** 降级：本阶段未拿到理想产出，但结论仍可安全使用（如模型候选不可识别，落封闭兜底值）。 */
    DEGRADED,

    /** 合法空集：检索成功但零命中（空≠失败，且据此跳过生成）。 */
    EMPTY,

    /** 超时：模型调用超过韧性层预算，回读既有 {@code RagErrorCode.GENERATION_TIMEOUT}。 */
    TIMED_OUT,

    /** 后端不可用：检索面/模型面依赖故障，或端口抛出不受控异常（fail-closed 收敛，不外溢）。 */
    BACKEND_UNAVAILABLE,

    /**
     * 产出未采信（R2-⑥ 新增）：本阶段确实执行且有产出（证据集合或模型文本），
     * 但被既有<b>权威核验面</b>判为不可外发。
     *
     * <p>与 {@link #BACKEND_UNAVAILABLE} 必须分家：后者是「服务没给东西」，需要运维报警；
     * 本位是「服务给了，但内容不可信」，需要的是<b>质量／幻觉指标</b>报警。混在一起会让
     * 「模型挂了」与「模型在编」在同一个计数里再也分不开。</p>
     *
     * <p>与 {@link #REJECTED} 也必须分家：REJECTED 发生在<b>取数与调用之前</b>
     * （入参／身份／配置／路由），本位发生在<b>取数与调用之后</b>——两者对
     * 「拒绝时业务面零调用」这条安全不变式的含义完全不同，不可互相顶替。</p>
     */
    UNVERIFIED,

    /** 未达：前序阶段已终止本链，本阶段未执行（必须可数，用于断言「拒绝时检索与模型均未执行」）。 */
    NOT_REACHED;

    /** 是否为终止性失败（引擎据此停止推进）。{@link #EMPTY} 与 {@link #DEGRADED} 不属失败。 */
    public boolean isTerminalFailure() {
        return this == REJECTED || this == TIMED_OUT || this == BACKEND_UNAVAILABLE
                || this == UNVERIFIED;
    }

    /** 本阶段是否真正执行过（端口被调用过）。 */
    public boolean isExecuted() {
        return this != NOT_REACHED;
    }

    /** 是否为「可继续」结论（通过或降级）。 */
    public boolean allowsAdvance() {
        return this == PASSED || this == DEGRADED;
    }

    /** 是否为需运维关注的失败（拒绝属业务预期，不计入故障）。 */
    public boolean isOperationalFailure() {
        return this == TIMED_OUT || this == BACKEND_UNAVAILABLE;
    }
}
