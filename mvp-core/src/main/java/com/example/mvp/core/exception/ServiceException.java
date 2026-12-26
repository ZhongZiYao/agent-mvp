package com.example.mvp.core.exception;

/**
 * 服务端错误 —— <b>「我们的问题」</b>。
 *
 * <p>典型场景：模型调用失败、状态存储不可用、外部依赖超时、代码里的逻辑 bug。</p>
 *
 * <p><b>⚠️ 与 {@link ClientException} 的区别</b>：客户端错误<b>重试有意义</b>（改参数再来一次），
 * 服务端错误<b>重试可能也有意义</b>（对方服务恢复后重试）但<b>必须记进监控</b> ——
 * 客户端错误是常态，服务端错误是事故。</p>
 *
 * <p><b>⚠️ 消息不要带内部细节</b>：这个异常的 message 会被全局处理器放进响应体返回给前端。
 * 堆栈、内部路径、SQL 语句、密钥片段<b>一律不能进 message</b> ——
 * 详见 {@code GlobalExceptionHandler} 里「对外只给 message，对内才给堆栈」的处理。</p>
 */
public class ServiceException extends AbstractException {

    private static final long serialVersionUID = 1L;

    public ServiceException(int code, String message) {
        super(code, message);
    }

    public ServiceException(int code, String message, Throwable cause) {
        super(code, message, cause);
    }

    @Override
    protected int defaultCode() {
        return com.example.mvp.core.common.ErrorCode.INTERNAL_ERROR;
    }
}
