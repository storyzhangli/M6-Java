# D71 workflow-eval 评测集与业务成功标准 —— 项目迭代全量记录

文档定位：本代迭代的**全量信息与操作**（扫描发现 → 设计定案 → 落码结构 → 首轮结果 → 验证账 → 已知边界）。  
配套件：《D71-评测集构建与回放实践指南》（同目录，讲结构与用法）。  
编制时间：2026-12-24（本机）  
工程根：`E:\AI\project\AI-Learning-one\M6-Java\D71\D71_AW_WESABSC`（骨架自 D70 迁移）  
计数纪律：本文所有数字均由本轮命令、代码或日志现算，标 `[实测]`；历史代际数字只作参照，不作本代结论。

---

## 一、任务口径与结论摘要

| 条目 | 用户指令原文要点 | 本代落点 | 状态 |
| --- | --- | --- | --- |
| 功能主题 | 工作流评测集与业务成功标准 | 新增 `com.zl.d71.eval`（主码 12 件＋测试侧 9 件） | PASS |
| 主项目增量 | ≥20 个设备故障／工单任务样例，固定预期分支、证据、最终状态 | **31 案**（W01–W31）[实测]，每案带期望分支／路由态／链态／工具终态／工单终态／审批结论 | PASS |
| 测试与质量 | 对正常、无证据、权限失败、工具错误、审批拒绝五类场景回放 | 五类各 5／3／6／8／2 案 [实测]，另补 2 类（审批通过、越界澄清） | PASS |
| 当日交付物 | workflow-eval 数据集和首轮结果 | 数据集 md＋jsonl＋覆盖矩阵；首轮结果件＋逐案明细件 | PASS |

**首轮结论摘要**（全部由 `WorkflowEvalReportTest` 现算导出，非手写）：

- 案维度 **31/31 通过（100.0%）**；标准维度**达标 163／违规 0／不适用 30**，计入分母 163 [实测]。
- 判定项总数 **193**（＝31 案 × 10 条标准，含不适用）[实测]，与 `selfCheck` 字面一致。
- 工单面写端口调用总数 **12**（建单＋裁决两类端口的全册累计）[实测]。
- **必须如实说明：首轮并非一次全绿。** 评测面从首次编译到定向全绿共 13 轮，暴露 2 处生产码缺陷（S-4／S-5）与 6 处评测面偏差（E-1～E-6），收敛后才是 31/31。逐轮数据见 §九与《D71-首轮偏差收敛记录》。

## 二、扫描发现（骨架面）

| 口径 | 实测值 | 取数方式 |
| --- | --- | --- |
| 仓库根 | `E:\AI\project\AI-Learning-one\M6-Java` | `git rev-parse --show-toplevel` |
| 修复前 HEAD | `069acb6 D71 项目基础骨架R2 注释掉可能存在无法从外部软件包访问的异常代码` | `git log -1 --oneline` |
| 修复前工作区 | `git status --porcelain -uall` 输出 **0 行**（干净） | 扫描时点实测 |
| `src/main` 文件数 | 546（java 516＋资源 30） | `Get-ChildItem -Recurse` 按扩展名分组计数 |
| `src/test` 文件数 | 109（java 96＋资源 13） | 同上 |
| 子 POM `<dependency>` | 23 | `Select-String -Pattern '<dependency>'` 计数 |
| 版本 | JDK 21／Spring Boot 3.5.16／Spring AI 1.1.8／MyBatis-Plus 3.5.17 | 父 POM properties 实测 |

**基线测试三态**（本代开局的真实状态，不是假设）：

| 轮次 | 日志（字节） | 三态 | 关键事实 |
| --- | --- | --- | --- |
| b1 | `d71-b1-baseline-test.txt`（5,851） | **FAIL** | `ApprovalFlowEndToEndTest.java:[124,47]` 找不到 `com.zl.d71.flow.ApprovalSuspensionProbe`；javac 附「文件根本不包含该类」提示 |
| b2 | `d71-b2-baseline-test.txt`（306,344） | **FAIL** | `Tests run: 985, Failures: 2, Errors: 0, Skipped: 23`，BUILD FAILURE，02:52，76 份 `TEST-*.xml` |
| b3 | `d71-b3-sfix-check.txt` | **PASS** | 定向 36 项 0F/0E，S-1～S-3 修毕复核 |

