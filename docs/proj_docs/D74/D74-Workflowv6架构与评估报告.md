# D74-Workflow v6 架构与评估报告（含演示操作指南）

版本：R1（2026-12-27）｜里程碑：**Workflow v6**（六阶段链在 boot 真进程 + 真 MySQL + 真 PG 向量面全通）
配套全量记录：`D74-Workflow阶段验收与六阶段演示全量记录.md`

---

## 1. Workflow v6 里程碑定义

v5→v6 的代际差（v5=D73 收工态：引擎+端口+审批+观测组件齐备但**验收面停在单元/组件层**）：

1. **阶段验收面成立**：七类场景 × 三层状态核对（链态/草稿表/审计表）以生产装配切片固化 16 例（12 验收 + 4 身份）。
2. **boot 真进程六阶段全通**：问设备故障→检索证据→查询设备/建草稿→人工审批→完成/驳回，HTTP 面 + 真 MySQL 写面 + **真 PG 向量检索命中**（S3B 臂 ANSWERED 实证 hitCount>0→LOW 直答）。
3. **身份模型闭环**：身份=Bearer 凭据表宿主侧绑定；closed DTO 下请求体伪造身份位整包忽略；无凭据请求链连 CREATED 都不产生。
4. **异常语义全覆盖**：策略拒先于数据面（零审计留痕口径）、终态再投三账不变、工具失败/超时显式 ABORTED_BACKEND 且同锚可修复重开、fail-closed 缺席装配「阻断而非降级」。

## 2. 架构快照（本轮实证到的装配形态）

```
HTTP /api/v1/workflow/{device-issue|approval|trace}
  └─ AuthContextFilter（ACCESS_ENABLED 条件装配；deny=HTTP200+$.code 4030）
       └─ WorkflowEntryController（IssueRequest 封闭 8 字段，零身份位）
            └─ DeviceIssueWorkflowRunner（Clock 注入，幂等锚 requestKey）
                 └─ DeviceIssueWorkflow（六节点：validate→AUTHZ→retrieve→assess→draft→approval）
                      └─ ServiceBackedWorkflowPorts（零判定委派，守卫扫描锁形）
                           ├─ AccessPolicyService（scopeOf=currentScope 线程绑定）
                           ├─ RagRetrievalService→SimilaritySearchService→PgVectorStore
                           │    （app.pgvector.*：host 192.168.200.153 实测可达，
                           │     PG_VECTOR_PASSWORD 系统 env 已注入＝键面闭环）
                           ├─ TicketDraftService→MybatisTicketDraftStore
                           │    （putIfAbsent=INSERT 冲突回查；依赖 Spring 异常翻译）
                           └─ TicketApprovalService（draft+audit 双表，DENIED 内闩留痕形制）
旁路在场（继承 D59-R2）：McpServerProductionAssembly / McpToolTurnRouter→RemoteAiChatService
观测缺省：WfTrace registry=false→trace 视图空（failsafe）；audit=true 常驻
```

**版本尺**（本模块 POM 实测口径）：Boot 3.5.x / JDK21 / MyBatis-Plus starter（异常翻译来源）/ Spring AI pgvector-store。

## 3. 关键工程判断（评估）

### 3.1 本轮最有价值的三个发现

1. **测试装配必须与生产异常翻译同构（D239）**
   手搭 `MybatisSqlSessionFactoryBean.openSession().getMapper()` = 纯 MyBatis 代理（`MybatisMapperProxy` 栈可见），`DuplicateKeyException` **永不出现**——冲突以 `PersistenceException` 形态上抛。凡以「唯一键冲突→回查」为控制流的代码做切片测试，mapper 必须经 `org.mybatis.spring.SqlSessionTemplate` 获取。这是**假阴性/假阳性双向陷阱**：本轮表现为假 BACKEND_FAIL；反向也可能把真冲突误判为可重试。
