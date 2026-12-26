package com.example.mvp.app.diagnostics;

import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.State;
import io.agentscope.core.state.VersionedState;
import io.agentscope.extensions.redis.state.RedisAgentStateStore;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.UnifiedJedis;

import java.util.Optional;

/**
 * 站 5 真机验证程序（<b>不是单元测试</b>）—— 连真 Redis，验证持久化与版本 CAS。
 *
 * <p><b>为什么单独做成 main 而不是单测</b>：
 * 单测要求「零外部依赖、不联网」；连 Redis 的验证需要外部服务。
 * 两者混在一起会让 CI 依赖 Redis —— 这正是生产级客服系统踩过的坑
 * （CI 的 MinIO 镜像失效 ⇒ 一条测试都没跑，红灯被误当成代码回归）。
 * <b>所以：单测管结构，真机程序管事实。</b></p>
 *
 * <p><b>怎么跑</b>（本项目<b>没有 exec 插件</b>，所以不用 {@code mvn exec:java}）：
 * <pre>
 *   # 1) 起 Redis
 *   docker run -d --name agent-mvp-redis -p 6379:6379 redis:7.4-alpine --appendonly yes
 *
 *   # 2) 编译 + 生成运行时 classpath
 *   mvn -B clean compile
 *   mvn -B dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt -Dmdep.includeScope=runtime
 *
 *   # 3) 运行（Windows Git Bash；PowerShell 用 ; 分隔同理）
 *   java -cp "target/classes;$(cat target/cp-run.txt)" com.example.mvp.app.diagnostics.RedisRealCheck
 * </pre>
 * 环境变量：{@code REDIS_HOST}（默认 127.0.0.1）、{@code REDIS_PORT}（默认 6379）。
 * 全部检查通过时进程退出码 0，失败时 1。
 */
public final class RedisRealCheck {

    private RedisRealCheck() {
    }

    /**
     * 极简 State —— 只带一个字符串。
     *
     * <p>⚠️ <b>真机验证发现的框架约束（两条，都是连上 Redis 后才暴露的）</b>：
     * {@code RedisAgentStateStore} 用 {@code JacksonJsonCodec} 把 State <b>序列化成 JSON 落盘</b>，
     * 所以 State 必须<b>能被 Jackson 双向往返</b>：
     * <ol>
     *   <li><b>序列化</b>：属性必须可被发现 ——
     *       私有字段 + 无 getter 会抛
     *       {@code InvalidDefinitionException: No serializer found ... no properties discovered}；</li>
     *   <li><b>反序列化</b>：必须有<b>无参构造器</b>（或 Jackson 注解的 creator）——
     *       否则抛 {@code MismatchedInputException: cannot deserialize from Object value}。</li>
     * </ol>
     *
     * <p><b>这两条约束在内存实现 {@code InMemoryAgentStateStore} 上都不会暴露</b>
     * （它直接存对象引用，从不序列化）——
     * <b>所以只有真正切到 Redis 时才会撞上。</b>
     * 这是「换实现后行为一致」这句话的真实代价，值得写进站 5 的结论。</p>
     */
    static final class Payload implements State {
        private String text;

        /** Jackson 反序列化需要：无参构造器。 */
        Payload() {
        }

        Payload(String text) {
            this.text = text;
        }

        /** Jackson 序列化需要：public getter 才能发现属性。 */
        public String getText() {
            return text;
        }

        public void setText(String text) {
            this.text = text;
        }

        String text() {
            return text;
        }
    }

    public static void main(String[] args) {
        String host = System.getenv().getOrDefault("REDIS_HOST", "127.0.0.1");
        int port = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
        String prefix = "agent-mvp:check";

        DefaultJedisClientConfig config = DefaultJedisClientConfig.builder()
                .connectionTimeoutMillis(3000)
                .socketTimeoutMillis(3000)
                .build();
        UnifiedJedis jedis = new UnifiedJedis(new HostAndPort(host, port), config);

        // —— 检查 1：框架的 store 真的支持版本化 ——
        AgentStateStore store = RedisAgentStateStore.builder()
                .jedisClient(jedis)
                .keyPrefix(prefix)
                .build();

        check("supportsVersioning() 为 true", store.supportsVersioning());

        // —— 检查 2：写入后能读回 ——
        store.save("u-check", "s-check", "k1", new Payload("第一段"));
        Optional<Payload> loaded = store.get("u-check", "s-check", "k1", Payload.class);
        check("写入后能读回", loaded.isPresent() && "第一段".equals(loaded.get().text()));

        // —— 检查 3：两个 store 实例指向同一 Redis ⇒ 第二个能读到第一个写的 ——
        //    这一条是关键：它证明「真的落盘了」，而不是内存假象。
        AgentStateStore second = RedisAgentStateStore.builder()
                .jedisClient(new UnifiedJedis(new HostAndPort(host, port), config))
                .keyPrefix(prefix)
                .build();
        Optional<Payload> viaSecond = second.get("u-check", "s-check", "k1", Payload.class);
        check("另一个实例能读到（证明真的落盘，不是内存假象）",
                viaSecond.isPresent() && "第一段".equals(viaSecond.get().text()));

        // —— 检查 4：版本 CAS —— 过期版本必须写不进去 ——
        VersionedState<Payload> versioned = store.getVersioned("u-check", "s-check", "k1", Payload.class);
        long currentVersion = versioned.version();
        check("读到的版本号 > 0（框架真在做版本化）", currentVersion > 0);

        long ok = store.saveIfVersion("u-check", "s-check", "k1", new Payload("第二段"), currentVersion);
        check("用正确版本 CAS 写入成功", ok > 0);

        long stale = store.saveIfVersion("u-check", "s-check", "k1", new Payload("第三段"), currentVersion);
        check("用过期版本 CAS 被拒绝（返回 -1）", stale == -1);

        Optional<Payload> afterStale = store.get("u-check", "s-check", "k1", Payload.class);
        check("被拒绝的写入没有覆盖原值",
                afterStale.isPresent() && "第二段".equals(afterStale.get().text()));

        // —— 检查 5：会话列举 ——
        check("能列出该用户下的会话", store.listSessionIds("u-check").contains("s-check"));

        // —— 清理 ——
        store.delete("u-check", "s-check");
        jedis.close();

        System.out.println();
        System.out.println(failures == 0 ? "全部检查通过" : ("有 " + failures + " 项检查失败"));
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static int failures = 0;

    private static void check(String what, boolean ok) {
        System.out.printf("[%s] %s%n", ok ? "PASS" : "FAIL", what);
        if (!ok) {
            failures++;
        }
    }
}
