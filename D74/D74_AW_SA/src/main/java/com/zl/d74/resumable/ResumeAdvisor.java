package com.zl.d74.resumable;

import com.zl.d74.execution.RecoveryDisposition;
import com.zl.d74.execution.RecoveryPlan;
import com.zl.d74.resumable.RecoverableNodeCatalog;
import com.zl.d74.resumable.ResumeDecision;
import com.zl.d74.workflow.RepeatPolicy;
import com.zl.d74.workflow.WorkflowNode;
import com.zl.d74.execution.ExecutionRow;

import java.util.ArrayList;
import java.util.List;

/**
 * 续投判定器：把恢复层的「整体处置」翻译成编排器的「本步动作」。
 *
 * <p><b>它在链路里的位置</b>：{@code WorkflowExecutionRecovery#inspect} 已经回答「这条记录怎么处置」
 * （八值），但那是给扫描报告看的；编排器重启后要的是「现在这一步做什么」。
 * 中间这一步若由各接线方自行 if-else，就会出现 N 份翻译规则——本代把它收成一个纯函数，
 * 于是「恢复测试」和「幂等回归报告」都只需对着一处判定断言。</p>
 *
 * <p><b>判序（互斥，自上而下首个命中即出）</b>：</p>
 * <ol>
 *   <li>现场自相矛盾——处置说可续投、现场却说仍在等人裁决 → {@code STATE_INCONSISTENT}，
 *      判不可续投。放在最前，因为此时任何推进都是越过人的裁决；</li>
 *   <li>处置不可续投 → {@code BLOCKED_NOT_RESUMABLE} ／ {@code DISP_<处置名>}；</li>
 *   <li>处置为 {@code FRESH_START} → {@code FRESH_RESTART}（此时 currentStep 通常为空，属正常态）；</li>
 *   <li>可续投却无当前步 → {@code STEP_MISSING}，判不可续投（缺步即无法定位重入点）；</li>
 *   <li>按当前步的 {@link RepeatPolicy} 分派：读面直接放行；键控写面先看效应位，
 *      再看键位；单次效应节点只看效应位，无自证即禁重放。</li>
 * </ol>
 *
 * <p><b>为什么效应位检查排在键位检查之前</b>：若草稿号已经落在行上，正确动作是跳过本步；
 * 此时再去问「有没有键」会把一次已成功的外部效应重新推上写路径——那是重复建单的成因。
 * 顺序颠倒在这套代码里没有编译期后果，只有业务后果，所以把它写成显式判序并由测试钉住。</p>
 *
 * <p>记忆简语：先看人有没有说话，再看库里有没有落，最后才看手上有没有键。</p>
 */
public final class ResumeAdvisor {

    /** 原因码词表（本代判定唯一允许出现的取值集合，尺见 {@code ResumeAdvisorTest}）。 */
    public static final List<String> REASON_CODES = List.of(
            "STATE_INCONSISTENT",
            "DISP_ABSENT",
            "DISP_ALREADY_TERMINAL",
            "DISP_DIVERGENT_EVENT_MISSING",
            "DISP_NEEDS_HUMAN",
            "DISP_ROW_CORRUPT",
            "DISP_STALE_EXPIRED",
            "STEP_MISSING",
            "FRESH_START",
            "READ_REPLAY",
            "UNANCHORED_REPLAY",
            "LANDED_EFFECT_SKIP",
            "KEY_PRESENT_REPLAY",
            "KEY_MISSING_BLOCK",
            "SINGLE_SHOT_BLOCK");

