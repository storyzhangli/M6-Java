# D74-Workflow 阶段验收与六阶段演示全量记录

版本：R1（2026-12-27）｜仓 `E:\AI\project\AI-Learning-one\M6-Java`｜模块 `D74\D74_AW_SA`｜包根 `com.zl.d74`
基线锚：HEAD=f15bb53（未 commit，收工只出对账）｜骨架来源：D73 迁移（`D74_AW_SA`）
主题：Workflow 阶段验收（演示六阶段链 + 七类场景回归 + Workflow v6 里程碑）

---

## 0. 任务书与五条需求的 D74 映射裁定

用户消息开头的五条 D59-R2 式需求，经盘点裁定为**验收纪律模板**，映射到 D74 语境：

| # | 通用需求 | D74 语境落点 | 实证位置 |
| --- | --- | --- | --- |
| ① | 生产 Server 装配真委派、零第二通道 | workflow 生产端口=ServiceBackedWorkflowPorts 委派既有四服务；MCP 面 22 件全套继承 D59-R2（McpServerProductionAssembly 开态装配）在场 | 验收件 productionRunner 切片 + 复用守卫扫描 |
| ② | 对话链路 ToolCallback 接入 | McpToolTurnRouter 已挂 RemoteAiChatService（D59-R2 遗产继承在场）；对话侧 0 引用 workflow——裁定：workflow 入口=HTTP，②在 D74 的验收对象=MCP 桥接在场性，不新增接线 | 盘点结论 §3 + 本文档登记 |
| ③ | 真实生产 E2E | 六阶段链 boot 真进程实证（HTTP 全链 + 真 MySQL 写面 + 真 PG 向量检索） | boot-demo 转录 |
| ④ | 异常场景（断连/超时/服务不可用/工具列表变更） | 七类回归：正常/无证据/越权/工具失败/超时/重复执行/审批拒绝 | 验收件 12 例 |
| ⑤ | 身份宿主侧绑定、模型参数不传身份 | Bearer 凭据表全链 + 请求体伪造身份位整包忽略 + closed schema 观察 | 身份件 4 例 + boot ID 面 |

既有通过测试**零重跑纪律**承接（D59「96 个测试」=既有件不动）；本轮预算口径=优先质量。

## 1. P0 基线盘点（摘要）

- 全量 `mvn test` 首跑（`logs\D74\mvn-baseline-run01.log`）：**1232 项 / 2F / 0E / 23S / 102 份 surefire XML**；@Test 源码计数 1191（差值=参数化展开）。
- 双红清算（详见登记 D237/D238）：
  - 红① `ExecutionSqlShapeGuardTest.rollbackSectionExists`：骨架守卫预写本代期待（回滚段须含 `DEMO-D74-`），`schema-one-workflow-execution.sql` 补 D74 口径注释段（保留 D73 历史行）→ 17/17 绿。
  - 红② `WfTraceConcurrencyTest.staleCacheEntryIsReplacedNotReused`：D73 同用例重跑亦红=既有缺陷非迁移回退；根因=CC-03 filler 循环 `driveAllPorts` 占壳缓存（bound 与 registry 共用容量尺 2），`evictSealed` 按插入序先淘汰旧槽 → filler 改只 begin/finish → 7/7 绿。
- 附带修复：`ApprovalSuspendTest` 缺 2 个单类型 import（骨架编译缺陷，同包注释遮蔽通配 import 死路再证）。
- DB 盘点：`one_ticket_draft` 存量 3 行 / `one_ticket_approval_audit` 26 行；实列 `draft_status`（非 status）。
- 检索面查明：pgvector 键默认 host=192.168.200.153、口令 env `PG_VECTOR_PASSWORD`；**boot 实证阶段发现该 env 已在系统级注入且 153 可达**（P0 期"不可达"预判被实测推翻，登记 D242）；embedding 缺省 local-hashing 384 维无需真模型键。

## 2. P1 验收面盘点与关键定性

