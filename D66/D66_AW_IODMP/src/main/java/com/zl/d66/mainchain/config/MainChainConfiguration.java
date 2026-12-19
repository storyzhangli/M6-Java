package com.zl.d66.mainchain.config;

import com.zl.d66.access.AccessPolicyService;
import com.zl.d66.mainchain.DeterministicMainChain;
import com.zl.d66.mainchain.ServiceBackedChainPorts;
import com.zl.d66.rag.citation.CitationVerificationService;
import com.zl.d66.rag.config.RagProperties;
import com.zl.d66.rag.context.ContextAssemblyService;
import com.zl.d66.rag.generation.GenerationService;
import com.zl.d66.rag.retrieval.RagRetrievalService;
import com.zl.d66.rag.validation.ResponseValidationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 主链装配（R2-④ 落地：把「接缝可编译」推进到「运行期真的接得上」）。
 *
 * <p><b>为什么装配集中在本件，而不是给 {@code ServiceBackedChainPorts} 直接挂
 * {@code @Component}</b>：本链有一个<b>必须唯一可审</b>的危险位——
 * {@code devModeAllowed}（权限 Bean 缺席时是否放行）。若把注解贴在类上并用字段注入，
 * 这个位就只能靠「构造参数默认值」隐式成立，接线正确性退化成读代码时的信任；
 * 显式 {@code @Bean} 让它变成一个可被机器核对的单点：全仓只有本件调用
 * {@link ServiceBackedChainPorts#production}，而该方法根本没有开发模式入参
 * （由 {@code MainChainBoundaryGuardTest} G-17 扫描 {@code src/main} 核对）。</p>
 *
 * <p><b>{@code AccessPolicyService} 用 {@link ObjectProvider} 取，其余协作者直接声明为入参</b>：
 * 前者在 {@code app.access.enabled=false} 时本就不存在（既有条件装配事实），
 * 若强行要求会让开发环境启不来；此处刻意让它可缺席，缺席后链在阶段 1 即以
 * {@code CONFIG_MISSING／ACCESS_POLICY_ABSENT} <b>fail-closed 拒绝</b>，
 * 并把缺席事实写在启动日志里——「起得来但每次拒」优于「起不来」与「起得来且照查不误」两者。
 * 其余五件（检索、组装、生成、RAG 配置、两个核验件）是主链成立的硬前提，
 * 缺任一即装配失败，不做静默降级。</p>
 *
 * <p><b>本件不引入新配置键</b>：{@code application.yml} 里没有任何
 * {@code chain}／{@code devMode} 相关项，也没有 {@code @ConditionalOnProperty}
 * 开关——主链是否可用只由既有 Bean 是否在位决定，避免「改一行配置就绕过身份闸」
 * （沿 D60 R2 P0 的同一纪律）。</p>
 */
@Configuration
public class MainChainConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MainChainConfiguration.class);

    /**
     * 生产安全形态端口：权限 Bean 缺席时以 {@code null} 注入，
     * 由端口在阶段 1 fail-closed；核验两件必传（缺席即启动失败）。
     */
    @Bean
    public ServiceBackedChainPorts serviceBackedChainPorts(
            ObjectProvider<AccessPolicyService> accessPolicyProvider,
            RagRetrievalService retrievalService,
            ContextAssemblyService contextAssemblyService,
            GenerationService generationService,
            RagProperties ragProperties,
            CitationVerificationService citationVerificationService,
            ResponseValidationService responseValidationService) {
        AccessPolicyService accessPolicy = accessPolicyProvider.getIfAvailable();
        if (accessPolicy == null) {
            log.warn("主链装配未见 AccessPolicyService（app.access.enabled=false 或未装配）："
                    + "主链仍以 fail-closed 形态注册，任何请求都会在输入校验阶段被拒绝，"
                    + "不会退化为无权限过滤的检索");
        }
        return ServiceBackedChainPorts.production(accessPolicy, retrievalService,
                contextAssemblyService, generationService, ragProperties,
                citationVerificationService, responseValidationService);
    }

    /**
     * 主链引擎单例：时钟位固定为 {@code System::nanoTime}（只取差值，不读挂钟），
     * 计数位随实例走，禁在运行期重建该 Bean（否则观测面计数被清零而无人知晓）。
     */
    @Bean
    public DeterministicMainChain deterministicMainChain(ServiceBackedChainPorts chainPorts) {
        return DeterministicMainChain.create(chainPorts);
    }
}
