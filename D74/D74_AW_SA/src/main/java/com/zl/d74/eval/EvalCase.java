package com.zl.d74.eval;

import com.zl.d74.eval.EvalExpectation;
import com.zl.d74.eval.EvalInputs;
import com.zl.d74.eval.EvalScenario;
import com.zl.d74.eval.EvalScript;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一条评测案（输入位＋端口脚本位＋期望位＋适用业务成功标准的<b>绑定件</b>）。
 *
 * <p><b>为什么四段必须在同一个 record 里</b>：本代需求是「固定预期分支、证据和最终状态」。
 * 若期望与输入分表存放，改输入时不会触发期望核对，评测集会静默失真——D67 的误分类清单
 * 之所以能立住，正是因为 gold 与样本同处一行、偏差当场可数。本 record 因此把四段焊死，
 * 并在构造期做交叉闸（案号字符域、标准集非空、脚本与期望的平面一致性）。</p>
 *
 * <p>案号形如 {@code W01}，仅允许 {@code [A-Z][A-Z0-9]{0,7}}：它会被拼进 {@code ChainRequest}
 * 的标识位（字符域 {@code [A-Za-z0-9_-]}、上限 64），中文与标点在该位会被构造闸直接拒绝，
 * 因此这里提前锁形，避免问题推迟到回放期才炸。</p>
 *
 * @param caseId      案号（数据集内唯一）
 * @param title       中文一句话说明（进导出表，不参与判定）
 * @param scenario    评测场景
 * @param inputs      输入位
 * @param script      端口脚本位
 * @param expectation 期望位
 * @param criteria    本案适用的业务成功标准（至少一条，通常含 {@code GOLD_PATH_HIT}）
 */
public record EvalCase(String caseId,
                       String title,
                       EvalScenario scenario,
                       EvalInputs inputs,
                       EvalScript script,
                       EvalExpectation expectation,
                       List<SuccessCriterion> criteria) {

    /** 案号字符域（同时满足 {@code ChainRequest} 标识位约束）。 */
    public static final Pattern CASE_ID_PATTERN = Pattern.compile("[A-Z][A-Z0-9]{0,7}");

    public EvalCase {
        criteria = List.copyOf(Objects.requireNonNull(criteria, "criteria"));
        Objects.requireNonNull(scenario, "scenario");
        Objects.requireNonNull(inputs, "inputs");
        Objects.requireNonNull(script, "script");
        Objects.requireNonNull(expectation, "expectation");
        if (caseId == null || !CASE_ID_PATTERN.matcher(caseId).matches()) {
            throw new IllegalArgumentException("caseId 字符域非法（须形如 W01）: " + caseId);
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("title 不可为空（导出表须能读懂本案在测什么）");
        }
        if (criteria.isEmpty()) {
            throw new IllegalArgumentException("评测案禁无标准（无标准即无从判负）: " + caseId);
        }
        if (expectation.expectedApprovalCalls() > 0 && !script.driveApproval()) {
            throw new IllegalArgumentException("期望裁决调用却未投递裁决: " + caseId);
        }
        if (script.workflowEntry() && script.toolTerminal() != null) {
            throw new IllegalArgumentException("工单面直接入口案不应同时声明工具终态: " + caseId);
        }
        if (!script.workflowEntry() && expectation.workflowStatus() != null
                && expectation.branch() != com.zl.d74.mainchain.route.BusinessBranch.TICKET_DRAFT) {
            throw new IllegalArgumentException("经路由放行的案，工作流终态只允许挂在工单草稿分支: "
                    + caseId + " branch=" + expectation.branch());
        }
    }

    /** 主链标识位（由案号派生，禁在别处另拼一套）。 */
    public String chainId() {
        return "EVC" + caseId;
    }

    /** 会话标识位。 */
    public String sessionId() {
        return "EVS" + caseId;
    }

    /** 工作流请求标识位。 */
    public String runId() {
        return "EVR" + caseId;
    }

    /** 本案是否包含工单面（数据集覆盖率的分子之一）。 */
    public boolean touchesWorkflowPlane() {
        return expectation.workflowStatus() != null;
    }

    /** 本案是否包含工具面。 */
    public boolean touchesToolPlane() {
        return expectation.toolTerminal() != null;
    }

    /** 导出用一行摘要（案号、场景、输入摘要、期望摘要）。 */
    public String line() {
        return caseId + "|" + scenario.name() + "|" + inputs.summary() + "|" + expectation.summary();
    }
}
