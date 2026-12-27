# D74-R2 closeout（裁决落实轮收工对账）

日期：2026-12-27（周日）｜裁据：用户批文「全走推荐」（四组待裁清单，2026-12-27 轮）
性质：R1 收工（记忆账 p1_AWwlW7Ae6s8）之后的批文执行轮。全量核销见同目录 `D74-r2-closing-register.md`。

## 1. 代码改动（本批全部，porcelain 对账）

| 仓 | 文件 | 内容 |
|---|---|---|
| M6 one | `D74/D74_AW_SA/src/main/java/com/zl/d74/common/GlobalExceptionHandler.java` | D241：ReplayMismatch→4090 专属分支（零新增码表位） |
| M6 one | `D74/D74_AW_SA/src/test/java/com/zl/d74/wfentry/WorkflowStageAcceptanceR1Test.java` | D240：A-8 钉死用例（12→13 例）＋assertFalse import |
| M6 one | `D74/D74_AW_SA/src/test/java/com/zl/d74/execution/ExecutionStateVocabularyGuardTest.java` | Q13：新建对账守卫（3 例） |
| M6 one | `.gitattributes` | 组三：D69–D74 点名批 30 条（200→240 行，check-attr 30/30 unset） |
| M6 one | `docs/proj_docs/D74/` 双文档 | R2 追加段（doc1 12,380→17,544B；doc2 9,446→13,273B；均 LF/CR=0/UTF-8 无 BOM） |
| M6 one | `docs/evidence/D74/r02/` | 结案账＋本件＋manifest |
| M5 | `D58/D58_MCP_RPTB/src/test/java/com/zl/d58/mcp/McpPathPrimitiveGuardTest.java` | D205：FS 八模式扩尺＋EXEMPT8 行级豁免双向锁＋尺⑥负形（5→6 例） |
| M5 | `D59/D59_MCP_CI/src/test/java/com/zl/d59/mcp/McpClientRoundTripTest.java` | D236：negotiationEvidenceDump→Compare（只读比对，锚件零写） |
| 线规 | `E:\AI\project\AI-Learning-one\AGENTS.md`（仓外） | §5.8 PG 凭据／§5.9 装配位形制／§5.10 dev-mode 禁令（纯追加） |

## 2. 验证（三态如实）

| 批 | 结果 | 证据 |
|---|---|---|
| R2 定点合跑（4 件） | **PASS 20/20**（首跑 1 次编译红=误引 Registry/Ledger 名与 arity，修正复跑；D241 无既有测试期待改道红） | `logs\D74\mvn-r2-first-run01.txt`（FAIL 轮留档）／`mvn-r2-first-run02.txt` |
| **M6 R2 终锚**（D74_AW_SA 全量） | **PASS 1252/0F/0E/23S**＝R1 1248＋A-8 1＋G13 3 逐项对账成立；surefire XML 105 件现算同值 | `logs\D74\mvn-r2-final-anchor-run01.txt` |
| M5 D58 全量 | **PASS 134/0F/0E/0S**（扩尺后计数账自洽） | `logs\D74\m5-d58-full-run01.txt` |
| M5 D59 全量 | **PASS 132/0F/0E/15skip＝run-18 终锚逐项一致**；r01 锚件 `git status` 零漂移 | `logs\D74\m5-d59-full-run01.txt` |
| DB 对账 | `one_ticket_draft=3 / one_ticket_approval_audit=26 / one_workflow_execution=0`（G13 前缀残留=0，守卫 AfterAll 行数回基线断言在跑批内生效） | 本轮 mysql 现查输出（转录见 §5） |
| boot 面超时臂 | **NOT RUN**（沿 R1 口径，范围外） | — |

## 3. commit 执行记录（批文=验收通过，逐线一笔，不 push）

| 仓 | 批文锚 | 实测基线锚 | commit | 说明 |
|---|---|---|---|---|
| M6 one | f15bb53 | **4b7521f**（用户已手commit「D74 项目迭代 R1」含 R01 存量） | R2 单 commit 于 4b7521f 上追加（hash 见本件末尾追记） | porcelain 7→0 |
| M5 | 4ac97be | **e871af1**（D63 R1；D59-R02 存量已在用户前笔入库） | R2 单 commit（D58/D59 两件） | porcelain 2→0 |
| two M6-Java-ds | ef735a2 | **007c298**（用户已手commit「D74 项目迭代」；porcelain=0） | **不适用**——本批 two 线零改动（组四仅登记），无 commit 对象 | — |

## 4. 遗留与后续（R2 后终态）

- DEFER 三项：D75 对话 workflow 真接线／D60 动态 addTool 活体臂／M2 轮批跑 EOF 根治；two 线 DISABLED 真臂＋soak 已登记。
- 留观两项：D70 Q4（文件通道）／Q12（DDL 注释代际名）——不删不改，立题再裁。
- temp_docs 全部保留未删（D74 三件 R01 过程件＋历代），交用户处置。

## 5. 过程转录指针

跑批日志六件：`logs\D74\mvn-r2-first-run01.txt`／`mvn-r2-first-run02.txt`／`mvn-r2-final-anchor-run01.txt`／`m5-d58-full-run01.txt`／`m5-d59-full-run01.txt`／`m5-d59-neg-run01.txt`（全留）。
事故披露（.gitattributes 覆盖→checkout 恢复→正确重写）全文在结案账 §五第 4 条。

## 6. commit hash 追记（amend 收编）

- M6 one 线 R2＝本笔（1b04ce7 经 amend 后 tip，见 git log）；M5 R2＝13b7470；two 线无对象（007c298）。
