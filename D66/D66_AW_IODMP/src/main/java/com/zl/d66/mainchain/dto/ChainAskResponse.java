package com.zl.d66.mainchain.dto;

import com.zl.d66.mainchain.ChainRun;
import com.zl.d66.mainchain.ChainStage;
import com.zl.d66.mainchain.StageTrace;

import java.util.ArrayList;
import java.util.List;

/**
 * 主链问答出参（HTTP 面，R2-⑤）——{@link ChainRun} 的<b>只读投影</b>，不新增任何判定。
 *
 * <p>本 DTO 的构造只允许从 {@link ChainRun} 取值（{@link #of(ChainRun)} 是唯一工厂），
 * 目的是让「观测面写什么」与「链上发生什么」不可能分叉：结论、归类、阶段序、
 * 端口调用账全部来自同一份运行快照。文档与演示件里的同一张表也必须与之逐字核对。</p>
 *
 * <p><b>敏感位纪律</b>：不外泄 {@code AuthContext}（身份对象）、不外泄组装上下文与 Prompt、
 * 不外泄上游异常原文（只有封闭字面 {@code reasonCode}）；{@code answer} 位只在结论为
 * {@code ANSWERED} 时非空——核验未通过（{@code ANSWER_FABRICATED_URL}／
 * {@code ANSWER_UNVERIFIED}）与来源全部失效（{@code EVIDENCE_REVOKED}）时该位恒为
 * {@code null}，不可信文本不会经本 DTO 外发。</p>
 *
 * @param chainId         链运行标识（回显，供调用方对账）
 * @param sessionId       会话标识（回显）
 * @param verdict         业务结论（封闭枚举名）
 * @param verdictLabel    结论中文名
 * @param verdictCategory 结论归类（成功产出／正常分流／预期拒绝／运维故障／产出未采信）
 * @param resultCode      既有 {@code ResultCode} 的字面名（链上只回读名字，不新增码位）
 * @param ragErrorCode    既有 {@code RagErrorCode} 的字面名；非 RAG 语义时为 {@code null}
 * @param intent          意图（封闭枚举名；未进入分类时为 {@code null}）
 * @param intentLabel     意图中文名
 * @param answer          答案文本（仅 {@code ANSWERED} 非空）
 * @param totalMillis     全链耗时
 * @param generationMillis 生成阶段耗时（未生成为 0）
 * @param hitCount        证据命中数
 * @param portCallCount   端口调用账（本链对四个端口方法发起的调用总次数，拒绝路径应为小值）
 * @param stageSequence   阶段声明序（恒为四阶段）
 * @param executedStages  实际执行到的阶段
 * @param stages          逐阶段轨迹
 */
public record ChainAskResponse(String chainId,
                               String sessionId,
                               String verdict,
                               String verdictLabel,
                               String verdictCategory,
                               String resultCode,
                               String ragErrorCode,
                               String intent,
                               String intentLabel,
                               String answer,
                               long totalMillis,
                               long generationMillis,
                               int hitCount,
                               int portCallCount,
                               List<String> stageSequence,
                               List<String> executedStages,
                               List<StageView> stages) {

    /** 由运行快照投影，唯一构造入口（禁在控制器里手拼字段，防两处口径分叉）。 */
    public static ChainAskResponse of(ChainRun run) {
        List<StageView> views = new ArrayList<>(run.traces().size());
        for (StageTrace t : run.traces()) {
            views.add(new StageView(t.sequence(), t.stage().name(), t.stage().label(),
                    t.outcome().name(), t.reasonCode(), t.hitCount(), t.latencyMillis(),
                    t.portInvoked()));
        }
        List<String> declared = new ArrayList<>(ChainStage.count());
        for (ChainStage s : ChainStage.values()) {
            declared.add(s.name());
        }
        List<String> executed = new ArrayList<>(run.executedStages().size());
        for (ChainStage s : run.executedStages()) {
            executed.add(s.name());
        }
        return new ChainAskResponse(run.chainId(), run.sessionId(),
                run.verdict().name(), run.verdict().label(), run.verdict().category().label(),
                run.verdict().resultCodeName(), run.verdict().ragErrorCodeName(),
                run.intent() == null ? null : run.intent().name(),
                run.intent() == null ? null : run.intent().label(),
                run.answer(), run.totalMillis(), run.generationMillis(), run.hitCount(),
                run.portCallCount(), List.copyOf(declared), List.copyOf(executed),
                List.copyOf(views));
    }

    /**
     * 单阶段轨迹投影。
     *
     * @param sequence      阶段序号（与声明序同源，禁在观测面重排）
     * @param stage         阶段名
     * @param stageLabel    阶段中文名
     * @param outcome       执行结论（未执行时为 {@code NOT_REACHED}）
     * @param reasonCode    封闭字面原因码（无则 {@code null}）
     * @param hitCount      该阶段计数位
     * @param latencyMillis 该阶段耗时
     * @param portInvoked   本阶段端口是否被实际调用（拒绝路径应为 false）
     */
    public record StageView(int sequence,
                            String stage,
                            String stageLabel,
                            String outcome,
                            String reasonCode,
                            int hitCount,
                            long latencyMillis,
                            boolean portInvoked) {
    }
}