2. **「不可达」预判要用实测推翻纸面推断（D242）**
   P0 依据 yml 默认 host 为内网 IP + 裸 psql 交互挂死，裁定「PG 面不可达、boot 演示臂只能负向」；boot 实测 `pgvector-pool - Added connection` 直接推翻——**系统级 env 早已注入凭据且 153 在线**。结论纪律：**基础设施可达性只认证据，不认推断**；psql 挂死≠服务不可达（口令通道不同）。
3. **HTTP 面与容器测试面同码不同径，分歧要用「同源口径」而非「改一边」来清算**
   USER 自批在 HTTP 面「无 DENIED 审计行」与 `TicketApprovalService` javadoc「拒绝同样落 DENIED 留痕」表面冲突——实为**两层门闩各守其位**：workflow 链上策略拒发生在**引擎层（先于数据面）**，服务层 DENIED 臂的留痕承诺适用于到达服务面的拒绝。A-3b 冻结断言与该 HTTP 行为**同源吻合**，无需改码。审读要点：javadoc 承诺的**作用主体**（服务内 vs 链上）不可互洗。

### 3.2 设计口径登记（待裁，未动码）

| 编号 | 事项 | 现状口径 | 若要收紧的改动面 |
| --- | --- | --- | --- |
| D240 | 越权设备报单不被链拦（S7 实测 DEV-OTHER-999→AWAITING） | AUTHZ 只管 principal/scope 派生；设备域参与工具面与检索谓词，报单动作本身不设设备闸（报≠操作） | 引擎 AUTHZ 节点加 deviceSerial∈scope 判定=**引擎契约变更**，需授权 |
| D241 | 终态再投的用户可见语义 | ReplayMismatchException→GlobalExceptionHandler 泛化「系统繁忙」（5000 类）；三账防护正确，仅**文案区分度不足** | 专属 @ExceptionHandler 分支映射业务码；用户纪律「保留现有异常处理实现」→不做 |
| 观察 | 同 requestKey 重投：run 层新实例 + 草稿层幂等收口 | 单草稿行 ✓；若需 run 层也复用=引擎 launch.reused 短路口径与 HTTP 门面组合的新语义，未裁 | —— |

### 3.3 七类场景验收覆盖对表

| 场景 | 容器件 | boot HTTP 件 | 状态核对 |
| --- | --- | --- | --- |
| 正常 | A-1/A-1b | S2→S5 全链 | 三层 ✓ |
| 无证据 | A-2a/A-2b | S3C（垃圾词臂） | 三层 ✓ |
| 越权 | A-3a/A-3b | S3C 自批 + ID-3/4 | 三层 + 零审计口径 ✓ |
| 工具失败 | A-4 | 态A ACCESS_POLICY_ABSENT（装配缺位形态） | ABORTED_BACKEND ✓ |
| 超时 | A-5（检索 throw 透传） | NOT RUN（boot 面无注入通道，如实申报） | —— |
| 重复执行 | A-6a/b/c | S4 同键重投 | 单草稿行 ✓ |
| 审批拒绝 | A-7 | S8 | 三层 ✓ |

## 4. 操作实践指南（复现手册）

### 4.1 通道与命令（Windows 本机实证形）

```powershell
# 跑批（cmd 壳 + 无引号 -Dtest，S163）
& "$env:SystemRoot\System32\cmd.exe" /c "set MAVEN_OPTS=-Dfile.encoding=UTF-8&& `
  D:\SoftwareInstall\Apache\Maven\apache-maven-3.9.16\bin\mvn.cmd `
  -f E:\AI\project\AI-Learning-one\M6-Java\D74\D74_AW_SA\pom.xml test `
  -q -Dtest=WorkflowStageAcceptanceR1Test,WorkflowIdentityPropagationR1Test -DfailIfNoTests=false"
# 尺=surefire XML 现算（-q 下 stdout 不可靠）；判完成三查：存在/大小/LastWriteTime