- D74 `mcp` 包 22 件全套继承 D59-R2 遗产（生产装配/对话路由/守卫在场）。
- workflow 生产装配在场：`WorkflowEntryConfiguration`（matchIfMissing=true）+ `WorkflowEntrySupport.productionPorts`。
- 对话侧 0 引用 workflow（runner 仅 controller/配置引用）→ 需求③六阶段链入口=workflow HTTP。
- `ServiceBackedWorkflowPorts`：retrieveEvidence 无 try/catch（异常透传，测试件控超时形状用 throw）；writeDraft 吞 RuntimeException→BACKEND_FAIL；decideApproval 映射 APPROVAL_UNAUTHORIZED→DENIED。
- HTTP 面形制：controller=`wfentry.WorkflowEntryController`；端点 `POST /api/v1/workflow/device-issue`、`POST /approval`、`GET /trace/{runId}`；`IssueRequest` 封闭 8 字段**无身份位**；deny 形=HTTP 200 + `$.code`=denyCode(4030)。

## 3. P2 主码增量

- **`ServiceBackedWorkflowPorts` javadoc 对账更新**（本轮唯一主码改动）：类注释原自称「尚未挂 Bean / 接线属待裁 D-1」为 D73-R2 口径，实际 D73-R3 已由 `WorkflowEntrySupport#productionPorts` 装配、HTTP 面已接入——改为「装配状态（D74-R1 对账更新）」段，说明无注解形制是有意分层（Bean 生命周期归装配位，本类只管映射语义，守卫扫描锁定零判定形）。
- 装配位零新增：盘点确认五条需求在 D74 均无需新主码接缝（①②⑤继承在场、③④由测试与 boot 实证承接）。

## 4. P3 验收件（12 例）——七类场景 × 三层状态核对

`src\test\java\com\zl\d74\wfentry\WorkflowStageAcceptanceR1Test.java`
形制=**生产装配切片**（AnnotationConfigApplicationContext + WorkflowEntryConfiguration + WfTraceAssemblyConfiguration(trace=true) + registerSingleton 真协作者）× **真 MySQL 写面**；检索面 Mockito 桩控形状（HIT/EMPTY/FAILED/超时 throw），其余全真。三层核对=链态 / `one_ticket_draft.draft_status` / 审计行数。

| 例 | 场景 | 关键断言（冻结口径） |
| --- | --- | --- |
| A-1 | 正常·SAFETY 全链 | AWAITING→admin 批准→APPROVED 三层同步 |
| A-1b | 正常·HIT 低风险 | 直答 ANSWERED，APPROVAL 记 NOT_REACHED，零草稿 |
| A-2a | 无证据·EMPTY+NA | HIGH→人工审批（「没有资料」不冒充「越权」） |
| A-2b | 无证据·空故障码 | normalize("")→"NA"→HIGH；assessRisk 纯函数直证探针同件 |
| A-3a | 越权·匿名 | ACCESS_DENIED 停鉴权节点，零草稿 |
| A-3b | 越权·USER 自批 | 链态不变+**策略拒先于数据面零审计**；换 admin 重裁仍生效 |
| A-4 | 工具失败·FAILED | ABORTED_BACKEND；同锚修复后重开成功（失败非黑洞） |
| A-5 | 超时·检索 throw | 异常透传收敛 ABORTED_BACKEND |
| A-6a | 重复执行·终态再投 | ReplayMismatchException，链/草稿/审计三账不变 |
| A-6b | 重复执行·同键并发形状 | DUPLICATE 命中回查复用同一草稿 |
| A-6c | 幂等键服务层直探 | putIfAbsent 同键二次=回查非插入 |
| A-7 | 审批拒绝 | REJECT→REJECTED 三层同步 |

**收敛过程**（红→绿三轮）：
1. 首轮 9E+2F：全部 SQL 列名错（真库=`draft_status`，S164）→ 修 4 处。
2. 二轮 F=2 + A-6c 探针打中根因：**手搭 `MybatisSqlSessionFactoryBean.openSession().getMapper()` 得到纯 MyBatis 代理，无 Spring 异常翻译**——唯一键冲突以 `PersistenceException(SQLIntegrityConstraintViolationException)` 上抛，`catch (DuplicateKeyException)` 永不命中 → DUPLICATE 分支整段失效 → 假 BACKEND_FAIL。**判定=测试装配形制缺陷（生产走 Boot starter 的 SqlSessionTemplate 自动翻译），非主码缺陷**（登记 D239）。
3. 三轮：mapper 改经 `org.mybatis.spring.SqlSessionTemplate` 获取（与生产同构）→ **12/12 全绿**；A-2b 同轮恢复（原形制下连接/事务时序污染证据形状）。

