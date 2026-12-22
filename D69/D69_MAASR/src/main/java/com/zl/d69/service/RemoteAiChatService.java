package com.zl.d69.service;

import com.zl.d69.adapter.ChatModelPort;
import com.zl.d69.common.AiConfigurationException;
import com.zl.d69.config.AiConstants;
import com.zl.d69.config.AiProperties;
import com.zl.d69.dto.ChatReplyResponse;
import com.zl.d69.observability.ModelCallObservation;
import com.zl.d69.observability.ModelCallRecorder;
import com.zl.d69.resilience.ModelResilienceSupport;
import com.zl.d69.service.AiChatResult;
import com.zl.d69.service.AiChatService;
import com.zl.d69.service.ChatInvocation;
import com.zl.d69.service.StreamChunk;
import com.zl.d69.service.ThinkingSettings;
import com.zl.d69.tool.ToolContextKeys;
import com.zl.d69.tool.ToolExecutionService;
import com.zl.d69.tool.ToolTurnRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

/**
 * 供应商中立的真实（远程）聊天服务（由原 DeepSeekAiChatService 重命名并去耦合）。
 *
 * <p>仅当 {@code app.ai.mode=deepseek} 时装配。注入 Spring AI 的可移植 {@link ChatModel}
 * （运行时由适配层构造），通过可移植抽象发起同步/流式调用，而非直接操作底层 HTTP 客户端。
 * 本类<b>不引用任何供应商专有 DTO/Options/消息类型</b>：每次请求的选项与推理内容读取
 * 都委托给中立的 {@link ChatModelPort}，供应商细节被收敛到适配边界。</p>
 *
 * <p>安全约束：每次调用前先校验密钥，缺失/空白/占位密钥一律抛出
 * {@link AiConfigurationException}，<b>在发起外部请求之前快速失败</b>；本类不打印、不回显密钥。</p>
 */
@Slf4j
@Service
@ConditionalOnProperty(
        prefix = "app.ai",
        name = "mode",
        havingValue = AiConstants.MODE_DEEPSEEK
)
public class RemoteAiChatService implements AiChatService {

    /** 结构化记录中的 Provider 名称（观测标签，非类型耦合）。 */
    private static final String PROVIDER = "deepseek";

    /**
     * R03-FIX1：工具循环轮次上限（模型调用轮数上界=maxToolCallsPerTurn+1：4 个工具轮 +
     * 1 轮收敛确认）。缺此闸时若模型每轮都回 toolCalls，{@code while} 循环将无界外呼
     * （成本失控/潜在死循环）；执行层 priorCalls 守卫只限执行次数，不终止模型往返。
     */
    public static final int MAX_TOOL_ROUNDS = ToolExecutionService.MAX_TOOL_CALLS_PER_TURN + 1;

    private final ChatModel chatModel;

    private final AiProperties aiProperties;

    /**
     * 供应商中立端口：负责每次请求选项构造与推理内容读取，隐藏供应商专有类型。
     */
    private final ChatModelPort chatModelPort;

    /**
     * 模型调用韧性支持：本服务唯一的超时/有限重试责任层。
     */
    private final ModelResilienceSupport resilienceSupport;

    /**
     * 模型调用记录器：负责 TraceId 关联、脱敏终态记录、单调时钟延迟与真实 usage 提取。
     */
    private final ModelCallRecorder recorder;

    /**
     * 思考模式实际切换到的推理模型名，服务端配置白名单，客户端无法通过请求 DTO 指定任意模型。
     * 默认 deepseek-reasoner，可由环境变量 DEEPSEEK_REASONER_MODEL 覆盖。
     */
    private final String reasonerModel;

    /**
     * 工具执行服务（ObjectProvider 软依赖：mock 装配态无该 Bean 时工具链显式降级为
     * 无工具旧行为，不阻断既有启动路径；真实态由 {@code @Component} 装配）。
     */
    private final ObjectProvider<ToolExecutionService> toolExecutionServiceProvider;