    /**
     * 判定入口（纯函数，无副作用、不碰存储）。
     *
     * @param plan 恢复层给出的处置（不可为空）
     * @param ctx  现场位（不可为空；重启路径请用 {@link ResumeContext#cold()} 或
     *             {@link ResumeContext#from(ExecutionRow)}）
     */
    public static ResumeDecision advise(RecoveryPlan plan, ResumeContext ctx) {
        if (plan == null) {
            throw new IllegalArgumentException("plan 不可为空");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("ctx 不可为空");
        }
        RecoveryDisposition d = plan.disposition();
        // 判序 1：现场矛盾优先。等人裁决的记录绝不允许被重启悄悄推下去。
        if (ctx.humanAwaiting() && d.resumable()) {
            return new ResumeDecision(plan.recordId(), plan.currentStep(),
                    ResumeVerdict.BLOCKED_NOT_RESUMABLE, d, "STATE_INCONSISTENT",
                    ctx.keyAvailable(), plan.version(),
                    "处置判可续投但现场仍在等人裁决，按不可续投处理：" + d.actionNote());
        }
        // 判序 2：处置本身不可续投。
        if (!d.resumable()) {
            return new ResumeDecision(plan.recordId(), plan.currentStep(),
                    ResumeVerdict.BLOCKED_NOT_RESUMABLE, d, "DISP_" + d.name(),
                    ctx.keyAvailable(), plan.version(), d.actionNote());
        }
        // 判序 3：全新开始（记录已建但未推进任何步）。
        if (d == RecoveryDisposition.FRESH_START) {
            return new ResumeDecision(plan.recordId(), plan.currentStep(),
                    ResumeVerdict.FRESH_RESTART, d, "FRESH_START",
                    ctx.keyAvailable(), plan.version(), d.actionNote());
        }
        WorkflowNode step = plan.currentStep();
        // 判序 4：可续投却无当前步。
        if (step == null) {
            return new ResumeDecision(plan.recordId(), null,
                    ResumeVerdict.BLOCKED_NOT_RESUMABLE, d, "STEP_MISSING",
                    ctx.keyAvailable(), plan.version(),
                    "处置可续投但当前步缺失，无法定位重入点");
        }
        // 判序 5：按契约策略分派。
        RecoverableNode node = RecoverableNodeCatalog.of(step);
        RepeatPolicy policy = node.repeatPolicy();
        return switch (policy) {
            case IDEMPOTENT_READ -> new ResumeDecision(plan.recordId(), step,
                    ResumeVerdict.REPLAY_SAFE_READ, d, "READ_REPLAY",
                    ctx.keyAvailable(), plan.version(),
                    "读面可无键重放（" + node.owner().name() + "，上限 " + node.maxAttempts() + " 次）");
            case REPEATABLE_NON_ANCHORING -> new ResumeDecision(plan.recordId(), step,
                    ResumeVerdict.REPLAY_UNANCHORED, d, "UNANCHORED_REPLAY",
                    ctx.keyAvailable(), plan.version(),
                    "可重放但结果禁作幂等锚（上限 " + node.maxAttempts() + " 次，超限转失败分支）");
            case KEY_GUARDED_WRITE -> ctx.effectLanded()
                    ? new ResumeDecision(plan.recordId(), step,
                    ResumeVerdict.SKIP_LANDED_EFFECT, d, "LANDED_EFFECT_SKIP",
                    ctx.keyAvailable(), plan.version(),
                    "效应位已落库，跳过本步走后继：" + nextOf(step))
                    : ctx.keyAvailable()
                    ? new ResumeDecision(plan.recordId(), step,
                    ResumeVerdict.REPLAY_WITH_KEY, d, "KEY_PRESENT_REPLAY",
                    true, plan.version(), "带键重放，同键由唯一约束收敛")
                    : new ResumeDecision(plan.recordId(), step,
                    ResumeVerdict.BLOCKED_KEY_MISSING, d, "KEY_MISSING_BLOCK",
                    false, plan.version(), "写面缺键：持久行不落键输入两段，重启后不可复原同一把键");
            case SINGLE_SHOT_AFTER_EFFECT -> ctx.effectLanded()
                    ? new ResumeDecision(plan.recordId(), step,
                    ResumeVerdict.SKIP_LANDED_EFFECT, d, "LANDED_EFFECT_SKIP",
                    ctx.keyAvailable(), plan.version(),
                    "单次效应已落库，跳过本步走后继：" + nextOf(step))
                    : new ResumeDecision(plan.recordId(), step,
                    ResumeVerdict.FORBIDDEN_AFTER_EFFECT, d, "SINGLE_SHOT_BLOCK",
                    ctx.keyAvailable(), plan.version(),
                    "单次外部效应且无落库自证，禁自动重放（判定权属 " + node.owner().name() + "）");
        };
    }

    /** 批量判定（扫描报告直接调用；顺序与入参一致，便于与恢复计划表逐行对照）。 */
    public static List<ResumeDecision> adviseAll(List<RecoveryPlan> plans, ResumeContext ctx) {
        List<ResumeDecision> out = new ArrayList<>();
        for (RecoveryPlan p : plans) {
            out.add(advise(p, ctx));
        }
        return List.copyOf(out);
    }

    /** 导出行集合（与 {@link ResumeDecision#header()} 同列序）。 */
    public static List<String> exportRows(List<ResumeDecision> decisions) {
        List<String> rows = new ArrayList<>(decisions.size());
        for (ResumeDecision x : decisions) {
            rows.add(x.line());
        }
        return List.copyOf(rows);
    }

    private static String nextOf(WorkflowNode step) {
        List<WorkflowNode> next = RecoverableNodeCatalog.successorsOf(step);
        return next.isEmpty() ? "（本步即终点）" : next.stream().map(Enum::name).toList().toString();
    }

    /** 原因码词表尺寸（尺用）。 */
    public static int reasonCodeCount() {
        return REASON_CODES.size();
    }

    private ResumeAdvisor() {
    }
}