package com.zl.d74.resumable;

import com.zl.d74.execution.RecoveryPlan;
import com.zl.d74.execution.WorkflowExecutionRecovery;
import com.zl.d74.resumable.DataAccessFailureKind;
import com.zl.d74.resumable.ResumeAdvisor;
import com.zl.d74.resumable.ResumeDecision;

import java.util.ArrayList;
import java.util.List;

/**
 * 恢复扫描器：把「扫一次未完成记录并给出续投判定」收成一个可重复调用的动作。
 *
 * <p><b>它是本代的「后台任务」本体</b>：需求写的是「只在需要时加入简单调度或后台任务」。
 * 真正需要的是<b>一个能被反复调用、结果可进证据表的扫描动作</b>，而不是一个已经装好却没人接的
 * {@code @Scheduled}——恢复层本身按 D70 的有意边界尚未接进主链（见
 * {@code ExecutionWiringBoundaryTest} 的 W-02／W-03），此时先建调度器只会得到一个永不触发的 bean。</p>
 *
 * <p>因此本代交付两层：本类是<b>动作本体</b>（无 Spring 依赖、可在测试与运维脚本里直接调用），
 * {@code RecoverySweepConfiguration} 是<b>可选接线位</b>（默认关闭，容器里没有恢复层时原样跳过）。</p>
 *
 * <p><b>扫描失败的方向</b>：{@code WorkflowExecutionRecovery#scanUnfinished} 对单条读失败是
 * 「上抛不吞」（前代刻意设计，脏行必须让人看见）。本扫描器承接这一方向——它不接住异常做兜底，
 * 而是把已完成的部分与失败点一起报出来，让「扫到一半挂了」在报告里是一条可见记录，
 * 而不是被静默解释成「没有未完成流程」。</p>
 *
 * <p>记忆简语：扫描是个动作，调度只是它的一种触发方式。</p>
 */
public final class RecoverySweepRunner {

    /** 一次扫描的结果。 */
    public record SweepReport(int scanned,
                              int attentionNeeded,
                              int autoReplayable,
                              int humanRequired,
                              boolean aborted,
                              String abortNote,
                              List<ResumeDecision> decisions) {

        /** 结论行（导出件用）。 */
        public String summary() {
            return "扫描=" + scanned + "|需关注=" + attentionNeeded + "|可自动续投=" + autoReplayable
                    + "|须人工=" + humanRequired + "|中断=" + (aborted ? "是" : "否");
        }

        /** 空报告（恢复层缺席时的安全返回）。 */
        public static SweepReport empty() {
            return new SweepReport(0, 0, 0, 0, false, "恢复层缺席，本次未扫描", List.of());
        }
    }

    private final WorkflowExecutionRecovery recovery;
    private final ResumeContextFactory contextFactory;

    /**
     * @param recovery       恢复层（可为 {@code null}：表示尚未接线，扫描直接返回空报告）
     * @param contextFactory 现场位提供者（重启语境下通常返回 {@link ResumeContext#cold()}）
     */
    public RecoverySweepRunner(WorkflowExecutionRecovery recovery, ResumeContextFactory contextFactory) {
        this.recovery = recovery;
        this.contextFactory = contextFactory == null ? plan -> ResumeContext.cold() : contextFactory;
    }

    /** 现场位提供者（每条记录可有不同现场，由接线方按业务位推导）。 */
    @FunctionalInterface
    public interface ResumeContextFactory {
        /** 取该记录当前的现场位。 */
        ResumeContext contextFor(RecoveryPlan plan);
    }

    /** 恢复层是否已接线。 */
    public boolean wired() {
        return recovery != null;
    }

    /**
     * 扫一次。
     *
     * <p>入参不接时钟：时间基准由恢复层自带的注入时钟决定（D70 纪律），
     * 本类不引入第二个「现在几点」，否则陈旧判定会出现两处口径。</p>
     */
    public SweepReport sweepOnce() {
        if (recovery == null) {
            return SweepReport.empty();
        }
        List<RecoveryPlan> plans;
        boolean aborted = false;
        String abortNote = "-";
        try {
            plans = recovery.scanUnfinished();
        } catch (RuntimeException ex) {
            // 不吞：扫描本身失败时，报告必须写「中断」而不是「扫到 0 条」。
            return new SweepReport(0, 0, 0, 0, true,
                    DataAccessFailureKind.of(ex).label() + "｜" + ex.getClass().getSimpleName(), List.of());
        }
        List<ResumeDecision> picked = new ArrayList<>();
        int attention = 0;
        int auto = 0;
        int human = 0;
        for (RecoveryPlan plan : plans) {
            ResumeDecision decision = ResumeAdvisor.advise(plan, contextFactory.contextFor(plan));
            if (plan.needsAttention()) {
                attention++;
            }
            if (decision.autoReplayAllowed()) {
                auto++;
            }
            if (decision.humanRequired()) {
                human++;
            }
            picked.add(decision);
        }
        return new SweepReport(plans.size(), attention, auto, human, aborted, abortNote, List.copyOf(picked));
    }

    /**
     * 从本次扫描结果里挑出须人工的判定（供告警或工单侧消费，不改变判定、不再扫第二遍）。
     *
     * <p>刻意只吃 {@code report}：若在此重扫一次，同一批记录在两次扫描之间可能已推进，
     * 「计数」与「子集」就会各算一套口径，报告里的数字再也对不上。</p>
     */
    public List<ResumeDecision> attentionNeeded(SweepReport report) {
        List<ResumeDecision> out = new ArrayList<>();
        for (ResumeDecision d : report.decisions()) {
            if (d.humanRequired()) {
                out.add(d);
            }
        }
        return List.copyOf(out);
    }

    /**
     * 处置面的需关注清单（{@code RecoveryDisposition#needsAttention}）。
     *
     * <p>与 {@link #attentionNeeded(SweepReport)} <b>不是同一口径</b>：前者问「判定是否必须人来推」，
     * 后者问「持久化处置本身是否可疑（留痕缺失／行损坏／陈旧）」。挂起待人工的记录
     * 判定上须人，处置上却是正常等人——本代 S-05 实测即栽在这条区分上。</p>
     */
    public List<RecoveryPlan> attentionByDisposition() {
        return recovery == null ? List.of() : recovery.scanAttentionNeeded();
    }
}