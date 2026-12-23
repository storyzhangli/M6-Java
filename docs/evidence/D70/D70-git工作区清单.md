# D70 git 工作区清单（本轮改动面自证）

采集时间：2026-12-23  
命令口径（一律带 `-C E:\AI\project\AI-Learning-one\M6-Java` ＋ `-c core.quotepath=false`，PowerShell 7）：

```powershell
git -C $g -c core.quotepath=false rev-parse --short HEAD
git -C $g -c core.quotepath=false status --porcelain=v1 -uall
git -C $g -c core.quotepath=false diff --numstat
git -C $g check-attr text eol -- <样本路径>
```

## 一、基线与提交状态

| 项 | 实测值 |
| --- | --- |
| HEAD | `f042b29`（`D70 项目基础骨架 R2`） |
| 分支 | `master` |
| 本轮是否 commit | **否**（Q7 未授权，沿用历轮由用户自行提交的约定） |
| 本轮是否 push | **否** |
| porcelain 行数 | 采集时点 40（` M` 5 件 ＋ `??` 35 件）；本轮文档与证据件全部落盘后复测 **47**（新增 7 件证据＋2 件交付文档），两数差异即「采集先后」，非改动丢失 |
| 采集时附带告警 | `warning: in the working copy of '...application.yml', LF will be replaced by CRLF the next time Git touches it` |

## 二、修改件（5 件，全部在授权面内）

| 状态 | 路径 | numstat（＋/−） | 改动性质 | 归属 |
| --- | --- | --- | --- | --- |
| M | `D70/D70_AW_ERAPS/src/main/java/com/zl/d70/statemachine/ErrorSummary.java` | 58／0 | 纯新增 `restore(...)` 静态回建入口＋javadoc，既有 7 访问器与常量零改动 | Q8 待裁（本代唯一前代 main 件） |
| M | `D70/D70_AW_ERAPS/src/main/resources/application.yml` | 21／0 | 在 `app:` 下追加 `workflow-execution` 子段四键，不改任何既有键 | 本代配置面 |
| M | `D70/D70_AW_ERAPS/src/test/java/com/zl/d70/flow/ApprovalFlowSourceScan.java` | 1／1 | S-1 骨架缺陷修复（测试根路径） | Q2 待裁 |
| M | `D70/D70_AW_ERAPS/src/test/java/com/zl/d70/flow/ApprovalFlowEndToEndTest.java` | 5／2 | S-2 断言还原（两处改走测试侧桥接件）＋补失败消息 | Q2／Q9 待裁 |
| M | `D70/D70_AW_ERAPS/src/test/java/com/zl/d70/flow/ApprovalSuspendTest.java` | 1／1 | S-2 断言还原（一处改走桥接件） | Q2／Q9 待裁 |

结论：**除上表 5 件，前代任何源码／资源／测试文件未被触碰**（`git diff` 面即全部）。

## 三、新增件（35 件）

| 分类 | 件数 | 路径前缀 |
| --- | --- | --- |
| main 持久化与恢复层 `com.zl.d70.execution` | 13 | `src/main/java/com/zl/d70/execution/` |
| main 真库通道 `execution.db` | 5 | `src/main/java/com/zl/d70/execution/db/` |
| main 文件通道 `execution.journal` | 1 | `src/main/java/com/zl/d70/execution/journal/` |
| 建表脚本 | 1 | `src/main/resources/db/schema-one-workflow-execution.sql` |
| 测试侧桥接件（S-2） | 1 | `src/test/java/com/zl/d70/approval/flow/ApprovalSuspensionProbe.java` |
| 测试类 | 10 | `src/test/java/com/zl/d70/execution/*Test.java` |
| 测试支撑件 | 2 | `src/test/java/com/zl/d70/execution/{ExecutionFixtures,ExecutionSourceScan}.java` |
| 证据件 | 2 | `docs/evidence/D70/{D70-恢复演示输出.txt,D70-测试汇总.md}` |
| 合计 | **35** | — |

