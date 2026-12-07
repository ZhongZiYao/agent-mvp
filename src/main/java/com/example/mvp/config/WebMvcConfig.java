package com.example.mvp.config;

import com.example.mvp.interceptor.TraceInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC 配置 —— <b>注册拦截器</b>。
 *
 * <p><b>⚠️ 站 7 的技术栈切换：从 WebFlux 换到 Spring MVC 之后，
 * 拦截器从「{@code WebFilter}」变成了「{@code HandlerInterceptor}」</b>，
 * 配置方式也从 {@code WebFluxConfigurer} 变成 {@code WebMvcConfigurer}。
 * <b>这是换栈时最容易漏掉的一处</b>：不注册的话代码能编译、能启动，
 * 但<b>拦截器根本不生效</b> —— 没有任何报错。</p>
 */
@Configuration(proxyBeanMethods = false)
public class WebMvcConfig implements WebMvcConfigurer {

    private final TraceInterceptor traceInterceptor;

    public WebMvcConfig(TraceInterceptor traceInterceptor) {
        this.traceInterceptor = traceInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(traceInterceptor)
                // 排除不该打追踪的路径（静态资源、健康检查）
                .addPathPatterns("/api/**")
                .excludePathPatterns("/actuator/**", "/error");
    }
}