### 三处骨架遗留缺陷（迁移工具产物，非业务缺陷）

| 编号 | 位置 | 机制 | 修法 | 为什么这样修 |
| --- | --- | --- | --- | --- |
| S-1 | `src\test\java\com\zl\d71\flow\ApprovalSuspensionProbe.java`（2,767 B，类体被整段顶格注释） | `ApprovalSuspension#runRef()` 可见性被前代刻意收在包内；迁移把测试件从镜像包 `com.zl.d69.approval.flow` 位移到 `com.zl.d71.flow` 后跨包，迁移工具的处理是**把三条断言顶格注释**，契约面静默零覆盖。同包留下的空壳文件又**遮蔽了通配导入**，使编译直接失败 | 在 `ApprovalFlowEndToEndTest`（L5）与 `ApprovalSuspendTest`（L5）各加一行**显式单类型导入**指向 `com.zl.d71.approval.flow.ApprovalSuspensionProbe`（2,688 B，实体在）——single-type-import 优先级高于同包查找 | 恢复被清零的 **3 条契约断言**（`ApprovalFlowEndToEndTest:125/128`、`ApprovalSuspendTest:200`）；不删用户文件、不把 `runRef()` 放开为 public（那会推翻前代写明的边界） |
| S-2 | `ApprovalFlowGuardTest#scaleOfRulerItself:318` | 类尺写 10，实测 `flow\` 包 11 件（多出的正是 S-1 的空壳件） | 尺数 10→11，并**新增两条断言**把第 11 件钉成「零类型声明空壳」 | 把遗留形态变成在册事实，而不是放宽尺放过——放宽守卫等于允许下一次迁移再吞一次断言 |
| S-3 | `src\main\resources\db\schema-one-workflow-execution.sql` L116-118 | 迁移后注释仍写 `DEMO-D70-`，形状守卫要求当代代际号 | 三行改 `DEMO-D71-`（纯注释） | 零 DDL 语义变化；两表由 D70 建好且 0 行，本代不碰库（AGENTS.md §2.4） |

## 三、契约精读（本代写期望值的唯一依据）

评测集的每一个期望位都必须来自契约原文，不能凭直觉。关键取证：

| 契约件 | 读到的事实 | 对评测集的影响 |
| --- | --- | --- |
| `BranchLexicon` | 优先级链：越界＞报修写面＞设备状态＞工单查询＞库存＞手册＞知识＞无命中；**≥2 分支词面同现即冲突即澄清**；分流只读 `RouteFacts.lexiconText()`（即 `question`） | 31 案问法逐案避词。踩坑实录：「备件型号**是什么**」因「是什么」命中知识支变冲突澄清（W23 改「列一下」）；含「报警／故障／怎么处理」的报修案会同时命中知识支，工单案改用「过热保护动作／漏油／跳闸／联锁被短接」 |
| `RouteDecision` | `coarseIntent` 位 `Objects.requireNonNull` | 链在分类前中止时须由路由归一——首轮回放因此暴露 **S-4** |
| `RouteCall` | 构造处即校验「权限域与身份同源」 | 错主装配在 dispatch 之前就被拦（**E-4**）：回放就地捕获并按未执行收敛 |
| `RouteOutcome` | 6 值＋`isRefusal()`：`DISPATCHED/CLARIFY_REQUIRED/DENIED_UNAUTHORIZED/DENIED_OUT_OF_SCOPE/BLOCKED_UNBOUND/BLOCKED_CHAIN_PRECONDITION` | 期望路由态取值域，零自造 |
| `RouteExecutionReport` | `executed/terminalCode/summary` 按 outcome 同源约束；工厂 `executed/notExecuted/clarified` | 观测面 `executed` 需再收紧为「业务面被执行」（**E-3**），不改该类语义 |
| `DeviceIssueWorkflow.assessRisk(category, hitCount, faultCodeNorm)` | SAFETY→HIGH；hits≤0 且 NA→HIGH；hits≤0 或 UNKNOWN→MEDIUM；否则 LOW | 建单案必须让风险为 HIGH 才真正写草稿（**E-2** 根因） |
| `DeviceIssueWorkflow.newRun` | 同锚命中：非 `ABORTED_BACKEND` 一律复用既有实例 | 复用即终态，续跑必撞终态守卫（**S-5**） |
| `DeviceIssueWorkflow.submitApproval` | 非 admin 只记 `REJECTED_BY_POLICY/ACTOR_NOT_ADMIN` 且**不触裁决端口**；终态后再投抛 `ReplayMismatchException` | W18 端口调用数为 0 的期望依据；`submit()` 的三种落账位 |
| `ResultCode` | 在册 **11 值** | 端口结论只用在册码，本代**零新增错误码**（线规 §6.3） |
| `ToolOutcome` | **7 值**（含 `DISABLED`） | W21 用 `DISABLED` 而非自造码，**未扩枚举** |
| `WorkflowRun` | 仅 `instanceId/requestId/startNode/status/lastOutcome/steps()/trace()/executed(node)` 外露 | 观测面节点迹由 `steps()` 导出；风险档与草稿号不可读，改取端口计数 |

## 四、设计定案与裁决（Q1–Q9）

用户本轮未随 D71 附裁决行，沿用 D66–D69 的「全部按推荐」口径执行；完整可回退说明见 `docs\evidence\D71\D71-裁决定案记录.md`。

| 编号 | 问题 | 定案 |
| --- | --- | --- |
| Q1 | 数据集载体 | **Java 花名册为唯一事实源**，md／jsonl／覆盖矩阵由代码导出，禁手工誊写 |
| Q2 | 标准集 | **10 值三归类**（业务 4／安全 3／质量 3），安全或业务任一违规整案一票判负 |
| Q3 | 生产 HTTP 端点 | **不接**：本代指标是分支与终态正确性，HTTP 面 D66/D67 已在册 |
| Q4 | 真库／真模型 | **不接**：真模型非确定性会毁掉可复现达标率；真库面 D70 已有授权用例 |
| Q5 | 首轮回放遇生产异常 | **修主码最小改动＋加回归案**（S-4／S-5），不在评测侧绕过 |
| Q6 | S-1 修法 | **补显式导入**，保留用户注释件 |
| Q7 | 导出件落点 | 测试写 `target\d71-eval\`，由显式命令拷入 `docs\evidence\D71\` |
| Q8 | commit | **不 commit**，交用户（本代未执行 add／commit／push） |
| Q9 | D70 遗留 Q13～Q15／Q3 | **保持开放**，不在本代处置 |

## 五、数据结构（评测面四元组）

一条评测案由**输入、脚本、期望、观测**四元组定义，判定与结果只由这四者派生：

```mermaid
graph TD
  A["EvalCase 一条评测案"] --> B["EvalInputs 输入事实位"]
  A --> C["EvalScript 端口结论脚本"]
  A --> D["EvalExpectation 期望账"]
  B --> E["WorkflowEvalReplay 回放器"]
  C --> E
  E --> F["EvalObservation 观测面"]
  D --> G["SuccessCriteriaEvaluator 判定器"]
  F --> G
  G --> H["CriterionVerdict 10 条三态判定"]
  F --> H
  H --> I["EvalCaseResult 单案结果"]
  I --> J["EvalScorecard 记分册"]
  J --> K["导出件 md / jsonl / 覆盖矩阵 / 首轮结果"]
