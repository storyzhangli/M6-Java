# D74-R2 裁决结案账（全量待裁项核销册）

- 裁据：2026-12-27 用户批复「全走推荐」——针对同轮 assistant 交付的四组待裁清单（组一 D74-R1 新立待裁、组二 历史代际在册待裁、组三 形制与仓务、组四 two 线存量）逐项生效；组一#5 装配位口径、组二 ⑧devModeAllowed 升线规。
- 账的性质：本件是**合并结案账**，落 `docs\evidence\D74\r02\`。前代各册（D66/D70/D72/D73）原文**一字未动**——裁决生效面以本件为准，前代在册文本作过程存证保留（线规「证据只追加」口径）。
- 状态词：`CLOSED-按推荐`＝批文推荐案已落地或维持现状钉死；`CLOSED-事实超越`＝该待裁对象已被后续代际实际演进取代，无残留动作；`CLOSED-改道确认`＝定案记录中标注「需用户过目」的改道条，批文一并确认；`DEFER`＝批文明确延后至下轮/用户手工路径。

## 一、组一：D74-R1 新立待裁（14 项）

| # | 事项 | 推荐（=生效案） | 落点 | 状态 |
|---|---|---|---|---|
| 1 | D240 越权设备报单不拦（AUTHZ 只管 principal 派生） | 维持引擎契约现状＋A-8 钉死用例＋写入冻结契约说明 | `WorkflowStageAcceptanceR1Test#outOfScopeDeviceReportIsContained`（R01 后追加第 13 例，首跑 5 断言面全绿）；口径段入双文档 R2 段 | CLOSED-按推荐 |
| 2 | D241 ReplayMismatch 落全局兜底泛化 5000 | 专属 4090 分支（复用既有 `TICKET_DRAFT_CONFLICT`，零新增码表位） | `common/GlobalExceptionHandler` +`handleWorkflowReplayMismatch`（log.warn 不泄堆栈全量）；既有 5000 期待测试无冲突（ApprovalTicketHttpFlow 4/4 回归绿） | CLOSED-按推荐 |
| 3 | run 层幂等（同 runId 重复 submit 不新建链） | 接受现状（引擎按事件重放语义），登记不改动 | 双文档 R2 段边界条 | CLOSED-按推荐 |
| 4 | 对话侧 workflow 真接线 | D75 立轮（跨契约面，需当次任务书） | 线规 §5.9 装配位口径先行登记；D75 候选在册 | DEFER（批文=下轮立题） |
| 5 | 条件件装配位不统一 | 统一口径入线级 AGENTS.md（主业务件 matchIfMissing=true＋关断键；旁路件 matchIfMissing=false＋开启键；单一关断位；D235 defaultProperties 坑注记） | `E:\AI\project\AI-Learning-one\AGENTS.md` §5.9（2026-12-27 追加） | CLOSED-按推荐 |
| 6 | PG 凭据制度化 | setup 文档段只写变量名与来源层级（`PG_VECTOR_PASSWORD`＝进程 env 权威源），禁明文入文档；fail-fast 指引 | 线规 §5.8 追加；实践指南文档 R2 段 setup 小节 | CLOSED-按推荐 |
| 7 | 动态 addTool 活体臂（MCP 面） | D60 候选轮处置（属 M5 线议题） | 记忆账在册；本账不重复开动作 | DEFER（D60） |
| 8 | 首调用慢（模型/DB 预热窗口） | 定「首调用慢合法」口径，不引入预热线程 | 双文档 R2 段边界条 | CLOSED-按推荐 |
| 9 | A-55/M2 批跑 EOF 偶发 | M2 轮根治（跑批协议层），本代不修 | 记忆账在册 | DEFER（M2 轮） |
| 10 | Q13 词表外 status 静默漏扫（D70 B-11 转注） | 补对账守卫——**零主码改动**：mapper 既有 `selectAllStatuses` 对账面＋守卫测试 | 新增 `execution/ExecutionStateVocabularyGuardTest`（3 例：漏扫钉现状＋对账必抓／合法行双账对照防假绿／点名清单⊆词表源码层锁）。首跑 3/3 绿 | CLOSED-按推荐 |
| 11 | Q14 scanUnfinished 单条读失败整批中断 | 维持「不吞」（javadoc 已冻结），不改契约 | 无代码动作；本账记录 | CLOSED-按推荐 |
| 12 | 三词表并存（RecoveryDisposition/ResumeVerdict/RecoveryAction） | 保留，指南区分表已在册 | 无动作 | CLOSED-按推荐 |
| 13 | D68 Q1 MODEL_TIMEOUT 零重放 | 接受钉死（超时不自动重放=语义契约） | 双文档 R2 段 | CLOSED-按推荐 |
| 14 | 轨迹是否落库（D73 Q2 转注） | 暂不落库（复用 D70 表加列方案待真需求） | 无动作；D75 候选保留 | CLOSED-按推荐 |

