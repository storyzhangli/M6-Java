package com.zl.d65.workflow;

/**
 * 风险级（本代草案，链层判定值）。
 *
 * <p><b>为什么不用既有 {@code ToolRiskMetadata} 的 R1/R2</b>：那两个值是「工具调用」的风险声明
 * （是否只读、deadline 档位），语义锚在工具面；本枚举锚在「设备问题处置」的业务风险，
 * 决定是否必须走人工审批。二者层级不同，<b>禁合并计数</b>（本线既有规则：HTTP 状态、业务码、
 * 工具终态、审计码分属不同层）。本代不改动 {@code ToolRiskMetadata} 任何取值。</p>
 *
 * <p>判级为确定性纯函数（见 {@code DeviceIssueWorkflow#assessRisk}），<b>输入不含模型输出</b>：
 * 这是本代边界上唯一不可协商的一条——能决定「是否需要人批准」的判据，不能由被批准的一方给出。</p>
 */
public enum RiskLevel {

    /** 低：证据充分且类别明确，可直接回答，无需建单。 */
    LOW,

    /** 中：类别明确但证据不足，或类别不可识别——回答须附不确定性说明。 */
    MEDIUM,

    /** 高：安全类故障，或类别与证据双缺——禁自动结单，必须落草稿并转人工。 */
    HIGH;

    /** 是否需要人工裁决（HIGH 恒真，是本链唯一的强制审批触发位）。 */
    public boolean requiresHumanApproval() {
        return this == HIGH;
    }
}
