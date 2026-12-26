package com.example.mvp.app.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.UUID;
import com.example.mvp.core.trace.RequestContextHolder;

/**
 * 请求追踪拦截器 —— <b>给每个请求挂一个 traceId</b>。
 *
 * <h3>为什么需要它</h3>
 * <p>Agent 一次问答会跨好几层：Controller → Service → Agent → 模型 → 中间件链 → 落库。
 * 出问题时排查的第一句话永远是「<b>这是哪一次请求</b>」，
 * 没有 traceId 就只能靠时间戳猜 —— 而并发请求的时间戳几乎一样。</p>
 *
 * <p><b>做法</b>：请求进来时生成（或沿用上游传来的）traceId，
 * 放进 {@link RequestContextHolder} 与 MDC，
 * <b>日志里每行都自动带上它</b>（logback 的 pattern 里加 {@code %X{traceId}}）。</p>
 *
 * <p><b>⚠️ 为什么放在拦截器而不是 AOP</b>：拦截器在<b>请求进入时</b>触发，
 * 拿得到 {@code HttpServletRequest}（能读 header、设响应头）；
 * AOP 切的是方法，参数里不一定有 request。
 * <b>「在请求维度做的事用拦截器，在方法维度做的事用 AOP」</b> —— 这是两者的分工。</p>
 */
@Component
public class TraceInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(TraceInterceptor.class);

    /** traceId 在 MDC 里的 key（logback pattern 里用 %{X{traceId}} 引用）。 */
    public static final String MDC_KEY = "traceId";

    /** 响应头名 —— 让前端能在报错时把 traceId 报给我们。 */
    public static final String HEADER_NAME = "X-Trace-Id";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 上游网关传了 traceId 就沿用（跨服务链路要接得上），否则自己生成。
        String traceId = request.getHeader(HEADER_NAME);
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        RequestContextHolder.setTraceId(traceId);
        org.slf4j.MDC.put(MDC_KEY, traceId);
        response.setHeader(HEADER_NAME, traceId);
        log.debug("[trace] {} {} traceId={}", request.getMethod(), request.getRequestURI(), traceId);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        // ⚠️ 必须在 afterCompletion 清理 —— 线程池会复用线程，
        //    不清理的话下一个请求会看到上一个请求的 traceId。
        org.slf4j.MDC.remove(MDC_KEY);
        RequestContextHolder.clear();
    }
}
