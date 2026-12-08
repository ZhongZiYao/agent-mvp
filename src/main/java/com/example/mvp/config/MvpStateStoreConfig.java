package com.example.mvp.config;

import io.agentscope.core.state.AgentStateStore;
import io.agentscope.extensions.redis.state.RedisAgentStateStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.UnifiedJedis;

import java.time.Duration;

/**
 * 站 5：<b>会话状态存储的选型层</b> —— 框架给了实现，我们只做「选型 + 装配 + 配置」。
 *
 * <h3>这一站回答的问题</h3>
 * <p>边界清单站 5 的第 1 问是：「{@code AgentStateStore} 框架只给接口，
 * {@code InMemory} / {@code JsonFile} 两个实现够不够？customer_work 自建的 Redis 版能不能替掉？
 * <b>版本号 CAS 谁来做</b>（框架默认实现返回 {@code -1} = 不支持版本）？」
 *
 * <h3>实测结清（2026-12-07，javap 反编译核实，非记忆）</h3>
 * <table border="1">
 *   <caption>各实现的版本化能力</caption>
 *   <tr><th>实现</th><th>{@code supportsVersioning()}</th><th>依据</th></tr>
 *   <tr><td>{@code AgentStateStore} 接口 default</td><td>false</td>
 *       <td>接口上的 default 方法（{@code getVersioned} 固定返回 {@code UNVERSIONED}）</td></tr>
 *   <tr><td>{@code InMemoryAgentStateStore}（框架）</td><td><b>true</b></td>
 *       <td>javap 实测</td></tr>
 *   <tr><td>{@code RedisAgentStateStore}（扩展件）</td><td><b>true</b></td>
 *       <td>javap 反编译：方法体是 {@code iconst_1; ireturn} —— <b>硬编码无条件返回 true</b></td></tr>
 * </table>
 *
 * <p><b>「版本 CAS 谁来做」的答案是：框架扩展件已经做了，而且是真 CAS。</b>
 * {@code RedisAgentStateStore} 提供：
 * <pre>
 *   saveIfVersion(userId, sessionId, key, state, expectedVersion) → 成功返回新版本，失败返回 -1
 *   getVersioned(userId, sessionId, key, type)                   → 带版本号地读
 * </pre>
 * 底层用 {@code RedisStateVersionSupport.SAVE_SCRIPT}（<b>Lua 脚本</b>）做原子比较-写入，
 * 不是一个「先读后写」的假 CAS。
 *
 * <h3>所以本项目不自造 Redis 持久化</h3>
 * <p>这正是边界清单「复盘 A」里标记为「大概率重复」的那一项 ——
 * 现在结清为「<b>确认重复</b>」：框架扩展件把三客户端（jedis / lettuce / redisson）、
 * 键布局版本（{@code V0} / {@code V1}）、版本 CAS 全写好了。
 * <b>我们写的是选型与装配，不是持久化本身。</b>
 *
 * <h3>为什么还要保留自建的内存实现</h3>
 * <p>本工程有一条硬纪律：<b>测试不联网、不烧 token</b>。
 * 如果生产与测试用同一个 Bean，那么跑单测就得起 Redis —— CI 会多一个失败点，
 * 也违背「假模型 + 本地假实现」的门禁理念。
 * <b>所以这里用 profile 切实现：</b>
 * <ul>
 *   <li>默认（{@code memory}）→ 自建的内存实现，<b>零外部依赖</b>，测试与本地默认都走它；</li>
 *   <li>{@code redis} → 框架的 {@code RedisAgentStateStore}，用于多实例部署的真机验证。</li>
 * </ul>
 * 两者都实现同一个 {@code AgentStateStore} 接口，
 * <b>装配层对实现完全无感</b> —— 这一点由 {@code StateStoreProfileTest} 钉住。
 */
@Configuration
public class MvpStateStoreConfig {

