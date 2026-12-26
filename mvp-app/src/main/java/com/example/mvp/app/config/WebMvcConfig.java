package com.example.mvp.app.config;

import com.example.mvp.core.trace.TraceInterceptor;
import com.example.mvp.identity.security.AuthInterceptor;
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
    private final AuthInterceptor authInterceptor;

    public WebMvcConfig(TraceInterceptor traceInterceptor, AuthInterceptor authInterceptor) {
        this.traceInterceptor = traceInterceptor;
        this.authInterceptor = authInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // ① 追踪：所有 API 都打 traceId
        registry.addInterceptor(traceInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/actuator/**", "/error");

        // ② 鉴权：除了「注册 / 登录」以外的 API 都要登录态
        //    ⚠️ 顺序有意义：追踪先跑，这样鉴权失败的日志也有 traceId。
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/register",
                        "/api/auth/login",
                        "/actuator/**",
                        "/error");
    }
}
