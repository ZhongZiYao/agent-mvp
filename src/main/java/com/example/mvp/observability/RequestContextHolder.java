package com.example.mvp.observability;

/**
 * 请求上下文 —— <b>把「当前请求是谁发的」这件事传递下去</b>。
 *
 * <h3>为什么不用 ThreadLocal 直接散着用</h3>
 * <p>裸用 {@code ThreadLocal} 有一堆坑：<b>忘了 remove 就污染下一个请求</b>
 * （线程池复用线程）、<b>异步线程里就取不到了</b>、
 * <b>嵌套调用会覆盖</b>。所以本类做三件事：</p>
 * <ol>
 *   <li><b>set/clear 成对提供</b>，并在拦截器的 {@code afterCompletion} 里强制清理；</li>
 *   <li><b>取值一律走 {@link #getTraceId()} 这一个入口</b>，
 *       不让外部直接碰 ThreadLocal；</li>
 *   <li>取值失败返回 {@code null} 而非抛异常 ——
 *       <b>非 HTTP 线程（定时任务、MQ 消费）里没有 traceId，这是正常情况</b>。</li>
 * </ol>
 */
public final class RequestContextHolder {

    private static final ThreadLocal<String> TRACE_ID = new ThreadLocal<>();

    private RequestContextHolder() {
    }

    public static void setTraceId(String traceId) {
        TRACE_ID.set(traceId);
    }

    /** 当前请求的 traceId；不在请求线程里时返回 {@code null}。 */
    public static String getTraceId() {
        return TRACE_ID.get();
    }

    /** 清理 —— 必须在请求结束时调用，否则会污染复用线程。 */
    public static void clear() {
        TRACE_ID.remove();
    }
}
