package com.example.mvp.identity.config;

import com.example.mvp.identity.mapper.AuditLogMapper;
import com.example.mvp.identity.audit.AuditSink;
import com.example.mvp.identity.audit.JdbcAuditSink;
import com.example.mvp.identity.audit.LoggingAuditSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ★ 站 14：<b>审计写入方的装配</b>。
 *
 * <h3>选型口径：按「有没有数据库」选实现</h3>
 * <p>有库 ⇒ 落 {@code cs_audit_log}（可查询、可合规导出）；
 * 没库 ⇒ 退化成日志（开发态也能留痕）。
 * <b>形状照 {@link ChatConfig} 里那几个 Store 的选型口径</b>：
 * 「不装数据库也能跑起来」这条便利必须同样成立。</p>
 *
 * <h3>⚠️ 为什么用 {@link ObjectProvider} 而不是直接注入 {@code AuditLogMapper}</h3>
 * <p>{@code @MapperScan("com.example.mvp.dao.mapper")} 是<b>无条件</b>声明的
 * （见 {@code MvpApplication}），所以 Mapper Bean 一直都在；
 * 但<b>数据库开不开</b>是本项目自己的开关（{@code mvp.datasource.enabled}）。
 * 两件事要分开判断：</p>
 * <ul>
 *   <li>Mapper 在不在 ⇒ 用 {@link ObjectProvider} 取（取不到就退化成日志，不启动失败）；</li>
 *   <li>数据库开不开 ⇒ 看 {@code mvp.datasource.enabled}。</li>
 * </ul>
 * <p>直接注入 Mapper 的话，<b>没有数据源时整个应用起不来</b>
 * （这正是站 7 记过的坑）。</p>
 */
@Configuration(proxyBeanMethods = false)
public class AuditConfig {

    private static final Logger log = LoggerFactory.getLogger(AuditConfig.class);

    /**
     * 审计写入方。
     *
     * @param mapperProvider Mapper 提供者（取不到就不落库）
     * @param datasourceEnabled 数据库装配开关（{@code mvp.datasource.enabled}）
     */
    @Bean
    public AuditSink auditSink(ObjectProvider<AuditLogMapper> mapperProvider,
                               @Value("${mvp.datasource.enabled:false}") boolean datasourceEnabled) {
        AuditLogMapper mapper = mapperProvider == null ? null : mapperProvider.getIfAvailable();
        if (!datasourceEnabled || mapper == null) {
            log.info("[audit] 落库未启用（datasource.enabled={}, mapper={}）—— 审计改为写日志",
                    datasourceEnabled, mapper != null);
            return new LoggingAuditSink();
        }
        log.info("[audit] 落库已启用（表 cs_audit_log）");
        return new JdbcAuditSink(mapper);
    }
}
