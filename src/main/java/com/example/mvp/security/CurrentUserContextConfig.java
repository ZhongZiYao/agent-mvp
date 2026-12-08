package com.example.mvp.security;

import io.micrometer.context.ContextRegistry;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Hooks;

/**
 * ★ 站 11 阶段 C5：<b>跨线程还原</b>（Reactor 自动上下文传播）。
 *
 * <h3>⚠️ 为什么必须有这一步</h3>
 * <p>Agent 调用跑在 {@code boundedElastic} 上：</p>
 * <pre>
 * ChatController.java:75          .subscribeOn(Schedulers.boundedElastic())
 * ChatStreamController.java:121   .subscribeOn(Schedulers.boundedElastic())
 * </pre>
 * <p>⇒ <b>工具执行时已经不在 Tomcat 线程上了</b>，ThreadLocal 是空的。
 * 没有这一步，DAO 层补 {@code user_id} 时会「没有身份」⇒ 按纪律抛异常 ⇒
 * <b>所有工具调用都会失败</b>。</p>
 *
 * <h3>⚠️ API 变了（照抄 customer_work 会编译不过）</h3>
 * <p>customer_work（Reactor 3.7）用的是 {@code reactor.util.context.ThreadLocalAccessor}，
 * 而本项目（Spring Boot 4.1 / Reactor 3.8）里它已经搬到
 * <b>{@code io.micrometer.context}</b>（Micrometer Context Propagation）。</p>
 * <p>这里用 {@code ContextRegistry#registerThreadLocalAccessor(String, ThreadLocal)} 这个便利重载 ——
 * 不必自己实现 accessor 接口。</p>
 *
 * <p><b>⚠️ Hook 是 JVM 全局的</b>：会给所有 reactive 链的线程边界加上 ThreadLocal 存取开销。
 * 但少了它，工具线程读不到身份 ⇒ 隔离层形同虚设。二者缺一不可。</p>
 */
@Configuration(proxyBeanMethods = false)
public class CurrentUserContextConfig {

    private static final Logger log = LoggerFactory.getLogger(CurrentUserContextConfig.class);

    @PostConstruct
    public void setupContextPropagation() {
        // ① 注册：把 CurrentUserContext 的 ThreadLocal 接到 Reactor 的上下文传播上
        ContextRegistry.getInstance()
                .registerThreadLocalAccessor(CurrentUserContext.CONTEXT_KEY, CurrentUserContext.threadLocal());
        // ② 开自动传播（只注册不开 Hook，跨线程照样丢 —— 两者缺一不可）
        if (!Hooks.isAutomaticContextPropagationEnabled()) {
            Hooks.enableAutomaticContextPropagation();
            log.info("[scope] Reactor 上下文传播已开启（ThreadLocal 跨线程还原）");
        }
    }
}