    /**
     * R2 需求②：MCP 回合路由器（软依赖——{@code app.mcp.client.dialog-bridge-enabled}
     * 关闭态容器内零本 Bean，工具回合继续走 R01 直调路径，行为恒等；开启态桥目标工具
     * 经 P2 生产装配子进程执行，执行链仍是同一张 invokers 表）。
     */
    private final ObjectProvider<com.zl.d69.mcp.McpToolTurnRouter> toolTurnRouterProvider;

    public RemoteAiChatService(
            ChatModel chatModel,
            AiProperties aiProperties,
            ChatModelPort chatModelPort,
            ModelResilienceSupport resilienceSupport,
            ModelCallRecorder recorder,
            @Value("${app.ai.thinking.reasoner-model:deepseek-reasoner}") String reasonerModel,
            ObjectProvider<ToolExecutionService> toolExecutionServiceProvider,
            ObjectProvider<com.zl.d69.mcp.McpToolTurnRouter> toolTurnRouterProvider) {
        this.chatModel = chatModel;
        this.aiProperties = aiProperties;
        this.chatModelPort = chatModelPort;
        this.resilienceSupport = resilienceSupport;
        this.recorder = recorder;
        this.reasonerModel = reasonerModel;
        this.toolExecutionServiceProvider = toolExecutionServiceProvider;
        this.toolTurnRouterProvider = toolTurnRouterProvider;
    }

    @Override
    public ChatReplyResponse chat(String message) {
        // 调用前置校验：空白/占位密钥绝不允许触发真实外部请求
        validateCredential();

        Prompt prompt = new Prompt(new UserMessage(message));
        // 不再打印完整 Prompt 与完整响应，统一由记录器输出脱敏后的白名单终态记录
        ChatResponse response = observeBlocking(this.aiProperties.getModel(), prompt);
        String content = response.getResult().getOutput().getText();

        return new ChatReplyResponse(
                AiConstants.MODE_DEEPSEEK,
                this.aiProperties.getModel(),
                Boolean.FALSE,
                content
        );
    }

    @Override
    public Flux<String> streamChat(String message) {
        // 与同步调用相同的前置校验：空白/占位密钥绝不允许触发真实外部请求
        validateCredential();

        Prompt prompt = new Prompt(new UserMessage(message));
        log.info("开始流式调用，model={}", this.aiProperties.getModel());

        // 先在保留 metadata 的 ChatResponse 流上做观测，再抽取文本增量并过滤空块；
        // 超时与有限重试由韧性支持统一治理，终态由记录器统一输出。
        return observeStream(this.aiProperties.getModel(), prompt)
                .map(RemoteAiChatService::extractText)
                .filter(StringUtils::hasText);
    }

    /**
     * 角色链路同步调用：系统角色提示词 → 历史消息 → 当前用户消息，按消息角色独立组装，
     * 用户输入只进入 UserMessage，无法覆盖 SystemMessage 中的角色规则。
     */
    @Override
    public ChatReplyResponse chat(ChatInvocation invocation) {
        validateCredential();

        Prompt prompt = new Prompt(buildMessages(invocation));
        log.info("角色对话同步调用，model={}，历史消息数={}",
                this.aiProperties.getModel(), invocation.history().size());
        ChatResponse response = observeBlocking(this.aiProperties.getModel(), prompt);
        String content = response.getResult().getOutput().getText();

        return new ChatReplyResponse(AiConstants.MODE_DEEPSEEK,
                this.aiProperties.getModel(), Boolean.FALSE, content);
    }

    /**
     * 角色链路流式调用，消息组装顺序与同步链路保持一致。
     */
    @Override
    public Flux<String> streamChat(ChatInvocation invocation) {
        validateCredential();

        Prompt prompt = new Prompt(buildMessages(invocation));
        log.info("角色对话流式调用，model={}，历史消息数={}",
                this.aiProperties.getModel(), invocation.history().size());

        return observeStream(this.aiProperties.getModel(), prompt)
                .map(RemoteAiChatService::extractText)
                .filter(StringUtils::hasText);
    }