**组一附注（D242）**：「PG 不可达」预判已被 boot 实证推翻（系统 env 在场＋153 在线），教训「可达性只认证据」已随 §5.8 入线规。

## 二、组二：历史代际在册待裁（四册）

### 2.1 D66 §8 十一条

| # | 事项 | 结案口径 | 状态 |
|---|---|---|---|
| ① | StageOutcome 另立不复用 NodeOutcome | 维持另立（线规禁改封闭枚举） | CLOSED-按推荐 |
| ② | 时序图 graph TD 形态 | 维持 | CLOSED-按推荐 |
| ③ | ChainIntent 与 TicketCategory 分离 | 维持分离 | CLOSED-按推荐 |
| ④ | 生产装配挂 Bean | D66 R2 增补轮（2026-12-19）已按备选落地（主链挂容器）——R1 推荐案被本代后续演进取代 | CLOSED-事实超越 |
| ⑤ | HTTP 面接入 | 同上，R2 增补轮已暴露只读端点 | CLOSED-事实超越 |
| ⑥ | 权威核验串接 | 维持不接（既有 `/api/rag/ask` 路径未变，D74 六阶段链自证三层对账） | CLOSED-按推荐 |
| ⑦ | 基线 4F/6S 不修 | 维持；D74 终锚口径重算时该批面已被后续代际全量覆盖 | CLOSED-事实超越 |
| ⑧ | devModeAllowed 配置化 | **不配置化升长期禁令**：dev-mode 放行语义禁成配置键，豁免逻辑只许测试路径——已登记线级 AGENTS.md §5.10 | CLOSED-按推荐＋升线规 |
| ⑨ | 归类四桶保留 | 保留（C-28/C-29/F-18 锁） | CLOSED-按推荐 |
| ⑩ | .gitattributes 补 D62–D66 | 批文扩至 D69–D74 统一点名批落地（见 2.5 与本账§四）；D62–D66 面维持登记 | CLOSED-按推荐（部分被 D69–D74 批覆盖） |
| ⑪ | 探针 out/ 与 classpath 件保留 | 保留（temp_docs 禁自动删口径一致） | CLOSED-按推荐 |

### 2.2 D70 §十 十二条（＋B-11/B-13 转注）

