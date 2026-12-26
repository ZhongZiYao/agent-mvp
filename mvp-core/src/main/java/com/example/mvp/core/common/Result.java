package com.example.mvp.core.common;

import java.io.Serializable;

/**
 * 统一响应体 —— <b>所有 HTTP 出口都返回它</b>。
 *
 * <p><b>为什么要有它</b>：没有统一响应体时，前端要面对
 * 「有的接口返回对象、有的返回 Map、有的直接返回字符串」，
 * 出错时的结构也各不相同 ⇒ 前端的错误处理只能靠 if/else 猜。
 * 统一之后，<b>前端只需判断 {@code code == 0}</b>，其余分支结构相同。</p>
 *
 * <p><b>字段命名与语义</b>：</p>
 * <ul>
 *   <li>{@code code} —— 0 表示成功，非 0 是业务错误码（见 {@code ErrorCode}）；</li>
 *   <li>{@code message} —— 给人看的提示，<b>不用于程序判断</b>；</li>
 *   <li>{@code data} —— 业务数据，失败时为 {@code null}。</li>
 * </ul>
 *
 * @param <T> 业务数据类型
 */
public class Result<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 成功码。 */
    public static final int SUCCESS_CODE = 0;

    private int code;

    private String message;

    private T data;

    public Result() {
    }

    public Result(int code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    /** 成功（无数据）。 */
    public static <T> Result<T> success() {
        return new Result<>(SUCCESS_CODE, "ok", null);
    }

    /** 成功（带数据）。 */
    public static <T> Result<T> success(T data) {
        return new Result<>(SUCCESS_CODE, "ok", data);
    }

    /** 失败（带错误码与提示）。 */
    public static <T> Result<T> failure(int code, String message) {
        return new Result<>(code, message, null);
    }

    public int getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }

    @Override
    public String toString() {
        return "Result{code=" + code + ", message='" + message + "', data=" + data + '}';
    }
}