## 5. P3 身份件（4 例）——HTTP 真过滤器全链

`WorkflowIdentityPropagationR1Test.java`：MockMvc `standaloneSetup(controller).addFilters(真 AuthContextFilter)` + 真 MySQL。

| 例 | 验收点 | 结果 |
| --- | --- | --- |
| ID-1 | Bearer 建链→落库 user_id=凭据表值；请求体塞 userId/role/admin 三伪造位**被整包忽略**（closed DTO） | 绿 |
| ID-2 | 跨请求身份接力：用户建链、admin Bearer 批准，engineInstance 内存锚复用，链态/草稿/审计三层收敛 | 绿 |
| ID-3 | 无 Bearer→deny 体（HTTP200+code=4030）且草稿零行=链连 CREATED 都不产生 | 绿 |
| ID-4 | 未知 token 与停用 token 同形拒绝，都不触达业务 | 绿 |

**两轮修正**：JSON path 层级（Result 包装下视图在 `$.data.*`）；deny 判据 `$.success` 字段不存在→改 `$.code`=4030（Result 无 success 布尔位，deny 语义=denyCode）。合跑互扰验证：Acceptance+Identity 同 JVM 连跑 16/16 绿，跑后 DB 残留 0。

## 6. P4 boot 真进程演示实证（Workflow v6 核心证据）

**双态启动**（jar=`target\D74_AW_SA-1.0-SNAPSHOT.jar` 194.3MB，JDK21 直跑）：

- 态A 默认键（`logs\D74\boot-default-run01.log`）：**起得来（12.5s）**；`AccessPolicyService 缺席→生产端口 fail-closed（ACCESS_POLICY_ABSENT）` WARN 实证——无身份层时链在鉴权节点即终止，**阻断而非降级**；pgvector-pool 真连接（PG 键 env 在场）。
- 态B `ACCESS_ENABLED=true`（`boot-demo-run01.log`，12.0s 起）：三枚 `DEMO-D74-R1-*` 凭据 seed（stdin SQL 通道，S165）后打六阶段链。

**六阶段演示结果**（转录 `docs\temp_docs\D74\boot-demo-http-transcript.txt`，evidence 副本在册）：

| 阶段 | 演示臂 | 实测 |
| --- | --- | --- |
| ① 问设备故障 | S1 无 token | 4030 deny，链不入 |
| ① 问设备故障 | S2 USER Bearer | AWAITING_APPROVAL |
| ② 检索证据 | S3B MECHANICAL+真词 | **ANSWERED=PG 向量真命中 hitCount>0→LOW 直答**（检索阶段 boot 面实锤） |
| ③ 查询设备/创建草稿 | S2/S3C | draft 行 PENDING_APPROVAL，归属=凭据 userId |
| ④ 人工审批 | S3C USER 自批 | 拒（链态不变+策略拒先于数据面零审计，与 A-3b 口径同源） |
| ⑤ 完成 | S5/S3C ADMIN APPROVE | APPROVED，审计 ALLOWED 行 +1 |
| ⑥ 驳回 | S8 ADMIN REJECT | REJECTED_BY_APPROVAL 链态/REJECTED 草稿/审计 REJECT 行 |
| 重复执行 | S4 同 requestKey 重投 | 单草稿行（DUPLICATE 回查复用，草稿层幂等收口） |
| 终态再投 | S3C APPROVED 后再投 | ReplayMismatchException 被 GlobalExceptionHandler 折叠「系统繁忙」文案（boot log 14:26:38 栈实证）=**登记发现 D241，按「保留现有异常处理实现」纪律不改** |

**归因登记**：S6 trace 空=观测 registry=false 缺省（failsafe）非缺陷；S7 越权设备（DEV-OTHER-999）不被链拦=引擎 AUTHZ 节点仅做 principal/scope 派生闸，deviceSerial 可见域参与工具面与检索谓词**不拦报单**——**设计口径，登记 D240 待裁观察项**（如需链式设备闸属引擎契约变更，须用户授权）。

**收尾核验**：实例停止（CIM 命令行核对后 kill，leftover=0）；演示数据全清（凭据 3 行 + draft/audit `DEMO-D74-R1%`）→ DB 回基线 **3/26**。

## 7. 验证结果总账