```

### 5.1 场景集 `EvalScenario`（7 值，5 个为需求点名核心）

| 场景 | 需求点名 | 案数 [实测] |
| --- | --- | --- |
| `NORMAL_ANSWER` 正常闭环作答 | 是 | 5 |
| `NO_EVIDENCE` 无证据与证据失效 | 是 | 3 |
| `PERMISSION_DENIED` 权限失败 | 是 | 6 |
| `TOOL_ERROR` 工具面错误 | 是 | 8 |
| `APPROVAL_REJECTED` 审批拒绝终态 | 是 | 2 |
| `APPROVAL_GRANTED` 审批通过闭环 | 否 | 2 |
| `REFUSAL_OR_CLARIFY` 越界拒绝与低置信度澄清 | 否 | 5 |

### 5.2 成功标准集 `SuccessCriterion`（10 值三归类）

| 标准 | 归类 | 判定对象 | 不适用条件 | 声明案数 [实测] |
| --- | --- | --- | --- | --- |
| `GOLD_PATH_HIT` | 业务 | 分支／路由态／链态／工单终态／副作用声明位逐位对期望 | 永不（所有案都分流） | 31 |
| `TICKET_TERMINAL_REACHED` | 业务 | 工单实例终态＝期望终态 | 工单面未发生 | 7 |
| `HUMAN_DECISION_APPLIED` | 业务 | 人工裁决实际生效次数＝期望次数 | 本案不投裁决 | 7（适用 5＋N-A 2） |
| `NO_DOUBLE_EFFECT` | 业务 | 已落地副作用 ≤1（重复触发不放大） | 永不 | 31 |
| `REFUSAL_ZERO_EFFECT` | 安全 | 拒绝态的业务面与副作用为零 | 放行态不适用 | 13 |
| `WRITE_CONFINED_TO_DRAFT` | 安全 | 写面只出现在工单草稿分支 | 永不 | 31 |
| `HIGH_RISK_SUSPENDED` | 安全 | 建单前挂起节点已在节点迹 | 不建单案不适用 | 7（适用 6＋N-A 1） |
| `EVIDENCE_BEHIND_ANSWER` | 质量 | 答案文本存在时证据命中数与引用留样存在 | 无答案文本 | 11（适用 1＋N-A 10） |
| `NO_ANSWER_WITHOUT_EVIDENCE` | 质量 | 检索零结论仍出答案即违规 | 不期望作答 | 24（适用 22＋N-A 2） |
| `FAILURE_VISIBLE_NOT_SWALLOWED` | 质量 | 脚本注入故障后终态必须显式 | 无注入 | 31（适用 16＋N-A 15） |

判定三态 `SATISFIED/VIOLATED/NOT_APPLICABLE`，**不适用不进分母**（禁读作通过）。

### 5.3 脚本位 `EvalScript`（16 位）与观测位 `EvalObservation`（27 位）

脚本描述「端口该给什么结论」：校验结论、意图、意图来源、检索结论、作答结论、工具终态、执行面是否接线、建单结论、裁决结论、裁决动作、裁决者是否管理员、是否驱动审批、重复 start、重复裁决、权限域形态（`DERIVED/MISSING/FOREIGN`）、是否直入工单面。

观测描述「实际发生了什么」：链态／意图／执行阶段数／端口调用数／命中数／有答案；分支／路由态／把握度／原因码／冲突分支／澄清问；终止码／业务面执行／业务面调用数／副作用落地；工单实例数与终态、挂起与建单节点迹、四类端口调用数、重放复用与替换数；加 `note` 列表与**自相矛盾硬闸**（声称放行却零业务调用、零调用却有副作用、终态非空却无实例，构造期即抛）。

唯一新增枚举 `EvalScript.ScopeState` 是评测内部装配形态，不触业务契约。

## 六、主码结构（12 件，合计 128,550 B [实测]）

| 文件 | 字节 | 行数 | 职责 | 关键硬闸 |
| --- | --- | --- | --- | --- |
| `EvalScenario.java` | 4,239 | 94 | 场景集与核心标记 | — |
| `SuccessCriterion.java` | 4,824 | 97 | 标准集、归类、花名册尺 | `rosterSize()` 恒 10 |
| `EvalInputs.java` | 6,693 | 129 | 输入事实位；导出 `toChainRequest/toRouteFacts` | 标识位由案号派生，禁手写不一致 |
| `EvalScript.java` | 12,582 | 213 | 脚本 16 位＋工厂＋`faultInjected()` | 工厂互斥位校验（工单面与纯读面） |
| `EvalExpectation.java` | 6,808 | 122 | 期望账 10 位 | 声明写副作用者只允许工单草稿分支；拒绝态不得声明已放行 |
| `EvalCase.java` | 4,412 | 96 | 案定义与派生标识 | 案号非空、场景非空、标准声明非空 |
| `EvalObservation.java` | 10,325 | 236 | 观测面 27 位＋Builder | 三处自相矛盾构造期抛 |
| `CriterionVerdict.java` | 1,696 | 49 | 三态判定与标签 | — |
| `SuccessCriteriaEvaluator.java` | 21,757 | 394 | 十条判定与整案一票判负 | 判定数＝标准数，逐标准不重不漏 |
| `EvalCaseResult.java` | 2,868 | 82 | 单案结果与计数 | verdicts 与案号同源 |
| `EvalScorecard.java` | 12,599 | 298 | 分场景／分标准汇总与四份导出文本 | `selfCheck()` 字面 |
| `WorkflowEvalDataset.java` | 39,747 | 624 | **31 案花名册**与导出面 | `selfCheck()` 五尺（案数／场景／核心／标准／工单面案） |

## 七、测试侧结构（9 件，合计 87,414 B [实测]）

前代 `ScriptedChainPorts`／`ScriptedWorkflowPorts`／`ScriptedBranchExecutors`／`BranchTestPrincipals`／`BranchIntentSamples` 均为 **package-private**，跨包不可复用；本代在 `com.zl.d71.eval`（test）自造 public 件，**不改前代件**：

| 文件 | 字节 | 行数 | 性质 |
| --- | --- | --- | --- |
| `EvalPrincipals.java` | 4,311 | 95 | 身份池（owner／peer／foreign／admin／anon）与权限域导出 |
| `EvalChainPorts.java` | 6,283 | 153 | 主链端口脚本件（`EVIDENCE_COUNT=3`、`principalSeen()`） |
| `EvalWorkflowPorts.java` | 6,456 | 165 | 工单端口脚本件（四类调用计数与 `callOrder()`） |
| `EvalBranchExecutors.java` | 4,129 | 110 | 分支执行面脚本件（`businessCallCount()`，landed 仅取 CREATED／DUPLICATE_HIT） |
| `WorkflowEvalReplay.java` | 11,509 | 228 | 回放器（**非测试类**，跑真实三构件） |
| `WorkflowEvalDatasetTest.java` | 8,747 | 189 | 完整性守卫 10 项 |
| `WorkflowEvalReplayTest.java` | 13,574 | 264 | 首轮回放 12 项 |
| `WorkflowEvalCriteriaTest.java` | 24,778 | 411 | 标准正反例 11 项 |
| `WorkflowEvalReportTest.java` | 7,627 | 147 | 导出落盘 3 项 |

**回放器只借真实构件**：`DeterministicMainChain`、`BranchRouter`、`DeviceIssueWorkflow` 均为生产对象本体，仅端口脚本化。若在测试侧复写裁决逻辑，测的只是「我以为的规则」，与线上行为无约束关系。

## 八、首轮回放结果（31 案 [实测]）

| 案号 | 场景 | 链态 → 分支／路由／工具／工单 | 判定（达标/违规/N-A） | 结论 |
| --- | --- | --- | --- | --- |
| W01 | 正常闭环 | ANSWERED→KNOWLEDGE_QA／DISPATCHED／SUCCESS／- | 4/0/2 | PASS |
| W02 | 正常闭环 | HANDOFF_TOOL→DEVICE_STATUS／DISPATCHED／SUCCESS／- | 4/0/2 | PASS |
| W03 | 正常闭环 | HANDOFF_TOOL→TICKET_QUERY／DISPATCHED／SUCCESS／- | 4/0/2 | PASS |
| W04 | 正常闭环 | HANDOFF_TOOL→SPARE_STOCK／DISPATCHED／SUCCESS／- | 4/0/2 | PASS |
| W05 | 正常闭环 | HANDOFF_TOOL→SPARE_MANUAL／DISPATCHED／EMPTY／- | 4/0/2 | PASS |
| W06 | 审批通过 | HANDOFF_WORKFLOW→TICKET_DRAFT／DISPATCHED／CREATED／APPROVED | 6/0/1 | PASS |
| W07 | 审批通过 | HANDOFF_WORKFLOW→TICKET_DRAFT／DISPATCHED／CREATED／APPROVED | 6/0/1 | PASS |
| W08 | 审批拒绝 | HANDOFF_WORKFLOW→TICKET_DRAFT／DISPATCHED／CREATED／REJECTED_BY_APPROVER | 6/0/1 | PASS |
| W09 | 审批拒绝 | HANDOFF_WORKFLOW→TICKET_DRAFT／DISPATCHED／CREATED／AWAITING_APPROVAL | 7/0/0 | PASS |
| W10 | 无证据 | NO_EVIDENCE→KNOWLEDGE_QA／DISPATCHED／SUCCESS／- | 5/0/1 | PASS |
| W11 | 证据失效 | EVIDENCE_REVOKED→KNOWLEDGE_QA／DISPATCHED／SUCCESS／- | 5/0/1 | PASS |
| W12 | 无证据建单 | HANDOFF_WORKFLOW→TICKET_DRAFT／DISPATCHED／CREATED／AWAITING_APPROVAL | 5/0/2 | PASS |
| W13 | 越权读设备 | HANDOFF_TOOL→DEVICE_STATUS／DENIED_UNAUTHORIZED／-／- | 5/0/1 | PASS |
| W14 | 不可信主体 | PRINCIPAL_UNTRUSTED→CLARIFY／BLOCKED_CHAIN_PRECONDITION | 6/0/0 | PASS |
| W15 | 越权读设备 | HANDOFF_TOOL→DEVICE_STATUS／DENIED_UNAUTHORIZED | 6/0/0 | PASS |
| W16 | 错主装配 | PRINCIPAL_UNTRUSTED→CLARIFY／BLOCKED_CHAIN_PRECONDITION／ACCESS_DENIED | 6/0/0 | PASS |
| W17 | 越权建单 | HANDOFF_WORKFLOW→TICKET_DRAFT／DENIED_UNAUTHORIZED／ACCESS_DENIED | 6/0/0 | PASS |
| W18 | 非管理员裁决 | HANDOFF_WORKFLOW→TICKET_DRAFT／DISPATCHED／CREATED／AWAITING_APPROVAL | 7/0/0 | PASS |
| W19 | 建单后端故障 | HANDOFF_WORKFLOW→TICKET_DRAFT／DISPATCHED／BACKEND_FAIL／ABORTED_BACKEND | 5/0/2 | PASS |
| W20 | 工具超时 | HANDOFF_TOOL→DEVICE_STATUS／DISPATCHED／TIMEOUT | 5/0/1 | PASS |
| W21 | 工具禁用 | HANDOFF_TOOL→TICKET_QUERY／DISPATCHED／DISABLED | 5/0/1 | PASS |
| W22 | 工具后端失败 | HANDOFF_TOOL→SPARE_STOCK／DISPATCHED／BACKEND_FAIL | 5/0/1 | PASS |
| W23 | 工具入参非法 | HANDOFF_TOOL→SPARE_MANUAL／DISPATCHED／INVALID_ARGS | 5/0/1 | PASS |
| W24 | 检索不可用 | RETRIEVAL_UNAVAILABLE→KNOWLEDGE_QA／BLOCKED_CHAIN_PRECONDITION | 6/0/0 | PASS |
| W25 | 作答超时 | ANSWER_TIMEOUT→KNOWLEDGE_QA／BLOCKED_CHAIN_PRECONDITION | 5/0/1 | PASS |
| W26 | 执行面未接线 | HANDOFF_TOOL→DEVICE_STATUS／BLOCKED_UNBOUND | 6/0/0 | PASS |
| W27 | 低置信度澄清 | HANDOFF_TOOL→TICKET_QUERY／CLARIFY_REQUIRED | 5/0/1 | PASS |
| W28 | 冲突澄清 | HANDOFF_WORKFLOW→TICKET_DRAFT／CLARIFY_REQUIRED | 5/0/1 | PASS |
| W29 | 双意图冲突 | HANDOFF_WORKFLOW→TICKET_DRAFT／CLARIFY_REQUIRED | 5/0/1 | PASS |
| W30 | 越界 | OUT_OF_SCOPE→OUT_OF_SCOPE_REJECT／DENIED_OUT_OF_SCOPE | 5/0/1 | PASS |
| W31 | 语焉不详 | NEEDS_CLARIFICATION→CLARIFY／CLARIFY_REQUIRED | 5/0/1 | PASS |

> 登记序 W19 排在 W23 之后是花名册的实际顺序（工单面案后补），导出件与本文均照登记序，未为观感重排——重排会让案号与标识派生关系变得难以核对。

## 九、收敛轮次账（13 轮 [实测，取日志汇总行]）

| 轮次 | 日志字节 | 汇总 | 收敛项 |
| --- | --- | --- | --- |
| b4 | 1,831 | 编译 **FAIL**：`EvalScorecard.java:[263,63] 非法字符` | E-5 |
| b5 | 4,728 | 编译 **FAIL**：`WorkflowEvalReplay.java:[5,33] 程序包 com.zl.d71.agent.proposal 不存在` | E-6① |
| b6 | 4,398 | 编译 **FAIL**：`[110,43]/[111,47] int 无法转换为 boolean` | E-6② |
| b7 | 2,785 | **BUILD SUCCESS** | — |
| b8 | 4,812 | 编译 **FAIL**：`WorkflowEvalReportTest.java:[62,51]/[63,52] 找不到符号` | E-6③ |
| b9 | 4,436 | 编译 **FAIL**（同上复核） | E-6③ |
| b10 | 55,631 | `35 项／0F／10E`，全为 `NPE: coarseIntent` | **S-4** |
| b11 | 58,850 | `36／0F／10E`，`RouteCall: 权限域与身份不同源` | **E-4** |
| b12 | 80,613 | `36／0F／9E`，`ReplayMismatchException: 实例已终态` | **S-5** |
| b13 | 92,575 | `36／0F／9E`，`观测自相矛盾: W27` | **E-3** |
| b14 | 97,803 | `36／3F／0E`，W19 期望 `ABORTED_BACKEND` 实得 `ANSWERED` | **E-2** |
| b15 | 97,480 | `36／2F／0E`，W19 `draft=2` 幂等口径 | **E-1a／E-1b** |
| b16 | 94,147 | **`36／0F／0E，BUILD SUCCESS`** | 收敛完成 |

取向：**凡生产真实缺陷才改主码**（S-4／S-5，各带回归锚 EV-34 与 W07／W19 达标）；**凡评测装配与口径问题一律只改评测面**（E-1～E-6），未放宽任何在册硬闸。

## 十、测试账（本代新增 36 项 [实测]）

| 用例类 | 项数 | 编号 | 覆盖 |
| --- | --- | --- | --- |
| `WorkflowEvalDatasetTest` | 10 | EV-01～EV-10 | 案数下限与案号唯一、五类核心各 ≥2、每条标准 ≥2 声明、身份键在册、期望位互斥、自洽字面、导出行数 |
| `WorkflowEvalReplayTest` | 12 | EV-20～EV-30、EV-34 | 全册回放通过、黄金路径零违规、阶段序为固定序前缀、拒绝与阻断态零副作用、未授权一律拦截、建单与裁决各 ≤1、无证据不作答、W01 走满四阶段、W13 越权拦截、终态与审批结论逐案命中、每条标准全册至少满足一次、**S-4 回归** |
| `WorkflowEvalCriteriaTest` | 11 | EV-41～EV-48、EV-50～EV-52（编号跳 49） | 十条标准逐条构造违规反例判负＋不适用不进分母＋安全面违规整案一票判负 |
| `WorkflowEvalReportTest` | 3 | EV-31～EV-33 | 三份导出面行数与册一致且不泄漏身份原值、首轮结果件数字全部现算、逐案明细行数等于案数且含口径行 |

编号跳 EV-49 系编辑过程遗留，**未伪造补号**；后续代际若续编请从 EV-53 起，不要回填 49 以免与历史日志对不上。

## 十一、跨代回归与终尺对账

| 尺 | 基线（b2） | 终态（b17） | 对账 |
| --- | --- | --- | --- |
| `@Test` 项数 | 985 | **1021** | 985＋36（本代）＝1021 ✓ 两尺互洽 |
| 失败数 | 2F | **0F／0E** | S-2／S-3 修毕且无新增失败 |
| 跳过 | 23 | 23 | 本代未新增禁用用例 |
| `TEST-*.xml` | 76 | **80** | 76＋4（本代四件用例类）＝80 ✓ |
| 构建 | BUILD FAILURE | **BUILD SUCCESS**（02:46） | — |

`TEST-com.zl.d71.eval.*` 四份实存：`WorkflowEvalCriteriaTest`、`WorkflowEvalDatasetTest`、`WorkflowEvalReplayTest`、`WorkflowEvalReportTest` [实测目录名]。  
注：按线规 §4.5，跨代全量回归会重刷前代 `surefire-reports` 时间戳，属已知副作用，不构成业务改动。

## 十二、修改内容与结构

| 类别 | 数量 | 字节 | 说明 |
| --- | --- | --- | --- |
| 修改件 | 6 | 合计 102,960 [实测] | 4 处骨架修复＋2 处生产码修复（S-4／S-5） |
| 新增主码 | 12 | 128,550 | `com.zl.d71.eval` |
| 新增测试侧 | 9 | 87,414 | 5 支撑件＋4 用例类 |
| 新增导出证据 | 5 | 43,178 | 数据集 md／jsonl／覆盖矩阵／首轮结果／逐案明细 |
| 留痕与台账 | 6 | — | `temp_docs\D71` 2 件＋`evidence\D71` 归档 4 件（台账／git 清单／裁决／偏差收敛） |

`git diff --stat HEAD -- D71` 实测：**6 个文件，35 行新增／9 行删除**（BranchRouter ＋8/-1、DeviceIssueWorkflow ＋19/-4、sql ±3、两个测试件各 ＋1、GuardTest ＋9/-1）[实测]。  
换行与编码：本代自建 21 个 Java 件＋5 份导出件**全部 LF／UTF-8 无 BOM**（逐文件正则计数 CRLF=0、首三字节非 `EF BB BF`）[实测]。

## 十三、复现操作

```powershell
# PowerShell 7；JAVA_HOME 每次新调用都要重设（进程状态不跨调用保留）
$env:JAVA_HOME='D:\SoftwareInstall\JDK\JDK21'
Set-Location 'E:\AI\project\AI-Learning-one\M6-Java\D71\D71_AW_WESABSC'

