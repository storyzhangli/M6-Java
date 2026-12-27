package com.zl.d74.wfentry;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.zl.d74.access.AccessPolicyService;
import com.zl.d74.access.AccessProperties;
import com.zl.d74.access.AuthContext;
import com.zl.d74.access.AuthContextHolder;
import com.zl.d74.access.AuthRole;
import com.zl.d74.access.DocumentScopeRepository;
import com.zl.d74.approval.TicketApprovalProperties;
import com.zl.d74.approval.TicketApprovalService;
import com.zl.d74.one.draft.MybatisTicketDraftStore;
import com.zl.d74.one.draft.mapper.OneTicketApprovalAuditMapper;
import com.zl.d74.one.draft.mapper.OneTicketDraftMapper;
import com.zl.d74.rag.model.RetrievalStatus;
import com.zl.d74.rag.retrieval.RagRetrievalQuery;
import com.zl.d74.rag.retrieval.RagRetrievalResult;
import com.zl.d74.rag.retrieval.RagRetrievalService;
import com.zl.d74.document.retrieval.dto.SimilarityMatchView;
import com.zl.d74.tool.draft.TicketDraftService;
import com.zl.d74.wftrace.TraceIds;
import com.zl.d74.wftrace.assembly.WfTraceAssemblyConfiguration;
import com.zl.d74.wftrace.assembly.WfTraceAssemblySupport;
import com.zl.d74.wftrace.lifecycle.WfRunContext;
import com.zl.d74.workflow.AgentProposal;
import com.zl.d74.workflow.WorkflowPorts;
import com.zl.d74.workflow.WorkflowRequest;
import com.zl.d74.workflow.WorkflowStatus;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D74-R1 阶段验收套件：Workflow 七类场景 × 生产装配形态 × 三层状态核对。
 *
 * <p><b>被验收的到底是什么</b>：入口层容器装配（{@code WorkflowEntryConfiguration}
 * ＋ {@code WfTraceAssemblyConfiguration} 同装、trace 开启）拿到的是
 * {@code WorkflowEntrySupport.productionPorts} 的<b>真实委派</b>——授权、草稿、
 * 裁决三个协作者是生产类真身，草稿与审计两条写面直落 MySQL 正式表
 * （{@code one_ticket_draft}/{@code one_ticket_approval_audit}）。全链不开第二执行通道：
 * 本件不存在任何手写端口替身，检索面只以 Mockito 控制「结果形状」
 * （HIT/EMPTY/FAILED/超时异常），因为检索基础设施自有前代验收，
 * 本代验收对象是阶段推进与状态落账，不是检索内部。</p>
 *
 * <p><b>七类场景</b>（任务书③「测试与质量」）：正常（A-1，含低风险直答 A-1b）、
 * 无证据（A-2，双臂）、越权（A-3，双臂：匿名缺身份 + 普通用户越权裁决）、
 * 工具失败（A-4，含同锚重开实证）、超时（A-5，异常透传形态）、
 * 重复执行（A-6，双形态：终态再投 + 同幂等键双链）、审批拒绝（A-7）。</p>
 *
 * <p><b>三层状态核对口径</b>：①链层＝门面返回的 {@link WorkflowStatus} 终态；
 * ②数据层＝草稿表 {@code status} 与审计表行数（现查 SQL，禁以链态推定落库）；
 * ③同锚一致性＝重复场景下两层数字不变。<b>链态说 APPROVED 而表里还是
 * PENDING_APPROVAL 即验收不过</b>——这正是本件与内存桩用件的分工差。</p>
 *
 * <p><b>数据纪律</b>：本件全部落库行的 {@code user_id} 以 {@code DEMO-D74-ACC} 为前缀
 * （与 schema 回滚段 D74 代际口径一致），前后各清一次且逐条带 WHERE，禁无 WHERE 清表；
 * 不触碰存量 3 草稿 / 26 审计行（盘点基线见 D74 证据件）。</p>
 */
@DisplayName("D74-R1 Workflow 阶段验收（七类场景×生产装配×状态核对）")
class WorkflowStageAcceptanceR1Test {