    /**
     * 内存实现（默认）。
     *
     * <p>⚠️ <b>这里直接 new，不注入 Bean</b> ——
     * {@code com.example.mvp.agent.state.InMemoryAgentStateStore} <b>刻意没有 {@code @Component}</b>。
     * 原因：它一旦自带注解就会<b>无条件</b>注册，
     * 与本类的条件 Bean 撞成两个 {@code AgentStateStore} 候选 ⇒ 启动失败
     * （「expected single matching bean but found 2」）。
     * <b>「谁创建哪个实现」只由本选型层决定。</b></p>
     */
    @Bean
    @ConditionalOnProperty(name = "mvp.state.store", havingValue = "memory", matchIfMissing = true)
    public AgentStateStore inMemoryStateStore() {
        return new com.example.mvp.agent.state.InMemoryAgentStateStore();
    }

    /**
     * Redis 实现。
     *
     * <p>用框架扩展件的 {@code RedisAgentStateStore}，<b>不自造</b>（理由见类注释）。
     */
    @Bean
    @ConditionalOnProperty(name = "mvp.state.store", havingValue = "redis")
    public AgentStateStore redisStateStore(MvpStateProperties properties) {
        // ⚠️ Jedis 7.x 的构造器签名与旧版不同（javap 实测）：
        //    UnifiedJedis(HostAndPort, JedisClientConfig, Cache)
        //    DefaultJedisClientConfig.builder() 是【静态工厂】，不是 new Builder()。
        DefaultJedisClientConfig.Builder configBuilder = DefaultJedisClientConfig.builder()
                .connectionTimeoutMillis((int) properties.resolvedTimeout().toMillis())
                .socketTimeoutMillis((int) properties.resolvedTimeout().toMillis());

        // ⚠️【站 7 真机验证抓到的 bug】compose 里的 Redis 设了密码（requirepass），
        //    而这里【原来根本没设密码】⇒ 连上去必然 NOAUTH 错误。
        //    **密码不设不会在启动时报错，只在第一次读写时炸** —— 又是一个「静默失败」。
        String password = properties.resolvedPassword();
        if (password != null && !password.isBlank()) {
            configBuilder.password(password);
        }

        UnifiedJedis jedis = new UnifiedJedis(
                new HostAndPort(properties.resolvedHost(), properties.resolvedPort()),
                configBuilder.build());

        return RedisAgentStateStore.builder()
                .jedisClient(jedis)
                .keyPrefix(properties.resolvedKeyPrefix())
                .build();
    }

    /**
     * 状态存储相关配置。
     *
     * @param store     实现选择：{@code memory}（默认）/ {@code redis}
     * @param host      Redis 主机
     * @param port      Redis 端口
     * @param password  Redis 密码（<b>与 compose 的 {@code --requirepass} 必须一致</b>）
     * @param keyPrefix Redis 键前缀（多环境共用一个 Redis 时用它隔离）
     * @param timeoutSeconds 连接与读超时（秒）
     */
    @ConfigurationProperties(prefix = "mvp.state")
    public record MvpStateProperties(
            String store,
            String host,
            Integer port,
            String password,
            String keyPrefix,
            Integer timeoutSeconds) {

        private static final int DEFAULT_PORT = 6379;
        private static final int DEFAULT_TIMEOUT_SECONDS = 5;

        public String resolvedHost() {
            return host == null || host.isBlank() ? "127.0.0.1" : host.trim();
        }

        public int resolvedPort() {
            return port == null || port <= 0 ? DEFAULT_PORT : port;
        }

        /**
         * Redis 密码。
         *
         * <p>⚠️ <b>必须与 compose 的 {@code --requirepass} 一致</b> ——
         * 不一致的症状是 {@code NOAUTH Authentication required}，
         * 而<b>它在启动时不会报，只在第一次读写状态时炸</b>。</p>
         *
         * <p>留空则不设密码（连无密码的 Redis）。</p>
         */
        public String resolvedPassword() {
            return password == null ? "" : password.trim();
        }

        public String resolvedKeyPrefix() {
            return keyPrefix == null || keyPrefix.isBlank() ? "agent-mvp" : keyPrefix.trim();
        }

        public Duration resolvedTimeout() {
            return Duration.ofSeconds(timeoutSeconds == null || timeoutSeconds <= 0
                    ? DEFAULT_TIMEOUT_SECONDS : timeoutSeconds);
        }
    }
}
