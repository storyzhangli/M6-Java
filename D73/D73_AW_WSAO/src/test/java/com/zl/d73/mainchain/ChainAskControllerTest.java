package com.zl.d73.mainchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d73.mainchain.ScriptedChainPorts;
import com.zl.d73.mainchain.controller.ChainAskController;
import com.zl.d73.rag.controller.RagController;
import com.zl.d73.rag.dto.RagQuestionRequest;
import com.zl.d73.rag.orchestrator.RagOrchestrator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 主链只读端点测试（R2-⑤，裁决 ⑤＝备选：补 HTTP 端点与错误语义对照）。
 *
 * <p><b>为什么用 {@code MockMvcBuilders.standaloneSetup}</b>：实测本线既有 468 项用例
 * <b>零</b> {@code MockMvc}、<b>零</b> {@code @SpringBootTest}（见台账与 classpath 留痕件），
 * 本件是本线<b>首次</b>引入 MVC 层测试。standalone 形态只装配被注册的控制器与消息转换器，
 * 不加载 {@code WebMvcConfigurer}、过滤器链、AOP 切面与全局异常处理器，因此它证明的是
 * 「路由、入参绑定、校验位、响应投影」四件事。以下三项在本件<b>不可</b>证明，如实记
 * {@code NOT RUN}：① 既有 {@code ControllerAccessLogAspect} 是否真的切到新端点（切点是
 * 包路径匹配，静态成立，运行时未验）；② 鉴权过滤器是否覆盖 {@code /api/v1/chain/**}
 * （属安全过滤器链配置，需整栈启动）；③ {@code AccessDeniedAdvice} 的异常映射
 * （主链已在阶段 1 内部收敛，端点不外抛越权异常）。</p>
 *
 * <p><b>核心信任边界</b>：请求体里出现 {@code userId}／{@code tenantId} 等多余字段时，
 * 判定结果不得改变——身份只能来自服务端
 * {@code AccessPolicyService.requireCurrent()}（由桩端口代表）。本件反向钉住这条不变量。</p>
 *
 * @author zl
 * @date 2026-12-19
 */
@DisplayName("主链端点（R2-⑤）")
class ChainAskControllerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ScriptedChainPorts ports;
    private DeterministicMainChain chain;

    @BeforeEach
    void setUp() {
        ports = ScriptedChainPorts.happyPath();
        chain = new DeterministicMainChain(ports, new AtomicLong()::incrementAndGet);
    }

    /** 主链端点与既有 RAG 端点并列注册（同一 standalone 容器，便于错误语义对照）。 */
    private MockMvc mvc(RagOrchestrator orchestrator) {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        return MockMvcBuilders.standaloneSetup(new ChainAskController(chain), new RagController(orchestrator))
                .setValidator(validator)
                .build();
    }

    private static String body(String extra) {
        return "{\"chainId\":\"chain-h1\",\"sessionId\":\"session-h1\",\"question\":\"主轴温度报警怎么处理\","
                + "\"deviceModel\":\"VM-850\",\"rawFaultCode\":\"E-12\",\"requestedTopK\":5"
                + (extra == null ? "" : "," + extra) + "}";
    }

    /** 键值对入参构造（禁拼串：拼串出现过同名字段重复，Jackson 对 record 的重复 creator 属性直接抛 500）。 */
    private static String json(Object... pairs) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < pairs.length; i += 2) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(pairs[i]).append("\":");
            Object v = pairs[i + 1];
            if (v instanceof Number || v instanceof Boolean) {
                sb.append(v);
            } else if (v == null) {
                sb.append("null");
            } else {
                sb.append('"').append(v).append('"');
            }
        }
        return sb.append('}').toString();
    }

    // ───────────────────────────── 正向 ─────────────────────────────

    @Test
    @DisplayName("H-01 正常请求返回受控 200，响应含结论、归类与四阶段轨迹")
    void happyPathReturnsProjectedRun() throws Exception {
        mvc(mock(RagOrchestrator.class)).perform(post("/api/v1/chain/ask")
                        .contentType(MediaType.APPLICATION_JSON).content(body(null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.chainId").value("chain-h1"))
                .andExpect(jsonPath("$.data.verdict").value("ANSWERED"))
                .andExpect(jsonPath("$.data.verdictCategory").value("成功产出"))
                .andExpect(jsonPath("$.data.resultCode").value("SUCCESS"))
                .andExpect(jsonPath("$.data.answer").value(ScriptedChainPorts.ANSWER))
                .andExpect(jsonPath("$.data.portCallCount").value(4))
                .andExpect(jsonPath("$.data.stages.length()").value(4));
    }

    @Test
    @DisplayName("H-02 响应投影不携带身份对象与上下文原文（敏感位纪律）")
    void responseHasNoIdentityOrContextLeak() throws Exception {
        String content = mvc(mock(RagOrchestrator.class)).perform(post("/api/v1/chain/ask")
                        .contentType(MediaType.APPLICATION_JSON).content(body(null)))
                .andReturn().getResponse().getContentAsString();

        for (String forbidden : List.of("principal", "tenantId", "userId", "deptId", "AuthContext",
                "evidence", "contextText", "password", "jdbc:")) {
            org.junit.jupiter.api.Assertions.assertFalse(content.contains(forbidden),
                    "响应出现敏感位: " + forbidden);
        }
    }

    // ─────────────────── 身份：请求体自报无效（核心信任边界） ───────────────────

    @Test
    @DisplayName("H-03 请求体自报 userId/tenantId 不改变判定（身份唯一来源在服务端）")
    void selfReportedIdentityIsIgnored() throws Exception {
        mvc(mock(RagOrchestrator.class)).perform(post("/api/v1/chain/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("\"userId\":\"u-ADMIN\",\"tenantId\":\"t-OTHER\","
                                + "\"role\":\"ADMIN\",\"deptId\":\"d-9\",\"isAdmin\":true")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.verdict").value("ANSWERED"));

        // 端口看到的主体必须是桩里那颗，而不是请求体自报值
        assertEquals("u-1", ports.principalSeenAt(ChainStage.RAG_RETRIEVE).userId(),
                "检索阶段主体来源被污染");
        assertEquals(List.of(ChainStage.INPUT_VALIDATE, ChainStage.INTENT_CLASSIFY,
                        ChainStage.RAG_RETRIEVE, ChainStage.ANSWER_GENERATE),
                ports.invocations());
    }

    @Test
    @DisplayName("H-04 服务端无主体时端点仍 200 且结论为身份不可信，检索与生成零调用")
    void missingPrincipalFailsClosedAtEndpoint() throws Exception {
        ports = ScriptedChainPorts.happyPath().validation(
                ChainPorts.ValidationTicket.reject(ChainPorts.ValidationVerdict.PRINCIPAL_MISSING,
                        "NO_CREDENTIAL"));
        chain = new DeterministicMainChain(ports, new AtomicLong()::incrementAndGet);

        mvc(mock(RagOrchestrator.class)).perform(post("/api/v1/chain/ask")
                        .contentType(MediaType.APPLICATION_JSON).content(body(null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.verdict").value("PRINCIPAL_UNTRUSTED"))
                .andExpect(jsonPath("$.data.verdictCategory").value("预期拒绝"))
                // 实测映射：身份不可信回读既有 ResultCode.APPROVAL_UNAUTHORIZED（HTTP 仍 200，
                // 错误在载荷内表达——与既有 RagOrchestrator 受控返回同型，非新增码）
                .andExpect(jsonPath("$.data.resultCode").value("APPROVAL_UNAUTHORIZED"))
                .andExpect(jsonPath("$.data.answer").doesNotExist())
                .andExpect(jsonPath("$.data.executedStages.length()").value(1))
                .andExpect(jsonPath("$.data.portCallCount").value(1));

        assertEquals(0, ports.times(ChainStage.RAG_RETRIEVE));
        assertEquals(0, ports.times(ChainStage.ANSWER_GENERATE));
    }

    @Test
    @DisplayName("H-05 核验未通过的产出：端点给出未采信归类且 answer 为空")
    void unverifiedAnswerIsNotDelivered() throws Exception {
        ports = ScriptedChainPorts.happyPath()
                .answer(new ChainPorts.AnswerSlice(ChainPorts.AnswerVerdict.FABRICATED_URL,
                        null, 51L, "FABRICATED_URL", false));
        chain = new DeterministicMainChain(ports, new AtomicLong()::incrementAndGet);

        mvc(mock(RagOrchestrator.class)).perform(post("/api/v1/chain/ask")
                        .contentType(MediaType.APPLICATION_JSON).content(body(null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.verdict").value("ANSWER_FABRICATED_URL"))
                .andExpect(jsonPath("$.data.verdictCategory").value("产出未采信"))
                .andExpect(jsonPath("$.data.ragErrorCode").value("FABRICATED_URL"))
                .andExpect(jsonPath("$.data.answer").doesNotExist());
    }

    // ───────────────────────────── 校验与错误语义 ─────────────────────────────

    @Test
    @DisplayName("H-06 空白问题在端点即 400，链零调用（校验位与既有 RAG 入口同值）")
    void blankQuestionRejectedBeforeChain() throws Exception {
        MockMvc mockMvc = mvc(mock(RagOrchestrator.class));
        long callsBefore = chain.runs();

        mockMvc.perform(post("/api/v1/chain/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chainId\":\"c\",\"sessionId\":\"s\",\"question\":\"   \"}"))
                .andExpect(status().isBadRequest());

        assertEquals(callsBefore, chain.runs(), "校验未过时链不得被执行");
        assertEquals(0, ports.invocations().size());
    }

    @Test
    @DisplayName("H-07 topK 越界与 chainId 非法字符均 400（入口先拒一次，端口内再判一次）")
    void constraintViolationsReturnBadRequest() throws Exception {
        MockMvc mockMvc = mvc(mock(RagOrchestrator.class));

        mockMvc.perform(post("/api/v1/chain/ask").contentType(MediaType.APPLICATION_JSON)
                        .content(json("chainId", "chain-h1", "sessionId", "s", "question", "温度报警",
                                "requestedTopK", 21)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/chain/ask").contentType(MediaType.APPLICATION_JSON)
                        .content(json("chainId", "chain/../x", "sessionId", "s", "question", "温度报警")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/chain/ask").contentType(MediaType.APPLICATION_JSON)
                        .content(json("chainId", "c", "sessionId", "s")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/chain/ask").contentType(MediaType.APPLICATION_JSON)
                        .content(json("chainId", "c", "sessionId", "s",
                                "question", "x".repeat(2001))))
                .andExpect(status().isBadRequest());

        assertEquals(0, ports.invocations().size());
    }

    /**
     * 边界事实登记：同一 JSON 里出现<b>重复键</b>时，record 形态的入参会在反序列化阶段抛
     * {@code HttpMessageConversionException}（Jackson：{@code No fallback setter/field defined
     * for creator property}），standalone 形态下表现为 500 而非 400。
     *
     * <p>本用例<b>只钉住「链零调用」这一安全不变量</b>，不断言状态码——真实应用里
     * {@code HttpMessageNotReadableException} 由 {@code GlobalExceptionHandler} 映射，
     * standalone 未加载该 advice（同文件头 {@code NOT RUN} 清单）。是否要给 DTO 补
     * {@code @JsonAlias}/改用普通类以让重复键也走 400，列入待裁项，不擅自扩面。</p>
     */
    @Test
    @DisplayName("H-07b 重复键入参不得触达链（状态码属全局异常映射面，standalone 不证）")
    void duplicateKeyPayloadNeverReachesChain() throws Exception {
        MockMvc mockMvc = mvc(mock(RagOrchestrator.class));

        mockMvc.perform(post("/api/v1/chain/ask").contentType(MediaType.APPLICATION_JSON)
                .content("{\"chainId\":\"c\",\"sessionId\":\"s\",\"question\":\"q\","
                        + "\"requestedTopK\":5,\"requestedTopK\":21}"));

        assertEquals(0, ports.invocations().size(), "重复键请求不得进入主链");
    }

    @Test
    @DisplayName("H-08 与既有 /api/v1/rag/ask 的错误语义一致（空白 400、正常 200＋code 200）")
    void errorSemanticsMatchLegacyRagEndpoint() throws Exception {
        RagOrchestrator orchestrator = mock(RagOrchestrator.class);
        org.springframework.test.web.servlet.MvcResult legacy = mvc(orchestrator)
                .perform(post("/api/v1/rag/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        org.springframework.test.web.servlet.MvcResult modern = mvc(orchestrator)
                .perform(post("/api/v1/chain/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chainId\":\"c\",\"sessionId\":\"s\",\"question\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andReturn();

        // 同一族错误在两个入口必须给同一种 HTTP 语义，否则调用方要写两套分支
        assertEquals(legacy.getResponse().getStatus(), modern.getResponse().getStatus());

        org.mockito.Mockito.doReturn(new com.zl.d73.rag.dto.RagAnswerResponse())
                .when(orchestrator).ask(any(RagQuestionRequest.class));
        mvc(orchestrator).perform(post("/api/v1/rag/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"主轴温度报警怎么处理\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<RagQuestionRequest> captor = ArgumentCaptor.forClass(RagQuestionRequest.class);
        verify(orchestrator).ask(captor.capture());
        assertEquals("主轴温度报警怎么处理", captor.getValue().getQuestion());
    }

    @Test
    @DisplayName("H-09 只读端点：GET 同路径 405，本代不提供任何写语义路由")
    void endpointIsPostOnly() throws Exception {
        // 实测 spring-test 6.2.19 的 StatusResultMatchers 无 isMethodNotSupported()/isEqualTo()
        // （javap 在册方法为 isMethodNotAllowed()），按 405 语义取该位
        mvc(mock(RagOrchestrator.class)).perform(get("/api/v1/chain/ask"))
                .andExpect(status().isMethodNotAllowed());

        // 端点只有一条路由位（新增写接口必须先过裁决）
        assertNotNull(ChainAskController.class.getDeclaredMethods());
        List<String> handlers = java.util.Arrays.stream(ChainAskController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(org.springframework.web.bind.annotation.PostMapping.class)
                        || m.isAnnotationPresent(org.springframework.web.bind.annotation.GetMapping.class)
                        || m.isAnnotationPresent(org.springframework.web.bind.annotation.PutMapping.class)
                        || m.isAnnotationPresent(org.springframework.web.bind.annotation.DeleteMapping.class))
                .map(java.lang.reflect.Method::getName).toList();
        assertEquals(List.of("ask"), handlers, "端点出现新增路由位（未经裁决）");
    }

    @Test
    @DisplayName("H-10 请求体 JSON 字段名与 DTO 组件同源（禁文档与代码两处各写一套入参）")
    void requestShapeIsStable() throws Exception {
        RagQuestionRequest legacyProbe = new RagQuestionRequest();
        legacyProbe.setQuestion("probe");
        assertNotNull(JSON.writeValueAsString(legacyProbe));

        String json = JSON.writeValueAsString(new com.zl.d73.mainchain.dto.ChainAskRequest(
                "c1", "s1", "温度报警", null, null, null));
        for (String field : List.of("chainId", "sessionId", "question", "deviceModel",
                "rawFaultCode", "requestedTopK")) {
            org.junit.jupiter.api.Assertions.assertTrue(json.contains(field), "入参字段名变化: " + field);
        }
    }
}
