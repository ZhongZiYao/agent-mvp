package com.example.mvp.exception;

import com.example.mvp.common.ErrorCode;
import com.example.mvp.common.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * 全局异常处理 —— <b>把异常翻译成统一响应体</b>。
 *
 * <h3>三条纪律</h3>
 * <ol>
 *   <li><b>对外只给 message，对内才给堆栈</b>：
 *       业务异常返回自己的 message；未识别的异常返回「系统繁忙」+ 通用码，
 *       <b>堆栈只进日志，不进响应体</b> —— 堆栈里有路径、类名、偶尔还有 SQL。</li>
 *   <li><b>兜底 handler 必须存在</b>：{@code @ExceptionHandler(Exception.class)}
 *       是最后一道网。没有它，任何没被专门处理的异常都会以 Spring 默认格式返回
 *       —— 那是一坨带堆栈的 JSON，<b>前端拿不到错误码，也没法统一处理</b>。</li>
 *   <li><b>HTTP 状态码与业务码分离</b>：HTTP 层用 200 + body 里的 code 表达业务失败
 *       （前端只判断 body.code），只有「请求本身不合法」才用 4xx。
 *       <b>两套码混用是前端最常见的坑</b>。</li>
 * </ol>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 业务异常 —— <b>已知、可预期</b>。
     *
     * <p>返回它自己的错误码与 message，<b>不记 error 日志</b>（这是常态，不是事故）。
     */
    @ExceptionHandler(AbstractException.class)
    @ResponseStatus(HttpStatus.OK)
    public Result<Void> handleBusiness(AbstractException e) {
        log.warn("[business] code={} message={}", e.getCode(), e.getMessage());
        return Result.failure(e.getCode(), e.getMessage());
    }

    /**
     * 参数校验失败 —— {@code @Valid} 的结果。
     *
     * <p>把<b>所有</b>字段错误拼成一条消息返回，
     * 而不是只报第一个 —— 前端一次就能把表单全部标红。</p>
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.OK)
    public Result<Void> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(this::describeFieldError)
                .collect(Collectors.joining("；"));
        log.warn("[validation] {}", message);
        return Result.failure(ErrorCode.INVALID_PARAM, message.isEmpty() ? "参数校验失败" : message);
    }

    /** 单个字段错误 → 「字段名: 提示」。 */
    private String describeFieldError(FieldError error) {
        String field = error.getField();
        String detail = error.getDefaultMessage();
        return field + ": " + (detail == null ? "不合法" : detail);
    }

    /**
     * 请求体读不出来 —— 典型是 JSON 格式错或中文编码不对。
     *
     * <p>⚠️ <b>这条 handler 的存在救过一次命</b>：agent-mvp 曾出现「传中文一律 400」，
     * 而 Spring 默认的 400 响应<b>不带任何业务错误码</b>，
     * 前端只能看到 {@code "Bad Request"} —— 排查时完全不知道是编码问题还是字段问题。
     * 有这条 handler，至少能给出「请求体格式错误」这个明确信号。</p>
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.OK)
    public Result<Void> handleUnreadable(HttpMessageNotReadableException e) {
        log.warn("[unreadable] {}", e.getMessage());
        return Result.failure(ErrorCode.INVALID_PARAM, "请求体格式错误（请检查 JSON 与字符编码）");
    }

    /**
     * 兜底 —— <b>最后一道网</b>。
     *
     * <p>⚠️ <b>这里只给通用 message，不把 {@code e.getMessage()} 透出去</b>：
     * 未预期的异常消息里常含内部路径、SQL、连接串片段。
     * <b>堆栈完整进日志（error 级别），前端只看到「系统繁忙」+ 通用码。</b></p>
     */
    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.OK)
    public Result<Void> handleUnexpected(Exception e) {
        // error 级别 + 完整堆栈 —— 这是事故，要能告警
        log.error("[unexpected] {}", e.getMessage(), e);
        return Result.failure(ErrorCode.INTERNAL_ERROR, "系统繁忙，请稍后重试");
    }
}
