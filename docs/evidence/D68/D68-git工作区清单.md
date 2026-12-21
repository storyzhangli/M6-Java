# D68 Git 工作区清单（收工复核 · 命令现采）

```powershell
git -C E:\AI\project\AI-Learning-one\M6-Java rev-parse --short HEAD
git -C <repo> log --oneline -6
git -C <repo> status --porcelain
git -C <repo> diff --name-only HEAD
git -C <repo> ls-files --others --exclude-standard
git -C <repo> check-ignore -v <path>
git -C <repo> check-attr text eol -- <path>
```

## 一、HEAD 与近期提交

HEAD = `ea75e80`（D68 项目基础骨架）。本代**未获 commit／push 授权**，全部改动留在工作区。

```text
ea75e80 D68 项目基础骨架
e162fa4 D67 项目迭代 R1
445989a D67 项目基础骨架
bef18f1 D66 项目迭代 R1
aabbbbe D66 项目基础骨架
a08df04 D65 项目迭代 R1
```

## 二、工作区状态（关键结论：零前代件改动）

| 命令 | 结果 | 含义 |
| --- | --- | --- |
| `git diff --name-only HEAD` | 1 行 | **未修改任何已跟踪文件**，即 471 个前代 main 件与 62 个前代 test 件原样 |
| `git status --porcelain` | 5 行 | 全部为未跟踪目录（新增件），无 M／D／R |

```text
 M .gitattributes
?? D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/
?? D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/
?? docs/evidence/D68/
?? docs/proj_docs/D68/
```

未跟踪明细（`git ls-files --others --exclude-standard`，共 41 行，以下为本代 recovery 面）：

```text
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/FailureBranchGraph.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/FailureClassifier.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/FailureFamily.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/FailureNature.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/FailureScript.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/FailureSignal.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/FailureSite.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryAction.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryBudget.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryDecision.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryLedger.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryPolicy.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryRunReport.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryRunner.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RetryOwnership.java
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/TerminationCause.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoveryBranchGraphTest.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoveryBudgetLedgerTest.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoveryCrossLayerTest.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoveryFaultInjectionTest.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoveryFixtures.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoveryLoopGuardTest.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoveryPolicyTableTest.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoverySourceScan.java
D68/D68_AW_FBRAT/src/test/java/com/zl/d68/recovery/RecoveryTerminationStateTest.java
docs/evidence/D68/surefire-recovery/TEST-com.zl.d68.recovery.RecoveryBranchGraphTest.xml
docs/evidence/D68/surefire-recovery/TEST-com.zl.d68.recovery.RecoveryBudgetLedgerTest.xml
docs/evidence/D68/surefire-recovery/TEST-com.zl.d68.recovery.RecoveryCrossLayerTest.xml
docs/evidence/D68/surefire-recovery/TEST-com.zl.d68.recovery.RecoveryFaultInjectionTest.xml
docs/evidence/D68/surefire-recovery/TEST-com.zl.d68.recovery.RecoveryLoopGuardTest.xml
docs/evidence/D68/surefire-recovery/TEST-com.zl.d68.recovery.RecoveryPolicyTableTest.xml
docs/evidence/D68/surefire-recovery/TEST-com.zl.d68.recovery.RecoveryTerminationStateTest.xml
```

`docs/temp_docs/D68` 与 `logs/D68` 不在未跟踪列表内，归因为前代既有忽略规则（现采）：

```text
.gitignore:40:/docs/temp_docs/	docs/temp_docs/D68/probe3-out.txt
.gitignore:41:/logs/*	logs/D68/d68-b0-baseline-full.txt
```

## 三、本代新增件逐件统计（16 主源 + 9 测试）

| 类型 | 文件 | 字节 | LF | CR | BOM | @Test |
| --- | --- | --- | --- | --- | --- | --- |
| main | `FailureBranchGraph.java` | 10912 | 231 | 0 | False | - |
| main | `FailureClassifier.java` | 14708 | 276 | 0 | False | - |
| main | `FailureFamily.java` | 3880 | 76 | 0 | False | - |
| main | `FailureNature.java` | 2111 | 50 | 0 | False | - |
| main | `FailureScript.java` | 2929 | 77 | 0 | False | - |
| main | `FailureSignal.java` | 4035 | 83 | 0 | False | - |
| main | `FailureSite.java` | 2794 | 60 | 0 | False | - |
| main | `RecoveryAction.java` | 3722 | 87 | 0 | False | - |
| main | `RecoveryBudget.java` | 2646 | 55 | 0 | False | - |
| main | `RecoveryDecision.java` | 5788 | 124 | 0 | False | - |
| main | `RecoveryLedger.java` | 13362 | 274 | 0 | False | - |
| main | `RecoveryPolicy.java` | 23952 | 435 | 0 | False | - |
| main | `RecoveryRunner.java` | 2094 | 54 | 0 | False | - |
| main | `RecoveryRunReport.java` | 3219 | 83 | 0 | False | - |
| main | `RetryOwnership.java` | 2076 | 49 | 0 | False | - |
| main | `TerminationCause.java` | 2172 | 51 | 0 | False | - |
| test | `RecoveryBranchGraphTest.java` | 9108 | 196 | 0 | False | 13 |
| test | `RecoveryBudgetLedgerTest.java` | 13879 | 252 | 0 | False | 14 |
| test | `RecoveryCrossLayerTest.java` | 10968 | 233 | 0 | False | 15 |
| test | `RecoveryFaultInjectionTest.java` | 14237 | 263 | 0 | False | 18 |
| test | `RecoveryFixtures.java` | 2145 | 53 | 0 | False | - |
| test | `RecoveryLoopGuardTest.java` | 14042 | 249 | 0 | False | 12 |
| test | `RecoveryPolicyTableTest.java` | 12742 | 259 | 0 | False | 17 |
| test | `RecoverySourceScan.java` | 3204 | 84 | 0 | False | - |
| test | `RecoveryTerminationStateTest.java` | 14865 | 277 | 0 | False | 15 |

合计：主源 16 件 100400 B；测试面 9 件 95190 B，@Test 声明 104 个（其中 7 个测试类 104 项＋2 个支撑类 0 项）。全部 LF／CR=0／无 BOM，与同目录前代件一致。

## 四、行尾属性实测（未点名 D68，沿用仓库级规则）

```text
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryPolicy.java: text: set
D68/D68_AW_FBRAT/src/main/java/com/zl/d68/recovery/RecoveryPolicy.java: eol: lf
docs/proj_docs/D68/x.md: text: unset
docs/proj_docs/D68/x.md: eol: unset
```

即：Java 源码受 `text eol=lf` 约束（入库会归一为 LF），而 `docs/proj_docs/D68/*.md` 为 `text: unset`——
文档不受归一约束，因此本代落盘一律自证 LF（见上表 CR 列全为 0）。D68 未被 `.gitattributes` 点名，待用户裁决是否补点名。