    // ------------------------------------------------------------------
    // D16 思考模式（Thinking Mode）：通过按请求覆盖模型为 deepseek-reasoner 开启，
    // 复用同一 ChatModel 调用链，不新增第二套 HTTP 客户端。
    // ------------------------------------------------------------------

    /**
     * 带思考设置的同步调用。
     *
     * <p>Spring AI 1.1.8 不支持 thinking/reasoning_effort 请求参数（已核验 jar），思考开关只能通过
     * 选择 deepseek-reasoner 模型实现；响应中的 reasoning_content 由
     * {@link ChatModelPort#reasoningContent(AssistantMessage)}
     * 单独取出，绝不与 content 拼接。</p>
     */
    @Override
    public AiChatResult chat(ChatInvocation invocation, ThinkingSettings settings) {
        validateCredential();
        String effectiveModel = effectiveModel(settings);
        Prompt prompt = new Prompt(buildMessages(invocation), buildModelOptions(effectiveModel));
        log.info("角色对话同步调用，thinkingEnabled={}，model={}，历史消息数={}",
                settings.enabled(), effectiveModel, invocation.history().size());

        ChatResponse response = observeBlocking(effectiveModel, prompt);
        AssistantMessage output = response.getResult().getOutput();
        String content = output.getText();
        String reasoning = chatModelPort.reasoningContent(output);
        // 推理全文不入日志，仅记录长度，避免内部思维链泄漏到业务审计日志
        log.info("同步调用完成，model={}，answerLength={}，reasoningLength={}",
                effectiveModel, content == null ? 0 : content.length(),
                reasoning == null ? 0 : reasoning.length());
        return new AiChatResult(AiConstants.MODE_DEEPSEEK, effectiveModel, false,
                settings.enabled(), content, reasoning);
    }

    @Override
    public AiChatResult chat(String message, ThinkingSettings settings) {
        validateCredential();
        String effectiveModel = effectiveModel(settings);
        Prompt prompt = new Prompt(List.of(new UserMessage(message)), buildModelOptions(effectiveModel));
        log.info("同步调用，thinkingEnabled={}，model={}", settings.enabled(), effectiveModel);

        ChatResponse response = observeBlocking(effectiveModel, prompt);
        AssistantMessage output = response.getResult().getOutput();
        String reasoning = chatModelPort.reasoningContent(output);
        return new AiChatResult(AiConstants.MODE_DEEPSEEK, effectiveModel, false,
                settings.enabled(), output.getText(), reasoning);
    }

    /**
     * 带思考设置的流式调用。每个 ChatResponse 分片可能携带推理增量、答案增量或二者之一，
     * 这里拆成独立的类型化分片并保持到达顺序；使用 concatMap 保证分片顺序不被并发打乱。
     */
    @Override
    public Flux<StreamChunk> streamChat(ChatInvocation invocation,
                                        ThinkingSettings settings) {
        validateCredential();
        String effectiveModel = effectiveModel(settings);
        Prompt prompt = new Prompt(buildMessages(invocation), buildModelOptions(effectiveModel));
        log.info("角色对话流式调用，thinkingEnabled={}，model={}，历史消息数={}",
                settings.enabled(), effectiveModel, invocation.history().size());
        return toTypedStream(prompt, effectiveModel);
    }

    @Override
    public Flux<StreamChunk> streamChat(String message, ThinkingSettings settings) {
        validateCredential();
        String effectiveModel = effectiveModel(settings);
        Prompt prompt = new Prompt(List.of(new UserMessage(message)), buildModelOptions(effectiveModel));
        log.info("流式调用，thinkingEnabled={}，model={}", settings.enabled(), effectiveModel);
        return toTypedStream(prompt, effectiveModel);
    }

