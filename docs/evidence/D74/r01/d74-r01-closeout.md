# D74-R01 收工对账（2026-12-27）

## 终锚尺

- 首跑基线（run01）：1232 / 2F / 0E / 23S（双红 D237/D238 已清算）
- **终锚（run02）**：**1248 / 0F / 0E / 23S / 104 类 XML**（=1232+16 新例，算术吻合；surefire 现算与转录汇总行双口径一致）
- 新增测试类：`WorkflowStageAcceptanceR1Test` 12 例 + `WorkflowIdentityPropagationR1Test` 4 例；单跑、合跑、终锚三轮全绿
- 既有件零重跑纪律=其代码/用例本轮未动（除 D237/D238 两处已登记清算）

## 登记册增量

| 编号 | 事项 | 状态 |
| --- | --- | --- |
| D237 | ExecutionSqlShapeGuard 预写 DEMO-D74 期待 vs 骨架 SQL 缺段 | 已修（回滚段注释追加，D73 历史行保留） |
| D238 | CC-03 filler driveAllPorts 污染壳缓存淘汰序 | 已修（filler 只 begin/finish；D73 同缺陷对照实证） |
| D239 | 手搭 MyBatis 工厂 mapper 未经 SqlSessionTemplate→异常翻译缺失→DUPLICATE 分支假 BACKEND_FAIL | 已修（两 R1 件同修；教训=切片测试与生产翻译面同构） |
| D240 | workflow 链 AUTHZ 不拦越权设备报单（S7 实测 DEV-OTHER→AWAITING） | OPEN 待裁（引擎契约，设计口径=报≠操作） |
| D241 | ReplayMismatchException 落 GlobalExceptionHandler 泛化「系统繁忙」文案 | OPEN 登记不改（用户纪律=保留现有异常处理实现；三账正确） |
| D242 | P0 判「PG 不可达」被 boot 实测推翻（PG_VECTOR_PASSWORD 系统 env 在场、153 在线、pool 真连接） | 已清算为口径修正（可达性只认证据） |
| S163 | cmd 壳内 `-Dtest='A,B'` 单引号原样透传→须无引号形 | 教训在册 |
| S164 | 真库列名 `draft_status`（非 status）；mysql 短参 -tAc 被吞→长参形 | 教训在册 |
| S165 | mysql `-e "source f.sql"` exit=1 静默→stdin 重定向通道 | 教训在册 |
| S166 | Select-Object -First 截断管道污染 $LASTEXITCODE→输出内容判定 | 教训在册 |
| S167 | 「@SpringBootTest 命中 6 件」全为注释文本——注解甄别按行首正则复核 | 教训在册 |

## 五需求 DoD 对表

1. 生产装配真委派零第二通道：**PASS**（端口=ServiceBackedWorkflowPorts 既有委派 + 守卫扫描；MCP 面继承在场）
2. 对话链路接入在场验证：**PASS（口径=D74 语境验收对象）**——McpToolTurnRouter 挂点继承在场；对话侧 0 引用 workflow=设计现状登记（收紧需授权）
3. 真实生产 E2E：**PASS**（boot 真进程六阶段 HTTP 全链 + 真 PG 检索命中 + 真 MySQL 三层对账；转录在册）
4. 异常场景四类：**容器面 PASS（12 例）**；超时臂 boot 面 NOT RUN 如实申报
5. 身份宿主侧绑定：**PASS**（ID-1..4 + boot S1/S3C；伪造位整包忽略 + deny 先于链）

## 交付物清单

- 代码：2 测试件（16 例）+ 3 处已登记修正（schema SQL / CC-03 / ApprovalSuspendTest import）+ 1 处主码注释对账（ServiceBackedWorkflowPorts javadoc）
- 文档：`proj_docs\D74\D74-Workflow阶段验收与六阶段演示全量记录.md`（12380B）/ `D74-Workflowv6架构与评估报告.md`（9446B），LF/UTF-8 无 BOM 已验
- 当日交付物三件：Workflow v6 里程碑（报告 §1）/ 演示脚本（temp_docs+evidence 双份）/ 架构与评估报告 ✓
- evidence：11 件（双 XML 快照×3 轮、双态 boot 关键行、HTTP 转录、seed/脚本、本对账）
- temp_docs（保留不删）：seed-principal-r1.sql / demo-http-r1.ps1 / boot-demo-http-transcript.txt

## 系统终态

- DB：draft=3 / audit=26 / DEMO 凭据=0（基线复原，清理带 WHERE LIKE 前缀）
- 进程：D74 java 残留=0（CIM 命令行核对后停）
- Git：HEAD=f15bb53 零移动，**未 commit**（纪律）；porcelain 见下
- 8080：已释放

## porcelain 终采

（同目录 `d74-r01-porcelain.txt` 快照为准；全部应为白名单内：2 新测试件 + 3 修改码件 + 1 javadoc 件 + docs/logs/temp 目录外不入库件）
