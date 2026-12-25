package com.zl.d72.mainchain;

import com.zl.d72.mainchain.ChainPorts;
import com.zl.d72.mainchain.ChainStage;

/**
 * 主链入参（一次确定性主流程的用户可见字段集）。
 *
 * <p><b>本 record 里没有身份字段</b>：主体只能由 {@link ChainPorts#validate} 从服务端产出
 * （{@code AccessPolicyService}／线程绑定上下文），沿 D64「{@code AgentProposal} 里没有主体字段，
 * 所以『模型自称是管理员』在类型层面不可表达」的同一手法。同理，本 record 不携带
 * {@code AuthContext}、{@code PermissionScope}、租户或部门字段——任何想影响可见域的入参
 * 都在这里被结构性排除。</p>
 *
 * <p>构造期只锁<b>标识形状</b>（链标识与会话标识必须存在且字符域安全），不锁业务合法性：
 * 问题是否空白、是否超长、{@code topK} 是否越界属 {@link ChainStage#INPUT_VALIDATE} 的判定域，
 * 若在构造器直接抛异常，「入参违规」这一结论就永远无法在链上被观测和计数
 * （变成异常而不是结论，正是本线要避免的语义塌缩）。</p>
 *
 * @param chainId       链实例标识（非空、字符域 {@code [A-Za-z0-9_-]}、≤64）
 * @param sessionId     会话标识（同上；用于并发场景的归属核对，禁传身份）
 * @param question      用户问题原文（可为空——空是待判定的入参违规，不是构造失败）
 * @param deviceModel   设备型号（可空，仅作意图分类的事实位）
 * @param rawFaultCode  故障码原文（可空，归一化由校验阶段完成）
 * @param requestedTopK 调用方请求的检索上限（可空；越界由校验阶段拒，缺省由端口取既有默认值）
 */
public record ChainRequest(String chainId,
                           String sessionId,
                           String question,
                           String deviceModel,
                           String rawFaultCode,
                           Integer requestedTopK) {

    /** 标识字符域上限（与会话/链路标识既有口径一致，防把自由文本塞进标识位）。 */
    public static final int MAX_ID_CODE_POINTS = 64;

    /** 问题长度硬上限（超出即入参违规；既有 {@code RagQuestionRequest} 的 2000 为业务上限，本位仅防噪）。 */
    public static final int MAX_QUESTION_CODE_POINTS_HARD = 4000;

    private static final java.util.regex.Pattern ID_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]+");

    public ChainRequest {
        requireId("chainId", chainId);
        requireId("sessionId", sessionId);
        if (question != null && question.codePointCount(0, question.length()) > MAX_QUESTION_CODE_POINTS_HARD) {
            throw new IllegalArgumentException("question 超出硬上限，应由调用方截断: " + chainId);
        }
    }

    private static void requireId(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.codePointCount(0, trimmed.length()) > MAX_ID_CODE_POINTS) {
            throw new IllegalArgumentException(field + " 超出长度上限: " + field);
        }
        if (!ID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(field + " 字符域非法（禁空白与标点）: " + field);
        }
    }

    /** 问题码点数（空视为 0，供校验阶段与文档同源取值）。 */
    public int questionCodePoints() {
        return question == null ? 0 : question.codePointCount(0, question.length());
    }

    /** 问题是否空白（含仅空白）。 */
    public boolean isQuestionBlank() {
        return question == null || question.isBlank();
    }

    /** 是否一个事实位都没有（型号/故障码/问题全空，供澄清判定复用既有「事实不足」口径）。 */
    public boolean hasNoFacts() {
        return isQuestionBlank() && isBlankField(deviceModel) && isBlankField(rawFaultCode);
    }

    private static boolean isBlankField(String value) {
        return value == null || value.isBlank();
    }
}