    /** 设备序列号尺：授权臂内合法、越权臂外缺席。 */
    private static final String SERIAL = "SN-ACC-D74R1";
    /** 演示落库行统一前缀（清理尺与审计隔离尺同源）。 */
    private static final String USER_PREFIX = "DEMO-D74-ACC";

    private static final long BASE_EPOCH = 1_760_000_000L;

    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static OneTicketDraftMapper draftMapper;
    private static OneTicketApprovalAuditMapper auditMapper;

    private AnnotationConfigApplicationContext ctx;

    // ─────────────────────────── 真库装配 ───────────────────────────

    @BeforeAll
    static void upRealDb() throws Exception {
        dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        dataSource.setUrl(ymlKey("MYSQL_URL", "url"));
        dataSource.setUsername(ymlKey("MYSQL_USER", "username"));
        dataSource.setPassword(ymlKey("MYSQL_PASSWORD", "password"));
        jdbc = new JdbcTemplate(dataSource);

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        factoryBean.setConfiguration(configuration);
        factoryBean.setMapperLocations();
        // mapper 经 @MapperScan 之外手工注册：接口继承 BaseMapper，工厂用 MyBatis-Plus 版
        factoryBean.setTypeAliasesPackage("com.zl.d74.one.draft.po");
        SqlSessionFactory factory = factoryBean.getObject();
        assertNotNull(factory, "SqlSessionFactory 构造失败");
        try (var session = factory.openSession(true)) {
            session.getConnection(); // 真连一次，失败在装配位而非用例位暴露
        }
        // MybatisSqlSessionFactoryBean 未带 MapperRegistrar，手工补 mapper 注册；
        // D74-R1 纪律修正：mapper 代理必须经 SqlSessionTemplate 取——生产 Boot 装配即走
        // template（异常翻译器在场，SQLIntegrityConstraintViolation→DuplicateKeyException），
        // 裸 openSession().getMapper 拿原生代理不翻译，草稿面 putIfAbsent 的
        // 「冲突即回查」分支会整段失效（A-6c 探针实测 PersistenceException 即此形状）。
        factory.getConfiguration().addMapper(OneTicketDraftMapper.class);
        factory.getConfiguration().addMapper(OneTicketApprovalAuditMapper.class);
        var template = new org.mybatis.spring.SqlSessionTemplate(factory);
        draftMapper = template.getMapper(OneTicketDraftMapper.class);
        auditMapper = template.getMapper(OneTicketApprovalAuditMapper.class);

        cleanDemoRows();
        // 存量基线不吞并：验收结束后行数须回到本数
    }

    @AfterAll
    static void downRealDb() {
        if (jdbc != null) {
            cleanDemoRows();
        }
    }

    /** DEMO-D74-ACC 前缀行清理（先子表后主表，逐条带 WHERE，禁全表）。 */
    private static void cleanDemoRows() {
        if (jdbc == null) {
            return;
        }
        jdbc.update("DELETE FROM one_ticket_approval_audit WHERE draft_id IN ("
                + "SELECT draft_id FROM one_ticket_draft WHERE user_id LIKE ?)", USER_PREFIX + "%");
        jdbc.update("DELETE FROM one_ticket_draft WHERE user_id LIKE ?", USER_PREFIX + "%");
    }

    /** 键值按「环境变量优先 → 当前模块 application.yml datasource 块默认」解析，禁口令字面量。 */
    private static String ymlKey(String envName, String ymlKey) throws IOException {
        String fromEnv = System.getenv(envName);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        Path yml = Path.of("src", "main", "resources", "application.yml");
        if (!Files.exists(yml)) {
            throw new IllegalStateException("工作目录应为模块根，未找到 " + yml.toAbsolutePath());
        }
        for (String raw : Files.readAllLines(yml, StandardCharsets.UTF_8)) {
            String line = raw.strip();
            if (line.startsWith(ymlKey + ":")) {
                String value = line.substring(ymlKey.length() + 1).trim();
                int dflt = value.indexOf(':');
                if (value.startsWith("${") && dflt > 0) {
                    return value.substring(dflt + 1, value.length() - 1);
                }
                return value;
            }
        }
        throw new IllegalStateException("application.yml datasource 块缺键: " + ymlKey);
    }

