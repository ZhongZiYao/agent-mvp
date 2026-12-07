package com.example.mvp.aspect;

import com.example.mvp.interceptor.RequestContextHolder;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 操作耗时切面 —— <b>记录每个 Service 方法的耗时</b>。
 *
 * <h3>为什么用 AOP 而不是拦截器</h3>
 * <p>拦截器切的是<b>请求</b>（一个 HTTP 请求一个），AOP 切的是<b>方法</b>。
 * 「某个 Service 方法耗时多久」是<b>方法维度</b>的问题 ⇒ 用 AOP。</p>
 *
 * <h3>⚠️ 一个必须知道的坑：耗时被 Spring MVC 计入</h3>
 * <p>如果切 Controller 方法，测出来的耗时里<b>包含了流式响应的整个生命周期</b>
 * （SSE 是异步推送的，方法早就返回了，但响应还没结束），
 * 这个数字<b>没有意义</b>。所以本切面<b>只切 Service 层</b>。</p>
 *
 * <p><b>⚠️ 另一个坑：别切在会阻塞的链路上做重活</b>。
 * 切面本身是同步的，它耗的time 会计入被切方法的耗时 ——
 * 所以切面里只做打日志这种极轻的事。</p>
 */
@Aspect
@Component
public class OperationLogAspect {

    private static final Logger log = LoggerFactory.getLogger(OperationLogAspect.class);

    /** 超过这个毫秒数就单独打一行 warn —— 慢操作要能被发现。 */
    private static final long SLOW_THRESHOLD_MILLIS = 1000L;

    /** 切点：Service 层的所有 public 方法。 */
    @Pointcut("execution(public * com.example.mvp.service..*.*(..))")
    public void serviceLayer() {
    }

    @Around("serviceLayer()")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        long start = System.currentTimeMillis();
        String signature = joinPoint.getSignature().toShortString();
        try {
            return joinPoint.proceed();
        } finally {
            // finally：方法抛异常时也要记耗时 —— 异常路径的耗时往往更值得看
            long cost = System.currentTimeMillis() - start;
            String traceId = RequestContextHolder.getTraceId();
            if (cost > SLOW_THRESHOLD_MILLIS) {
                log.warn("[slow-op] {} cost={}ms traceId={}", signature, cost, traceId);
            } else {
                log.debug("[op] {} cost={}ms traceId={}", signature, cost, traceId);
            }
        }
    }
}
