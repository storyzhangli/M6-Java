package com.zl.d68.recovery;

/**
 * 重试权归属：<b>谁</b>有权对这一族故障做第 2 次尝试。本代的核心约束件。
 *
 * <p>仓内实测存在三处各自独立的「上限」，彼此不知情：</p>
 * <ol>
 *   <li>{@code ModelResilienceProperties.maxAttempts=2}——已在
 *       {@code ModelResilienceSupport.executeBlocking} 实施，且该类注释自称
 *       「全链路<b>唯一</b>的重试与超时责任层」；</li>
 *   <li>{@code NodeContract.EVIDENCE.maxAttempts=2}——<b>从未被消费</b>：
 *       {@code DeviceIssueWorkflow.start()} 只调一次 {@code retrieveEvidence}；</li>
 *   <li>{@code StageContract.maxAttempts} 由构造期强制 {@code ==1}（D66 裁决
 *       「禁在链上自动重试」）。</li>
 * </ol>
 *
 * <p>若本层对模型故障再数一轮，实际总尝试数会变成 {@code 2 × 2 = 4}，
 * 直接推翻第 1 处的唯一责任层结论，也让「超时预算 60s」形同虚设。故
 * {@link #RESILIENCE_LAYER} 位的故障，本层<b>只判终态、不计数、不重放</b>；
 * 只有 {@link #RECOVERY_LAYER} 位才进 {@code RecoveryLedger} 的预算。</p>
 *
 * <p>记忆简语：权归一层，二层只判终态；三层各数各的，必然翻倍。</p>
 */
public enum RetryOwnership {

    /** 韧性层独占（模型面）：本层不计数、不重放，只决定耗尽后的收敛态。 */
    RESILIENCE_LAYER("韧性层独占"),

    /** 本层可重放（工作流节点面）：进预算账本，受上限与无进展检测约束。 */
    RECOVERY_LAYER("本层可重放"),

    /** 任何层都禁重放（写副作用位、判定权在人位、单次执行位）。 */
    NO_REPLAY("禁重放");

    private final String label;

    RetryOwnership(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** 本层是否允许产生一次真实重放（唯一判据位，禁在别处再写一套布尔式）。 */
    public boolean mayReplayHere() {
        return this == RECOVERY_LAYER;
    }
}