    @BeforeEach
    void resetRequest() {
        RequestContextHolder.resetRequestAttributes();
        WfRunContext.clear();
        org.slf4j.MDC.remove(TraceIds.MDC_KEY);
    }

    @AfterEach
    void closeContext() {
        if (ctx != null) {
            ctx.close();
            ctx = null;
        }
        RequestContextHolder.resetRequestAttributes();
        WfRunContext.clear();
    }

    // ─────────────────────────── 场景装配 ───────────────────────────

    /**
     * 生产装配切片：真 AccessPolicyService ＋真 TicketDraftService ＋真 TicketApprovalService
     * ＋按场景控制的检索面，经 {@code WorkflowEntryConfiguration} 组装（端口 Bean 名、
     * trace 壳、门面全部走配置类，测试不自 new 生产件）。
     */
    private DeviceIssueWorkflowRunner productionRunner(RagRetrievalService retrieval) {
        TicketApprovalProperties approvalProperties = new TicketApprovalProperties();
        approvalProperties.setTtlSeconds(86_400L);
        approvalProperties.setAuditRequired(true);

        ctx = new AnnotationConfigApplicationContext();
        Map<String, Object> pairs = new HashMap<>();
        pairs.put(WfTraceAssemblySupport.ENABLED_KEY, "true");   // 观测开启＝生产演示形态
        pairs.put(WorkflowEntrySupport.ENABLED_KEY, "true");
        ctx.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("d74-r1-acceptance", pairs));

        ctx.getBeanFactory().registerSingleton("accessPolicyService",
                new AccessPolicyService(new AccessProperties(),
                        org.mockito.Mockito.mock(DocumentScopeRepository.class)));
        ctx.getBeanFactory().registerSingleton("ragRetrievalService", retrieval);
        ctx.getBeanFactory().registerSingleton("ticketDraftService",
                new TicketDraftService(new MybatisTicketDraftStore(draftMapper), 3_600L));
        ctx.getBeanFactory().registerSingleton("ticketApprovalService",
                new TicketApprovalService(draftMapper, auditMapper, approvalProperties));
        ctx.register(WorkflowEntryConfiguration.class, WfTraceAssemblyConfiguration.class);
        ctx.refresh();

