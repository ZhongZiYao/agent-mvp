package com.example.mvp.agent;

import com.example.mvp.agent.state.InMemoryAgentStateStore;

import com.example.mvp.agent.config.AgentProperties;
import com.example.mvp.agent.config.MvpStateStoreConfig;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.ConflictPolicy;
import io.agentscope.core.state.State;
import io.agentscope.core.state.VersionedState;
import io.agentscope.extensions.redis.state.RedisAgentStateStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站 5：<b>状态存储选型层的测试</b>。
 *
 * <p><b>这一站要钉住三件事</b>：
 * <ol>
 *   <li><b>框架的版本化是真的</b> —— 不是「接口 default 返回 -1」的假版本化；</li>
 *   <li><b>换实现后装配层无感</b> —— 内存版与 Redis 版走同一套装配代码，
 *       产出的 Agent 装配快照完全一致；</li>
 *   <li><b>选型配置生效</b> —— {@code mvp.state.store} 切 profile 时 Bean 真的换了。</li>
 * </ol>
 *
 * <h3>⚠️ 关于 Redis 的真机验证</h3>
 * <p>本测试类<b>不需要 Redis 服务</b> —— 它验证的是「选型层与装配层的结构正确性」。
 * 真正连 Redis 的验证放在 {@code RedisAgentStateStoreRealRedisTest}，
 * 那个测试用 Testcontainers 起容器，<b>没有 Docker 时整体跳过</b>。
 *
 * <p>这个切分是刻意的：<b>CI 门禁不允许依赖外部容器</b>
 * （生产级客服系统项目踩过「CI 的 MinIO 镜像失效 → 一条测试都没跑」的坑）。
 */
class StateStoreProfileTest {

    // ─────────────────────────── 一、框架的版本化能力 ───────────────────────────

    @Test
    @DisplayName("框架接口的 default 版本化是「不支持」—— 这决定了扩展件必须自己补")
    void interfaceDefaultDoesNotSupportVersioning() {
        // AgentStateStore.UNVERSIONED 是「无版本」的哨兵值。
        assertEquals(-1L, AgentStateStore.UNVERSIONED);

        // 自建的内存实现补上了真正的 CAS（supportsVersioning → true）。
        assertTrue(new InMemoryAgentStateStore().supportsVersioning());
    }

    @Test
    @DisplayName("内存实现：版本号 CAS —— 版本不匹配时必须不写入并返回 -1")
    void inMemoryCasRejectsStaleVersion() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        StubState first = new StubState("v1");
        StubState second = new StubState("v2");

        // 首次写入：期望版本 0（初始版本），应成功并返回新版本 1。
        long version = store.saveIfVersion("u1", "s1", "k1", first, 0L);
        assertTrue(version > 0, "首次 CAS 写入应当成功，实际返回 " + version);

        // 拿着过期的版本号（0）再写：必须失败。
        long stale = store.saveIfVersion("u1", "s1", "k1", second, 0L);
        assertEquals(AgentStateStore.UNVERSIONED, stale,
                "版本不匹配时必须返回 UNVERSIONED(-1)，且不得覆盖已有状态");

