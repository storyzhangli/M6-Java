package com.zl.d73.mainchain;

import com.zl.d73.mainchain.ChainStage;
import com.zl.d73.mainchain.StageTrace;

/**
 * 主链业务结论（封闭枚举）——一次 {@code run} 唯一的对外语义位。
 *
 * <p><b>本枚举不新增任何错误码</b>（线规 §6.3：未经逐项授权禁新增 {@code ResultCode} 码位、
 * 禁新增错误码）。每个结论经 {@link #ragErrorCodeName()} 与 {@link #resultCodeName()}
 * 分别指向既有 {@code com.zl.d73.rag.model.RagErrorCode}（实测 22 个在册字面）与
 * {@code com.zl.d73.common.ResultCode}（实测 11 值）的<b>字面名</b>，链上只存「既有码的名字」，
 * 由观测面按需回读原码。该「只读回名字」范式与本仓 D65 的
 * {@code com.zl.d73.statemachine.StateErrorKind#resultCodeName()} 同源，
 * 由 {@code MainChainBoundaryGuardTest} 机器核对（逐值反射核对字面名在册，零新增即通过）。</p>
 *
 * <p><b>R2-⑥ 的两条新增结论位</b>（{@link #ANSWER_FABRICATED_URL}／
 * {@link #ANSWER_VALIDATION_FAILED}）仍然遵守同一纪律：二者回读的
 * {@code FABRICATED_URL} 与 {@code GENERATION_VALIDATION_FAILED} 都是既有
 * {@code RagErrorCode} 的在册字面（见 {@code RagOrchestrator} 生成后核验支路，
 * 本链不另立第三套核验语义），故本代<b>成员由 16 增至 18，错误码面零扩张</b>。
 * 新增位落在 {@link Category#FAILURE}：模型产出的内容不可信时必须可数、可报警，
 * 不得计入 {@link Category#REJECTION}（那是安全／入参面的预期拒绝，混桶会让幻觉率
 * 在审计面上伪装成越权拦截）。</p>
 *
 * <p>为什么还要再造一层结论而不是直接用 {@code RagErrorCode}：{@code RagErrorCode} 是
 * 「RAG 单次问答的失败原因」，它表达不了本链的路由结论（建单意图要移交工作流、
 * 工具意图要移交工具面、越界要拒答）。这些不是错误，是<b>正常分流</b>；
 * 若硬套错误码，就得为「移交」造一个新码位，正是本代禁止的动作。故分层登记、只读回名字。</p>
 *
 * <p>{@link Category} 是本枚举存在的第二个理由，也是结论对照表「归类」列的取值源：
 * 身份缺失、入参违规、越权拒绝都是<b>预期结论</b>（不计入故障告警），
 * 而超时、依赖不可用、端口违约是<b>运维故障</b>（必须可数、可报警），
 * 分流与成功产出则两者都不是。把四类混成一类，
 * 会让安全测试的正常拒绝在监控面上伪装成服务不稳定，
 * 也会让端口接线错误在审计面上伪装成正常分流。四类的划分是<b>互斥且穷尽</b>的
 * （由 {@code StageContractTableTest} C-28 逐值核对）。</p>
 */
public enum ChainVerdict {

    /** 已生成答案：四阶段全通过，且生成结论为成功。 */
    ANSWERED("已回答", null, "SUCCESS", ChainStage.ANSWER_GENERATE, Category.ANSWER),

    /** 合法空检索：检索成功但无命中，按既有不变量跳过生成（不调模型）。 */
    NO_EVIDENCE("无可用证据", "NO_EVIDENCE", "SUCCESS", ChainStage.RAG_RETRIEVE, Category.ROUTING),

    /** 需澄清：意图不可判定或证据不足以定位问题，要求补充信息。 */
    NEEDS_CLARIFICATION("需澄清", "MISSING_REQUIRED_CONTEXT", "SUCCESS",
            ChainStage.INTENT_CLASSIFY, Category.ROUTING),

    /** 越界拒答：与设备知识域无关或命中拒答面，不检索、不生成。 */
    OUT_OF_SCOPE("越界拒答", "UNSUPPORTED_CLAIM", "SUCCESS",
            ChainStage.INTENT_CLASSIFY, Category.ROUTING),

    /** 移交工作流：建单/报修类意图，交由 D64 六节点链（含人工裁决）处理。 */
    HANDOFF_WORKFLOW("移交工作流", null, "SUCCESS", ChainStage.INTENT_CLASSIFY, Category.ROUTING),

    /** 移交工具面：设备状态、工单进度、备件与库存等结构化查询，走原生工具／MCP 门面。 */
    HANDOFF_TOOL("移交工具面", null, "SUCCESS", ChainStage.INTENT_CLASSIFY, Category.ROUTING),

