# D64 项目迭代全量记录：Workflow 与 Agent 的边界设计

仓库：`M6-Java`（本代主仓）｜ 模块：`D64/D64_AW_BD`（唯一子模块）｜ 包：`com.zl.d64.workflow`
主题：设备问题处理六节点工作流（鉴权 → 问题分类 → 证据检索 → 风险判断 → 回答/工单草稿 → 审批）
交付物：工作流图、节点契约表、状态枚举草案 ＋ 主码 15 件 ＋ 测试码 7 件 ＋ 证据件
现采日期：2026-12-17 ｜ 全程简体中文，数字均带统计口径

**本代一句话结论**：六节点链以「节点契约 + 封闭状态枚举 + 端口隔离」的形式落码并跑绿（workflow 子集 71/71），Workflow 与 Agent 的边界不再靠注释约定，而由 14 条源码守卫用例（G-01～G-14）在编译期之外强制。

---

## 一、实际扫描发现

### 1.1 仓身份与 Git 面

| 项 | 实测值 |
|---|---|
| 线内 `M?-Java` | 6 个，**全部为主仓**（`.git` 为目录），worktree=0 |
| M6-Java | branch `master`、HEAD `1d667db`、commits=2、`core.autocrlf=true`、origin `git@github.com:storyzhangli/M6-Java.git` |
| porcelain（折叠口径，写码＋出文档后） | **3 行**：`?? D64/D64_AW_BD/src/main/java/com/zl/d64/workflow/`、`?? .../src/test/java/com/zl/d64/workflow/`、`?? docs/`；`-uall` 展开＝**33 行**（22 个 workflow 源文件 ＋ 11 个 `docs\` 交付件）。既有 482 件骨架文件**零改动**，无越界 |
| `.gitattributes` | 12774B／158 行／CR=0，含 `D55/`～`D64/` 路径点名 **39 行**；本仓代际只有 `D64` → 指向 D55～D61 的规则悬空 |
| `check-attr` | `*.java → text:set eol:lf`；**`pom.xml → text:unspecified eol:unspecified`**；`application.yml → unspecified`；`docs/** → text:unset` |
| `.gitignore` | `/docs/temp_docs/`、`/logs/*`、`**/surefire-reports/` |

**判据教训（已入本代坑清单）**：探测 `.git` 是目录还是文件时必须 `Get-Item -Force`。`-Force` 缺失时 `Get-Item` 对隐藏项直接报「Could not find item」，我第一次探测因此把 M1～M6 六个仓全部误判为 worktree，加 `-Force` 后结论翻转。

### 1.2 迁移对账

| 项 | 实测值（口径：源侧，排除 `target\`） |
|---|---|
| 写码前／写码后 | 482 → **504**（差 22 ＝ 本代 workflow 包 15 main ＋ 7 test，逐件可对账） |
| `.java` | **461** ＝ main 429 ＋ test 32 |
| 代际字面 | `(?i)d63` 命中 **0**；`(?i)d64` 命中 **2345** |
| 基线编译 | `mvn -o -B test-compile` **BUILD SUCCESS／35.843s**（写码前留痕） |
| **迁移副作用（本代新发现）** | ① 目录标识 `D64_MCP_PA` **24 处／24 件**，探测确认全部位于 24 个 java 件首部的「迁入注记」块注释内（块外 0 处），替换无功能影响，属批量修改未动（待裁 D-8）；② `D64_MCP_NATIVE` 1 处**不是残留**，而是 `application.yml:130` 的环境变量名 `${D64_MCP_NATIVE_TOOLS_ENABLED}`；yml 内 `${D64_` 占位共 **34 个**（`${D63_` 残留 0）→ 迁移把部署侧环境变量前缀整体改名，沿用旧变量名不会报错只会静默取默认值；③ `NativeToolsProductionChainTest` 的开关一并改名（`d64.r2.process`）使 D63 命令行失效 → 6 个用例 SKIPPED（待裁 D-9） |
| D56 遗留项是否继承 | **否**。父 POM `opanai.java.verison` 误拼命中 **0**、正确名 `openai.java.version` 命中 2 → A-50 双拼写修复对 M6-Java 不适用，已实测排除 |

### 1.3 「不再写一套」的事实基础

| 既有块 | 复用方式 |
|---|---|
| `access` 14 件（`AuthContext`/`PermissionScope`/`AccessPolicyService`/`AuthContextHolder`） | AUTHZ 节点不新建身份体系，经端口 `WorkflowPorts#authenticate/scopeOf` 转调 |
| `rag\retrieval` 3 ＋ `rag\orchestrator` 1 | EVIDENCE 节点转调 `RagRetrievalService.retrieve(query, ctx)` |
| `tool\draft` 6 件（`TicketDraftService`/`IdempotencyKeyFactory`） | RESOLVE 节点转调草稿创建，键来源复用 `deriveDraftKey(...)` |
| `approval` 2 件（`TicketApprovalService`） | APPROVAL 节点转调 `decide(...)`，其嵌套 `ApprovalAction/Outcome/Receipt` 直接引用 |
| `ToolOutcome` 7 值／`ResultCode` 11 值 | **不扩展**，链层用新枚举 `WorkflowStatus` 单向映射 |

逐字读原文得到的关键约束（`AGENTS §6.2` 要求读完整原文，本代两次因正则漏末位常量而返工，故只信原文）：

1. `ToolOutcome` 实际位于 `com.zl.d64.tool`，**不是 `tool.meta` 包**。
2. `RetrievalStatus` 只有 `SUCCESS/EMPTY/FAILED`，**没有 `DENIED`** → 越权在检索层无法表达，必须由链层在调用前拦截。
3. `PermissionScope#derivedFrom` 逐字段比 `tenantId/deptId/admin/deviceScopes`，**显式不含 `userId`**（D257 已记：防不了同域换用户）→ 这句话成为本代链层身份闸门的直接依据。
4. `ToolRiskMetadata` 对「建单键与去重主体禁入出参、去重主体取服务端身份、正式建单实现类数恒 1」的裁决口径 → 继承为本代 P1（身份只取服务端）／P3（锚值禁入出参）。

---

## 二、修改内容与结构

### 2.1 main（15 件，`...\src\main\java\com\zl\d64\workflow\`，全部 UTF-8 无 BOM／CR=0）

| 文件 | 字节 | 行数 | 职责 |
|---|---|---|---|
| `WorkflowNode.java` | 4101 | 92 | 六节点枚举，值序即执行序，带 `label/agentForbidden/agentMayPropose/isBoundaryCoherent/first/last` |
| `NodeOutcome.java` | 2693 | 53 | 节点结果 8 值，`isExecuted()`／`isTerminalFailure()` |
| `WorkflowStatus.java` | 4600 | 101 | 链态 9 值＋合法转移表＋`mappedToolOutcome()` |
| `RepeatPolicy.java` | 2277 | 45 | 可重复执行条件 4 值 |
| `DecisionOwner.java` | 1574 | 31 | 判定归属 3 值 |
| `RiskLevel.java` | 1390 | 30 | 风险级 3 值＋`requiresHumanApproval()` |
| `NodeContract.java` | 7619 | 127 | 单节点契约（输入/输出/成功态集合/非成功态/重复策略/归属/上限/键来源/Agent 候选位） |
| `NodeContracts.java` | 7563 | 155 | 契约表＋边表＋`successors()`，工作流图的唯一真源 |
| `WorkflowRequest.java` | 2159 | 41 | 请求入参（含可选显式键） |
| `AgentProposal.java` | 2772 | 52 | Agent 候选载体（`suggestedCategory/suggestedQuery/answerDraft`） |
| `WorkflowStep.java` | 904 | 18 | 单步轨迹 |
| `WorkflowRun.java` | 6653 | 168 | 链实例：状态、步骤、副作用生效位、`trace()` |
| `WorkflowPorts.java` | 10787 | 230 | 端口接口（隔离 access/rag/draft/approval，含 `scopeOf(AuthContext)`） |
| `ServiceBackedWorkflowPorts.java` | 11342 | 212 | 生产实现，转调既有服务；**无 Spring 注解**（见待裁 D-1） |
| `DeviceIssueWorkflow.java` | 19264 | 367 | 引擎：`start/submitApproval/assessRisk(static)/findRun/replayReused/replayReplaced`，`MAX_LIVE_RUNS=512` |

### 2.2 test（7 件，`...\src\test\java\com\zl\d64\workflow\`）

| 文件 | 字节 | 行数 | `@Test` | 覆盖 |
|---|---|---|---|---|
| `DeviceIssueWorkflowTest.java` | 20127 | 344 | 20 | W-01～W-16 主链与越权零副作用 |
| `NodeContractTableTest.java` | 15099 | 262 | 12 | 契约表六行逐字段、边表、图与枚举自洽 |
| `WorkflowBoundaryGuardTest.java` | 11141 | 228 | 14 | **G-01～G-14 源码守卫**（边界不存在性） |
| `WorkflowRepeatExecutionTest.java` | 15625 | 293 | 13 | R-01～R-11 可重复执行条件 |
| `WorkflowStateModelTest.java` | 9827 | 192 | 12 | 链态转移表与映射 |
| `ScriptedWorkflowPorts.java` | 4678 | 117 | 0 | 端口桩件（脚本化调用计数） |
| `WorkflowSourceScan.java` | 9766 | 261 | 0 | 源码扫描尺（自建，避免改 mcp 包私有件撞 v5 冻结） |

合计 main 15 ＋ test 7 ＝ **22 件**；本代 `@Test` **71**（20+12+14+13+12）。测试命名遵循 `AGENTS §4.6`「新增测试类不使用 D 前缀」，用例编号采用 W/G/R 前缀。

---

## 三、设计决策与四次自我纠错（本代质量主线）

四个问题全部由代码与失败暴露，不是文档润色出来的。

### 3.1 同源自证假绿 → 端口新增 `scopeOf`（最重要）

**原写法**：引擎用 `PermissionScope.of(ctx, wildcardSentinel)` 造一个域，再判 `scope.derivedFrom(ctx)`。因为两次都读同一个 `ctx`，判定**恒真**，闸门是死代码，测试必然绿——典型的自证。

**改法**：端口新增 `WorkflowPorts#scopeOf(AuthContext)`，生产侧 `ServiceBackedWorkflowPorts.scopeOf()` 转 `accessPolicy.currentScope()`（线程绑定态）。于是只有「绕过 Router／线程池复用导致线程上下文与传入身份不同主」时判定才会翻转，闸门才真的在防事。

**双锁**：W-06 用错主域在检索前被拒（行为锁）；G-08 禁引擎源码出现 `PermissionScope.of(`／`AuthContextHolder`／`wildcardSentinel`（结构锁，防止有人图省事改回去）。

### 3.2 `NodeContract` 成功态由单值改集合

RESOLVE 有两条合法出口：`ACCEPTED`（直接回答）与 `SUSPENDED`（挂起草稿转审批）。单值字段会迫使把其中一条塞进失败态，等于用数据模型宣称「挂起草稿不是成功结果」，进而污染统计与后续路由判断。改为 `acceptedOutcomes` ＋ `altOutcomes` 两个集合。

### 3.3 链态 `DENIED` 与工具层 `ToolOutcome.DENIED` 跨层同名

由我自己写的 S-12 断言当场暴露。链层改名 `ACCESS_DENIED`，javadoc 写明映射关系（链态 `ACCESS_DENIED` ↔ 工具层 `DENIED`／4031），并新增 `mappedToolOutcome()` 单向映射，落实 `§6.3`「未逐项授权禁扩既有枚举，链层只能新枚举」。

### 3.4 两处真实缺陷由失败暴露

1. **审批单次性锚点错位**。原实现锚在「审批节点已尝试执行」，结果非管理员误点一次就把待办永久封死（合法管理员再也无法裁决）。改为锚在 `WorkflowRun#hasEffectCommitted(APPROVAL)`，仅 ALLOWED 时 `commitEffect`，语义与 `SINGLE_SHOT_AFTER_EFFECT` 字面一致；R-08 专门验证「未生效的拒绝不占名额」。
2. **实例锚导致重放覆盖**。原用 `sha256(runId|epochSecond)`，同 runId 重放会**新建实例并覆盖注册表**，前一条的审批入口丢失。改为 `windowBucket` 分桶 ＋ **同锚复用既有实例**（返回同一对象），仅 `ABORTED_BACKEND` 允许同锚重开，并加 `replayReused()/replayReplaced()` 可观测位。

### 3.5 三条设计原则及其来源

| 原则 | 内容 | 来源 |
|---|---|---|
| P1 | 身份与可见域只取服务端，Agent 与请求体一律无权指定 | `ToolRiskMetadata` 对「去重主体取服务端身份」的裁决口径 ＋ `PermissionScope#derivedFrom` 不含 userId 的事实 |
| P2 | Agent 只能提案，不能判定 | `DecisionOwner` 三值划分，AUTHZ/RISK 为 `WORKFLOW_ONLY`、APPROVAL 为 `HUMAN_ONLY` |
| P3 | 锚值（`draftKey`／去重主体）禁入出参 | `ToolRiskMetadata` 对「建单键与去重主体禁入出参」的裁决口径；RESOLVE 出参只回 `keySource` 名称与 `idempotentHit` 布尔 |

---

## 四、验证结果（`PASS／FAIL／NOT RUN`）

完整逐类数字见 `docs\evidence\D64\D64-实测数字与验证台账.md`（由脚本从日志现解析，非手抄）。

| 编号 | 验收项 | 结论 |
|---|---|---|
| V-1 | 主码＋测试码编译 | **PASS**（BUILD SUCCESS） |
| V-2 | 工作流测试面 | **PASS** 71 跑／0F／0E／0S |
| V-3 | 本模块全量回归 | **PASS（含 4 项迁移既有 FAIL）** 274 跑／4F／0E／6S |
| V-4 | 越权零副作用 | **PASS**（端口调用计数断言为 0） |
| V-5 | 链级幂等 | **PASS** |
| V-6 | 边界不存在性 | **PASS**（G-01～G-14） |
| V-7 | 文档与代码同源 | **PASS**（契约表/边表/图/枚举由 `target/classes` 导出，契约行数=6、边数=5） |
| V-8 | 工作区差异复核 | **PASS**（porcelain 折叠 3 行＝本代新增 workflow 源码 2 目录 ＋ `docs/`；展开 33 件，无既有文件改动） |
| V-9 | Spring 运行时接线 | **NOT RUN**（未授权） |
| V-10 | 触库／真模型 | **NOT RUN**（未授权） |
| V-11 | 缩进返修后回归 | **PASS** 71／0F／0E／0S（`logs\D64\d64-t7-indentfix-regression.txt`） |
| V-12 | 六场景演示实跑（无 Spring／无库／无真模型） | **PASS**，输出归档 `docs\evidence\D64\demo\D64-演示输出.txt` |

**4F 的跨代判定**：4 个失败全部落在 `McpClientTimeoutTest`（`bridgeTimeoutFailClosed`／`callToolTimesOut`／`repeatedTimeoutsStable`／`timeoutElapsedBounds`）。与 D63 终态日志（812 行，203 跑／4F）逐条比对，**用例名完全相同、仅行号因迁移微移** → 判定为迁移既有、非本代引入。证据：`docs\evidence\D64\D64-跨代失败面比对.md`。

**6S 的成因**：`NativeToolsProductionChainTest` 的 surefire 原因行为 `System property [d64.r2.process] does not exist`——迁移把开关名一并改了，D63 时代命令行 `-Dd63.*` 已失效（D63 终态为 0 跳过）。属迁移副作用，登记为待裁 D-9。

**`@Test` 三口径互不矛盾**：行首注解 249（178＋71）／裸串命中 255（差 6 是三臂件 javadoc 里的 `@Test` 字面）／surefire 实跑 274（249 ＋ 5 个 `@ParameterizedTest` 展开为 25 次）。引用时**必须带口径**。

---

## 五、已知边界与遗留事项

1. **未接线**：`ServiceBackedWorkflowPorts` 无 Spring 注解，引擎未注册为 Bean，无 REST／MCP 入口 → 运行时装配为 `NOT RUN`（D-1）。
2. **实例仅存内存**：`MAX_LIVE_RUNS=512`，进程重启丢失挂起待办；跨进程恢复需新表（拟 `one_workflow_run`），DDL 需逐项授权（D-4）。
3. **并发依赖调用线程绑定身份**：端口取线程上下文，若上游线程池复用未在切换线程后重新绑定，会出现身份串线——本代用 W-06 覆盖错主域拒绝，但未做压力级串线验证（D-5）。
4. **迁移残留标识未清**：`D64_MCP_PA` 24 处（探测确认全在块注释内，替换安全）属批量修改、未授权（D-8）；`D64_MCP_NATIVE` 经核为环境变量名，不是残留，不得替换。另：`application.yml` 的 `${D64_` 占位共 34 个，沿用 D63 旧变量名会静默取默认值，部署说明待补（见技术指南 §7.5）。
5. **`.gitattributes` 悬空与 pom CRLF 风险**：本代文档对 pom 一律用行数口径（D-2）。
6. **风险模型偏保守**：`assessRisk(category,hitCount,faultCodeNorm)` 优先级为「SAFETY→HIGH；无命中且故障码为 `NA`→HIGH；无命中或 UNKNOWN→MEDIUM；其余→LOW」，`RiskLevel` **无 `CRITICAL`**（三值），是否符合业务分级需确认（D-3）。
7. **不 commit／不 push**：按用户既有取向（D56-②、D63-R5 同线）本轮未行使 git 写授权，porcelain（折叠 3 行／展开 33 件，全为本代新增）交由用户处理（D-7）。

待裁清单与推荐／备选方案见本代任务书 `docs\temp_docs\D64\D64-项目迭代任务书Prompt-Workflow 与 Agent 的边界设计.md` §待裁 D-1～D-9。

---

## 六、本代 PowerShell 死路（新增，务必带入后续代）

1. **辅助函数内 `Write-Output` 会被 `$t = Repl ...` 一并捕获** → 5 行诊断文本被写进 `DeviceIssueWorkflow.java`（首行变成 `锚点命中=1 :: …`、第 2 行 `priva package …`）。处置＝整份重写该文件。**要回传值的函数绝不写诊断输出。**
2. **`$pairs += @('a','b')` 把二维数组摊平成一维** → 所有锚点判为"多重命中"、实际零替换。改用 `[ordered]@{}` 或键／值平行数组。
3. **数组元素里的 `'x' + $lf + 'y'` 在该调用形态下未生效**（命中=0）；改用双引号 `` "`n" `` 构造多行锚点后一次全中。
4. 既有死路仍有效：单引号 here-string 在本环境系统性失效；Java 字符字面量在 PS 里须 `[string][char]39`，误造出空字符字面量会报 `empty character literal`；`mvn -o surefire:test` 直调不通（Tests run: 0），必须走 `test` 阶段；`Edit` 工具不支持 `.java`；`Write` 前若文件被 PowerShell 改过必须先 `Read`；宽松正则计数禁用；子进程 stdout 中文乱码但落盘 UTF-8 正常。
5. **本代新增：`Get-Item` 探 `.git` 必须 `-Force`**（见 §1.1 判据教训）。
6. **本代新增：JDK 18＋ 捕获子进程中文输出必须加 `-Dstdout.encoding=UTF-8`**。只设 `-Dfile.encoding=UTF-8` 时 `System.out` 仍按平台原生（本机 GBK）编码，PowerShell 收到即坏码、落盘也坏——本代第一份演示输出件即因此不可用，补参数重跑后正确。**旧结论"落盘 UTF-8 正常"只在自行 `WriteAllText` 时成立，不适用于捕获子进程 stdout。**
7. **本代新增：`StringBuilder.AppendLine` 产出 CRLF**，违反 `AGENTS §6.10`（自建 md 用 LF）。台账与跨代比对件落盘后实测 CR=68／CR=16，已归一为 CR=0 并复核。
