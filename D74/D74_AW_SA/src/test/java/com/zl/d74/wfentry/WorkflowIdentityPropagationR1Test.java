package com.zl.d74.wfentry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d74.access.AccessProperties;
import com.zl.d74.access.AccessTokenHasher;
import com.zl.d74.access.AuthContext;
import com.zl.d74.access.AuthPrincipal;
import com.zl.d74.access.AuthPrincipalRepository;
import com.zl.d74.access.AuthRole;
import com.zl.d74.access.DocumentScopeRepository;
import com.zl.d74.access.AccessPolicyService;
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
import com.zl.d74.wftrace.lifecycle.WfRunContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.context.request.RequestContextHolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * D74-R1 身份传播验收（需求⑤的最严形态）：HTTP 全链经真 {@code AuthContextFilter}。
 *
 * <p><b>被验收的到底是什么</b>：生产请求的可信身份<b>只来自宿主侧凭据链</b>——
 * Bearer 头 → SHA-256 → 凭据表回读 → {@code AuthContext}（由 {@code AuthPrincipal}
 * 行值逐字段构造，见 {@code AuthContextFilter#authenticate}）——请求体没有任何身份位，
 * 伪造的 {@code userId}/{@code role} 字段既进不了 DTO（封闭 record 无组件）
 * 也进不了链（引擎身份入口只有 {@code resolvePrincipal}）。</p>
 *
 * <p><b>与 {@code WorkflowStageAcceptanceR1Test} 的分工</b>：那件把身份绑在请求属性
 * （过滤器出口之后的形状），本件把身份绑在 <b>HTTP 头与凭据表</b>（过滤器入口之前的形状），
 * 两件合起来钉住「宿主绑定」的全程。凭据表本件用 mock 的
 * {@code AuthPrincipalRepository}（哈希→行值的映射是既有件、前代已验收），
 * 而草稿/裁决写面仍走真 MySQL——身份臂的每一行落库同样进数据层核对。</p>
 */
@DisplayName("D74-R1 身份传播（HTTP 真过滤器×宿主侧绑定×落库对账）")
class WorkflowIdentityPropagationR1Test {

    private static final String SERIAL = "SN-IDC-D74R1";
    private static final String USER_PREFIX = "DEMO-D74-ACC";
    private static final String USER_TOKEN = "d74r1-http-user-token";
    private static final String ADMIN_TOKEN = "d74r1-http-admin-token";
    private static final String DISABLED_TOKEN = "d74r1-http-disabled-token";

    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static OneTicketDraftMapper draftMapper;
    private static OneTicketApprovalAuditMapper auditMapper;

    private MockMvc mvc;
    private AccessProperties accessProperties;
    private ObjectMapper json;

    @BeforeAll
    static void upRealDb() throws Exception {
        dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        dataSource.setUrl(cfg("MYSQL_URL", "url"));
        dataSource.setUsername(cfg("MYSQL_USER", "username"));
        dataSource.setPassword(cfg("MYSQL_PASSWORD", "password"));
        jdbc = new JdbcTemplate(dataSource);
        var factoryBean = new com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        var mybatis = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        mybatis.setMapUnderscoreToCamelCase(true);
        factoryBean.setConfiguration(mybatis);
        var factory = factoryBean.getObject();
        assertNotNull(factory);
        factory.getConfiguration().addMapper(OneTicketDraftMapper.class);
        factory.getConfiguration().addMapper(OneTicketApprovalAuditMapper.class);
        // 同 Acceptance 件纪律：mapper 经 SqlSessionTemplate 取，异常翻译与生产同构
        var template = new org.mybatis.spring.SqlSessionTemplate(factory);
        draftMapper = template.getMapper(OneTicketDraftMapper.class);
        auditMapper = template.getMapper(OneTicketApprovalAuditMapper.class);
        cleanDemoRows();
    }

    @AfterAll
    static void downRealDb() {
        if (jdbc != null) {
            cleanDemoRows();
        }
    }

    private static void cleanDemoRows() {
        if (jdbc == null) {
            return;
        }
        jdbc.update("DELETE FROM one_ticket_approval_audit WHERE draft_id IN ("
                + "SELECT draft_id FROM one_ticket_draft WHERE user_id LIKE ?)", USER_PREFIX + "%");
        jdbc.update("DELETE FROM one_ticket_draft WHERE user_id LIKE ?", USER_PREFIX + "%");
    }

    private static String cfg(String envName, String ymlKey) throws IOException {
        String fromEnv = System.getenv(envName);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        Path yml = Path.of("src", "main", "resources", "application.yml");
        for (String raw : Files.readAllLines(yml, StandardCharsets.UTF_8)) {
            String line = raw.strip();
            if (line.startsWith(ymlKey + ":")) {
                String value = line.substring(ymlKey.length() + 1).trim();
                int d = value.indexOf(':');
                if (value.startsWith("${") && d > 0) {
                    return value.substring(d + 1, value.length() - 1);
                }
                return value;
            }
        }
        throw new IllegalStateException("application.yml 缺键: " + ymlKey);
    }

    @BeforeEach
    void wireHttpStack() {
        RequestContextHolder.resetRequestAttributes();
        WfRunContext.clear();
        org.slf4j.MDC.remove(TraceIds.MDC_KEY);

        accessProperties = new AccessProperties();
        json = new ObjectMapper();

        // 真协作者三件套（草稿/裁决落真库；检索面固定 HIT 形状——本件验收身份不验收检索）
        var rag = org.mockito.Mockito.mock(RagRetrievalService.class);
        org.mockito.Mockito.when(rag.retrieve(org.mockito.Mockito.any(RagRetrievalQuery.class),
                org.mockito.Mockito.any())).thenReturn(new RagRetrievalResult(
                RetrievalStatus.SUCCESS,
                List.of(org.mockito.Mockito.mock(SimilarityMatchView.class),
                        org.mockito.Mockito.mock(SimilarityMatchView.class)), null));
        TicketApprovalProperties approvalProperties = new TicketApprovalProperties();
        approvalProperties.setTtlSeconds(86_400L);
        approvalProperties.setAuditRequired(true);

        var policyService = new AccessPolicyService(accessProperties,
                org.mockito.Mockito.mock(DocumentScopeRepository.class));
        var draftService = new TicketDraftService(new MybatisTicketDraftStore(draftMapper), 3_600L);
        var approvalService = new TicketApprovalService(draftMapper, auditMapper, approvalProperties);

        // 生产端口工厂（需求①同一装配位），门面与 controller 手工组装（standalone 形制沿用 EN）
        var ports = WorkflowEntrySupport.productionPorts(policyService, rag, draftService, approvalService);
        var registry = new com.zl.d74.wftrace.assembly.WfTraceRegistry(64,
                com.zl.d74.wftrace.WfTraceBudget.defaults());
        var shellPorts = new com.zl.d74.wftrace.assembly.WfTraceScopedPorts(ports, registry, () -> 0L);
        var workflow = new com.zl.d74.workflow.DeviceIssueWorkflow(ports, 3_600L, 5);
        var runner = new DeviceIssueWorkflowRunner(
                workflow, new com.zl.d74.wftrace.lifecycle.WfTraceLifecycle(
                        registry, shellPorts, null, false, null),
                java.time.Clock.systemUTC());
        var traceQuery = new WorkflowTraceQueryService(registry, null);

        // 真过滤器：Bearer→sha256→仓储（mock 仅替换表查询 IO，映射与校验全真）
        var repository = org.mockito.Mockito.mock(AuthPrincipalRepository.class);
        org.mockito.Mockito.when(repository.findByTokenHash(AccessTokenHasher.sha256Hex(USER_TOKEN)))
                .thenReturn(Optional.of(new AuthPrincipal(AccessTokenHasher.sha256Hex(USER_TOKEN),
                        USER_PREFIX + "-HTTP-OWNER", "t-idc", "d-idc", java.util.Set.of(SERIAL),
                        AuthRole.USER, true, null)));
        org.mockito.Mockito.when(repository.findByTokenHash(AccessTokenHasher.sha256Hex(ADMIN_TOKEN)))
                .thenReturn(Optional.of(new AuthPrincipal(AccessTokenHasher.sha256Hex(ADMIN_TOKEN),
                        USER_PREFIX + "-HTTP-ADMIN", "t-idc", "d-idc", java.util.Set.of(SERIAL),
                        AuthRole.ADMIN, true, null)));
        org.mockito.Mockito.when(repository.findByTokenHash(AccessTokenHasher.sha256Hex(DISABLED_TOKEN)))
                .thenReturn(Optional.of(new AuthPrincipal(AccessTokenHasher.sha256Hex(DISABLED_TOKEN),
                        USER_PREFIX + "-HTTP-DIS", "t-idc", "d-idc", java.util.Set.of(SERIAL),
                        AuthRole.USER, false, null)));
        var filter = new com.zl.d74.access.AuthContextFilter(accessProperties, repository, json);

        var controller = new WorkflowEntryController(runner, traceQuery);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new com.zl.d74.access.AccessDeniedAdvice(accessProperties))
                .addFilters(filter)
                .setValidator(validator)
                .build();
    }

    @AfterEach
    void releaseRequest() {
        RequestContextHolder.resetRequestAttributes();
        WfRunContext.clear();
    }

    /** 请求体（IssueRequest 封闭八字段 + 伪造身份位的注入位 extraIdentityJson 可空）。 */
    private static String issueBody(String requestKey, String extraIdentityJson) {
        return "{\"workflowRunId\":\"\",\"deviceSerial\":\"" + SERIAL + "\",\"deviceModel\":\"X9\","
                + "\"rawFaultCode\":\"E-42\",\"symptomText\":\"设备冒烟并触发安全联锁告警\","
                + "\"requestKey\":\"" + requestKey + "\","
                + "\"suggestedCategory\":\"SAFETY\",\"suggestedQuery\":\"安全联锁 冒烟\""
                + (extraIdentityJson == null ? "" : "," + extraIdentityJson) + "}";
    }

    private String dbUserIdOfDraft(String requestKey) {
        List<String> rows = jdbc.queryForList(
                "SELECT user_id FROM one_ticket_draft WHERE draft_key = ?", String.class, requestKey);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Test
    @DisplayName("ID-1 身份全程宿主绑定：Bearer 用户建链，落库 user_id＝凭据表值而非请求体任何字段")
    void identityComesFromCredentialNotBody() throws Exception {
        mvc.perform(post("/api/v1/workflow/device-issue")
                        .header(accessProperties.getTokenHeader(),
                                accessProperties.getBearerPrefix() + USER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        // 伪造身份位：封闭 DTO 无对应组件，必须整被忽略而非生效
                        .content(issueBody("d74r1-idc-1",
                                "\"userId\":\"ATTACKER\",\"role\":\"ADMIN\",\"admin\":true")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AWAITING_APPROVAL"));

        String owner = dbUserIdOfDraft("d74r1-idc-1");
        assertEquals(USER_PREFIX + "-HTTP-OWNER", owner,
                "草稿归属必须是凭据表身份；出现 ATTACKER 即模型参数可伪造身份");
    }

    @Test
    @DisplayName("ID-2 跨请求身份接力：用户 Bearer 建链、admin Bearer 批准，链实例内存复用成立")
    void adminTokenCompletesChainStartedByUser() throws Exception {
        mvc.perform(post("/api/v1/workflow/device-issue")
                        .header(accessProperties.getTokenHeader(),
                                accessProperties.getBearerPrefix() + USER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issueBody("d74r1-idc-2", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AWAITING_APPROVAL"));
        String draftId = jdbc.queryForObject(
                "SELECT draft_id FROM one_ticket_draft WHERE draft_key = ?",
                String.class, "d74r1-idc-2");

        // 第二次同键请求返回的 engineInstance 才是本件要批准的实例锚——
        // 用独立 requestKey 再建一条，避免与上一行的锚混淆（幂等面归 A-6 管）
        String issueJson = mvc.perform(post("/api/v1/workflow/device-issue")
                        .header(accessProperties.getTokenHeader(),
                                accessProperties.getBearerPrefix() + USER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issueBody("d74r1-idc-2b", null)))
                .andReturn().getResponse().getContentAsString();
        var node = json.readTree(issueJson);
        assertEquals("AWAITING_APPROVAL", node.path("data").path("status").asText());
        String engineInstance = node.path("data").path("engineInstance").asText();
        String draftId2 = jdbc.queryForObject(
                "SELECT draft_id FROM one_ticket_draft WHERE draft_key = ?",
                String.class, "d74r1-idc-2b");

        mvc.perform(post("/api/v1/workflow/approval")
                        .header(accessProperties.getTokenHeader(),
                                accessProperties.getBearerPrefix() + ADMIN_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"engineInstanceId\":\"" + engineInstance + "\",\"draftId\":\""
                                + draftId2 + "\",\"action\":\"APPROVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        assertEquals("APPROVED", jdbc.queryForObject(
                "SELECT draft_status FROM one_ticket_draft WHERE draft_key = ?",
                String.class, "d74r1-idc-2b"));
        Integer audits = jdbc.queryForObject(
                "SELECT COUNT(*) FROM one_ticket_approval_audit WHERE draft_id IN ("
                        + "SELECT draft_id FROM one_ticket_draft WHERE draft_key = ?)",
                Integer.class, "d74r1-idc-2b");
        assertEquals(1, audits == null ? 0 : audits);
    }

    @Test
    @DisplayName("ID-3 无凭据整链不入：deny 体回写且草稿零行，链连 CREATED 都不产生")
    void missingBearerNeverEntersChain() throws Exception {
        mvc.perform(post("/api/v1/workflow/device-issue")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issueBody("d74r1-idc-3", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(4030));
        assertNull(dbUserIdOfDraft("d74r1-idc-3"), "未认证请求不得在写面留下任何痕迹");
    }

    @Test
    @DisplayName("ID-4 未知与停用凭据同形拒绝：CREDENTIAL_INVALID/DISABLED 都不触达业务")
    void unknownAndDisabledTokensRejected() throws Exception {
        mvc.perform(post("/api/v1/workflow/device-issue")
                        .header(accessProperties.getTokenHeader(),
                                accessProperties.getBearerPrefix() + "totally-unknown-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issueBody("d74r1-idc-4", null)))
                .andExpect(jsonPath("$.code").value(4030));
        mvc.perform(post("/api/v1/workflow/device-issue")
                        .header(accessProperties.getTokenHeader(),
                                accessProperties.getBearerPrefix() + DISABLED_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issueBody("d74r1-idc-4", null)))
                .andExpect(jsonPath("$.code").value(4030));
        assertNull(dbUserIdOfDraft("d74r1-idc-4"));
    }
}
