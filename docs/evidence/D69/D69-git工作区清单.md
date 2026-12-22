# D69 Git 工作区清单（收工复核 · 命令现采）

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

HEAD = `88ceda0`（D69 项目基础骨架，用户已自行提交）。本代**未获 commit／push 授权**，全部改动留在工作区。

```text
88ceda0 D69 项目基础骨架
913358e D68 项目迭代 R1
ea75e80 D68 项目基础骨架
e162fa4 D67 项目迭代 R1
445989a D67 项目基础骨架
bef18f1 D66 项目迭代 R1
```

## 二、工作区状态（关键结论：零前代件改动）

| 命令 | 结果 | 含义 |
| --- | --- | --- |
| `git diff --name-only HEAD` | 0 行 | **未修改任何已跟踪文件**，即前代 main 与 test 全量件原样（迁移归一化对账另见扫描留痕件） |
| `git status --porcelain` | 4 行 | 全部为未跟踪路径（本代新增），无 M／D／R |

```text
?? D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/
?? D69/D69_MAASR/src/test/java/com/zl/d69/approval/
?? docs/evidence/D69/
?? docs/proj_docs/D69/
```

未跟踪明细（`git ls-files --others --exclude-standard`，共 37 行，以下节选本代 approval\/flow 源码面、证据面与文档面）：

```text
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalAuditTrail.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalDisabledFollowUpPort.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalFlowDiagram.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalFlowLedger.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalFlowOutcome.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalFlowReason.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalFlowResult.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalFollowUpPort.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalReasonDigest.java
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalSuspension.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalAuthorityTest.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalDecisionTest.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalDuplicateDecisionTest.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalExpiryTest.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalFlowEndToEndTest.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalFlowFixtures.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalFlowGuardTest.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalFlowSourceScan.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalResumeFailureTest.java
D69/D69_MAASR/src/test/java/com/zl/d69/approval/flow/ApprovalSuspendTest.java
docs/evidence/D69/D69-git工作区清单.md
docs/evidence/D69/D69-审批状态流.md
docs/evidence/D69/D69-审批闭环演示输出.txt
docs/evidence/D69/D69-操作审计与状态表.md
docs/evidence/D69/D69-测试汇总.md
docs/evidence/D69/D69-裁决定案记录.md
docs/evidence/D69/D69-迭代台账.md
docs/evidence/D69/surefire-approval-flow/TEST-com.zl.d69.approval.flow.ApprovalAuthorityTest.xml
docs/evidence/D69/surefire-approval-flow/TEST-com.zl.d69.approval.flow.ApprovalDecisionTest.xml
docs/evidence/D69/surefire-approval-flow/TEST-com.zl.d69.approval.flow.ApprovalDuplicateDecisionTest.xml
docs/evidence/D69/surefire-approval-flow/TEST-com.zl.d69.approval.flow.ApprovalExpiryTest.xml
docs/evidence/D69/surefire-approval-flow/TEST-com.zl.d69.approval.flow.ApprovalFlowEndToEndTest.xml
docs/evidence/D69/surefire-approval-flow/TEST-com.zl.d69.approval.flow.ApprovalFlowGuardTest.xml
docs/evidence/D69/surefire-approval-flow/TEST-com.zl.d69.approval.flow.ApprovalResumeFailureTest.xml
docs/evidence/D69/surefire-approval-flow/TEST-com.zl.d69.approval.flow.ApprovalSuspendTest.xml
docs/proj_docs/D69/D69-人工审批暂停恢复迭代全量记录.md
docs/proj_docs/D69/D69-审批状态流与暂停恢复实践指南.md
```

`docs/temp_docs/D69` 与 `logs/D69` 不在未跟踪列表内，归因为仓库既有忽略规则（现采）；`docs/evidence/D69` **不被忽略**，随源码一起入库：

```text
.gitignore:40:/docs/temp_docs/	docs/temp_docs/D69/d69-dump-raw.txt
.gitignore:41:/logs/*	logs/D69/d69-b11-full-cmd.txt
（check-ignore 对 docs/evidence/D69 无命中 → 不忽略）
```

## 三、本代新增件逐件统计（10 主源 + 10 测试）

