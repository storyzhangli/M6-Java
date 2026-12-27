package com.zl.d74.common;

import com.zl.d74.common.AiConfigurationException;
import com.zl.d74.common.Result;
import com.zl.d74.common.ResultCode;
import com.zl.d74.resilience.ModelInvocationException;
import com.zl.d74.workflow.WorkflowRun;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * 全局异常处理器。
 *
 * <p>将各类异常归一为统一 {@link Result} 结构（HTTP 状态保持 200，业务结果通过 code 区分）。
 * 该「恒 200」契约的<b>唯一例外</b>见 {@link #handleRoutingFamily(Exception)}：请求根本没进入
 * 业务层的容器级异常（未注册路由 / 方法不支持 / 媒体类型不支持）按 HTTP 原语义回 4xx。
 * 对外响应<b>只包含固定/安全提示，绝不回显异常堆栈、上游原始报文、请求头或 API Key</b>；
 * 详细诊断信息仅写入服务端日志。</p>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * Bean Validation 注解校验失败（@NotBlank / @Size 等）。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<Void> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(FieldError::getDefaultMessage)
                .orElse(ResultCode.PARAM_INVALID.getMsg());
        log.warn("参数校验失败: {}", detail);
        return Result.fail(ResultCode.PARAM_INVALID.getCode(), detail);
    }

    /**
     * 约束违反、请求体不可读/缺失、以及业务层主动抛出的非法参数（如可配置长度上限）。
     */
    @ExceptionHandler({
            ConstraintViolationException.class,
            HttpMessageNotReadableException.class,
            IllegalArgumentException.class
    })
    public Result<Void> handleBadRequest(Exception ex) {
        String detail;
        if (ex instanceof IllegalArgumentException && ex.getMessage() != null) {
            detail = ex.getMessage();
        } else if (ex instanceof ConstraintViolationException && ex.getMessage() != null) {
            detail = ex.getMessage();
        } else {
            detail = "请求体缺失或格式非法，需要 JSON 报文且包含 message 字段";
        }
        log.warn("请求参数异常: {}", detail);
        return Result.fail(ResultCode.PARAM_INVALID.getCode(), detail);
    }

    /**
     * 数据库完整性冲突（如 template_id 唯一约束在并发创建时兜底）。
     * 对外只给稳定业务提示，SQL 状态与约束名仅写服务端日志，不回显数据库细节。
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public Result<Void> handleDataIntegrity(DataIntegrityViolationException ex) {
        log.warn("数据库完整性约束冲突，异常类型: {}", ex.getClass().getSimpleName());
        return Result.fail(ResultCode.PARAM_INVALID.getCode(), "数据冲突或唯一约束校验失败，请检查业务标识是否重复");
    }

    /**
     * 容器级 multipart 大小超限（第一道防线）。
     * 对外给稳定提示，不回显容器配置细节。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Result<Void> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        log.warn("上传文件超过容器 multipart 大小限制");
        return Result.fail(ResultCode.PARAM_INVALID.getCode(), "上传文件大小超过服务端允许上限");
    }

    /**
     * 真实模式下密钥缺失/占位等配置问题，调用前拦截，未产生外部请求。
     */
    @ExceptionHandler(AiConfigurationException.class)
    public Result<Void> handleAiConfiguration(AiConfigurationException ex) {
        // 该消息为系统自定义安全文案，不含密钥，可入日志；对外仍返回稳定的统一提示
        log.error("AI 配置校验失败: {}", ex.getMessage());
        return Result.fail(ResultCode.AI_CONFIG_ERROR);
    }

    /**
     * Spring AI 不可重试异常：上游 4xx（含 401 鉴权失败、参数错误）。
     * 仅记录异常类型，不记录可能含上游报文的 message，更不记录请求头。
     */
    @ExceptionHandler(NonTransientAiException.class)
    public Result<Void> handleNonTransient(NonTransientAiException ex) {
        log.error("AI 客户端/鉴权异常，异常类型: {}", ex.getClass().getSimpleName());
        return Result.fail(ResultCode.AI_CONFIG_ERROR);
    }

    /**
     * Spring AI 可重试异常：上游 5xx/超时/限流且重试耗尽。
     */
    @ExceptionHandler(TransientAiException.class)
    public Result<Void> handleTransient(TransientAiException ex) {
        log.error("AI 服务端临时异常且重试耗尽，异常类型: {}", ex.getClass().getSimpleName());
        return Result.fail(ResultCode.AI_UNAVAILABLE);
    }

    /**
     * 应用层韧性支持抛出的统一异常：按其携带的内部分类映射业务码。
     * 仅记录分类与异常类型，不回显上游报文、堆栈或请求头。
     */
    @ExceptionHandler(ModelInvocationException.class)
    public Result<Void> handleModelInvocation(ModelInvocationException ex) {
        log.error("模型调用失败，分类: {}，异常类型: {}",
                ex.getCategory(), ex.getClass().getSimpleName());
        return Result.fail(ex.getCategory().getResultCode());
    }

    /**
     * 容器级「请求未进入业务层」异常族：未注册路由 / 方法不支持 / 媒体类型不支持。
     *
     * <p><b>为什么单列（(M4/D54) D116 的主流修法，2026-12-08 用户裁决授权）</b>：此前三类容器异常
     * 全部落入兜底 {@link #handleUnexpected(Exception)}，被折成 HTTP 200 + {@code code=5000}
     * 「系统繁忙」。后果有两层：① 调用方无法分辨「我把路径 / 动词 / Content-Type 写错了」与
     * 「服务端真的故障了」，故障告警被调用方缺陷污染；② 与测试层自相矛盾——MockMvc 侧
     * （standalone 装配只挂 {@code AccessDeniedAdvice}，不挂本类），真实容器同一请求却回 200/5000，
     * 同一异常两套语义。</p>
     *
     * <p><b>修法</b>：按 RFC 9110 回原生状态码（404 / 405 / 415），响应体仍是统一 {@link Result}，
     * 且 {@code code} 取与状态码同值，使只看 body 的旧调用方同样可辨。「恒 200」契约只覆盖
     * <b>业务结果</b>（参数、权限、领域冲突、系统故障），不覆盖「请求未进入业务层」这一传输面事实。</p>
     *
     * <p><b>未扩 {@link ResultCode} 封闭枚举</b>（L1，本轮未获该项授权）：可辨识性由 HTTP 状态码
     * 与固定文案承载；异常类型只写服务端日志，对外不说存在哪些正确路径（防路径探测外泄）。</p>
     */
    @ExceptionHandler({
            NoHandlerFoundException.class,
            NoResourceFoundException.class,
            HttpRequestMethodNotSupportedException.class,
            HttpMediaTypeNotSupportedException.class
    })
    public ResponseEntity<Result<Void>> handleRoutingFamily(Exception ex) {
        HttpStatus status = routingStatus(ex);
        // 只记类型与状态码：不回显请求体、请求头与完整路径
        log.warn("请求未达业务层，异常类型={}，按 HTTP 语义回 {}",
                ex.getClass().getSimpleName(), status.value());
        return ResponseEntity.status(status).body(Result.fail(status.value(), routingHint(ex)));
    }

    /** 异常类型 -&gt; HTTP 状态码的唯一映射点（禁在别处重复判定，防两套码面漂移）。 */
    private static HttpStatus routingStatus(Exception ex) {
        if (ex instanceof HttpRequestMethodNotSupportedException) {
            return HttpStatus.METHOD_NOT_ALLOWED;
        }
        if (ex instanceof HttpMediaTypeNotSupportedException) {
            return HttpStatus.UNSUPPORTED_MEDIA_TYPE;
        }
        return HttpStatus.NOT_FOUND;
    }

    /** 对外稳定文案：只说哪一类写错了，不说服务上有哪些可用路径。 */
    private static String routingHint(Exception ex) {
        if (ex instanceof HttpRequestMethodNotSupportedException) {
            return "该资源不支持此请求方法，请核对 HTTP 动词";
        }
        if (ex instanceof HttpMediaTypeNotSupportedException) {
            return "请求内容类型不被支持，请使用 application/json";
        }
        return "请求的路径不存在，请核对接口前缀与路径变量";
    }

    /**
     * 工作流终态再投拒（D241 落实，2026-12-27 批文「全走推荐」）：链已终态、三账不变，
     * 客户端重试无意义。此前该异常落 {@link #handleUnexpected(Exception)} 兜底，
     * 用户可见语义被折叠成 5000「系统繁忙」（D74-R1 boot 14:26:38 栈实证）。
     * 本分支只改**可辨识性**——复用封闭码表既有 {@link ResultCode#TICKET_DRAFT_CONFLICT}
     * （4090，语义恰为「终态、裁决未生效」），零新增码、零改动异常类与链行为。
     */
    @ExceptionHandler(WorkflowRun.ReplayMismatchException.class)
    public Result<Void> handleWorkflowReplayMismatch(WorkflowRun.ReplayMismatchException ex) {
        log.warn("工作流终态再投被拒：{}", ex.getMessage());
        return Result.fail(ResultCode.TICKET_DRAFT_CONFLICT);
    }

    /**
     * 兜底异常：完整堆栈仅写入服务端日志，对外返回通用提示。
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleUnexpected(Exception ex) {
        log.error("未预期的系统异常", ex);
        return Result.fail(ResultCode.SYSTEM_ERROR);
    }
}
