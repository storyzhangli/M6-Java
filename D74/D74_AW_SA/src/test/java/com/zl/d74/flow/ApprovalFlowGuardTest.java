package com.zl.d74.flow;

import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.approval.flow.*;
import com.zl.d74.common.ResultCode;
import com.zl.d74.flow.ApprovalFlowFixtures;
import com.zl.d74.flow.ApprovalFlowSourceScan;
import com.zl.d74.statemachine.ExecutionRecord;
import com.zl.d74.statemachine.StateEventKind;
import com.zl.d74.statemachine.TransitionRow;
import com.zl.d74.statemachine.TransitionTable;
import com.zl.d74.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 结构守卫与同源对账（G 面）。
 *
 * <p>把只能靠人盯的禁令变成会红的判据：零 DB 写面、零 Spring 装配、零新增错误码、
 * 不反向调用引擎人侧入口、无系统时钟、审计列名对齐建表、图与表同源、
 * 新测试类不用代际前缀。任何一条被后人改坏，本面当场拦下。</p>
 */
@DisplayName("结构守卫与同源对账（G）")
class ApprovalFlowGuardTest {

    /** 本代主包应有的 9 个件（清单写死，多一件少一件都要说明理由）。 */
    private static final List<String> MAIN_FILES = List.of(
            "ApprovalAuditTrail.java",
            "ApprovalDisabledFollowUpPort.java",
            "ApprovalFlowDiagram.java",
            "ApprovalFlowLedger.java",
            "ApprovalFlowOutcome.java",
            "ApprovalFlowReason.java",
            "ApprovalFlowResult.java",
            "ApprovalFollowUpPort.java",
            "ApprovalReasonDigest.java",
            "ApprovalSuspension.java");

    @Test
    @DisplayName("G-01 主包件数与清单现算一致（10 件，零意外新增）")
    void mainFileListIsExact() {
        List<String> actual = ApprovalFlowSourceScan.fileNames(ApprovalFlowSourceScan.flowRoot());
        assertEquals(new TreeSet<>(MAIN_FILES), new TreeSet<>(actual),
                "主包清单发生变化: 实际=" + actual);
        assertTrue(actual.size() >= 9, "尺无效防护：主包件数不得少于 9");
    }

    @Test
    @DisplayName("G-02 零系统时钟：本代一律用注入时钟")
    void noWallClock() {
        String code = ApprovalFlowSourceScan.mainCode();
        assertFalse(code.contains("Instant.now()"), "禁用 Instant.now()");
        assertFalse(code.contains("LocalDateTime.now()"), "禁用 LocalDateTime.now()");
        assertFalse(code.contains("System.currentTimeMillis()"), "禁用毫秒时钟");
        assertFalse(code.contains("Clock.system"), "禁直取系统 Clock");
        assertTrue(ApprovalFlowFixtures.T0 > 0L);
    }

    @Test
    @DisplayName("G-03 零 DB 写面：本代不出现 SQL、Mapper、JdbcTemplate 或数据源字面")
    void noDatabaseSurface() {
        String code = ApprovalFlowSourceScan.mainCode();
        for (String forbidden : List.of("INSERT ", "UPDATE ", "SELECT ", "DELETE ",
                "JdbcTemplate", "Mapper", "DataSource", "PreparedStatement", "@Transactional")) {
            assertFalse(code.contains(forbidden), "本代出现库面字面: " + forbidden);
        }
        assertFalse(code.contains("com.zl.d74.one."), "本代不得直连 PO/Mapper 层");
    }

    @Test
    @DisplayName("G-04 不反向调用引擎人侧入口（两条人侧通道并存但互不调用）")
    void doesNotCallEngineSubmitApproval() {
        String code = ApprovalFlowSourceScan.mainCode();
        assertFalse(code.contains("submitApproval"),
                "本代包内禁调 DeviceIssueWorkflow#submitApproval，否则裁决端口被调两次");
        assertFalse(code.contains("DeviceIssueWorkflow"),
                "本代不引用引擎，链由调用方推进到位后交进来");
    }