| 类型 | 文件 | 字节 | LF | CR | BOM | @Test（严格） |
| --- | --- | --- | --- | --- | --- | --- |
| main | `ApprovalAuditTrail.java` | 16176 | 368 | 0 | False | - |
| main | `ApprovalDisabledFollowUpPort.java` | 1249 | 24 | 0 | False | - |
| main | `ApprovalFlowDiagram.java` | 13993 | 288 | 0 | False | - |
| main | `ApprovalFlowLedger.java` | 50513 | 876 | 0 | False | - |
| main | `ApprovalFlowOutcome.java` | 6299 | 115 | 0 | False | - |
| main | `ApprovalFlowReason.java` | 7025 | 140 | 0 | False | - |
| main | `ApprovalFlowResult.java` | 4209 | 96 | 0 | False | - |
| main | `ApprovalFollowUpPort.java` | 5774 | 120 | 0 | False | - |
| main | `ApprovalReasonDigest.java` | 5165 | 103 | 0 | False | - |
| main | `ApprovalSuspension.java` | 16256 | 377 | 0 | False | - |
| test | `ApprovalAuthorityTest.java` | 10508 | 187 | 0 | False | 10 |
| test | `ApprovalDecisionTest.java` | 18287 | 315 | 0 | False | 13 |
| test | `ApprovalDuplicateDecisionTest.java` | 11172 | 198 | 0 | False | 10 |
| test | `ApprovalExpiryTest.java` | 10297 | 183 | 0 | False | 10 |
| test | `ApprovalFlowEndToEndTest.java` | 19717 | 355 | 0 | False | 13 |
| test | `ApprovalFlowFixtures.java` | 20302 | 490 | 0 | False | - |
| test | `ApprovalFlowGuardTest.java` | 24372 | 447 | 0 | False | 19 |
| test | `ApprovalFlowSourceScan.java` | 5565 | 156 | 0 | False | - |
| test | `ApprovalResumeFailureTest.java` | 18932 | 313 | 0 | False | 12 |
| test | `ApprovalSuspendTest.java` | 14328 | 243 | 0 | False | 12 |

合计：主源 10 件 126659 B／2507 LF；测试面 10 件 153480 B／2887 LF。
测试面 `@Test` 严格现算 99 个（只认独立注解行），分布于 8 个用例类；另 2 件为支撑件（`ApprovalFlowFixtures`／`ApprovalFlowSourceScan`，0 项）。
全部 LF／CR=0／无 BOM，与同目录前代件一致。宽松正则（全文匹配 `@Test`）会多算注释与字符串字面，本代不使用该尺。

## 四、行尾属性实测（`.gitattributes` 未点名 D69）

`.gitattributes` 现 200 行（LF），其中 `^D69/` 点名规则命中 0 条。

```text
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalFlowLedger.java: text: set
D69/D69_MAASR/src/main/java/com/zl/d69/approval/flow/ApprovalFlowLedger.java: eol: lf
docs/proj_docs/D69/x.md: text: unset
docs/proj_docs/D69/x.md: eol: unset
```

即：Java 源码受仓库级 `text eol=lf` 约束（入库归一为 LF，与本代落盘一致）；`docs/proj_docs/D69/*.md` 为 `text: unset`——
文档不受归一约束，因此本代落盘一律自证 LF（见上表 CR 列全为 0）。是否补 D69 点名段属仓库级配置变更，**待用户裁决（Q4）**，本代未改。

## 五、授权边界核对（本轮实际执行范围）

- 已做：`D69/D69_MAASR` 下新建 main 面 10 件、test 面 10 件；`docs/evidence/D69` 与 `docs/temp_docs/D69`、`logs/D69` 写盘；
- 未做：`git add`／`git commit`／`git push`；`pom.xml` 改动；依赖新增；数据库 DDL 与写库；`application.yml` 改动；前代任何文件的修改或删除；`.gitattributes` 改动；
- 清理：本代未删除任何 temp_docs／logs／evidence 文件（按用户明令交由用户自行决定）。

（命令为 PowerShell 7；git 一律带 `-C E:\AI\project\AI-Learning-one\M6-Java`。）
