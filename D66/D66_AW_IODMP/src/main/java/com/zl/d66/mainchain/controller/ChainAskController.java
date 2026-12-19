package com.zl.d66.mainchain.controller;

import com.zl.d66.common.Result;
import com.zl.d66.mainchain.ChainRequest;
import com.zl.d66.mainchain.ChainRun;
import com.zl.d66.mainchain.DeterministicMainChain;
import com.zl.d66.mainchain.dto.ChainAskRequest;
import com.zl.d66.mainchain.dto.ChainAskResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 主链只读 HTTP 端点（R2-⑤）。
 *
 * <p><b>只读的含义</b>：本端点只做「校验→分类→检索→生成」四阶段纯读链路，
 * 不建单、不写草稿、不落执行记录、不触发任何人工裁决位——链上阶段的
 * {@code RepeatPolicy} 全为读型（{@code StageContracts} 声明，由 G-15 机器核对），
 * 因此重复请求不产生副作用，仅产生观测记录。</p>
 *
 * <p><b>与既有 {@code POST /api/v1/rag/ask} 的关系是「并列对照」而非替换</b>：
 * 老入口走 {@code RagOrchestrator}（含意图澄清与生成前后编排的既有语义），本入口走 D66 主链
 * （带阶段账与封闭结论的分类）。两者共用同一批服务 Bean 与同一套身份闸，
 * 因此同一请求的权限判定、证据集与错误语义必须一致——这一致性由
 * {@code ChainAskControllerTest} 与既有 RAG 面用例对照钉住，老入口行为本代零改动。</p>
 *
 * <p>本类落在 {@code ..controller..} 包路径下，故自动被既有
 * {@code ControllerAccessLogAspect}（切点 {@code execution(public * com.zl..controller..*.*(..))}）
 * 纳入访问日志，越权异常沿用 {@code AccessDeniedAdvice} 与 {@code GlobalExceptionHandler}
 * 的统一收口——本代不新增异常处理面，也不新增权限矩阵位。</p>
 */
@RestController
@RequestMapping("/api/v1/chain")
public class ChainAskController {

    private final DeterministicMainChain mainChain;

    public ChainAskController(DeterministicMainChain mainChain) {
        this.mainChain = mainChain;
    }

    /**
     * 主链问答（只读）。
     *
     * @param request 入参（无身份位；身份由服务端唯一入口取得）
     * @return 统一包装的运行快照投影
     */
    @PostMapping("/ask")
    public Result<ChainAskResponse> ask(@Valid @RequestBody ChainAskRequest request) {
        return Result.success(ChainAskResponse.of(mainChain.run(toChainRequest(request))));
    }

    /**
     * DTO → 链入参（唯一映射位）。
     *
     * <p>刻意不提供从链入参反推 DTO 的方法，也不接受任何身份字段：
     * 调用方能影响的只有形状入参五位，判定所需的主体信息只能在链内部产生。</p>
     */
    static ChainRequest toChainRequest(ChainAskRequest request) {
        return new ChainRequest(request.chainId(), request.sessionId(), request.question(),
                request.deviceModel(), request.rawFaultCode(), request.requestedTopK());
    }
}
