package com.example.mvp.config;

import com.example.mvp.concurrency.SessionLock;
import com.example.mvp.concurrency.UserConcurrencyGate;
import com.example.mvp.dao.mapper.ChatMessageMapper;
import com.example.mvp.service.chatlog.ChatMessageStore;
import com.example.mvp.service.chatlog.InMemoryChatMessageStore;
import com.example.mvp.service.chatlog.MybatisChatMessageStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 站 9：会话与并发的装配层 —— <b>按配置选实现</b>。
 *
 * <p>形状与站 5 的 {@code MvpStateStoreConfig} 一致（也是 customer_work 的形状）：
 * <b>框架/starter 给能力，这里只做「选型 + 装配 + 配置」</b>。</p>
 *
 * <h3>三件事各自的可选实现</h3>
 * <table border="1">
 *   <caption>选型表</caption>
 *   <tr><th>能力</th><th>默认（零依赖）</th><th>生产</th></tr>
 *   <tr><td>消息落库</td><td>{@code memory}：进程内</td><td>{@code jdbc}：MyBatis-Plus</td></tr>
 *   <tr><td>会话串行锁</td><td>进程内 Semaphore</td><td>（待做）Redis 分布式锁</td></tr>
 *   <tr><td>用户并发门</td><td>进程内计数</td><td>（待做）Redis INCR</td></tr>
 * </table>
 *
 * <p><b>⚠️ 两个并发实现都是【单实例】语义</b>：多实例部署时每个进程各算各的，
 * 真实上限会变成 {@code N × 实例数}。要跨实例限流得换 Redis 实现 ——
 * <b>这是已知的边界，不是「差不多能用」</b>。</p>
 */
@Configuration(proxyBeanMethods = false)
public class ChatConfig {

    private static final Logger log = LoggerFactory.getLogger(ChatConfig.class);

    /**
     * 消息存储 —— 按 {@code mvp.chat-log.store} 选实现。
     *
     * <p><b>默认 {@code memory}</b>：零外部依赖，单测与本地默认走它。
     * {@code jdbc} 需要数据源已启用（{@code mvp.datasource.enabled=true}）。</p>
     */
    @Bean
    public ChatMessageStore chatMessageStore(ChatProperties properties,
                                             ObjectProvider<ChatMessageMapper> mapperProvider) {
        String mode = properties.resolvedStore();
        if ("jdbc".equalsIgnoreCase(mode)) {
            ChatMessageMapper mapper = mapperProvider.getIfAvailable();
            if (mapper == null) {
                // ⚠️ 配了 jdbc 但没有数据源 —— 这是【配置错误】，要明确报出来，
                //    而不是静默退回 memory（那会让「以为落库了其实没落」）。
                throw new IllegalStateException(
                        "mvp.chat-log.store=jdbc 需要数据源：请同时设置 mvp.datasource.enabled=true");
            }
            log.info("[chat-log] store=jdbc（MyBatis-Plus，表 cs_message）");
            return new MybatisChatMessageStore(mapper);
        }
        log.info("[chat-log] store=memory（进程内，重启不保留；生产建议 jdbc）");
        return new InMemoryChatMessageStore();
    }

    /**
     * 会话串行锁 —— 同一 sessionId 的并发请求排队。
     */
    @Bean
    public SessionLock sessionLock(ChatProperties properties) {
        return new SessionLock(properties.resolvedSessionLockWaitSeconds());
    }

    /**
     * ★ 单用户并发门 —— 一个用户最多 N 个会话同时在跑。
     */
    @Bean
    public UserConcurrencyGate userConcurrencyGate(ChatProperties properties) {
        int max = properties.resolvedMaxConcurrentSessions();
        log.info("[concurrency] 单用户最多 {} 个会话同时在跑（进程内计数，多实例部署时需换 Redis 实现）", max);
        return new UserConcurrencyGate(max);
    }

    /**
     * 会话与并发相关配置。
     *
     * @param store                  消息存储：{@code memory}（默认）/ {@code jdbc}
     * @param maxConcurrentSessions  单用户最多几个会话同时在跑（默认 5）
     * @param sessionLockWaitSeconds 同一会话排队等锁的秒数（默认 30；<=0 表示无限等）
     * @param historyPageSize        历史翻页每页条数（默认 20）
     */
    @ConfigurationProperties(prefix = "mvp.chat-log")
    public record ChatProperties(
            String store,
            Integer maxConcurrentSessions,
            Integer sessionLockWaitSeconds,
            Integer historyPageSize) {

        /** 默认并发上限 —— 用户需求：最多 5 个会话同时在跑。 */
        private static final int DEFAULT_MAX_CONCURRENT = 5;
        private static final int DEFAULT_LOCK_WAIT_SECONDS = 30;
        private static final int DEFAULT_PAGE_SIZE = 20;

        public String resolvedStore() {
            return store == null || store.isBlank() ? "memory" : store.trim();
        }

        public int resolvedMaxConcurrentSessions() {
            return maxConcurrentSessions == null || maxConcurrentSessions <= 0
                    ? DEFAULT_MAX_CONCURRENT : maxConcurrentSessions;
        }

        public long resolvedSessionLockWaitSeconds() {
            return sessionLockWaitSeconds == null ? DEFAULT_LOCK_WAIT_SECONDS : sessionLockWaitSeconds;
        }

        public int resolvedHistoryPageSize() {
            return historyPageSize == null || historyPageSize <= 0
                    ? DEFAULT_PAGE_SIZE : Math.min(historyPageSize, 200);
        }
    }
}