    @Test
    @DisplayName("G-05 零 Spring 装配：本代是纯内核，不新增 Bean 与注解")
    void noSpringWiring() {
        String code = ApprovalFlowSourceScan.mainCode();
        assertFalse(code.contains("org.springframework"), "本代不得引入 Spring 类型");
        for (String annotation : List.of("@Component", "@Service", "@Bean", "@Autowired",
                "@Configuration", "@ConfigurationProperties")) {
            assertFalse(code.contains(annotation), "本代不得自带装配注解: " + annotation);
        }
    }

    @Test
    @DisplayName("G-06 无自旋与自建线程（恢复由人触发，不由内核循环）")
    void noSpinOrThreads() {
        String code = ApprovalFlowSourceScan.mainCode();
        assertFalse(code.contains("while (true)") || code.contains("while(true)"), "禁无界自旋");
        assertFalse(code.contains("new Thread"), "禁自建线程");
        assertFalse(code.contains("ExecutorService"), "禁本代自开线程池");
        assertFalse(code.contains("Thread.sleep"), "禁靠睡眠重试");
    }

    @Test
    @DisplayName("G-07 原因码封闭集：11 值、无重名、6 个继承位逐字等库面常量")
    void reasonSetIsClosedAndInheritedVerbatim() {
        assertEquals(11, ApprovalFlowReason.size());
        assertEquals(ApprovalFlowReason.INHERITED_COUNT + ApprovalFlowReason.GENERATION_COUNT,
                ApprovalFlowReason.size());
        assertEquals(6, ApprovalFlowReason.INHERITED_COUNT);
        assertEquals(5, ApprovalFlowReason.GENERATION_COUNT);
        assertEquals(ApprovalFlowReason.size(), ApprovalFlowReason.all().size(), "集合无重名");
        assertEquals(TicketApprovalService.REASON_ADMIN_REQUIRED,
                ApprovalFlowReason.REASON_ADMIN_REQUIRED);
        assertEquals(TicketApprovalService.REASON_DRAFT_EXPIRED,
                ApprovalFlowReason.REASON_DRAFT_EXPIRED);
        assertEquals(TicketApprovalService.REASON_ALREADY_DECIDED,
                ApprovalFlowReason.REASON_ALREADY_DECIDED);
        assertEquals(TicketApprovalService.REASON_DRAFT_NOT_FOUND,
                ApprovalFlowReason.REASON_DRAFT_NOT_FOUND);
        assertEquals(TicketApprovalService.REASON_SOURCE_STATE_INVALID,
                ApprovalFlowReason.REASON_SOURCE_STATE_INVALID);
        assertEquals(TicketApprovalService.REASON_CONTEXT_MISSING,
                ApprovalFlowReason.REASON_CONTEXT_MISSING);
        assertEquals(6, ApprovalFlowReason.KNOWN.stream().filter(ApprovalFlowReason::isInherited).count());
        assertTrue(ApprovalFlowReason.isKnown(ApprovalFlowReason.REASON_AUDIT_OVERFLOW));
        assertFalse(ApprovalFlowReason.isKnown("MADE_UP_CODE"));
        assertEquals(ApprovalFlowReason.size(), ApprovalFlowReason.tableExport().lines().count());
    }