    /** 入参违规：问题空白、超长或形状不合法，链首即止。 */
    INPUT_REJECTED("入参违规", "INVALID_QUESTION", "PARAM_INVALID",
            ChainStage.INPUT_VALIDATE, Category.REJECTION),

    /** 身份不可信：无服务端主体或主体字段缺失（缺可信身份即 fail-closed，不触业务面）。 */
    PRINCIPAL_UNTRUSTED("身份不可信", null, "APPROVAL_UNAUTHORIZED",
            ChainStage.INPUT_VALIDATE, Category.REJECTION),

    /** 必要配置缺失：主链成立所需的装配项缺失（如身份源或参数配置），拒绝执行而非降级放行。 */
    CONFIG_MISSING("必要配置缺失", null, "AI_CONFIG_ERROR",
            ChainStage.INPUT_VALIDATE, Category.REJECTION),

    /** 可见域拒绝：检索面在取数前判定主体无权取该域数据（与身份缺失分家：已过身份闸）。 */
    SCOPE_DENIED("可见域拒绝", null, "APPROVAL_UNAUTHORIZED",
            ChainStage.RAG_RETRIEVE, Category.REJECTION),

    /** 端口异常：端口返回 {@code null} 或抛出不受控异常，自相矛盾的证据不能当作正常结论。 */
    PORT_FAILURE("端口异常", null, "SYSTEM_ERROR", null, Category.FAILURE),

    /** 模型未配置：需要生成但无可用 ChatModel（既有 NOT_CONFIGURED 语义，不伪装成功）。 */
    MODEL_UNCONFIGURED("模型未配置", "MODEL_NOT_CONFIGURED", "AI_CONFIG_ERROR",
            ChainStage.ANSWER_GENERATE, Category.FAILURE),

    /** 检索面不可用：向量检索依赖故障（与 {@link #NO_EVIDENCE} 严格分家）。 */
    RETRIEVAL_UNAVAILABLE("检索不可用", "RETRIEVAL_FAILED", "DATA_SOURCE_UNAVAILABLE",
            ChainStage.RAG_RETRIEVE, Category.FAILURE),

    /** 模型超时：韧性层判读超时，回读既有 {@code GENERATION_TIMEOUT}，本代不自动重试。 */
    ANSWER_TIMEOUT("模型超时", "GENERATION_TIMEOUT", "AI_UNAVAILABLE",
            ChainStage.ANSWER_GENERATE, Category.FAILURE),

    /** 生成失败：模型面非超时类故障。 */
    ANSWER_UNAVAILABLE("生成失败", "GENERATION_FAILED", "AI_UNAVAILABLE",
            ChainStage.ANSWER_GENERATE, Category.FAILURE),

    /** 模型空响应：调用成功但内容为空，按受控失败处理（既有 {@code EMPTY_RESPONSE} 语义）。 */
    ANSWER_EMPTY("空响应", "EMPTY_RESPONSE", "AI_UNAVAILABLE",
            ChainStage.ANSWER_GENERATE, Category.FAILURE),

    /**
     * 来源全部失效：证据在响应前被权威核验面全部剔除（生命周期删除／归属不符／未生效），
     * 链不外发答案。<b>本位的 {@code ragErrorCodeName} 故意为 {@code null}</b>：真实原因有三条
     * （{@code CITATION_TARGET_DELETED}／{@code CITATION_OWNERSHIP_MISMATCH}／
     * {@code EVIDENCE_NOT_EFFECTIVE}），由 {@link StageTrace#reasonCode()} 携带精确字面，
     * 这里若钉死其中一条就是在伪造证据。
     */
    EVIDENCE_REVOKED("来源全部失效", null, "SUCCESS",
            ChainStage.RAG_RETRIEVE, Category.UNVERIFIED),

    /**
     * 伪造引用：模型产出了内容，但既有权威核验面（{@code ResponseValidationService}）判其含
     * 危险协议或无来源支撑的链接，链<b>不外发该文本</b>。回读既有 {@code FABRICATED_URL} 字面。
     */
    ANSWER_FABRICATED_URL("伪造引用", "FABRICATED_URL", "SUCCESS",
            ChainStage.ANSWER_GENERATE, Category.UNVERIFIED),

    /**
     * 核验未通过：答案有产出但事实性断言缺证据支撑或引用与断言错配（既有
     * {@code GENERATION_VALIDATION_FAILED} 语义），链不外发该文本。
     */
    ANSWER_UNVERIFIED("核验未通过", "GENERATION_VALIDATION_FAILED", "SUCCESS",
            ChainStage.ANSWER_GENERATE, Category.UNVERIFIED);