    /**
     * 带工具声明的真实调用（应用侧工具循环，R-G3 支点 {@code internalToolExecutionEnabled=false}）。
     *
     * <p>流程：装配声明 → 模型返回 toolCalls → 逐个经 {@link ToolExecutionService#execute}
     * 走校验/剥离/deadline/审计全链 → ToolResponseMessage 回注 → 再调用收敛最终文本。
     * 本路径仅 {@code app.ai.mode=deepseek} 真实装配可达；mock 态由
     * {@code MockAiChatService.chatWithTools} 显式不选工具（平凡真，L5 另论）。</p>
     */
    @Override
    public AiChatResult chatWithTools(ChatInvocation invocation, ThinkingSettings settings,
                                      ToolTurnRequest request) {
        validateCredential();
        String effectiveModel = effectiveModel(settings);
        ToolExecutionService executionService = toolExecutionServiceProvider.getIfAvailable();
        if (executionService == null) {
            log.info("工具执行服务未装配，chatWithTools 显式降级为无工具路径（非静默：本行 INFO 即声明）");
            return chat(invocation, settings);
        }
        ChatOptions options = chatModelPort.requestToolOptions(
                effectiveModel, request.callbacks(), request.contextValues());
        List<Message> messages = buildMessages(invocation);
        int executedCalls = 0;
        int rounds = 0;
        // 同工具本回合计数——R1 工具无子上限（仅总闸），保留作 sameToolCalls 回落口径。
        java.util.Map<String, Integer> perToolCalls = new java.util.HashMap<>();
        // D9 上收：R2 族（query_maintenance_ticket/query_spare_part/query_spare_stock）
        // 同回合<b>合计</b>子上限 ≤3——第 6 参对 R2 族工具传 r2Calls（族计数），R1 工具传同名计数。
        // 算术前提见任务书 §7 assertB″（30000+3×8000+1×5000=59000≤60000，两闸与工具总数解耦）。
        int r2Calls = 0;
        // H18 链级墙钟：起点=本回合工具循环入口，每调用前下传「剩余可耗墙钟」（严格递减）。
        // 上限唯一来源=执行侧 chainWallBudgetMs()，禁在本类另立数字；≤0=不下传=链级闸不启用（行为恒等）。
        final long chainWall = executionService.chainWallBudgetMs();
        final long chainStart = System.nanoTime();
        // R2 需求②：路由器取一次（回合内不重复解析 Bean）；null=桥未开启 → R01 直调恒等路径。
        final com.zl.d69.mcp.McpToolTurnRouter turnRouter =
                toolTurnRouterProvider == null ? null : toolTurnRouterProvider.getIfAvailable();
        // R03-FIX1b：traceId 仅采信受控 String 值；缺键传 null，禁 String.valueOf 落审计 "null" 字面量
        Object traceIdValue = request.contextValues().get(ToolContextKeys.TOOL_CTX_TRACE_ID);
        String traceId = traceIdValue instanceof String t ? t : null;
        ChatResponse response;
        AssistantMessage output;
        while (true) {
            response = observeBlocking(effectiveModel, new Prompt(messages, options));
            rounds++;
            output = response.getResult() == null ? null : response.getResult().getOutput();
            if (output == null || !output.hasToolCalls()) {
                break;
            }
            if (rounds >= MAX_TOOL_ROUNDS) {
                // R03-FIX1a：轮次闸=停止继续外呼（显式 WARN，不静默；本响应文本如实返回，可为 null）
                log.warn("TOOL_LOOP_GUARD 模型连续 {} 轮返回 toolCalls 未收敛，停止工具循环（executedCalls={}）",
                        rounds, executedCalls);
                break;
            }
            List<ToolResponseMessage.ToolResponse> results = new ArrayList<>();
            for (AssistantMessage.ToolCall call : output.getToolCalls()) {
                if (executedCalls >= ToolExecutionService.MAX_TOOL_CALLS_PER_TURN) {
                    log.warn("RESOURCE_GUARD 本回合工具调用已达 {}，拒绝执行后续调用 tool={}",
                            ToolExecutionService.MAX_TOOL_CALLS_PER_TURN, call.name());
                    results.add(new ToolResponseMessage.ToolResponse(call.id(), "function",
                            "{\"error\":\"RESOURCE_GUARD\",\"code\":\"5002\"}"));
                    continue;
                }
                boolean r2Family = "R2".equals(
                        com.zl.d69.tool.meta.ToolRiskMetadata.of(call.name()).riskLevel());
                int sameCalls = r2Family ? r2Calls : perToolCalls.getOrDefault(call.name(), 0);
                java.util.Map<String, Object> turnCtx =
                        chainContext(request.contextValues(), chainStart, chainWall);
                // R2 需求②：桥开启态经路由器（桥目标工具走 P2，其余委托既有 execute）；
                // 关闭态 turnRouter=null → 直连 executionService.execute，与 R01 逐参恒等。
                ToolExecutionService.ToolInvocationResult result = turnRouter != null
                        ? turnRouter.route(call.name(), call.arguments(), turnCtx, traceId,
                                executedCalls, sameCalls)
                        : executionService.execute(call.name(), call.arguments(), turnCtx,
                                traceId, executedCalls, sameCalls);
                executedCalls++;
                perToolCalls.merge(call.name(), 1, Integer::sum);
                if (r2Family) {
                    r2Calls++;
                }
                results.add(new ToolResponseMessage.ToolResponse(call.id(), "function",
                        result.payloadJson()));
            }
            messages.add(output);
            messages.add(ToolResponseMessage.builder().responses(results).build());
        }
        String content = output == null ? null : output.getText();
        String reasoning = output == null ? null : chatModelPort.reasoningContent(output);
        log.info("带工具调用完成，model={}，工具执行次数={}，answerLength={}",
                effectiveModel, executedCalls, content == null ? 0 : content.length());
        return new AiChatResult(AiConstants.MODE_DEEPSEEK, effectiveModel, false,
                settings.enabled(), content, reasoning);
    }

