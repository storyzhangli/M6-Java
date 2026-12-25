# D72 git 工作区清单

工作区根：``E:\AI\project\AI-Learning-one\M6-Java``
当前 ``HEAD``：da6b59f D72 项目基础骨架 R1
本代**未创建 commit、未 push**（按线规 2.2 与前代同口径，交由用户验收后自行提交）。

## 一、``git status --porcelain`` 原样输出

```
 M D72/D72_AW_RAIR/src/main/resources/application.yml
 M D72/D72_AW_RAIR/src/main/resources/db/schema-one-workflow-execution.sql
 M D72/D72_AW_RAIR/src/test/java/com/zl/d72/approval/flow/ApprovalSuspensionProbe.java
?? D72/D72_AW_RAIR/src/main/java/com/zl/d72/resumable/
?? D72/D72_AW_RAIR/src/test/java/com/zl/d72/resumable/
?? docs/evidence/D72/
```

条目计 **5 项**：3 处既有件修改（``M``）＋ 2 个新增包目录（``??``）。
两个 ``??`` 目录展开后的文件数：main 侧 12 件、test 侧 8 件，合计 **20 件新增**
（main 12 ＋ test 7 个 ``*Test`` 类 ＋ 1 个夹具件）。

## 二、修改既有件（三处，均为代际残留与配置接线）

```
 D72/D72_AW_RAIR/src/main/resources/application.yml                 | 7 +++++++
 .../src/main/resources/db/schema-one-workflow-execution.sql        | 6 +++---
 .../java/com/zl/d72/approval/flow/ApprovalSuspensionProbe.java     | 4 ++--
 3 files changed, 12 insertions(+), 5 deletions(-)
```

| 文件 | 改动 | 是否触碰契约 |
| --- | --- | --- |
| ``src/main/resources/db/schema-one-workflow-execution.sql`` | 3 处注释 ``DEMO-D71-`` → ``DEMO-D72-`` | 否（零 DDL，仅注释） |
| ``src/test/java/com/zl/d72/approval/flow/ApprovalSuspensionProbe.java`` | 2 处包名注释 d71 → d72 | 否（仅注释） |
| ``src/main/resources/application.yml`` | ``app:`` 下新增 ``workflow-recovery-sweep`` 段 7 行 | 否（默认 ``enabled: false``） |

## 三、新增文件逐件列出（含字节与行数）

| `main/java/com/zl/d72/resumable/DataAccessFailureKind.java` | 4931 B | 111 行 |
| `main/java/com/zl/d72/resumable/FaultHandlingCatalogue.java` | 8758 B | 177 行 |
| `main/java/com/zl/d72/resumable/IdempotencyKeyAudit.java` | 9548 B | 186 行 |
| `main/java/com/zl/d72/resumable/IdempotencyRegressionMatrix.java` | 17177 B | 330 行 |
| `main/java/com/zl/d72/resumable/RecoverableNode.java` | 6040 B | 121 行 |
| `main/java/com/zl/d72/resumable/RecoverableNodeCatalog.java` | 7900 B | 172 行 |
| `main/java/com/zl/d72/resumable/RecoverySweepConfiguration.java` | 3416 B | 68 行 |
| `main/java/com/zl/d72/resumable/RecoverySweepRunner.java` | 6350 B | 140 行 |
| `main/java/com/zl/d72/resumable/ResumeAdvisor.java` | 8743 B | 164 行 |
| `main/java/com/zl/d72/resumable/ResumeContext.java` | 2708 B | 49 行 |
| `main/java/com/zl/d72/resumable/ResumeDecision.java` | 6058 B | 126 行 |
| `main/java/com/zl/d72/resumable/ResumeVerdict.java` | 5391 B | 106 行 |
| `test/java/com/zl/d72/resumable/FaultHandlingCatalogueTest.java` | 4311 B | 93 行 |
| `test/java/com/zl/d72/resumable/IdempotencyKeyAuditTest.java` | 4240 B | 87 行 |
| `test/java/com/zl/d72/resumable/IdempotencyRegressionMatrixTest.java` | 5858 B | 118 行 |
| `test/java/com/zl/d72/resumable/RecoverableNodeCatalogTest.java` | 6884 B | 124 行 |
| `test/java/com/zl/d72/resumable/RecoveryFaultRegressionTest.java` | 27127 B | 419 行 |
| `test/java/com/zl/d72/resumable/RecoverySweepRunnerTest.java` | 8294 B | 139 行 |
| `test/java/com/zl/d72/resumable/ResumableFixtures.java` | 8510 B | 210 行 |
| `test/java/com/zl/d72/resumable/ResumeAdvisorTest.java` | 9003 B | 184 行 |

## 四、代际残留复核

```powershell
Get-ChildItem <D72>\src -Recurse -File -Include *.java,*.yml,*.sql,*.json,*.xml -Force |
  Select-String -Pattern 'd71|D71'
```

实测 **1 行**：``src/test/java/com/zl/d72/resumable/ResumableFixtures.java:26``，
内容为「这是 D71 已登记的盘上事实」——属对前代事实的**引用**，非命名／前缀残留
（同仓 ``D70`` 字面命中 10 行，形制一致）。命名类残留（包名、``DEMO-`` 前缀、目录名）实测 **0 行**。

## 五、日志留痕

| 日志件 | 体量 |
| --- | --- |
| `d72-b1-baseline-test.txt` | 390.7 KB |
| `d72-b10-full-test.txt` | 390.3 KB |
| `d72-b2-compile.txt` | 4.7 KB |
| `d72-b3-compile.txt` | 2.4 KB |
| `d72-b5-test-compile.txt` | 5.3 KB |
| `d72-b6-test-compile.txt` | 2.7 KB |
| `d72-b7-resumable-test.txt` | 22.3 KB |
| `d72-b9-resumable-test.txt` | 4.4 KB |
| `d78-b8-resumable-test.txt` | 9.9 KB |

按线规，``logs\D72``／``docs\temp_docs\D72``／``docs\evidence\D72`` 内任何文件**不自动删除**，交由用户处置。