    /**
     * 结论归类（四类互斥穷尽）。计数口径由此唯一表达，禁在观测面另写 switch。
     */
    public enum Category {
        /** 成功产出（唯一可携带答案文本的一类）。 */
        ANSWER("成功产出"),
        /** 正常分流（移交、澄清、无证据、越界，属预期业务结论）。 */
        ROUTING("正常分流"),
        /** 预期拒绝（安全面与入参面，进审计计数，不进故障告警）。 */
        REJECTION("预期拒绝"),
        /** 运维故障（依赖不可用、超时与端口违约，必须可数可报警）。 */
        FAILURE("运维故障"),
        /**
         * 产出未采信（R2-⑥ 新增桶）：模型有产出或证据曾可用，但被既有<b>权威核验面</b>拦下，
         * 链不外发。既不属运维故障（服务没挂，报警口径不同），也不属预期拒绝（不是安全／入参面）。
         * 混进任一侧都会失去「幻觉率」这一独立指标。
         */
        UNVERIFIED("产出未采信");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        /** 中文归类名（结论对照表同源取值位）。 */
        public String label() {
            return label;
        }
    }

    private final String label;
    private final String ragErrorCodeName;
    private final String resultCodeName;
    private final ChainStage terminalStage;
    private final Category category;

    ChainVerdict(String label, String ragErrorCodeName, String resultCodeName,
                 ChainStage terminalStage, Category category) {
        this.label = label;
        this.ragErrorCodeName = ragErrorCodeName;
        this.resultCodeName = resultCodeName;
        this.terminalStage = terminalStage;
        this.category = category;
    }

    /** 中文结论名（文档与时序导出同源取值位）。 */
    public String label() {
        return label;
    }

    /** 既有 {@code RagErrorCode} 的字面名；非 RAG 语义（分流/身份/配置）时为 {@code null}。 */
    public String ragErrorCodeName() {
        return ragErrorCodeName;
    }

    /** 既有 {@code ResultCode} 的字面名（恒非空；本代不新增码位，只回读名字）。 */
    public String resultCodeName() {
        return resultCodeName;
    }

    /** 该结论在链上定型的阶段（守卫据此核对「结论必须与其终止阶段一致」，防串档）。
     * {@code null} 只出现在 {@link #PORT_FAILURE}：端口异常可在任意阶段发生，不声明阶段。 */
    public ChainStage terminalStage() {
        return terminalStage;
    }

    /** 结论归类（计数与告警口径的唯一来源）。 */
    public Category category() {
        return category;
    }

    /** 是否为成功产出答案（唯一带可用答案文本的结论）。 */
    public boolean isAnswered() {
        return this == ANSWERED;
    }

    /** 是否为运维故障（与 {@link #category()} 同源，禁两处各写一套判定）。 */
    public boolean isOperationalFailure() {
        return category == Category.FAILURE;
    }

    /** 是否为业务预期拒绝（属安全／入参面，不计入故障告警）。 */
    public boolean isBusinessRejection() {
        return category == Category.REJECTION;
    }

    /** 是否为「产出未采信」（有模型产出或有证据，但被权威核验面拦下；与 {@link #category()} 同源）。 */
    public boolean isUnverified() {
        return category == Category.UNVERIFIED;
    }

    /** 是否需要链外能力接管（工作流或工具面）。 */
    public boolean requiresHandoff() {
        return this == HANDOFF_WORKFLOW || this == HANDOFF_TOOL;
    }

    /**
     * 是否未调用模型（安全断言位：拒绝路径必须落在此集合内）。
     *
     * <p><b>R2-⑥ 的修订点</b>：本位是「已调用模型」清单的取反，清单为
     * {ANSWERED, ANSWER_TIMEOUT, ANSWER_UNAVAILABLE, ANSWER_EMPTY, MODEL_UNCONFIGURED,
     * ANSWER_FABRICATED_URL, ANSWER_UNVERIFIED}。两条核验结论<b>必须</b>登记在内——
     * 它们是模型已经产出、随后才被权威核验面拦下的路径；若漏登记，安全测试就会对着
     * 一段真实发生的模型调用宣布「零调用」成立（假绿）。新增结论位时，本清单是
     * 必须复核的位点，由 {@code MainChainFailureSemanticsTest} 逐值钉住。</p>
     */
    public boolean modelNotCalled() {
        return this != ANSWERED
                && this != ANSWER_TIMEOUT
                && this != ANSWER_UNAVAILABLE
                && this != ANSWER_EMPTY
                && this != MODEL_UNCONFIGURED
                && this != ANSWER_FABRICATED_URL
                && this != ANSWER_UNVERIFIED;
    }
}