| # | 事项 | 结案口径 | 状态 |
|---|---|---|---|
| Q1 | 建表授权 | 已按推荐执行且被 D71/D72-R2/D73/D74 连用坐实（两张 one_ 表在册在用） | CLOSED-事实超越 |
| Q2 | S-1/S-2 保留 | 维持在册 | CLOSED-按推荐 |
| Q3 | 不接入主链 | D72-R2 已接主链（后续代际演进取代本待裁） | CLOSED-事实超越 |
| Q4 | 保留文件通道 | **批文记有异议登记**：用户批复时点名此条留观察，不删不改，后续代际如需去通道另行立题 | CLOSED-按推荐＋留观注记 |
| Q5 | 仅声明级注解 | 维持 | CLOSED-按推荐 |
| Q6 | 不改 .gitattributes | 本 R2 轮批文统一补 D69–D74 点名批（属批文新授权，非 D70 本条改道） | CLOSED-事实超越（授权面转移） |
| Q7 | 不 commit | 验收通过，commit 授权成立→R2 收尾逐线单 commit（不 push） | CLOSED-按推荐（本账生效） |
| Q8 | ErrorSummary.restore 保留 | 维持 | CLOSED-按推荐 |
| Q9 | 桥接件方案 | 维持（D73 Q3 空壳桥件同题结案，见 2.4） | CLOSED-按推荐 |
| Q10 | 紧凑构造器校验登记 | 维持登记态 | CLOSED-按推荐 |
| Q11 | F-2 补前代 equals | 不补（前代冻结件不动，线规） | CLOSED-按推荐 |
| Q12 | DDL 注释去名 | **批文记有异议登记**：用户点名此条，维持「注释含代际名」现状不改（改名属文档面 churn，且历史注释是过程存证）；后续新 DDL 按线规 §6.1 不带代际号 | CLOSED-按推荐＋留观注记 |
| B-11→Q13 | 词表外漏扫 | 守卫已落（见组一#10） | CLOSED |
| B-13→Q14 | 整批中断 | 维持不吞（见组一#11） | CLOSED |

### 2.3 D72 §十三＋定案记录八条

八条（Q1 新包落点／Q2 不接主链→R2 轮已接／Q3 Reason 枚举不扩·改道 DataAccessFailureKind／Q4 调度降级两层／Q5 零 MQ／Q6 26 条矩阵形态／Q7 真库零 DDL→R2 轮已建／Q8 不 commit→本账生效）全部结案。

**改道专过标记（批文点名）**：
- **Q3 改道确认**：`ExecutionRowUnavailableException.Reason` 保持 5 值，诊断分层用 `DataAccessFailureKind`——批文确认改道成立（理由自证：线规 §6.3 禁新增错误码位优先于原推荐）。
- **Q4 改道确认**：`@Scheduled` bean 降级为「动作本体＋默认关闭接线位」（`app.workflow-recovery-sweep.enabled=false`）——批文确认降级成立（防表演式交付）。
- 附带确认「三条口径变更」第 3 项（代际残留复核 0→1 行=ResumableFixtures 对 D71 盘上事实的引用）为在册事实非命名残留。

状态：Q1/Q3/Q4/Q5/Q6 CLOSED-按推荐（Q3/Q4 为 **CLOSED-改道确认**）；Q2/Q7 CLOSED-事实超越（R2 轮）；Q8 CLOSED-本账生效。

### 2.4 D73 §九 六条

| # | 事项 | 结案口径 | 状态 |
|---|---|---|---|
| Q1 | R2 接线单独授权 | R2/R3 轮已执行（新包＋开关＋真库实证在册） | CLOSED-事实超越 |
| Q2 | 轨迹落库 | 按推荐「接线轮评估复用」→ 最终 R3 与 D74 均维持内存＋留痕不落库（=组一#14） | CLOSED-按推荐 |
| Q3 | **同名空壳桥件双件并存** | 按推荐**保留骨架态**（G-14 已钉；§三在册事实），不改名 | CLOSED-按推荐（批文点名条） |
| Q4 | MAX_LENGTH 等式断言 | 接线轮已现读现算（R2 轮执行） | CLOSED-事实超越 |
| Q5 | 真库开关名与前缀 | 接线轮现读现算（未沿用 D72 值） | CLOSED-事实超越 |
| Q6 | 计算节点纳入轨迹 | 维持「待排障需求」，未扩 TracedStep | CLOSED-按推荐 |

## 三、组三：形制与仓务