    /**
     * 把模型原生 ChatResponse 流拆成推理/答案两类分片；空块与空白文本均过滤。
     */
    private Flux<StreamChunk> toTypedStream(Prompt prompt, String effectiveModel) {
        return observeStream(effectiveModel, prompt)
                .concatMap(chunk -> {
                    List<StreamChunk> pieces = new ArrayList<>(2);
                    if (chunk == null || chunk.getResult() == null
                            || chunk.getResult().getOutput() == null) {
                        return Flux.<StreamChunk>empty();
                    }
                    AssistantMessage output = chunk.getResult().getOutput();
                    String reasoning = chatModelPort.reasoningContent(output);
                    if (StringUtils.hasText(reasoning)) {
                        pieces.add(new StreamChunk.ReasoningChunk(reasoning));
                    }
                    if (StringUtils.hasText(output.getText())) {
                        pieces.add(new StreamChunk.ContentChunk(output.getText()));
                    }
                    return Flux.fromIterable(pieces);
                });
    }

    // ------------------------------------------------------------------
    // 观测收口：同步与流式各一个统一入口，保证每次逻辑模型调用都写一条脱敏终态记录。
    // ------------------------------------------------------------------

    /**
     * 同步观测收口：观测范围覆盖韧性层的全部重试，成功写 SUCCESS，异常写 ERROR 后原样抛出。
     */
    private ChatResponse observeBlocking(String effectiveModel, Prompt prompt) {
        ModelCallObservation observation =
                recorder.begin(PROVIDER, effectiveModel, ModelCallRecorder.MODE_SYNC);
        try {
            ChatResponse response =
                    resilienceSupport.executeBlocking(() -> this.chatModel.call(prompt));
            return observation.recordSuccess(response);
        } catch (RuntimeException error) {
            observation.recordError(error);
            throw error;
        }
    }