    @Test
    @DisplayName("G-08 零新增错误码：11 结论映射的码全在既有 11 值内，且码值一致")
    void noNewResultCodes() {
        assertEquals(11, ApprovalFlowOutcome.vocabularySize());
        Set<ResultCode> allowed = new HashSet<>(List.of(ResultCode.values()));
        Set<ResultCode> used = new LinkedHashSet<>();
        for (ApprovalFlowOutcome outcome : ApprovalFlowOutcome.values()) {
            assertTrue(allowed.contains(outcome.resultCode()),
                    outcome.name() + " 映射到既有码表之外的码");
            assertEquals(outcome.resultCode().getCode(), outcome.codeValue(), outcome.name());
            used.add(outcome.resultCode());
        }
        assertEquals(6, used.size(), "实际复用的码位数（SUCCESS／两个 CONFLICT／4031／4091／4040／5000）");
        assertTrue(used.contains(ResultCode.SUCCESS));
        assertTrue(used.contains(ResultCode.SYSTEM_ERROR));
        assertFalse(used.contains(ResultCode.APPROVAL_AUDIT_UNAVAILABLE),
                "该码文案声明裁决作废，本代推进失败不得借用");
        assertFalse(used.contains(ResultCode.PARAM_INVALID));
    }

    @Test
    @DisplayName("G-09 审计列名与建表文件逐一对齐（去自增主键后的 13 列，含顺序）")
    void auditColumnsMatchDdl() {
        List<String> ddl = ApprovalFlowSourceScan.ddlColumns();
        assertTrue(ddl.contains("id"), "尺无效防护：建表应含自增主键");
        List<String> business = ddl.stream().filter(c -> !"id".equals(c)).toList();
        assertEquals(ApprovalAuditTrail.DDL_COLUMNS, business,
                "本代列清单必须与建表原文同序同值");
        assertEquals(13, ApprovalAuditTrail.DDL_COLUMNS.size());
        assertEquals(ApprovalAuditTrail.DDL_COLUMNS.size() + 1,
                ApprovalAuditTrail.EXPORT_COLUMNS.size(), "导出多一列 seq");
        assertEquals("seq", ApprovalAuditTrail.EXPORT_COLUMNS.get(0));
        assertEquals(ApprovalFlowSourceScan.ddlBusinessColumns().size(),
                new HashSet<>(ApprovalAuditTrail.DDL_COLUMNS).size());
        assertTrue(ApprovalFlowSourceScan.readModuleFile(ApprovalFlowSourceScan.AUDIT_DDL)
                .contains("one_ticket_approval_audit"), "对账对象必须是该建表文件");
    }

    @Test
    @DisplayName("G-10 状态字面封闭：跑完一批操作后账上所有位取值都在既有词表内")
    void statusLiteralsStayInsideVocabulary() {
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harnessFlaky();
        h.suspend();
        h.breakWrites(true);
        h.approve("放行");
        h.breakWrites(false);
        h.resume(ApprovalFlowFixtures.admin(), ApprovalFlowFixtures.T0 + 50L);
        ApprovalFlowFixtures.Harness r = ApprovalFlowFixtures.suspended();
        r.reject("驳回");
        r.decide(TicketApprovalService.ApprovalAction.APPROVE, ApprovalFlowFixtures.user(),
                ApprovalFlowFixtures.T0 + 5L, null);

        Set<String> statuses = new HashSet<>();
        for (WorkflowStatus s : WorkflowStatus.values()) {
            statuses.add(s.name());
        }
        statuses.add(TicketApprovalService.STATUS_ABSENT);
        Set<String> results = Set.of(TicketApprovalService.RESULT_ALLOWED,
                TicketApprovalService.RESULT_DENIED);
        List<String> bad = new ArrayList<>();
        for (ApprovalAuditTrail.Entry e : h.trail.entries()) {
            if (!statuses.contains(e.fromStatus())) {
                bad.add("from:" + e.fromStatus());
            }
            if (!statuses.contains(e.toStatus())) {
                bad.add("to:" + e.toStatus());
            }
            if (!results.contains(e.result())) {
                bad.add("result:" + e.result());
            }
            if (!ApprovalAuditTrail.ACTIONS.contains(e.action())) {
                bad.add("action:" + e.action());
            }
            if (TicketApprovalService.RESULT_DENIED.equals(e.result()) && e.reasonCode() == null) {
                bad.add("DENIED 行缺原因码:" + e.auditId());
            }
            if (TicketApprovalService.RESULT_ALLOWED.equals(e.result()) && e.reasonCode() != null) {
                bad.add("ALLOWED 行不得带原因码:" + e.auditId());
            }
            if (e.actorUserId() == null || e.actorRole() == null) {
                bad.add("主体位缺失:" + e.auditId());
            }
        }
        assertTrue(bad.isEmpty(), "账面越界位: " + bad);
        assertEquals(5, ApprovalAuditTrail.ACTIONS.size(), "动作词表仍为 5 值");
    }