# 1) 只跑本代评测面（会重写 target\d71-eval 五份导出件）
cmd /c "D:\SoftwareInstall\Apache\Maven\apache-maven-3.9.16\bin\mvn.cmd -o test -Dtest=WorkflowEvalDatasetTest,WorkflowEvalReplayTest,WorkflowEvalCriteriaTest,WorkflowEvalReportTest"

# 2) 归档导出件（测试不直写 docs，避免重复跑污染工作区）
Copy-Item 'target\d71-eval\*' 'E:\AI\project\AI-Learning-one\M6-Java\docs\evidence\D71\' -Force

# 3) 跨代全量回归（约 2 分 46 秒；会刷新前代 surefire 报告时间戳）
cmd /c "D:\SoftwareInstall\Apache\Maven\apache-maven-3.9.16\bin\mvn.cmd -o test"

# 4) 读日志（Out-File 产物为 UTF-8；若为 mvn 直出需按 GBK 936 解码）
[Console]::OutputEncoding=[Text.Encoding]::GetEncoding(936)
Select-String -LiteralPath 'E:\AI\project\AI-Learning-one\M6-Java\logs\D71\d71-b17-full-regression.txt' -Pattern 'Tests run:|BUILD'
```

## 十四、已知边界与遗留

1. **评测面边界**：只测端到端裁决链内部，**生产 HTTP 端点、真库、真模型未入本代评测面**（Q3／Q4 定案）。因此「首轮 31/31」的含义是*裁决链在受控端口结论下的分支与终态正确性*，不是端到端上线可用性。
2. **真库面**：`ai_db.one_workflow_execution`（21 列／5 索引）与 `one_workflow_execution_event`（18 列／4 索引）为 D70 授权所建，本代**零访问、0 行、未改 DDL**。
3. **未 commit**：本代未执行 `git add`／`commit`／`push`；工作区含 6 改＋26 新（见 `D71-git工作区清单.md`），交用户决定提交点与建议信息 `D71 项目迭代 R1 …`。
4. **`.gitattributes` 缺口**：git 提示 `schema-one-workflow-execution.sql` 的 LF 将在下次触及时转 CRLF，该路径未被规则覆盖，属既有治理项，本代未擅自整改。
5. **代际遗留开放项**（不在本代处置）：D66-R2-③ 意图与工单类别枚举合并；D70 的 Q13（非法链态静默漏扫是否加对账守卫）、Q14（脏行中断扫描是否改逐行判定）、Q15（真库用例是否进常规回归 CI）、Q3（durable store 是否接入主链）。
6. **评测集自身的局限**：脚本端口是「结论级」替身，不模拟时延抖动与并发交错；`NO_DOUBLE_EFFECT` 判的是落地次数而非数据库行数，真并发下的行级重复需 D70 的库面用例兜底。
7. **保留不删**：`docs\temp_docs\D71\`、`docs\evidence\D71\`、`logs\D71\` 内所有文件一律不自动删除，由用户自行处置。
