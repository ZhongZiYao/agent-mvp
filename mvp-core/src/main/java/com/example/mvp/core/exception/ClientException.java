package com.example.mvp.core.exception;

/**
 * 客户端错误 —— <b>「用户/调用方的问题」</b>。
 *
 * <p>典型场景：参数非法、没登录、权限不足、要操作的资源不存在、状态不允许当前操作。</p>
 *
 * <p><b>⚠️ 语义边界</b>：抛这个异常意味着「<b>重试没有意义</b>」——
 * 调用方必须先改变自己的行为（改参数、带凭证、换状态）才能成功。
 * 这条边界很重要：把「数据库连接失败」也归到客户端错误，
 * 监控上就会把它算成「用户的错」，从而掩盖真实的基础设施故障。</p>
 */
public class ClientException extends AbstractException {

    private static final long serialVersionUID = 1L;

    public ClientException(int code, String message) {
        super(code, message);
    }

    public ClientException(int code, String message, Throwable cause) {
        super(code, message, cause);
    }

    @Override
    protected int defaultCode() {
        return com.example.mvp.core.common.ErrorCode.INVALID_PARAM;
    }
}