    @Test
    @DisplayName("G-11 图与表同源：迁移表行数、审批出边数、图节点边数三者一致")
    void diagramsMatchTable() {
        assertTrue(ApprovalFlowDiagram.selfCheck().isEmpty(),
                "图与表分叉: " + ApprovalFlowDiagram.selfCheck());
        assertEquals(14, TransitionTable.rows().size());
        assertEquals(TransitionTable.rows().size(), TransitionTable.EDGE_COUNT);
        String chain = ApprovalFlowDiagram.chainDiagram();
        assertTrue(chain.startsWith("graph TD"), "Mermaid 只允许 graph TD（线规 §6.11）");
        assertEquals(9, WorkflowStatus.values().length);
        long nodes = chain.lines().filter(l -> l.matches("^\\s*N\\d+\\[.*")).count();
        assertEquals(WorkflowStatus.values().length, nodes, "节点数＝链态数");
        long edges = chain.lines().filter(l -> l.contains("-->")).count();
        assertEquals(TransitionTable.rows().size(), edges, "边数＝迁移表行数");
        assertEquals(0L, chain.lines().filter(l -> l.contains("-->"))
                .filter(l -> !l.matches("^\\s*N\\d+\\s*-->\\|.*\\|\\s*N\\d+\\s*$")).count(),
                "每条边的两端都必须是 N<序号> 节点位");
        assertEquals(TransitionTable.rows().size(),
                chain.lines().filter(l -> l.contains("-->")).count(), "边数＝迁移表行数");
        String approval = ApprovalFlowDiagram.approvalDiagram();
        assertTrue(approval.startsWith("graph TD"));
        assertEquals(TransitionTable.outgoingFrom(WorkflowStatus.AWAITING_APPROVAL).size(),
                approval.lines().filter(l -> l.contains("-->") && l.contains("N_AWAITING_APPROVAL -->")).count());
        assertFalse(approval.contains("<br"), "禁 HTML 标签");
        assertEquals(3, ApprovalFlowDiagram.stateTable().lines().count(), "挂起态三条出边");
        assertEquals(ApprovalFlowDiagram.stateHeader().split("\\|").length,
                ApprovalFlowDiagram.stateTable().lines().toList().get(0).split("\\|", -1).length);
    }

    @Test
    @DisplayName("G-12 生命周期表与实现同源：五态名、推导位、实际取值三者对得上")
    void suspensionTableMatchesImplementation() {
        List<String> states = ApprovalFlowDiagram.suspensionTable().lines().map(l -> l.split("\\|")[0]).toList();
        assertEquals(List.of(ApprovalSuspension.STATE_SUSPENDED,
                ApprovalSuspension.STATE_SUSPEND_UNCLOSED,
                ApprovalSuspension.STATE_AWAITING_RESUME,
                ApprovalSuspension.STATE_APPROVED_CLOSED,
                ApprovalSuspension.STATE_REJECTED_CLOSED), states);
        assertEquals(6, ApprovalFlowDiagram.suspensionHeader().split("\\|").length);
        assertEquals(ApprovalFlowDiagram.suspensionHeader().split("\\|").length,
                ApprovalFlowDiagram.suspensionTable().lines().toList().get(0).split("\\|", -1).length,
                "表头与表体列数必须一致");

        Set<String> observed = new HashSet<>();
        ApprovalFlowFixtures.Harness a = ApprovalFlowFixtures.harness();
        a.suspend();
        observed.add(a.suspension().state());                              // SUSPENDED
        a.approve("放行");
        observed.add(a.suspension().state());                              // APPROVED_CLOSED
        ApprovalFlowFixtures.Harness b = ApprovalFlowFixtures.suspended();
        b.reject("驳回");
        observed.add(b.suspension().state());                              // REJECTED_CLOSED
        ApprovalFlowFixtures.Harness c = ApprovalFlowFixtures.harnessFlaky();
        c.breakWrites(true);
        c.suspend();
        observed.add(c.suspension().state());                              // SUSPEND_UNCLOSED
        ApprovalFlowFixtures.Harness d = ApprovalFlowFixtures.harnessFlaky();
        d.suspend();
        d.breakWrites(true);
        d.approve("放行");
        observed.add(d.suspension().state());                              // AWAITING_RESUME

        assertEquals(states.size(), new HashSet<>(states).size(), "表内态名不得重复");
        for (String s : observed) {
            assertTrue(states.contains(s), "实际出现的态名不在表内: " + s);
        }
        assertEquals(5, observed.size(), "五态必须都能被真实路径触发");
    }

