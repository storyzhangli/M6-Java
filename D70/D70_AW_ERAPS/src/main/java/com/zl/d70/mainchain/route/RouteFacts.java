package com.zl.d70.mainchain.route;

import com.zl.d70.mainchain.route.BusinessBranch;

/**
 * 路由事实位（唯一入参载体，<b>禁 {@code Map} 传业务字段</b>，用户硬契约）。
 *
 * <p>本 record 与 D66 的 {@code ChainRequest} 的分工：{@code ChainRequest} 是<b>链</b>的入参
 * （带标识形状校验，无身份字段），本 record 是<b>路由层</b>补齐的分支所需事实
 * （设备号、备件词、工单号、会话位）。之所以另建而不扩 {@code ChainRequest}：
 * 后者是 D66 已发布契约，加字段会动到阶段 1 的形状校验与既有 32 行契约表；
 * 且这些事实位只对细分支有意义，链层刻意保持「问一句话」的最小面。</p>
 *
 * <p><b>身份不在本 record</b>：{@code AuthContext}／{@code PermissionScope} 一律由服务端注入
 * （沿 D64「{@code AgentProposal} 无主体字段，所以模型自称管理员在类型层面不可表达」的同一手法）。
 * 本 record 里出现的一切字段都是<b>可被调用方影响的业务事实</b>，因此其中任何一项都不得被当作授权依据——
 * 授权只看 {@code PermissionScope}。</p>
 *
 * @param question     用户问题原文（词面判定的唯一文本输入）
 * @param deviceSerial 设备编号（T1/T3 与写面的关键入参）
 * @param deviceModel  设备型号（事实补齐位，不参与词面匹配）
 * @param rawFaultCode 故障码原文（可空，归一化沿用既有 {@code normalizeFaultCode} 口径）
 * @param partKeyword  备件名称或编码（T4 用关键词、T5 用编码）
 * @param ticketRef    工单号或工单引用（T3 的替代入参）
 * @param sessionId    会话标识（仅作为工具 {@code ToolContext} 的归属校验输入，非身份）
 */
public record RouteFacts(String question,
                         String deviceSerial,
                         String deviceModel,
                         String rawFaultCode,
                         String partKeyword,
                         String ticketRef,
                         String sessionId) {

    public RouteFacts {
        question = blankToNull(question);
        deviceSerial = blankToNull(deviceSerial);
        deviceModel = blankToNull(deviceModel);
        rawFaultCode = blankToNull(rawFaultCode);
        partKeyword = blankToNull(partKeyword);
        ticketRef = blankToNull(ticketRef);
        sessionId = blankToNull(sessionId);
    }

    /** 便捷构造：只有问题与设备位（多数测试样例与只读分支够用）。
     *  <b>刻意不提供 7 参以上的重载链</b>——分支事实要么显式给，要么为空触发澄清，禁默认值造事实。</p>
     */
    public static RouteFacts ofQuestion(String question, String deviceSerial, String sessionId) {
        return new RouteFacts(question, deviceSerial, null, null, null, null, sessionId);
    }

    /** 问题是否为空（空问题不得进入任何数据面分支）。 */
    public boolean hasQuestion() {
        return question != null;
    }

    /** 词面判定输入文本（无问题即空串，交由词表判为无命中）。 */
    public String lexiconText() {
        return question == null ? "" : question.toLowerCase(java.util.Locale.ROOT);
    }

    /** 是否给出设备编号。 */
    public boolean hasDeviceSerial() {
        return deviceSerial != null;
    }

    /** 是否给出工单引用。 */
    public boolean hasTicketRef() {
        return ticketRef != null;
    }

    /** 是否给出备件位。 */
    public boolean hasPartKeyword() {
        return partKeyword != null;
    }

    /** 是否一个业务事实都没有（只有裸问题）。 */
    public boolean hasNoSupplementaryFacts() {
        return deviceSerial == null && deviceModel == null && rawFaultCode == null
                && partKeyword == null && ticketRef == null;
    }

    /**
     * 该分支所需的关键入参是否齐备。
     *
     * <p>判定表（唯一规则源，路由层与文档同源取此）：</p>
     * <ul>
     *   <li>{@link BusinessBranch#DEVICE_STATUS}：需 {@code deviceSerial}；</li>
     *   <li>{@link BusinessBranch#TICKET_QUERY}：需 {@code deviceSerial} 或 {@code ticketRef} 之一；</li>
     *   <li>{@link BusinessBranch#SPARE_MANUAL}：需 {@code partKeyword}；</li>
     *   <li>{@link BusinessBranch#SPARE_STOCK}：需 {@code partKeyword}；</li>
     *   <li>{@link BusinessBranch#TICKET_DRAFT}：需 {@code deviceSerial}（写面不接受「大概哪台」）；</li>
     *   <li>其余三支（问答／澄清／越界）无硬入参要求。</li>
     * </ul>
     *
     * <p>注意本方法只判<b>事实存在性</b>，不判事实合法性（设备是否存在、是否可见）——
     * 后者属 {@code BranchAuthorizer} 与执行体，混在一起会让「缺参数」与「无权限」两种
     * 对外语义完全不同的结论共用一条代码路径。</p>
     */
    public boolean satisfies(BusinessBranch branch) {
        return switch (branch) {
            case DEVICE_STATUS, TICKET_DRAFT -> hasDeviceSerial();
            case TICKET_QUERY -> hasDeviceSerial() || hasTicketRef();
            case SPARE_MANUAL, SPARE_STOCK -> hasPartKeyword();
            case KNOWLEDGE_QA, CLARIFY, OUT_OF_SCOPE_REJECT -> true;
        };
    }

    /** 缺失事实的中文提示位（转澄清时使用；分支无要求时返回 {@code null}）。 */
    public String missingFactHint(BusinessBranch branch) {
        if (satisfies(branch)) {
            return null;
        }
        return branch.factHint() == null ? "关键信息" : branch.factHint();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