    /**
     * 流式观测收口：在保留 metadata 的 ChatResponse 流上观测，再由调用方映射为文本/类型化分片。
     */
    private Flux<ChatResponse> observeStream(String effectiveModel, Prompt prompt) {
        ModelCallObservation observation =
                recorder.begin(PROVIDER, effectiveModel, ModelCallRecorder.MODE_STREAM);
        Flux<ChatResponse> guarded =
                resilienceSupport.guardFlux(this.chatModel.stream(prompt));
        return observation.instrument(guarded);
    }

    /**
     * 从 ChatResponse 分片中安全抽取文本增量；结构缺失时返回 null（由后续 filter 过滤）。
     */
    private static String extractText(ChatResponse chunk) {
        if (chunk == null || chunk.getResult() == null || chunk.getResult().getOutput() == null) {
            return null;
        }
        return chunk.getResult().getOutput().getText();
    }

    /**
     * 按请求构造模型覆盖选项（可移植 ChatOptions）；1.1.8 仅支持模型级开关，
     * 不存在 effort 字段，故此处只设置 model；供应商专有构造在适配层完成。
     */
    private ChatOptions buildModelOptions(String effectiveModel) {
        return chatModelPort.requestOptions(effectiveModel);
    }

    private String effectiveModel(ThinkingSettings settings) {
        return settings.enabled() ? this.reasonerModel : this.aiProperties.getModel();
    }

    /**
     * 按“系统提示词 + 多轮历史 + 当前用户消息”的顺序组装模型消息列表。
     */
    private List<Message> buildMessages(ChatInvocation invocation) {
        List<Message> messages = new ArrayList<>();
        if (StringUtils.hasText(invocation.systemPrompt())) {
            messages.add(new SystemMessage(invocation.systemPrompt()));
        }
        for (ChatInvocation.Turn turn : invocation.history()) {
            if ("assistant".equals(turn.role())) {
                messages.add(new AssistantMessage(turn.content()));
            } else {
                messages.add(new UserMessage(turn.content()));
            }
        }
        messages.add(new UserMessage(invocation.userMessage()));
        return messages;
    }

    /**
     * H18 链级墙钟下传：在受控上下文副本上写入「本回合尚可消耗的工具墙钟毫秒」（严格递减）。
     *
     * <p>纪律：① 键取 {@link ToolContextKeys#TOOL_CTX_CHAIN_DEADLINE_MS} 常量，<b>禁</b>自造字符串键；
     * ② {@code chainWall<=0} 时原样返回入参上下文（不写键=链级闸不启用，保持上一代行为恒等）；
     * ③ 剩余量下限钳到 0，禁负值下传（负值在执行侧同样是 TIMEOUT 语义，钳零让日志可读）；
     * ④ 入参 Map 为 {@code Map.copyOf} 不可变产物，此处必须建副本，禁原地改写。</p>
     */
    private static java.util.Map<String, Object> chainContext(java.util.Map<String, Object> base,
                                                              long chainStartNanos, long chainWall) {
        if (chainWall <= 0L || base == null) {
            return base;
        }
        long consumedMs = (System.nanoTime() - chainStartNanos) / 1_000_000L;
        java.util.Map<String, Object> merged = new java.util.LinkedHashMap<>(base);
        merged.put(ToolContextKeys.TOOL_CTX_CHAIN_DEADLINE_MS, Math.max(chainWall - consumedMs, 0L));
        return java.util.Map.copyOf(merged);
    }

    private void validateCredential() {
        String apiKey = this.aiProperties.getApiKey();
        if (!StringUtils.hasText(apiKey)
                || AiConstants.PLACEHOLDER_API_KEY.equals(apiKey)
                || apiKey.toLowerCase().contains("mock")) {
            throw new AiConfigurationException(
                    "真实模式未配置有效密钥：AI_API_KEY 缺失、为空白或仍为占位密钥，已阻止发起外部请求");
        }
    }
}