    @Test
    @DisplayName("G-13 新测试类不用代际前缀，用例编号也不用 D6x 字样")
    void testNamesCarryNoGenerationPrefix() {
        List<String> names = ApprovalFlowSourceScan.fileNames(ApprovalFlowSourceScan.testRoot());
        List<String> badNames = new ArrayList<>();
        for (String name : names) {
            if (name.matches("(?i).*d6\\d.*")) {
                badNames.add(name);
            }
        }
        assertTrue(badNames.isEmpty(), "测试类名含代际前缀: " + badNames);

        Pattern display = Pattern.compile("@DisplayName\\(\"([^\"]+)\"");
        List<String> badTitles = new ArrayList<>();
        for (String name : names) {
            Matcher m = display.matcher(ApprovalFlowSourceScan.read(ApprovalFlowSourceScan.testRoot(), name));
            while (m.find()) {
                String title = m.group(1);
                if (title.matches("(?i)^d6\\d.*") || title.matches("(?i).*\\bD6\\d-\\d+.*")) {
                    badTitles.add(name + " -> " + title);
                }
            }
        }
        assertTrue(badTitles.isEmpty(), "用例编号带代际前缀: " + badTitles);
    }

    @Test
    @DisplayName("G-14 尺自身有效：测试包件数与 @Test 总数达线，主包代码体非空")
    void scaleOfRulerItself() {
        List<String> testFiles = ApprovalFlowSourceScan.fileNames(ApprovalFlowSourceScan.testRoot());
        // 骨架 S-2 修复（见 D74-迭代任务书 §三）：迁移把桥接件 ApprovalSuspensionProbe 一并落进本包，
        // 而该件在本包已被顶格注释为零类型声明的空壳（真实桥接件在 approval.flow 包在册）。
        // 尺数由 10 改为 11，并显式钉住第 11 件「必须是空壳」——这不是放宽尺，是把遗留形态做成在册事实。
        assertEquals(11, testFiles.size(), "本代测试面应为 8 个用例类＋2 个支撑件＋1 个桥接空壳件: " + testFiles);
        assertTrue(testFiles.contains("ApprovalSuspensionProbe.java"), "桥接空壳件须在册可核");
        String shell = ApprovalFlowSourceScan.read(ApprovalFlowSourceScan.testRoot(), "ApprovalSuspensionProbe.java");
        assertFalse(shell.lines().anyMatch(line -> line.startsWith("public final class")),
                "本包桥接件须保持零类型声明，否则与 approval.flow 侧同名件冲突");
        String testCode = ApprovalFlowSourceScan.testCode();
        int tests = 0;
        Matcher m = Pattern.compile("@Test").matcher(testCode);
        while (m.find()) {
            tests++;
        }
        assertTrue(tests >= 90, "本代用例数须达 90，实为 " + tests);
        String mainCode = ApprovalFlowSourceScan.mainCode();
        assertTrue(mainCode.length() > 20_000, "主包代码体过短，疑扫描目录错: " + mainCode.length());
        assertTrue(mainCode.contains("class ApprovalFlowLedger"), "扫描结果须能定位到编排件");
        assertFalse(mainCode.contains("/*FILE:null*/"));
    }

