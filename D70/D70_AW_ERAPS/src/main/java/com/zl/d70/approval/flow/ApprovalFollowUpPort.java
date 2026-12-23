package com.zl.d70.approval.flow;

import com.zl.d70.approval.flow.ApprovalDisabledFollowUpPort;

import java.util.Objects;

/**
 * 批准后的<b>续办动作位</b>（「批准继续」的结构落点）。
 *
 * <p><b>需求为什么必须有这一段</b>：需求原文是「批准<b>继续</b>，驳回结束」。
 * 既有引擎的 {@code submitApproval} 把批准后直接落成终态 {@code APPROVED}——
 * 「继续」在链上没有任何后继动作，等于把需求里的动词丢了。本端口把「继续」显式化为一段：
 * 批准生效后必须有一个可观测的后续处置，其结果三值（已执行／未启用／失败）进入审计与出参。</p>
 *
 * <p><b>为什么不用既有 {@code FormalTicketPort} 当这一段</b>：
 * 该端口的入参 {@code FormalTicketCommand} 要设备型号、症状摘要、类别、责任部门，
 * 而这些事实<b>不在审批内核手里</b>（内核只有草稿锚与挂起标识）。若让审批内核去读库补齐，
 * 就形成第二条数据读取路径，既越出本代授权范围（不建表不写库不读业务表），
 * 也会把「审计凭证面」与「建单事实面」重新粘连（H23 物理分离令）。
 * 因此本代只<b>声明</b>动作位与其结果词表，具体接哪个实现由装配方决定；
 * 默认实现 {@link ApprovalDisabledFollowUpPort} 与 D18 的
 * {@code DisabledFormalTicketPort} 同纪律：不静默成功。</p>
 *
 * <p><b>与 D18 禁用实现的差异（刻意为之）</b>：禁用态 {@code DisabledFormalTicketPort} 抛
 * {@code UnsupportedOperationException}；本端口禁用态返回 {@link FollowUpVerdict#DISABLED}。
 * 理由是裁决此时<b>已经生效</b>，抛异常会让调用方误判「批准没成功」而重下裁决，
 * 必然撞上终态不可逆——用返回值表达「裁决成立、后续动作未启用」才是可核对的结论。</p>
 */
public interface ApprovalFollowUpPort {

    /** 续办结论（三值封闭；禁以 {@code null} 或异常表达业务态）。 */
    enum FollowUpVerdict {
        /** 后续动作已执行（引用位非空，可回溯）。 */
        EXECUTED,
        /** 后续动作未启用（本阶段常态：无正式建单需求）。 */
        DISABLED,
        /** 后续动作执行失败（裁决不回滚，失败须被审计与计数）。 */
        FAILED
    }

    /** 禁用态注记（审计 reason 之外的机器码，禁自由文本）。 */
    String NOTE_DISABLED = "PORT_DISABLED";

    /** 实现抛异常时的收敛注记。 */
    String NOTE_EXCEPTION = "PORT_EXCEPTION";

    /** 实现返回 {@code null} 时的收敛注记。 */
    String NOTE_NULL_RESULT = "PORT_NULL_RESULT";

    /** 实现返回 {@code EXECUTED} 但缺引用位时的收敛注记。 */
    String NOTE_MISSING_REFERENCE = "PORT_REFERENCE_MISSING";

    /**
     * 续办命令。
     *
     * <p>只带审批链持有的锚位，<b>不带</b>设备事实与理由原文：内核不应为了做一次后续动作
     * 而回读业务表；真需要业务事实的实现，由实现方自行凭 {@code draftId} 去取。</p>
     *
     * @param suspensionId 挂起标识
     * @param draftId      草稿锚（与库面同源）
     * @param instanceId   链实例标识
     * @param actorUserId  裁决人（服务端解析，非入参自证）
     * @param epochSecond  注入时钟
     */
    record FollowUpCommand(String suspensionId,
                           String draftId,
                           String instanceId,
                           String actorUserId,
                           long epochSecond) {

        public FollowUpCommand {
            Objects.requireNonNull(suspensionId, "suspensionId 不可为空");
            Objects.requireNonNull(draftId, "draftId 不可为空");
            if (epochSecond <= 0L) {
                throw new IllegalArgumentException("epochSecond 须为正（注入时钟）: " + epochSecond);
            }
        }
    }

    /**
     * 续办结果。
     *
     * @param verdict    三值结论
     * @param reference  后续动作产生的外部引用（如受理号）；{@link FollowUpVerdict#EXECUTED} 时必填
     * @param note       机器注记（取值限本接口常量，禁自由文本）
     */
    record FollowUpResult(FollowUpVerdict verdict, String reference, String note) {

        public FollowUpResult {
            Objects.requireNonNull(verdict, "verdict 不可为空");
        }

        /** 未启用（默认实现的返回值）。 */
        public static FollowUpResult disabled() {
            return new FollowUpResult(FollowUpVerdict.DISABLED, null, NOTE_DISABLED);
        }

        /** 故障（异常收敛后）。 */
        public static FollowUpResult failed(String note) {
            return new FollowUpResult(FollowUpVerdict.FAILED, null, note);
        }

        /** 已执行（引用位缺失会被记为 FAILED，禁「无凭据的成功」）。 */
        public static FollowUpResult executed(String reference) {
            return new FollowUpResult(FollowUpVerdict.EXECUTED, reference, null);
        }

        /** 结论是否成立（含禁用：禁用不是失败，是「本阶段无此动作」）。 */
        public boolean disposed() {
            return verdict == FollowUpVerdict.EXECUTED || verdict == FollowUpVerdict.DISABLED;
        }
    }

    /**
     * 执行续办动作。
     *
     * <p>实现方<b>不得</b>抛异常来表达业务拒绝（禁用、缺参）——那会让已生效的裁决看起来失败。
     * 编排件仍会把运行时异常收敛为 {@link FollowUpVerdict#FAILED}，因为端口是外部实现，
     * 不能假设它守纪律（fail-closed 的接收侧兜底）。</p>
     */
    FollowUpResult execute(FollowUpCommand command);
}