        // 关键断言：旧值还在，没被覆盖。
        Optional<StubState> current = store.get("u1", "s1", "k1", StubState.class);
        assertTrue(current.isPresent());
        assertEquals("v1", current.get().payload, "CAS 失败时原状态不得被覆盖");
    }

    @Test
    @DisplayName("内存实现：getVersioned 返回的版本号与 saveIfVersion 的返回值一致")
    void inMemoryVersionedReadMatchesCas() {
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        store.saveIfVersion("u1", "s1", "k1", new StubState("a"), 0L);

        VersionedState<StubState> versioned = store.getVersioned("u1", "s1", "k1", StubState.class);
        assertTrue(versioned.version() > 0, "写入成功后版本号必须大于 0");
        assertEquals("a", versioned.value().payload);
    }

    // ─────────────────────── 二、换实现后装配层无感 ───────────────────────

    @Test
    @DisplayName("装配层对状态存储实现无感 —— 换实现后装配快照完全一致")
    void assemblyIsIdenticalAcrossStateStoreImplementations() {
        MvpTestFixtures.CapturingModel model = new MvpTestFixtures.CapturingModel();

        // 两个不同的实现：自建内存版 vs 框架的 Redis 版（不连 Redis，只验装配层无感）。
        AgentStateStore memoryStore = new InMemoryAgentStateStore();
        AgentStateStore redisStore = RedisAgentStateStore.builder()
                .keyPrefix("mvp-test")
                .clientAdapter(new NoopRedisClientAdapter())
                .build();

        var agentA = new MvpAgentFactory(model, MvpTestFixtures.props(),
                MvpTestFixtures.governance(MvpTestFixtures.props()), memoryStore)
                .create("u1", "s1");
        var agentB = new MvpAgentFactory(model, MvpTestFixtures.props(),
                MvpTestFixtures.governance(MvpTestFixtures.props()), redisStore)
                .create("u1", "s1");

        // 装配快照里唯一会因实现而不同的是 stateStore 的类名 ——
        // 除此之外的所有键必须一致。
        var factory = new MvpAgentFactory(model, MvpTestFixtures.props(),
                MvpTestFixtures.governance(MvpTestFixtures.props()), memoryStore);
        var snapshotA = factory.describe(agentA);
        var snapshotB = factory.describe(agentB);

        assertEquals(snapshotA.keySet(), snapshotB.keySet(), "装配快照的键集合必须一致");

        snapshotA.forEach((key, value) -> {
            if (!"stateStore".equals(key)) {
                assertEquals(value, snapshotB.get(key), "装配快照的键 " + key + " 在两种实现下必须一致");
            }
        });

        // stateStore 本身要被正确记录下来（便于运维时从快照看出当前用的什么实现）。
        assertEquals("InMemoryAgentStateStore", snapshotA.get("stateStore"));
        assertEquals("RedisAgentStateStore", snapshotB.get("stateStore"));
    }

    @Test
    @DisplayName("Agent 实际拿到的是注入的那个 store —— 不是硬编码的")
    void agentUsesInjectedStateStore() {
        MvpTestFixtures.CapturingModel model = new MvpTestFixtures.CapturingModel();
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();

        var agent = new MvpAgentFactory(model, MvpTestFixtures.props(),
                MvpTestFixtures.governance(MvpTestFixtures.props()), store)
                .create("u1", "s1");

        assertSame(store, agent.getStateStore(),
                "Agent 持有的 stateStore 必须就是注入进来的那个（装配层不做二次包装）");
    }

    // ─────────────────────── 三、选型配置生效 ───────────────────────

    @Test
    @DisplayName("选型配置：memory profile 产出内存实现")
    void memoryProfileProducesMemoryStore() {
        AgentStateStore store = new MvpStateStoreConfig().inMemoryStateStore();
        assertNotNull(store);
        assertTrue(store instanceof InMemoryAgentStateStore);
        assertTrue(store.supportsVersioning());
    }

    @Test
    @DisplayName("选型配置：Redis profile 产出框架的 RedisAgentStateStore")
    void redisProfileProducesFrameworkRedisStore() {
        var props = new MvpStateStoreConfig.MvpStateProperties(
                "redis", "127.0.0.1", 6379, "mvp-pass", "mvp-test", 3);

        AgentStateStore store = new MvpStateStoreConfig().redisStateStore(props);

        assertTrue(store instanceof RedisAgentStateStore,
                "Redis profile 必须产出框架扩展件的 RedisAgentStateStore（不自造实现）");
        assertTrue(store.supportsVersioning(),
                "框架的 RedisAgentStateStore 必须支持版本化（javap 实测：supportsVersioning 硬编码返回 true）");
    }

    @Test
    @DisplayName("★ 选型配置：Redis 密码被解析出来（compose 开了 requirepass，代码必须带上）")
    void redisPasswordIsResolved() {
        // ⚠️ 站 7 真机验证抓到的 bug：compose 的 Redis 设了 --requirepass，
        //    而代码建 Jedis 时【没设密码】⇒ 连上去必然 NOAUTH。
        //    而这个错误【启动时不报】，只在第一次读写状态时炸。
        var withPassword = new MvpStateStoreConfig.MvpStateProperties(
                "redis", "127.0.0.1", 6379, "123456", "mvp-test", 3);
        assertEquals("123456", withPassword.resolvedPassword());

        // 没配密码时返回空串（而不是 null）—— 调用方直接判 isBlank 即可。
        var withoutPassword = new MvpStateStoreConfig.MvpStateProperties(
                "redis", "127.0.0.1", 6379, null, "mvp-test", 3);
        assertEquals("", withoutPassword.resolvedPassword());
    }

    @Test
    @DisplayName("选型配置：Redis 参数有默认值 —— 配置缺项不炸")
    void redisPropertiesHaveDefaults() {
        var props = new MvpStateStoreConfig.MvpStateProperties(null, null, null, null, null, null);

        assertEquals("127.0.0.1", props.resolvedHost());
        assertEquals(6379, props.resolvedPort());
        assertEquals("agent-mvp", props.resolvedKeyPrefix());
        assertEquals(5L, props.resolvedTimeout().toSeconds());
    }

    @Test
    @DisplayName("冲突策略仍由装配器统一提供 —— 状态存储实现不参与决策")
    void conflictPolicyComesFromAssemblerNotStore() {
        // 站 3 的纪律：策略只在一处定。状态存储换了实现，策略不能跟着漂。
        MvpTestFixtures.CapturingModel model = new MvpTestFixtures.CapturingModel();
        var props = MvpTestFixtures.props();

        var agent = new MvpAgentFactory(model, props, MvpTestFixtures.governance(props),
                new InMemoryAgentStateStore())
                .create("u1", "s1");

        assertEquals(ConflictPolicy.OVERWRITE, agent.getConflictPolicy(),
                "冲突策略来自装配器的统一配置，不受状态存储实现影响");
    }

    // ─────────────────────────── 测试替身 ───────────────────────────

    /** 最小的 {@link State} 实现。 */
    static final class StubState implements State {
        private final String payload;

        StubState(String payload) {
            this.payload = payload;
        }

        String payload() {
            return payload;
        }
    }

    /**
     * 不连 Redis 的客户端替身。
     *
     * <p>只用于验证「装配层拿到的确实是框架的 RedisAgentStateStore」，
     * <b>不做任何真实存储操作</b> —— 真实读写在 Testcontainers 那条测试里。
     */
    static final class NoopRedisClientAdapter
            implements io.agentscope.extensions.redis.state.RedisClientAdapter {

        @Override
        public void set(String key, String value) {
        }

        @Override
        public String get(String key) {
            return null;
        }

        @Override
        public void rightPushList(String key, String value) {
        }

        @Override
        public List<String> rangeList(String key, long start, long stop) {
            return List.of();
        }

        @Override
        public long getListLength(String key) {
            return 0L;
        }

        @Override
        public void deleteKeys(String... keys) {
        }

        @Override
        public void addToSet(String key, String value) {
        }

        @Override
        public java.util.Set<String> getSetMembers(String key) {
            return java.util.Set.of();
        }

        @Override
        public long getSetSize(String key) {
            return 0L;
        }

        @Override
        public boolean keyExists(String key) {
            return false;
        }

        @Override
        public java.util.Set<String> findKeysByPattern(String pattern) {
            return java.util.Set.of();
        }

        @Override
        public long evalScript(String script, List<String> keys, List<String> args) {
            return 0L;
        }

        @Override
        public void close() {
        }
    }

    @Test
    @DisplayName("自检：Noop 适配器确实不提供任何数据 —— 避免测试误以为存取成功")
    void noopAdapterIsIndeedNoop() {
        NoopRedisClientAdapter adapter = new NoopRedisClientAdapter();
        adapter.set("k", "v");
        assertFalse(adapter.keyExists("k"));
        assertEquals(null, adapter.get("k"));
    }
}