        // 装配证据（需求①）：生产端口 Bean 必须是真委派本体而非缺席拒绝形态
        WorkflowPorts production = ctx.getBean(WorkflowEntrySupport.PRODUCTION_PORTS_BEAN,
                WorkflowPorts.class);
        assertTrue(production instanceof com.zl.d74.workflow.ServiceBackedWorkflowPorts,
                "生产端口必须委派既有服务实现，实际 " + production.getClass().getSimpleName());
        DeviceIssueWorkflowRunner runner = ctx.getBean(DeviceIssueWorkflowRunner.class);
        assertTrue(runner.observationEnabled(), "trace 开启时门面必须报告观测在场");
        return runner;
    }

    /** 检索桩：固定返回给定结果（HIT/EMPTY/FAILED 三形状）。 */
    private static RagRetrievalService retrievalReturning(RetrievalStatus status, int hitCount) {
        RagRetrievalService retrieval = org.mockito.Mockito.mock(RagRetrievalService.class);
        List<SimilarityMatchView> matches;
        if (status == RetrievalStatus.SUCCESS && hitCount > 0) {
            matches = new java.util.ArrayList<>();
            for (int i = 0; i < hitCount; i++) {
                matches.add(org.mockito.Mockito.mock(SimilarityMatchView.class));
            }
        } else {
            matches = List.of();
        }
        org.mockito.Mockito.when(retrieval.retrieve(org.mockito.Mockito.any(RagRetrievalQuery.class),
                org.mockito.Mockito.any())).thenReturn(new RagRetrievalResult(status, matches,
                status == RetrievalStatus.FAILED ? "VECTOR_BACKEND_DOWN" : null));
        return retrieval;
    }

    /** 检索桩：抛连接超时（真实故障形状：底层 SocketTimeoutException 作 cause）。 */
    private static RagRetrievalService retrievalTimedOut() {
        RagRetrievalService retrieval = org.mockito.Mockito.mock(RagRetrievalService.class);
        org.mockito.Mockito.when(retrieval.retrieve(org.mockito.Mockito.any(RagRetrievalQuery.class),
                org.mockito.Mockito.any())).thenThrow(new RuntimeException("查询超时",
                new SocketTimeoutException("read timed out")));
        return retrieval;
    }

    /** 请求属性绑定（生产同形：过滤器写 attribute，服务层经 Holder 读取）。 */
    private static void bindRequest(AuthContext actor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, actor);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private static AuthContext owner() {
        return new AuthContext(USER_PREFIX + "-OWNER", "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER);
    }

    private static AuthContext admin(String tag) {
        return new AuthContext(USER_PREFIX + "-ADMIN-" + tag, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.ADMIN);
    }

    private static WorkflowRequest request(String runId, String faultCode, String requestKey, String userTag) {
        return new WorkflowRequest(USER_PREFIX + "-" + userTag, SERIAL, "X9",
                faultCode, "设备冒烟并触发安全联锁告警", requestKey, BASE_EPOCH);
    }

    private static AgentProposal proposal(String category) {
        return new AgentProposal(category, "安全联锁 冒烟 处置", null);
    }

    /** 数据层核对①：按链锚草稿的落库状态（现查，禁以链态推定）。 */
    private static String dbDraftStatus(String userId) {
        List<String> rows = jdbc.queryForList("SELECT draft_status FROM one_ticket_draft WHERE user_id = ?",
                String.class, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 数据层核对②：审计行数。 */
    private static int dbAuditCount(String userId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM one_ticket_approval_audit a "
                + "WHERE a.draft_id IN (SELECT draft_id FROM one_ticket_draft WHERE user_id = ?)",
                Integer.class, userId);
        return n == null ? 0 : n;
    }

    private static String dbDraftId(String userId) {
        List<String> rows = jdbc.queryForList("SELECT draft_id FROM one_ticket_draft WHERE user_id = ?",
                String.class, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ═══════════════════════════ A-1 正常链 ═══════════════════════════

    @Test
    @DisplayName("A-1 正常：SAFETY 证据命中→HIGH 建草稿→admin 批准→链 APPROVED 且草稿/审计两层落账")
    void normalChainDraftThenApproved() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.SUCCESS, 2));
        String userId = USER_PREFIX + "-A1";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));

        DeviceIssueWorkflowRunner.RunResult started = runner.start(
                request("WR-D74R1-A1", "E-42", "d74r1-a1-key", "A1"), proposal("SAFETY"), owner());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, started.status(),
                "SAFETY 必判 HIGH，链须停在待人工裁决");
        assertEquals("PENDING_APPROVAL", dbDraftStatus(userId), "链停在待审时草稿必须已落库为待审");

        String draftId = dbDraftId(userId);
        assertNotNull(draftId, "演示链的草稿主键必须可从库里回读");
        DeviceIssueWorkflowRunner.RunResult decided = runner.submitApproval(
                started.run().instanceId(), draftId,
                TicketApprovalService.ApprovalAction.APPROVE, admin("A1"), BASE_EPOCH + 60L);
        assertEquals(WorkflowStatus.APPROVED, decided.status(), "批准后台面终态必须是 APPROVED");
        assertEquals("APPROVED", dbDraftStatus(userId), "链态说通过而库里仍是待审＝状态账不平");
        assertEquals(1, dbAuditCount(userId), "一次生效＝审计恰好一行");
    }

    @Test
    @DisplayName("A-1b 低风险直答：MAINTENANCE 命中非 NA 码→LOW→不建草稿直接 ANSWERED")
    void lowRiskAnsweredWithoutDraft() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.SUCCESS, 3));
        String userId = USER_PREFIX + "-A1B";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        DeviceIssueWorkflowRunner.RunResult started = runner.start(
                request("WR-D74R1-A1B", "E-77", "d74r1-a1b-key", "A1B"), proposal("MAINTENANCE"), owner());
        assertEquals(WorkflowStatus.ANSWERED, started.status(), "LOW 风险无须人工，链应直接收口");
        assertNull(dbDraftStatus(userId), "低风险臂不得留草稿行——有行即风险规则被绕过");
        assertEquals(0, dbAuditCount(userId));
    }

    // ═══════════════════════════ A-2 无证据 ═══════════════════════════

    @Test
    @DisplayName("A-2a 无证据×常规码：EMPTY→MEDIUM→不建草稿，链以 ANSWERED 收口")
    void noEvidenceMediumAnswersWithoutDraft() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.EMPTY, 0));
        String userId = USER_PREFIX + "-A2A";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        DeviceIssueWorkflowRunner.RunResult started = runner.start(
                request("WR-D74R1-A2A", "E-42", "d74r1-a2a-key", "A2A"), proposal("MAINTENANCE"), owner());
        assertEquals(WorkflowStatus.ANSWERED, started.status());
        assertNull(dbDraftStatus(userId), "MEDIUM 无须人工，落草稿即越权写面");
    }

    @Test
    @DisplayName("A-2b 无证据×故障码缺位：EMPTY→码折叠 NA→HIGH→照样建草稿停待审（无据可依反而必须有人签字）")
    void noEvidenceNaCodeEscalatesToDraft() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.EMPTY, 0));
        String userId = USER_PREFIX + "-A2B";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        // 故障码留空：空值折叠哨兵 NA 的入口是 blank（H24），字面 "N/A" 不参与折叠
        DeviceIssueWorkflowRunner.RunResult started = runner.start(
                request("WR-D74R1-A2B", "", "d74r1-a2b-key", "A2B"), proposal("UNKNOWN"), owner());
        // 探针：纯函数直证（链态异常时区分「风险尺失守」还是「上游输入变形」）
        assertEquals(com.zl.d74.workflow.RiskLevel.HIGH,
                com.zl.d74.workflow.DeviceIssueWorkflow.assessRisk("UNKNOWN", 0, "NA"),
                "assessRisk 纯函数臂先行核对：EMPTY+NA 即 HIGH，若此红则尺非我所读");
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, started.status(),
                "链态=" + started.status() + " 节点账=" + started.summary().nodeRows());
        assertEquals("PENDING_APPROVAL", dbDraftStatus(userId));
        assertEquals(0, dbAuditCount(userId), "停在待审＝裁决尚未发生，审计必须零行");
    }

    // ═══════════════════════════ A-3 越权 ═══════════════════════════

    @Test
    @DisplayName("A-3a 缺可信身份：无请求上下文→AUTHZ 拒→链 ACCESS_DENIED 且零写面")
    void anonymousIsDeniedAtAuthz() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.SUCCESS, 2));
        // 不绑定任何请求上下文＝生产语义的「未认证」
        DeviceIssueWorkflowRunner.RunResult denied = runner.start(
                request("WR-D74R1-A3A", "E-42", "d74r1-a3a-key", "A3A"), proposal("SAFETY"), null);
        assertEquals(WorkflowStatus.ACCESS_DENIED, denied.status(), "匿名请求必须停在鉴权节点");
        assertNull(dbDraftStatus(USER_PREFIX + "-A3A"), "被拒的链不得产生草稿");
    }

    @Test
    @DisplayName("A-3b 普通用户越权裁决：REJECTED_BY_POLICY 不落库，实例保持待审可换人重裁")
    void nonAdminApprovalIsRejectedByPolicy() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.SUCCESS, 2));
        String userId = USER_PREFIX + "-A3B";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        DeviceIssueWorkflowRunner.RunResult started = runner.start(
                request("WR-D74R1-A3B", "E-42", "d74r1-a3b-key", "A3B"), proposal("SAFETY"), owner());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, started.status());

        DeviceIssueWorkflowRunner.RunResult rogue = runner.submitApproval(
                started.run().instanceId(), dbDraftId(userId),
                TicketApprovalService.ApprovalAction.APPROVE, owner(), BASE_EPOCH + 30L);
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, rogue.status(),
                "越权裁决不得改变链态——拒的是这次裁决，不是这条链");
        assertEquals("PENDING_APPROVAL", dbDraftStatus(userId), "越权臂禁触草稿表");
        assertEquals(0, dbAuditCount(userId), "越权臂连审计都不写＝策略判定先于数据面");

        // 换合法 admin 重裁必须仍可生效（策略拒绝不是终态封死）
        DeviceIssueWorkflowRunner.RunResult fixed = runner.submitApproval(
                started.run().instanceId(), dbDraftId(userId),
                TicketApprovalService.ApprovalAction.APPROVE, admin("A3B"), BASE_EPOCH + 45L);
        assertEquals(WorkflowStatus.APPROVED, fixed.status());
        assertEquals("APPROVED", dbDraftStatus(userId));
        assertEquals(1, dbAuditCount(userId), "策略拒的那次不留审计行，生效的这次恰好一行");
    }

    // ═══════════════════════════ A-4 工具失败 ═══════════════════════════

    @Test
    @DisplayName("A-4 检索失败：FAILED→ABORTED_BACKEND，同锚修复后重开成功（失败不是黑洞）")
    void toolFailureAbortsAndSameAnchorReopens() {
        DeviceIssueWorkflowRunner failing = productionRunner(retrievalReturning(RetrievalStatus.FAILED, 0));
        String userId = USER_PREFIX + "-A4";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        WorkflowRequest probe = request("WR-D74R1-A4", "E-42", "d74r1-a4-key", "A4");
        DeviceIssueWorkflowRunner.RunResult aborted = failing.start(probe, proposal("SAFETY"), owner());
        assertEquals(WorkflowStatus.ABORTED_BACKEND, aborted.status(), "后端故障必须显式停在 ABORTED_BACKEND");
        assertNull(dbDraftStatus(userId), "失败臂不得有半行草稿");

        // 同锚重开：故障修好后同一请求再来一次，必须能走通而不是永远卡死
        ctx.close();
        ctx = null;
        DeviceIssueWorkflowRunner healed = productionRunner(retrievalReturning(RetrievalStatus.SUCCESS, 2));
        DeviceIssueWorkflowRunner.RunResult reopened = healed.start(probe, proposal("SAFETY"), owner());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, reopened.status(),
                "ABORTED_BACKEND 的实例同锚可重开——否则一次抖动即永久黑洞");
        assertEquals("PENDING_APPROVAL", dbDraftStatus(userId));
    }

    // ═══════════════════════════ A-5 超时 ═══════════════════════════

    @Test
    @DisplayName("A-5 检索超时：底层异常原样透传门面，链不留半成品写面")
    void retrievalTimeoutPropagatesWithoutHalfWrite() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalTimedOut());
        String userId = USER_PREFIX + "-A5";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        RuntimeException thrown = assertThrows(RuntimeException.class, () -> runner.start(
                request("WR-D74R1-A5", "E-42", "d74r1-a5-key", "A5"), proposal("SAFETY"), owner()));
        Throwable root = thrown;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        assertTrue(root instanceof SocketTimeoutException,
                "门面必须保留底层故障原因，不得吞成笼统失败，实际 " + root.getClass().getName());
        assertNull(dbDraftStatus(userId), "超时臂不得留下任何草稿行");
        assertEquals(0, dbAuditCount(userId));
    }

    // ═══════════════════════════ A-6 重复执行 ═══════════════════════════

    @Test
    @DisplayName("A-6a 终态再投：同一实例二次裁决抛重放拒绝，草稿与审计两层数字不变")
    void terminalReplayIsRejected() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.SUCCESS, 2));
        String userId = USER_PREFIX + "-A6A";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        DeviceIssueWorkflowRunner.RunResult started = runner.start(
                request("WR-D74R1-A6A", "E-42", "d74r1-a6a-key", "A6A"), proposal("SAFETY"), owner());
        String draftId = dbDraftId(userId);
        DeviceIssueWorkflowRunner.RunResult approved = runner.submitApproval(
                started.run().instanceId(), draftId,
                TicketApprovalService.ApprovalAction.APPROVE, admin("A6A"), BASE_EPOCH + 60L);
        assertEquals(WorkflowStatus.APPROVED, approved.status());
        assertEquals(1, dbAuditCount(userId));

        assertThrows(com.zl.d74.workflow.WorkflowRun.ReplayMismatchException.class, () -> runner.submitApproval(
                started.run().instanceId(), draftId,
                TicketApprovalService.ApprovalAction.REJECT, admin("A6A"), BASE_EPOCH + 90L),
                "已生效实例再投必须被重放闸拦下——一次生效是本链的写面契约");
        assertEquals("APPROVED", dbDraftStatus(userId), "被拦的再投不得改写草稿状态");
        assertEquals(1, dbAuditCount(userId), "被拦的再投不得追加审计行");
    }

    @Test
    @DisplayName("A-6b 同幂等键双链：第二条链 DUPLICATE_HIT 挂起复用，草稿表仍只一行")
    void sameIdempotencyKeyProducesSingleDraft() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.SUCCESS, 2));
        String userId = USER_PREFIX + "-A6B";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        DeviceIssueWorkflowRunner.RunResult first = runner.start(
                request("WR-D74R1-A6B1", "E-42", "d74r1-a6b-key", "A6B"), proposal("SAFETY"), owner());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, first.status());

        DeviceIssueWorkflowRunner.RunResult second = runner.start(
                request("WR-D74R1-A6B2", "E-42", "d74r1-a6b-key", "A6B"), proposal("SAFETY"), owner());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, second.status(),
                "幂等命中同样停在待审——复用既有草稿而非再造一张");
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM one_ticket_draft WHERE user_id = ?",
                Integer.class, userId);
        assertEquals(1, rows == null ? 0 : rows, "同键双链必须收敛为一行草稿，否则幂等面失守");
    }

    @Test
    @DisplayName("A-6c 服务层幂等直证：同键二次 createOrHit 必须回命中而非异常（异常上抛形态在此暴露根因）")
    void serviceLayerIdempotencyDirectProbe() {
        var svc = new TicketDraftService(new MybatisTicketDraftStore(draftMapper), 3_600L);
        String uid = USER_PREFIX + "-A6C";
        svc.createOrHit(uid, "E-42", "X9", "探针症状", "SAFETY", "d74r1-a6c-key", BASE_EPOCH);
        com.zl.d74.tool.draft.TicketDraftRecord second;
        try {
            second = svc.createOrHit(uid, "E-42", "X9", "探针症状", "SAFETY", "d74r1-a6c-key", BASE_EPOCH);
        } catch (Throwable t) {
            StringBuilder sb = new StringBuilder("同键二次调用抛异常: ").append(t.getClass().getName())
                    .append(" / ").append(t.getMessage());
            for (StackTraceElement e : java.util.Arrays.copyOf(t.getStackTrace(),
                    Math.min(6, t.getStackTrace().length))) {
                sb.append("\n  at ").append(e);
            }
            org.junit.jupiter.api.Assertions.fail(sb.toString());
            return;
        }
        assertTrue(second.idempotentHit(), "第二次必须返回命中位（既有行复用）");
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM one_ticket_draft WHERE user_id = ?",
                Integer.class, uid);
        assertEquals(1, rows == null ? 0 : rows, "命中臂不得新增行");
    }

    // ═══════════════════════════ A-7 审批拒绝 ═══════════════════════════

    @Test
    @DisplayName("A-7 审批拒绝：REJECT→链 REJECTED_BY_APPROVER，草稿 REJECTED，审计一行留痕")
    void approvalRejectionClosesChain() {
        DeviceIssueWorkflowRunner runner = productionRunner(retrievalReturning(RetrievalStatus.SUCCESS, 2));
        String userId = USER_PREFIX + "-A7";
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        DeviceIssueWorkflowRunner.RunResult started = runner.start(
                request("WR-D74R1-A7", "E-42", "d74r1-a7-key", "A7"), proposal("SAFETY"), owner());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, started.status());

        DeviceIssueWorkflowRunner.RunResult rejected = runner.submitApproval(
                started.run().instanceId(), dbDraftId(userId),
                TicketApprovalService.ApprovalAction.REJECT, admin("A7"), BASE_EPOCH + 120L);
        assertEquals(WorkflowStatus.REJECTED_BY_APPROVER, rejected.status());
        assertEquals("REJECTED", dbDraftStatus(userId), "链态与表态必须同步落在拒绝");
        assertEquals(1, dbAuditCount(userId));
        String action = jdbc.queryForObject(
                "SELECT action FROM one_ticket_approval_audit WHERE draft_id = ?",
                String.class, dbDraftId(userId));
        assertEquals("REJECT", action, "审计行的动作位必须能分辨拒绝");
    }

    // ═══════════════ A-8 越权设备口径钉死（D240 裁决落实，2026-12-27 批文）═══════════════

    /**
     * D240 定案「报≠操作」的可执行契约：越权设备可报单，但该报单<b>不外溢任何效果</b>——
     * 归属仍是报单人、检索面不因报单获得越权设备资料、轨迹第三方不可读、
     * 裁决生效只落在工单本身。若未来收紧为「AUTHZ 拦设备域」，本用例第一断言会红，
     * 届时按契约变更走授权流程，禁静默改本件期待。
     */
    @Test
    @DisplayName("A-8 越权设备报单口径：可建链但零效果外溢（归属/检索/轨迹/裁决四面全闭）")
    void outOfScopeDeviceReportIsContained() {
        com.zl.d74.rag.retrieval.RagRetrievalService retrieval = retrievalReturning(RetrievalStatus.SUCCESS, 2);
        DeviceIssueWorkflowRunner runner = productionRunner(retrieval);
        String userId = USER_PREFIX + "-A8";
        String offScopeSerial = "DEV-OTHER-999";   // 不在任何 USER 可见域（scope 只含 SERIAL）
        bindRequest(new AuthContext(userId, "t-acc", "d-acc", Set.of(SERIAL), AuthRole.USER));
        WorkflowRequest offScope = new WorkflowRequest(userId, offScopeSerial, "Z9",
                "E-42", "设备冒烟并触发安全联锁告警", "d74r1-a8-key", BASE_EPOCH);
        DeviceIssueWorkflowRunner.RunResult started = runner.start(
                offScope, proposal("SAFETY"), owner());
        // 口径①：报单不被设备域拦（现状契约，钉死）
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, started.status(),
                "D240 口径：AUTHZ 只管 principal/scope 派生，越权设备可报单");
        // 口径②：草稿归属=报单人，设备域不改业务归属
        assertEquals(userId, jdbc.queryForObject(
                "SELECT user_id FROM one_ticket_draft WHERE draft_key = ?",
                String.class, "d74r1-a8-key"), "报单归属必须是凭据身份");
        // 口径③：检索面未因报单获得越权设备资料（capture 实际下发的查询）
        var captor = org.mockito.ArgumentCaptor.forClass(RagRetrievalQuery.class);
        org.mockito.Mockito.verify(retrieval, org.mockito.Mockito.atLeastOnce())
                .retrieve(captor.capture(), org.mockito.Mockito.any());
        for (RagRetrievalQuery q : captor.getAllValues()) {
            String surface = String.valueOf(q.question()) + '|' + q.documentId() + '|' + q.title();
            assertFalse(surface.contains(offScopeSerial),
                    "检索查询面不得携带越权设备号——报单不扩取数面: " + surface);
        }
        // 口径④：第三方用户按 runId 读轨迹必被拒（知锚不等于可见）
        var queryService = new com.zl.d74.wfentry.WorkflowTraceQueryService(
                ctx.getBean(com.zl.d74.wftrace.assembly.WfTraceRegistry.class),
                ctx.getBean(com.zl.d74.wftrace.audit.SecurityAuditLedger.class));
        var outsider = new AuthContext(USER_PREFIX + "-A8-OUT", "t-acc2", "d-acc2",
                Set.of(SERIAL), AuthRole.USER);
        bindRequest(outsider);
        var probe = queryService.query(started.workflowRunId(), outsider);
        assertFalse(probe.allowed(), "越权设备报单的轨迹不得对第三方开放，实得 " + probe.reasonCode());
        // 口径⑤：裁决照常生效且效果闭合在工单（admin 不需任何设备域）
        DeviceIssueWorkflowRunner.RunResult done = runner.submitApproval(
                started.run().instanceId(), dbDraftId(userId),
                TicketApprovalService.ApprovalAction.APPROVE, admin("A8"), BASE_EPOCH + 180L);
        assertEquals(WorkflowStatus.APPROVED, done.status());
        assertEquals("APPROVED", dbDraftStatus(userId));
        assertEquals(1, dbAuditCount(userId), "全链仅工单本身落账，审计一行无外溢");
    }
}
