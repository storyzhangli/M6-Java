# D71 git 工作区清单（本代收工时点）

取数命令：`git -C E:\AI\project\AI-Learning-one\M6-Java -c core.quotepath=false status --porcelain -uall`  
取数时间：2026-12-24（本机），全量回归 b17 之后。  
本代**未执行** `git add`／`git commit`／`git push`（线规 §2.2 默认禁止，用户未授权）。

## 一、修改（`M`，6 项，均属授权范围内的骨架修复）

```
 M D71/D71_AW_WESABSC/src/main/java/com/zl/d71/mainchain/route/BranchRouter.java
 M D71/D71_AW_WESABSC/src/main/java/com/zl/d71/workflow/DeviceIssueWorkflow.java
 M D71/D71_AW_WESABSC/src/main/resources/db/schema-one-workflow-execution.sql
 M D71/D71_AW_WESABSC/src/test/java/com/zl/d71/flow/ApprovalFlowEndToEndTest.java
 M D71/D71_AW_WESABSC/src/test/java/com/zl/d71/flow/ApprovalFlowGuardTest.java
 M D71/D71_AW_WESABSC/src/test/java/com/zl/d71/flow/ApprovalSuspendTest.java
```

| 文件 | 缺陷号 | 改动摘要 | 是否改变业务语义 |
| --- | --- | --- | --- |
| `BranchRouter.java` | S-4 | 链在分类前中止时空粗轴归一为 `UNKNOWN` | 否（原路径必抛 NPE，无既有可观测行为被替换） |
| `DeviceIssueWorkflow.java` | S-5 | 幂等复用实例时整段短路返回；`newRun` 改回 `Launch` 句柄 | 否（原路径在终态重放时抛异常） |
| `schema-one-workflow-execution.sql` | S-3 | 注释 `DEMO-D70-`→`DEMO-D71-`（3 行） | 否（纯注释，零 DDL 变化） |
| `ApprovalFlowEndToEndTest.java` | S-1 | ＋1 行显式单类型导入 | 否（恢复被静默清零的断言） |
| `ApprovalSuspendTest.java` | S-1 | ＋1 行显式单类型导入 | 否 |
| `ApprovalFlowGuardTest.java` | S-2 | 尺 10→11 ＋两条空壳件断言 | 否（收紧而非放宽守卫） |

## 二、新增（`??`，26 项）

```
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/CriterionVerdict.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/EvalCase.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/EvalCaseResult.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/EvalExpectation.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/EvalInputs.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/EvalObservation.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/EvalScenario.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/EvalScorecard.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/EvalScript.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/SuccessCriteriaEvaluator.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/SuccessCriterion.java
?? D71/D71_AW_WESABSC/src/main/java/com/zl/d71/eval/WorkflowEvalDataset.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/EvalBranchExecutors.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/EvalChainPorts.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/EvalPrincipals.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/EvalWorkflowPorts.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/WorkflowEvalCriteriaTest.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/WorkflowEvalDatasetTest.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/WorkflowEvalReplay.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/WorkflowEvalReplayTest.java
?? D71/D71_AW_WESABSC/src/test/java/com/zl/d71/eval/WorkflowEvalReportTest.java
?? docs/evidence/D71/D71-workflow-eval-case-ledger.md
?? docs/evidence/D71/D71-workflow-eval-coverage-matrix.md
?? docs/evidence/D71/D71-workflow-eval-dataset.jsonl
?? docs/evidence/D71/D71-workflow-eval-dataset.md
?? docs/evidence/D71/D71-workflow-eval-first-round.md
```

## 三、不在清单内的本代文件（被 git 忽略）

`docs\temp_docs\D71\`（扫描留痕、迭代任务书）、`docs\evidence\D71\` 中后写的台账／git 清单／裁决／偏差收敛四件、`logs\D71\`（17 份 mvn 日志）——沿本线既有 `.gitignore` 口径，临时件与日志不入版本面，但**保留在盘上**交用户处置。

## 四、越界自检

- 未出现本代授权范围外的文件改动：清单内 6 项修改全部对应 S-1～S-5 在册缺陷。
- 未删除、未改名、未移动任何用户既有文件；`ApprovalSuspensionProbe.java` 保持用户注释后的原样。
- 未改 `pom.xml`、未增依赖、未改数据库结构与数据（两张 `one_workflow_execution*` 表本代零访问）。
- 未把口令、Token、身份原值写入交付件（导出件断言 `!contains("u-owner")` 由 `WorkflowEvalReportTest` EV-31 强制）。
