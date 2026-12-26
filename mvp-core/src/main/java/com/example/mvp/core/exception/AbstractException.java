package com.example.mvp.core.exception;

import com.example.mvp.core.common.ErrorCode;

/**
 * 业务异常基类 —— <b>所有自定义异常的根</b>。
 *
 * <p><b>为什么要有基类</b>：全局异常处理器要能<b>用一套逻辑</b>接住所有业务异常
 * （取出错误码与提示、塞进统一响应体），而不必为每种异常写一个 handler。
 * 没有基类，就只能靠 {@code @ExceptionHandler} 逐个枚举，
 * <b>漏掉一个异常 ⇒ 它就以 500 的裸栈返回给前端</b>。</p>
 *
 * <p><b>继承体系</b>：</p>
 * <pre>
 *   AbstractException（本类）
 *     ├── ClientException  参数非法 / 权限不足 / 资源不存在 —— 4xx 语义
 *     └── ServiceException  业务状态冲突 / 外部依赖失败     —— 5xx 语义
 * </pre>
 *
 * <p><b>⚠️ 一条纪律</b>：业务异常<b>只在能被预期的地方抛</b>
 * （参数校验失败、资源不存在、状态不允许）。
 * <b>「代码写错了」要抛 RuntimeException，不要抛业务异常</b> ——
 * 否则真正的 bug 会被伪装成「业务错误」，前端拿到 4xx 就不会报警，
 * 线上就静默地错了。</p>
 */
public abstract class AbstractException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 错误码。 */
    private final int code;

    protected AbstractException(int code, String message) {
        super(message);
        this.code = code;
    }

    protected AbstractException(int code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    /** 业务异常的默认错误码。 */
    protected abstract int defaultCode();

    /**
     * 抛出参数非法异常。
     *
     * @param message 给用户看的提示
     */
    public static AbstractException invalidParam(String message) {
        return new ClientException(ErrorCode.INVALID_PARAM, message);
    }
}