| 项 | 命令/通道 | 结果 | 口径 |
| --- | --- | --- | --- |
| 基线全量 | mvn test run01 | 1232/2F/0E/23S | 双红已清算 |
| 验收件 | mvn -Dtest=WorkflowStageAcceptanceR1Test | **12/12 PASS** | surefire XML 现算 |
| 身份件 | mvn -Dtest=WorkflowIdentityPropagationR1Test | **4/4 PASS** | 同上 |
| 双件合跑 | mvn -Dtest=A,B | **16/16 PASS** | 无互扰+DB 残留 0 |
| boot 态A/态B | java -jar 真进程 | 均起得来 | 12.5s/12.0s |
| 演示链 | demo-http-r1.ps1 | 全阶段命中 | HTTP+DB 双层核对 |
| 既有测试 | —— | **NOT RUN（零重跑纪律）** | 终锚全量见 §8 |
| 终锚全量 | mvn test run02 | `logs\D74\mvn-final-anchor-run02.log` | 数值收工追加 |
| 演示脚本 PG 臂 | boot 态B | PASS（推翻 P0「不可达」预判） | D242 |

## 8. 已知边界与遗留

1. **boot 演示 corpus 为 D73 期种子**（文档 3/片段 8），本轮未做 PG 重灌；`DEMO-D74-R1-*` 请求键族清理已含 draft_key 与 user_id 双条件。
2. **动态工具列表变更/子进程断连真臂**：MCP 面继承 D59-R2 的等价口径申报（其 SIGKILL 中途臂 NOT RUN 口径沿用），workflow 面不涉及。
3. **对话侧 workflow 工具**：0 引用=设计现状；若未来要求「模型对话直接触发工单链」，属新接缝需授权（候选 D60 议题）。
4. **D240（设备域链式拦截）/D241（ReplayMismatch 泛化文案）**：登记待裁，本轮不动主码。
5. 本模块零 `@SpringBootTest`（6 处命中全为注释文本）——boot 上下文实证由**真进程**承担，非容器注解。
6. temp_docs 保留不删（用户纪律）：`seed-principal-r1.sql`/`demo-http-r1.ps1`/转录；token 明文在脚本内，均为一次性演示凭据且已随表清理失效。
7. A 册（授权台账）/D 册/S 谱系增量与终锚数字在收工件 `d74-r01-closeout.md` 追加；本文件为全量叙事件。

---

# R2 追加段 · 裁决落实轮（2026-12-27，批文「全走推荐」）

本段为 R1 正文的增量，R1 各章原文一字未动作过程存证；与 R1 冲突处以本段为准。
全量核销明细见 `docs\evidence\D74\r02\D74-r2-closing-register.md`（合并结案账，覆盖 D66/D70/D72/D73 四册）。

## R2-1 触发与范围

R1 收工后用户令「所有待裁决项列出清单＋推荐与备选」→ 扫两线登记册核销死项产出四组清单 → 用户批「全走推荐」。
本轮＝批文执行轮：代码落实（D241/D240/Q13＋M5 两项）＋形制登记（线规/结案账/gitattributes 点名批）＋验收后逐线单 commit（不 push）。

## R2-2 代码改动清单（M6 one 线，D74_AW_SA）

| 件 | 改动 | 钉住的口径 |
|---|---|---|
| `common/GlobalExceptionHandler.java` | 新增 `@ExceptionHandler(WorkflowRun.ReplayMismatchException.class)` → `Result.fail(4090)`，log.warn 不带堆栈全量；插在 handleUnexpected 前 | 组一#2：重放冲突从兜底 5000 泛化面独立可辨；复用既有 `TICKET_DRAFT_CONFLICT(4090)` 码表位，零新增码表（线规 §6.3） |
| `wfentry/WorkflowStageAcceptanceR1Test.java` | 追加第 13 例 `outOfScopeDeviceReportIsContained`（A-8） | 组一#1（D240）：越权设备号报单**不拦**为契约现状——五断言面钉死：链态停 AWAITING／草稿 user_id=报单人／检索查询面三字段均不含 DEV-OTHER-999／第三方按 runId 读轨迹必拒（`WorkflowTraceQueryService` 2 参构造：`wftrace.assembly.WfTraceRegistry`＋`wftrace.audit.SecurityAuditLedger`）／admin 照常裁决闭合审计 |
| `execution/ExecutionStateVocabularyGuardTest.java` | 新建（3 例） | 组一#10（Q13）：词表外 status「漏扫是事实＋对账可发现」双账面锁；点名清单⊆枚举词表源码级同步尺 |