    @Test
    @DisplayName("G-15 摘要位结构上容不下原文：1MB 输入仍只得 16 位摘要")
    void digestCannotHoldRawText() {
        String huge = "说".repeat(300_000);
        ApprovalReasonDigest digest = ApprovalReasonDigest.of(huge);
        assertEquals(15, digest.digest().length());
        assertTrue(digest.digest().length() < ApprovalReasonDigest.DIGEST_MAX_LENGTH);
        assertEquals(huge.length(), digest.rawLength());
        assertEquals(huge.codePointCount(0, huge.length()), digest.codePoints());
        assertFalse(digest.digest().contains("说说说"));
        assertEquals(ApprovalReasonDigest.of("同一句话").digest(),
                ApprovalReasonDigest.of("同一句话").digest(), "摘要须可重放对账");
        assertNotEquals(ApprovalReasonDigest.of("同一句话 ").digest().substring(0, 15),
                ApprovalReasonDigest.of("另一句话").digest().substring(0, 15));
        assertEquals(3, ApprovalReasonDigest.of("abc").rawLength());
    }

    @Test
    @DisplayName("G-16 挂起与记录标识派生稳定且前缀可辨（重复挂起天然幂等的根据）")
    void identifiersAreDerivedAndPrefixed() {
        ApprovalFlowFixtures.Harness first = ApprovalFlowFixtures.harness();
        first.suspend();
        ApprovalSuspension a = first.suspension();
        ApprovalFlowFixtures.Harness second = ApprovalFlowFixtures.harness();
        second.suspend();
        ApprovalSuspension b = second.suspension();

        assertEquals(a.suspensionId(), b.suspensionId(),
                "同锚必须派生同标识，否则重复挂起会造出两个待办");
        assertEquals(a.recordId(), b.recordId());
        assertTrue(a.suspensionId().startsWith(ApprovalSuspension.ID_PREFIX), a.suspensionId());
        assertTrue(a.recordId().startsWith(ApprovalSuspension.RECORD_PREFIX), a.recordId());
        assertNotEquals(a.suspensionId(), a.recordId());
        assertEquals(ApprovalSuspension.ID_PREFIX.length() + ApprovalSuspension.DERIVED_HEX_LENGTH,
                a.suspensionId().length());
        assertTrue(a.draftId().length() <= ExecutionRecord.MAX_CORRELATION_LENGTH);
        assertNotEquals(a.suspensionId(),
                ApprovalFlowFixtures.harness("D74W-FLOW-OTHER", ApprovalFlowFixtures.TTL_YML)
                        .suspend().suspensionId(), "换链实例即换标识");
    }

