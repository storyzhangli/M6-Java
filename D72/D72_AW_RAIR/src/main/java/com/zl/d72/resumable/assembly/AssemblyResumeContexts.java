package com.zl.d72.resumable.assembly;

import com.zl.d72.execution.RecoveryDisposition;
import com.zl.d72.execution.RecoveryPlan;
import com.zl.d72.resumable.ResumeContext;

/**
 * 容器侧的现场位派生点（把 {@link RecoveryPlan} 解释成 {@link ResumeContext} 的唯一位置）。
 *
 * <p><b>为什么需要本件</b>：R1 的调度位写死 {@code plan -> ResumeContext.cold()}，那是「恢复层尚未
 * 接进容器」时的占位形制——冷启意味着三个现场位全假，扫描器等于对每条记录都当作全新链来判。
 * 本轮接线后，恢复层给出的处置面（{@link RecoveryDisposition}）已经是真库里读回来的事实，
 * 继续把它压成「全 false」会白丢一位可机检的信息，故在此显式解释。</p>
 *
 * <p><b>三位的取值纪律（与 R1 实测结论同源，禁在此偷偷放宽）</b>：</p>
 * <ul>
 *   <li>{@code keyAvailable} —— <b>恒 false</b>。D70 的持久行有意不落 {@code userId} 与规范化故障码，
 *       重启后复原不出同一把幂等键（R1 结论，见 {@link ResumeContext#from} 的注释与本代
 *       {@code D72-恢复测试.md}）。要改成 true 必须先动表列面，属 DDL，须逐项授权。</li>
 *   <li>{@code effectLanded} —— <b>恒 false</b>。本件只拿到处置与步态，拿不到「外部效应是否已落」的
 *       自证凭据；该位只能由持行的调用方按效应证据置位，容器扫描侧无从代证。</li>
 *   <li>{@code humanAwaiting} —— <b>由处置面派生</b>，唯一规则：处置为 {@code NEEDS_HUMAN} 即为 true。
 *       这是本件唯一真正搬运信息的一位。</li>
 * </ul>
 *
 * <p><b>行为等价性（为什么这不改变判定结果）</b>：{@link ResumeContext#cold()} 三位全 false，
 * 而 {@code NEEDS_HUMAN.resumable()==false}。判定器的判序 1 要求「现场在等人 <b>且</b> 处置判可续投」
 * 才翻成 {@code BLOCKED_WAITING_HUMAN}；处置本就不可续投时直接走判序 2，同样落
 * {@code BLOCKED_NOT_RESUMABLE}。因此本件在现有全部处置值下与冷启<b>同判</b>——它是把信息接上，
 * 不是把结论改掉。等价性由 {@code RecoveryAssemblyConfigurationTest} 的 AS-04 逐处置钉住。</p>
 */
public final class AssemblyResumeContexts {

    private AssemblyResumeContexts() {
    }

    /**
     * 由恢复计划派生现场位。
     *
     * @param plan 恢复计划（不可为空；容器扫描侧每条计划都由恢复层现算，不存在缺计划的路径）
     * @return 三位现场位，其中仅 {@code humanAwaiting} 承载信息
     */
    public static ResumeContext from(RecoveryPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("plan 不可为空（现场位必须由一条恢复计划派生）");
        }
        boolean humanAwaiting = plan.disposition() == RecoveryDisposition.NEEDS_HUMAN;
        return new ResumeContext(false, false, humanAwaiting);
    }
}