## R2-3 代码改动清单（M5 线）

| 件 | 改动 | 钉住的口径 |
|---|---|---|
| `D58/D58_MCP_RPTB/.../McpPathPrimitiveGuardTest.java` | FS 七模式→**八模式**（补 `new java.io.File(`）；EXEMPT8 行级豁免（仅 `McpLocalClient.java` 的必要用途整行，命中数=1 双向锁）；新增尺⑥负形回归（4 负样本＋1 豁免生效样本，与尺①共用 `fsHit` 判据函数） | D205：全限定名绕过 G-1 子串尺的扩尺与裁决豁免注记——豁免是行级手术刀非文件名放行 |
| `D59/D59_MCP_CI/.../McpClientRoundTripTest.java` | `negotiationEvidenceDump`→`negotiationEvidenceCompare`：不再落盘 r01 锚件，改内存自洽＋锚件在册性断言＋四稳定键只读比对（protocolVersion/serverInfo.name/clientInfo.name/transport；capturedAt、frame_sha256 漂移键排除） | D236：消除「每跑批锚件漂移→收工 checkout 恢复」的测试副作用；锚件生成职责归取证脚本 |

## R2-4 验证结果（三态如实）

| 批 | 命令面 | 结果 | 日志 |
|---|---|---|---|
| R2 定点合跑 | `mvn test -Dtest=WorkflowStageAcceptanceR1Test,WorkflowIdentityPropagationR1Test,ApprovalTicketHttpFlowTest,ExecutionStateVocabularyGuardTest` | **PASS 20/20**（0F 0E；A-8 首跑绿；D241 无既有期待改道红） | `logs\D74\mvn-r2-first-run02.txt` |
| 同上首跑 | 同形 | 首跑 FAIL＝编译红（A-8 误引 Registry/Ledger 包名与 arity），修正后复跑转绿 | `logs\D74\mvn-r2-first-run01.txt` |
| M5 D58 全量 | `mvn test`（D58_MCP_RPTB） | **PASS 134/0F/0E/0S**（含扩尺守卫 6/6 与计数账同步） | `logs\D74\m5-d58-full-run01.txt` |
| M5 D59 全量 | `mvn test`（D59_MCP_CI） | **PASS 132/0F/0E/15skip＝与 R2 终锚 run-18 逐项一致**；锚件 `git status` 零漂移 | `logs\D74\m5-d59-full-run01.txt` |
| M6 R2 终锚 | `mvn test`（D74_AW_SA 全量） | 见 r02 closeout 现算数（预期 R1 1248＋A-8 1＋G13 3） | `logs\D74\mvn-r2-final-anchor-run01.txt` |

## R2-5 形制登记

1. **线级 AGENTS.md §5.8–5.10 追加**：PG 凭据注入源与 fail-fast／条件件装配位两形制与单一关断位（含 D235 `defaultProperties` 被 yml 压制、开闸必须 `--key=value` 的实证注记）／dev-mode 放行禁配置化长期禁令（D66-⑧ 升线规）。
2. **`.gitattributes` D69–D74 点名批**：追加 30 条（6 代×5 类：gen pom／mod pom／application.yml／logback-spring.xml／夹具目录/**），200→240 行；`check-attr text` 30/30 全 `unset`。D72 夹具按盘上实名 `d71-table-fixtures`。
3. **执行事故披露**：点名批首次追加脚本漏接原字节致文件被覆盖（200→40 行），因该件 HEAD 无未提交改动，`git checkout` 恢复 16,419B/200 行后正确重写并复验。全程未入库；教训「追加既有文件=先读全字节、写后核增量」入本段存证。

## R2-6 边界与遗留（R2 后口径）

- 对话侧 workflow 真接线＝D75 立题（跨契约面）；MCP 动态 addTool 活体臂＝D60；A-55/M2 批跑 EOF＝M2 轮根治。
- run 层幂等、首调用慢合法、MODEL_TIMEOUT 零重放、三词表并存——维持现状钉死，不再列待裁。
- Q4（文件通道）／Q12（DDL 注释代际名）两条按批文留观注记：不删不改，后续立题另行裁决。