package com.example.mvp.core.persistence;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ★ 站 11 阶段 C6：把「用户范围过滤」挂到 MyBatis-Plus 上。
 *
 * <p>{@code TenantLineInnerInterceptor} 会给每条 SQL 自动补
 * {@code AND user_id = <当前用户>}（范围列与忽略名单见 {@link UserScopeLineHandler}）。</p>
 *
 * <h3>⚠️ 为什么默认【开启】</h3>
 * <p>这一层是阶段 A 显式过滤的<b>兜底</b>：显式写 where 靠人记得，
 * 拦截器补 where 靠框架保证。两者同时在 ⇒ 一方漏了另一方还在。</p>
 *
 * <p>需要退回「不做 DAO 层过滤」时（例如临时排查 SQL 问题）：
 * {@code MVP_SCOPE_USER_FILTER_ENABLED=false}。</p>
 */
@Configuration(proxyBeanMethods = false)
public class UserScopeConfig {

    private static final Logger log = LoggerFactory.getLogger(UserScopeConfig.class);

    /**
     * MyBatis-Plus 拦截器 —— <b>必须是 Bean</b>，否则内层拦截器不生效。
     */
    @Bean
    @ConditionalOnProperty(name = "mvp.scope.user-filter-enabled",
            havingValue = "true", matchIfMissing = true)
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new TenantLineInnerInterceptor(new UserScopeLineHandler()));
        log.info("[scope] DAO 层用户范围过滤已启用（列 = user_id，忽略 = cs_user / cs_knowledge / cs_knowledge_vector / "
                + "cs_knowledge_document / cs_long_term_memory_cursor / cs_knowledge_gap / cs_knowledge_candidate）");
        return interceptor;
    }
}
