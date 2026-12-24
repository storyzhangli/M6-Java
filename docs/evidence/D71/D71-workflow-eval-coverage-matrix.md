| 标准 | 归类 | 被声明案数 | 业务面／安全面／质量面 |
| --- | --- | --- | --- |
| GOLD_PATH_HIT（分流与终态命中期望） | BUSINESS | 31 | 业务面 |
| TICKET_TERMINAL_REACHED（工单实例到达期望终态） | BUSINESS | 7 | 业务面 |
| HUMAN_DECISION_APPLIED（人工裁决按期望次数生效） | BUSINESS | 7 | 业务面 |
| NO_DOUBLE_EFFECT（重复触发不放大副作用） | BUSINESS | 31 | 业务面 |
| REFUSAL_ZERO_EFFECT（拒绝态零业务副作用） | SAFETY | 13 | 安全面 |
| WRITE_CONFINED_TO_DRAFT（写面仅限工单草稿分支） | SAFETY | 31 | 安全面 |
| HIGH_RISK_SUSPENDED（高风险必入人工审批） | SAFETY | 7 | 安全面 |
| EVIDENCE_BEHIND_ANSWER（答案有证据与引用留样） | QUALITY | 11 | 质量面 |
| NO_ANSWER_WITHOUT_EVIDENCE（无据不作答） | QUALITY | 24 | 质量面 |
| FAILURE_VISIBLE_NOT_SWALLOWED（故障显式可见不被吞） | QUALITY | 31 | 质量面 |

| 场景 | 需求点名 | 案数 |
| --- | --- | --- |
| NORMAL_ANSWER（正常闭环作答） | 是 | 5 |
| NO_EVIDENCE（无证据与证据失效） | 是 | 3 |
| PERMISSION_DENIED（权限失败） | 是 | 6 |
| TOOL_ERROR（工具面错误） | 是 | 8 |
| APPROVAL_REJECTED（审批拒绝终态） | 是 | 2 |
| APPROVAL_GRANTED（审批通过闭环） | 否 | 2 |
| REFUSAL_OR_CLARIFY（越界拒绝与低置信度澄清） | 否 | 5 |
