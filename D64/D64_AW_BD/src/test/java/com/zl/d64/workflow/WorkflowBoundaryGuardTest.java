package com.zl.d64.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 边界源码守卫（本代唯一允许的源码扫描式测试）。
 *
 * <p>行为测试只能证明「跑出来是对的」，证明不了「没有另写一套」。本代主题是
 * <b>Workflow 复用既有业务件</b>，因此最需要锁住的是反向事实：链上没长出第二套建单、
 * 第二套检索、第二套权限判定，也没把链层状态与工具层枚举混用。
 * 这类「不存在性」只能扫源码，行为断言覆盖不到。</p>
 *
 * <p>扫描一律先剥注释与字面量（口径见 {@link WorkflowSourceScan#codeOnlyLines(String)}）——
 * 否则本代 javadoc 里写的 {@code ToolOutcome}／表名说明会被自己的正则数成命中，
 * 这是本线已记的假阳成因。</p>
 */
class WorkflowBoundaryGuardTest {

    private static List<String> engineCode() throws IOException {
        return WorkflowSourceScan.codeOnlyLinesOf("DeviceIssueWorkflow.java");
    }

    private static List<String> adapterCode() throws IOException {
        return WorkflowSourceScan.codeOnlyLinesOf("ServiceBackedWorkflowPorts.java");
    }

    private static List<String> both() throws IOException {
        return Stream.concat(engineCode().stream(), adapterCode().stream()).collect(Collectors.toList());
    }

    @Test
    @DisplayName("G-01 本代落点件数锁定：main 侧 15 件全部存在且非空")
    void allWorkflowSourcesExist() {
        List<String> files = WorkflowSourceScan.fileNamesUnder(WorkflowSourceScan.mainRoot());
        assertEquals(15, files.size(), "工作流包 main 侧件数漂移：当前=" + files);
        for (String f : files) {
            assertTrue(new File(WorkflowSourceScan.mainRoot(), f).length() > 400L, "疑似空件：" + f);
        }
    }

    @Test
    @DisplayName("G-02 引擎不直连既有服务：只经端口，杜绝第二套编排入口")
    void engineTouchesServicesOnlyThroughPorts() throws IOException {
        for (String line : engineCode()) {
            for (String forbidden : List.of("accessPolicy.", "ragRetrieval.", "ticketDraftService.",
                    "ticketApprovalService.")) {
                assertFalse(line.contains(forbidden), "引擎绕过端口直调服务：" + line);
            }
        }
        assertTrue(engineCode().stream().anyMatch(l -> l.contains("ports.")),
                "引擎必须只经 WorkflowPorts 取外部能力");
    }

    @Test
    @DisplayName("G-03 链上不含第二套持久化与检索实现（复用而非重写）")
    void noSecondPersistenceOrRetrievalLayer() throws IOException {
        List<String> forbidden = List.of("JdbcTemplate", "PreparedStatement", "DataSource",
                "ResultSet", "DriverManager", "HttpClient", "SqlSession");
        for (String line : both()) {
            for (String f : forbidden) {
                assertFalse(line.contains(f), "链上出现第二套基础设施件：" + f + " :: " + line);
            }
        }
    }

    @Test
    @DisplayName("G-04 适配器点名四个既有服务，键工厂只在引擎侧复用")
    void adapterReusesExistingServices() throws IOException {
        List<String> adapter = adapterCode();
        for (String required : List.of("AccessPolicyService", "RagRetrievalService",
                "TicketDraftService", "TicketApprovalService")) {
            assertTrue(adapter.stream().anyMatch(l -> l.contains(required)),
                    "适配器未复用既有件：" + required);
        }
        // 键与归一只在引擎侧复用既有工厂：适配器若重算键，即形成第二套锚值来源。
        assertTrue(both().stream().anyMatch(l -> l.contains("IdempotencyKeyFactory")),
                "未复用既有幂等键工厂");
        assertFalse(adapter.stream().anyMatch(l -> l.contains("sha256HexLower")),
                "适配器不得自行算键");
    }

    @Test
    @DisplayName("G-05 链层不直引工具层封闭枚举名（应以链态映射而非混用）")
    void chainLayerDoesNotTouchToolLayerEnums() throws IOException {
        for (String line : both()) {
            for (String forbidden : List.of("ToolOutcome", "RetrievalStatus", "TicketDraftStatus")) {
                assertFalse(line.contains(forbidden), "链层出现工具层枚举名：" + forbidden + " :: " + line);
            }
        }
        assertEquals(9, WorkflowStatus.values().length);
        assertEquals(8, NodeOutcome.values().length);
    }

    @Test
    @DisplayName("G-06 无硬编码 SQL、错误码数字位与表名字面")
    void noSqlOrErrorCodeLiteralsInChain() throws IOException {
        List<String> forbidden = List.of("INSERT INTO", "SELECT ", "UPDATE ", "DELETE FROM",
                "4031", "4040", "4090", "4091", "5003", "5030", "d64_ticket_draft", "d64_approval_audit");
        for (String line : both()) {
            for (String f : forbidden) {
                assertFalse(line.contains(f), "链上出现 SQL/错误码/表名字面：" + f + " :: " + line);
            }
        }
    }

    @Test
    @DisplayName("G-07 身份不可由请求体或模型携带：引擎无 request/proposal 取身份")
    void identityNeverComesFromRequestPayload() throws IOException {
        for (String line : engineCode()) {
            assertFalse(line.contains("request.userId"), "身份取自请求体即失守：" + line);
            assertFalse(line.contains("agent.userId"), "身份取自模型提案即失守：" + line);
            assertFalse(line.contains("proposal.userId"), "身份取自模型提案即失守：" + line);
        }
        assertTrue(engineCode().stream().anyMatch(l -> l.contains("principal.context()")),
                "引擎主体只应来自端口解析结果");
    }

    @Test
    @DisplayName("G-08 引擎不改线程身份绑定，也不自造权限域（同源自证防线）")
    void engineDoesNotBindThreadIdentityOrForgeScope() throws IOException {
        for (String line : engineCode()) {
            for (String forbidden : List.of("AuthContextHolder", "PermissionScope.of(", "wildcardSentinel")) {
                assertFalse(line.contains(forbidden), "引擎自造身份/权限域：" + forbidden + " :: " + line);
            }
        }
        assertTrue(engineCode().stream().anyMatch(l -> l.contains("ports.scopeOf(ctx)")),
                "权限域必须取自端口（生产即线程绑定态），否则同源性闸门恒真不可测");
    }

    @Test
    @DisplayName("G-09 提案类型无权威位（结构上即不可越权）")
    void proposalCarriesNoAuthorityFields() throws IOException {
        List<String> proposal = WorkflowSourceScan.codeOnlyLinesOf("AgentProposal.java");
        String joined = String.join("|", proposal);
        for (String forbidden : List.of("userId", "tenantId", "deptId", "role", "admin",
                "requestKey", "epochSecond", "verdict")) {
            assertFalse(joined.contains(forbidden), "AgentProposal 含权威字段，模型可自报：" + forbidden);
        }
        assertEquals(1, proposal.stream().filter(l -> l.contains("public record AgentProposal")).count());
    }

    @Test
    @DisplayName("G-10 无系统时钟依赖：时刻一律由请求注入，否则重放不可复现")
    void noWallClockInChain() throws IOException {
        for (String line : both()) {
            for (String forbidden : List.of("System.currentTimeMillis", "LocalDateTime.now",
                    "Instant.now", "new Date(")) {
                assertFalse(line.contains(forbidden), "链上取系统时钟：" + forbidden + " :: " + line);
            }
        }
    }

    @Test
    @DisplayName("G-11 六节点在链上全部产生留痕（图与代码同构）")
    void everyDeclaredNodeAppearsInTrace() {
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.evidence = WorkflowPorts.EvidenceResolution.empty();
        WorkflowRun run = ports.workflow().start(ScriptedWorkflowPorts.request("g-11", null, null, 1L), null);
        for (WorkflowNode n : WorkflowNode.values()) {
            assertTrue(run.trace().contains("|" + n.name() + "|"), "留痕缺节点：" + n);
        }
        assertEquals(WorkflowNode.values().length, run.steps().size());
        assertEquals(NodeContracts.all().size(), WorkflowNode.values().length);
    }

    @Test
    @DisplayName("G-12 中止链显式记未达，不以留痕缺失隐式表达")
    void haltedChainRecordsNotReached() throws IOException {
        assertTrue(engineCode().stream().anyMatch(l -> l.contains("NodeOutcome.NOT_REACHED")),
                "引擎必须显式记未达态");
        ScriptedWorkflowPorts ports = new ScriptedWorkflowPorts();
        ports.principalStatus = WorkflowPorts.PrincipalStatus.ANONYMOUS;
        WorkflowRun run = ports.workflow().start(ScriptedWorkflowPorts.request("g-12", "E-1", null, 1L), null);
        int notReached = 0;
        for (WorkflowStep s : run.steps()) {
            if (s.outcome() == NodeOutcome.NOT_REACHED) {
                notReached++;
            }
        }
        assertEquals(5, notReached, "鉴权后五个节点应全记未达");
        assertEquals(1, ports.principalCalls);
    }

    @Test
    @DisplayName("G-13 任务书 §4.6：新增测试类不使用代际前缀")
    void newTestClassesAvoidGenerationPrefix() {
        List<String> tests = WorkflowSourceScan.fileNamesUnder(WorkflowSourceScan.testRoot());
        assertEquals(7, tests.size(), "测试面件数漂移：当前=" + tests);
        for (String f : tests) {
            assertFalse(f.matches("(?i)^d\\d{2}.*\\.java$"), "测试类名带代际前缀：" + f);
        }
        assertTrue(tests.contains("ScriptedWorkflowPorts.java"), "端口桩件缺失");
        assertTrue(tests.contains("WorkflowSourceScan.java"), "源码尺支撑件缺失");
    }

    @Test
    @DisplayName("G-14 尺自身有效性：目录定位失败即抛，禁以空结果冒充零命中")
    void scannerFailsLoudlyOnEmptyScope() {
        List<Throwable> thrown = new ArrayList<>();
        try {
            WorkflowSourceScan.fileNamesUnder(new File("src/test/java/com/zl/d64/nonexistent"));
        } catch (Throwable t) {
            thrown.add(t);
        }
        try {
            WorkflowSourceScan.javaFilesUnder(new File("src/main/java/com/zl/d64/nonexistent"),
                    new ArrayList<>());
        } catch (Throwable t) {
            thrown.add(t);
        }
        assertEquals(2, thrown.size(), "两处空目录都必须抛，不得静默返回空集");
        for (Throwable t : thrown) {
            assertTrue(t instanceof IllegalStateException, "应为尺无效异常，实为 " + t);
        }
    }
}