# 打包与 boot 演示
... package -DskipTests -q          # jar 194.3MB
$env:ACCESS_ENABLED='true'          # 演示态；缺省 false 则 fail-closed 负向
java -Dfile.encoding=UTF-8 -jar target\D74_AW_SA-1.0-SNAPSHOT.jar

# MySQL 一律长参形（短参 -tAc 被吞，S164 同源教训）；SQL 多值走 stdin：
& cmd.exe /c "mysql.exe --host=127.0.0.1 --user=root --password=*** --database=ai_db < seed.sql"
```

### 4.2 演示六阶段手序（脚本 `docs\temp_docs\D74\demo-http-r1.ps1`）

1. **seed 凭据**：`seed-principal-r1.sql`（DEMO-D74-R1-USER/ADMIN/DIS 三行，enabled/role/scopes 齐）——口令 sha256 由脚本外生成，表内零明文。
2. **起 boot**（ACCESS_ENABLED=true，等 `Started D74SpringAiApplication`）。
3. **按 S1→S8 打链**（每步 HTTP 转录 + 尾段 SQL 三层对账自动落 transcript）。
4. **收尾三连（必做）**：CIM 命令行核对停实例 → `LIKE 'DEMO-D74-R1%'` 清 draft/audit → 删凭据三行 → 复核 DB 回基线 3/26 + java 残留 0。

### 4.3 避坑清单（本轮新增死路）

- **Result 无 success 布尔位**：deny 判据用 `$.code`=denyCode(4030)；业务视图在 `$.data.*` 层级。
- **mockmvc standalone 必须 `.addFilters(...)`** 否则整体绕过身份层——身份件验收对象恰是身份层。
- **`-e "source file"` 在 mysql.exe 上 exit=1 且静默**：改 stdin 重定向。
- **PS 管道里 `Select-Object -First 1` 会污染 `$LASTEXITCODE`**：判定用输出内容匹配，不用 exit code。
- **同包同名注释文本会命中 grep 关键词**（「@SpringBootTest 6 件」全为注释）：注解甄别要按行首 `^\s*@` 复核。
- **filler 类并发测试禁 drive 业务端口**（D238）：会污染壳缓存淘汰序。

## 5. 证据索引

| 件 | 路径 |
| --- | --- |
| 基线全量转录 | `logs\D74\mvn-baseline-run01.log` |
| 终锚全量转录 | `logs\D74\mvn-final-anchor-run02.log` |
| boot 双态日志 | `logs\D74\boot-{default,demo}-run01.log(.err.log)` |
| 演示 HTTP 转录 | `docs\evidence\D74\r01\boot-demo-http-transcript.txt` |
| 合跑 surefire 快照 | `docs\evidence\D74\r01\r01-acceptance-merge-*.xml` |
| boot 关键行快照 | `docs\evidence\D74\r01\boot-*-key-lines.txt` |
| seed/演示脚本 | `docs\evidence\D74\r01\{seed-principal-r1.sql,demo-http-r1.ps1}`（temp_docs 原件保留） |
| 验收/身份测试件 | `D74\D74_AW_SA\src\test\java\com\zl\d74\wfentry\Workflow{StageAcceptance,IdentityPropagation}R1Test.java` |

## 6. 下一轮候选（D75）

装配位议题（D58/D59 遗留合流）/ PG 凭据制度化（env 注入源写进 setup 文档）/ D240 设备域闸裁决 / D205 裁尺 / 动态 addTool 真臂 / 预热窗口设计 / 对话侧 workflow 工具接缝（若用户要求需求②真接线）。

---

# R2 追加段 · 裁决落实的架构与评估增量（2026-12-27）

## R2-A. 架构面变化（三件，全部纯加法）

1. **错误可辨识性补层（D241）**：`GlobalExceptionHandler` 此前对 `WorkflowRun.ReplayMismatchException` 落全局兜底 5000（泛化 SYSTEM_ERROR），排障面无法区分「系统坏了」与「同一裁决重放到终态草稿」。新增专属分支映射 4090（`TICKET_DRAFT_CONFLICT` 既有码位，零码表扩张），恒 200 外层契约不变——错误语义分层从「路由族唯一 4xx 例外」扩为「重放冲突有独立业务码」。
2. **越权边界从「行为观察」升为「契约钉死」（D240/A-8）**：评估体系新增第 13 验收例，把 R01 实测的「越权设备号报单不拦」钉为**口径而非缺陷**——钉死面=引擎 AUTHZ 只负责 principal/scope 派生，设备号进 Prompt 文本不构成取数扩面（检索 query 三字段不含异权设备号＝副作用轴零扩面的直接证据）；第三方知 runId 亦不可读轨迹；裁决效果闭合在工单实体。若未来改判「应拦」，A-8 首红即回归信号。
3. **静默类缺陷的对账模式（Q13/G13 守卫）**：确立「漏扫可发现」双账面设计——恢复视野（三值点名 IN 清单）与对账视野（全表 status ∉ 九值词表）分别有断言，且合法行必须两账同时成立（防对账 SQL 恒非空假绿）。该模式可推广到一切「点名单据式扫描」场景（扫描面刻意窄＋对账面兜底可发现）。

## R2-B. 装配位与凭据口径（入线规 §5.8–5.10 的架构含义）

- 条件件装配位两形制（主业务 matchIfMissing=true＋关断键；旁路 matchIfMissing=false＋开启键）自此为线级统一口径；每种形制必须**单一关断位摘净**。开闸验证路径受 D235 约束：`SpringApplicationBuilder.properties()` 会被 yml 压制，boot 面开闸必须命令行 `--key=value`。
- PG 凭据制度化：`PG_VECTOR_PASSWORD` 进程 env 为权威注入源；文档/证据只写变量名与来源层级，禁明文；开启态缺凭据=fail-fast 显式报错（禁静默降级内存检索）；可达性结论只认证据（D242 教训：P0 静态预判「不可达」被 boot 实连推翻）。

## R2-C. setup 操作小节（演示环境复用路径）

1. 确认 PG 容器在线（本代实测 host=192.168.200.153 面）：`Test-NetConnection <host> -Port 5432`。
2. 注入凭据：会话内 `setx`/进程 env 设 `PG_VECTOR_PASSWORD`（值从本机受控渠道获取，**禁写入任何仓内文件**）；yml 占位 `${PG_VECTOR_PASSWORD:<本机默认>}` 的默认值层仅本机开发用，不入文档。
3. 演示键开闸（态B）：`java -jar target\D74_AW_SA-1.0-SNAPSHOT.jar --app.workflow.entry.access-enabled=true`（D235：必须命令行形，禁依赖 builder properties）。
4. fail-fast 验证（负形）：清空该 env 且开启检索装配时启动——断言启动/首用显式报错可归因到缺变量，而非静默走内存桩。
5. 凭据 seed 用后即清：演示行按 `DEMO-D74-R1-%` 前缀三删回基线 3/26（R01 口径），执行表守卫行按 `DEMO-D74-G13-` 前缀由守卫自清并核行数回基线。

## R2-D. 评估结论更新

- R1 的五需求映射结论全部维持；R2 增量为「待裁清零」——D74 代际在册待裁 14 项全部 CLOSED（除批文 DEFER 的 D60/M2/D75 三项），历史四册同轮核销（见结案账）。
- 终锚口径：R1 1248/0F/0E/23S ＋ R2 新增 4 例（A-8 1＋G13 3）＝预期 1252；实测数以 `logs\D74\mvn-r2-final-anchor-run01.txt` 与 r02 closeout 为准。
- M5 联动回归：D58=134/0F/0E/0S、D59=132/0F/0E/15skip（与 run-18 逐项一致，锚件零漂移）——两线改动未互相污染（跨线禁互洗纪律复核通过）。