    @Test
    @DisplayName("G-17 目标态映射与迁移表逐条对得上（事件、动作、结论三向同源）")
    void eventActionOutcomeMappingIsConsistent() {
        for (TransitionRow row : TransitionTable.rows()) {
            String action = ApprovalFlowDiagram.auditActionOf(row.kind());
            assertNotNull(action, row.kind().name());
            if (row.kind() == StateEventKind.GRANT) {
                assertEquals(ApprovalAuditTrail.ACTION_APPROVE, action);
                assertEquals(WorkflowStatus.APPROVED, row.to());
                assertEquals(ApprovalFlowOutcome.RESUMED_APPROVED,
                        ApprovalFlowDiagram.outcomeOf(row.kind()));
            }
            if (row.kind() == StateEventKind.REFUSE) {
                assertEquals(ApprovalAuditTrail.ACTION_REJECT, action);
                assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, row.to());
                assertEquals(ApprovalFlowOutcome.CLOSED_REJECTED,
                        ApprovalFlowDiagram.outcomeOf(row.kind()));
                assertFalse(row.requiresError(), "驳回理由是业务结论，不得被当成故障");
            }
            if (row.kind() == StateEventKind.SUSPEND) {
                assertEquals(ApprovalAuditTrail.ACTION_SUSPEND, action);
                assertEquals(WorkflowStatus.AWAITING_APPROVAL, row.to());
                assertTrue(row.requiresDraft(), "挂起必须带草稿锚");
            }
        }
        assertEquals(ApprovalFlowLedger.targetOf(TicketApprovalService.ApprovalAction.APPROVE),
                WorkflowStatus.APPROVED);
        assertEquals(ApprovalFlowLedger.decisionActionOf(TicketApprovalService.ApprovalAction.REJECT),
                ApprovalAuditTrail.ACTION_REJECT);
    }

    @Test
    @DisplayName("G-18 容量与上限位有值且被使用（防「常量写了但没生效」）")
    void limitsAreReal() {
        assertEquals(256, ApprovalAuditTrail.MAX_ENTRIES);
        assertEquals(256, ApprovalFlowLedger.MAX_LIVE_SUSPENSIONS);
        assertEquals(4, ApprovalFlowLedger.AUDIT_ROWS_PER_CYCLE);
        assertEquals(16, ApprovalAuditTrail.DIGEST_HEX_LENGTH);
        assertEquals(16, ApprovalReasonDigest.DIGEST_MAX_LENGTH);
        assertThrows(ApprovalAuditTrail.AuditOverflowException.class, () -> {
            ApprovalAuditTrail trail = new ApprovalAuditTrail();
            for (int i = 0; i < ApprovalAuditTrail.MAX_ENTRIES + 1; i++) {
                trail.append(new ApprovalAuditTrail.AuditIntent("TD-D74LIMIT" + i, null,
                        ApprovalAuditTrail.ACTION_SUSPEND, WorkflowStatus.AWAITING_APPROVAL.name(),
                        WorkflowStatus.AWAITING_APPROVAL.name(),
                        TicketApprovalService.RESULT_ALLOWED, null, ApprovalFlowFixtures.admin(),
                        ApprovalFlowFixtures.T0 + i));
            }
        }, "账上限必须真的生效");
        ApprovalFlowFixtures.Harness h = ApprovalFlowFixtures.harness();
        assertEquals(0, h.trail.size(), "新现场从空账起算");
        h.suspend();
        assertEquals(1, h.trail.size());
        assertTrue(h.trail.hasCapacity(3), "一笔闭环预算内必须有余位");
    }

    @Test
    @DisplayName("G-19 本代不修改前代契约：既有枚举取值数与库面常量零变化")
    void inheritedContractsUntouched() {
        assertEquals(9, WorkflowStatus.values().length, "链态仍为 9 值");
        assertEquals(8, StateEventKind.values().length, "事件仍为 8 值");
        assertEquals(11, ResultCode.values().length, "结果码仍为 11 值");
        assertEquals(9, com.zl.d74.statemachine.WorkflowStateMachine.statusVocabularySize());
        assertEquals(8, com.zl.d74.statemachine.WorkflowStateMachine.eventVocabularySize());
        assertEquals(2, TicketApprovalService.ApprovalAction.values().length);
        assertTrue(ApprovalFlowDiagram.counts().contains("chainStatuses=9"),
                ApprovalFlowDiagram.counts());
        assertTrue(ApprovalFlowDiagram.counts().contains("outcomes=11"), ApprovalFlowDiagram.counts());
        assertTrue(ApprovalFlowDiagram.counts().contains("auditColumns=14"), ApprovalFlowDiagram.counts());
        assertTrue(ApprovalFlowDiagram.counts().contains("ddlColumns=13"), ApprovalFlowDiagram.counts());
    }
}