注：`?? docs/evidence/D70/` 目录内其余证据件与 `docs\proj_docs\D70` 两份交付文档在本清单采集后追加，同样属未跟踪状态；`docs\temp_docs\`、`logs\` 被 `M6-Java\.gitignore`（命中 `/docs/temp_docs/`、`/logs/*`）忽略，不出现于 porcelain。

## 四、换行规则实查（`git check-attr`）

| 样本 | text | eol | 判定 |
| --- | --- | --- | --- |
| `.../execution/ExecutionRow.java` | set | lf | 新 java 件受点名规则保护 ✓ |
| `.../resources/db/schema-one-workflow-execution.sql` | unspecified | unspecified | 仓库既有未覆盖面（`.gitattributes` L66／L193 已自认），与前代同类 sql 件行为一致 |
| `D70_AW_ERAPS/pom.xml` | unspecified | unspecified | 同上，本代未改 POM |
| `.../resources/application.yml` | unspecified | unspecified | 同上，且实测已出现 CRLF 归一告警（见 §二末行） |
| `docs/evidence/D70/D70-测试汇总.md` | unset | unset | `docs/**` 显式不做文本处理，与历轮证据件一致 |

本代全部自建件（35 件）落盘后逐件回读：CR 数均为 0、无 BOM、UTF-8（度量见 `D70-迭代台账.md` §三）。

## 五、越界自查

| 默认禁止项 | 本轮实测 |
| --- | --- |
| `git push`／创建 commit／改写历史 | 未执行（porcelain 与 HEAD 可复核） |
| 修改未授权文件 | 未发现（§二仅 5 件，均可对到 Q2／Q8／配置面） |
| 改 `pom.xml`、增依赖、升版本 | 未改（porcelain 无 POM 条目） |
| 变更公共接口／数据库结构／冻结契约／封闭枚举 | 未变更；建表脚本仅落盘未执行（V-10 `NOT RUN`） |
| 删除用户文件或历史证据 | 未删除；`temp_docs`／`logs`／前代证据件全部保留 |
| 上传源码／配置／日志到外部服务 | 未发生 |
| 明文密钥入代码／文档／日志 | 探针凭据只读环境变量；本清单不含任何口令值 |

## 六、R1.2 追加（授权轮：建表与真库面）

- 采集时点：2026-12-23 R1.2 收工前；命令 `git -C E:\AI\project\AI-Learning-one\M6-Java -c core.quotepath=false status --porcelain -uall`
- 总量：**52 行（5 M ＋ 47 ??）**，全部落在 D70 面（含 D70 的行＝52）；较 R1 采集时点的 47 行增 5 件＝真库用例件 1 ＋ 证据件 4（`D70-真库建表与列面实证.md`／`D70-真库恢复演示输出.txt`／两份用例原始报告 XML）
- HEAD 仍为 `f042b29 D70 项目基础骨架 R2`；**本轮仍未 commit、未 push**（Q7 未授权）
- `git diff --numstat` 与 R1 完全一致，无新增修改件：`ErrorSummary.java 58/0`／`application.yml 21/0`／`ApprovalFlowEndToEndTest.java 5/2`／`ApprovalFlowSourceScan.java 1/1`／`ApprovalSuspendTest.java 1/1`
  （R1.2 对 `MybatisExecutionRowGateway.java`、`ExecutionSqlShapeGuardTest.java` 的改动是注释文本，两件都在未跟踪的新件里，不进 numstat）
- `temp_docs`／`logs` 命中仍为 0（`/docs/temp_docs/`、`/logs/*` 生效），故建表转写、演示转写与日志不在 porcelain 面内，改由证据件留痕
- 越界自查（R1.2 增量）：本轮对数据库执行了 DDL 与写入，授权来源为用户本轮明确指令「授权建表补真库面（Q1＋G-6）」；只操作两张获批表；探针带「语句点名未获批对象即拒绝执行」的闸（`D70DbApply#namedTables`）；另线副本表与既有 6 张 `one_*` 表零读写零改结构；演示数据按 `DEMO-D70-%` 清理并前后直查对账归零