| 事项 | 批文 | 落地 | 状态 |
|---|---|---|---|
| M6 仓 .gitattributes D69–D74 点名批 | 照 D58/D68 批形制：点名＋check-attr 逐件复验 | 追加 30 条（6 代×5 类），文件 200→240 行，追加块 CR=0；`git check-attr text` 复验 30/30 全 `unset`（-text 生效），eol 面 `unspecified` 为 -text 正常语义。D72 夹具目录按盘上实名 `d71-table-fixtures` 点名 | CLOSED |
| 逐线 commit（批文=验收通过，授权成立） | M6 one 线／M5／two 线各一笔，**不 push** | 见本账 §五执行记录 | 本轮执行 |

## 四、组四：two 线存量（登记不执行）

| 事项 | 批文口径 | 状态 |
|---|---|---|
| DISABLED 真臂 | 下轮立题（R01 册候选） | DEFER（登记） |
| 开闸 soak | commit 后另议，本轮不跑 | DEFER（登记） |
| 装配位口径 | 并入组一#5 线规统一口径（线规为 one 线文件；two 线同名 D74 禁互洗，其线级登记待该线自有 AGENTS.md 立卷时引用） | CLOSED-按推荐（one 线面） |

## 五、执行记录（R2 实测）

- 代码改动（M6 one 线，D74_AW_SA）：`GlobalExceptionHandler.java`（+4090 分支）、`WorkflowStageAcceptanceR1Test.java`（+A-8，13 @Test）、`ExecutionStateVocabularyGuardTest.java`（新建 3 @Test）。合跑定点批 `mvn-r2-first-run02.txt`：20/20（含身份 4／HTTP 流 4／验收 13／守卫 3 中的目标面）0F 0E；首轮编译红一次=A-8 误引 `wftrace.WfTraceRegistry`/`WfTraceAuditLedger`，按盘上真名（`wftrace.assembly.WfTraceRegistry`／`wftrace.audit.SecurityAuditLedger`，且构造实为 2 参）修正——归因：凭注记记忆未先读构造签名。
- 代码改动（M5 线）：`D58/.../McpPathPrimitiveGuardTest.java`（D205 扩尺：七→八模式＋EXEMPT8 行级手术刀豁免＋豁免计数双向锁＋尺⑥负形回归，5→6 例）、`D59/.../McpClientRoundTripTest.java`（D236 落盘→只读比对：内存自洽＋r01 锚件在册性＋四稳定键等值，漂移键 excluded）。实测：D58 全量 134/0F/0E/0S（`m5-d58-full-run01.txt`）；D59 全量 132/0F/0E/15skip（`m5-d59-full-run01.txt`，**与 run-18 终锚逐项一致**）；锚件 `git status` 零漂移。
- 线规登记：`AI-Learning-one\AGENTS.md` §5 追加第 8/9/10 条（PG 凭据、装配位形制、devModeAllowed 禁令），纯追加无改写。
- M6 终锚：r02 全量批跑见 `logs\D74\mvn-r2-final-anchor-run01.txt`（结果数入 closeout，本账不预填）。
- **执行事故披露（过程存证）**：.gitattributes 首次追加时脚本漏接原文件字节，致 200 行在册文件被覆盖为 40 行块；因该件在 HEAD 无未提交改动，立即 `git checkout -- .gitattributes` 恢复（回采 16,419B/200 行），随后以「原字节+块」正确重写并复验。全程未入库、未影响其他件；教训：追加既有文件必须先读全字节再拼接，写后立即核字节数增量。

## 六、残余在册（非待裁，仅口径备忘）

以下不因批文产生新动作，登记为长期在册事实：run 层幂等现状（组一#3）／首调用慢合法（组一#8）／MODEL_TIMEOUT 零重放（组一#13）／三词表并存（组一#12）／Q4、Q12 留观注记（2.2）／D60 与 M2 与 D75 候选（DEFER 项）。temp_docs（D74 三件＋历代）全部保留未删，交用户处置。
