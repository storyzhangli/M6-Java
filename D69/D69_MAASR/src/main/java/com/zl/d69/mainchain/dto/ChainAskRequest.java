package com.zl.d69.mainchain.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 主链问答入参（HTTP 面，R2-⑤）。
 *
 * <p><b>本 DTO 里没有身份字段</b>：没有 {@code userId}／{@code tenantId}／{@code role}，
 * 也没有任何 token 位。主链的可信身份唯一来源是服务端
 * {@code AccessPolicyService.requireCurrent()}（阶段 1 内部取得），调用方自报的身份
 * 一律不采信——这条纪律沿 D60 R2 P0（缺可信身份即 fail-closed）与 D64 的适配器口径，
 * 并由 {@code ChainAskControllerTest} 以「请求体塞入 userId 也不改变判定」反向钉住。</p>
 *
 * <p>校验位与端口常量同值（{@code ServiceBackedChainPorts.MAX_QUESTION_CODE_POINTS}=2000、
 * {@code MIN_TOP_K}=1、{@code MAX_TOP_K}=20、{@code ChainRequest.MAX_ID_CODE_POINTS}=64）：
 * 在入口先拒一次（返回 400 族），端口内再判一次（返回 {@code INPUT_REJECTED}）——
 * 两处取值同源，不另立第三套边界。</p>
 *
 * @param chainId       链运行标识（调用方生成的追溯位，字符域同 {@code ChainRequest}）
 * @param sessionId     会话标识（仅溯源，不参与任何判定）
 * @param question      问题文本（不可空白；长度上限与既有 RAG 入口同值）
 * @param deviceModel   设备型号（可空，仅作分类词面输入）
 * @param rawFaultCode  原始故障码（可空，服务端归一，空值折叠 {@code NA}）
 * @param requestedTopK 检索上限（可空＝取既有 {@code RagProperties.defaultTopK}）
 */
public record ChainAskRequest(

        @NotBlank(message = "chainId 不能为空")
        @Pattern(regexp = "[A-Za-z0-9_-]{1,64}", message = "chainId 只允许字母数字下划线短横线，长度 1-64")
        String chainId,

        @NotBlank(message = "sessionId 不能为空")
        @Pattern(regexp = "[A-Za-z0-9_-]{1,64}", message = "sessionId 只允许字母数字下划线短横线，长度 1-64")
        String sessionId,

        @NotBlank(message = "问题不能为空")
        @Size(max = 2000, message = "问题长度超限")
        String question,

        @Size(max = 128, message = "设备型号超长")
        String deviceModel,

        @Size(max = 128, message = "故障码超长")
        String rawFaultCode,

        @Min(value = 1, message = "topK 须为正")
        @Max(value = 20, message = "topK 上限 20")
        Integer requestedTopK) {
}
