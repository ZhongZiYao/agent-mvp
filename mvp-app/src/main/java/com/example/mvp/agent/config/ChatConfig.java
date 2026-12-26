package com.example.mvp.agent.config;

import com.example.mvp.core.concurrency.SessionLock;
import com.example.mvp.core.concurrency.UserConcurrencyGate;
import com.example.mvp.agent.middleware.ContextCompactionMiddleware;
import com.example.mvp.agent.middleware.UserMemoryMiddleware;
import com.example.mvp.agent.tool.RememberMemoryTool;
import com.example.mvp.identity.mapper.ChatCompactionMapper;
import com.example.mvp.identity.mapper.ChatMessageMapper;
import com.example.mvp.identity.mapper.ChatSessionMapper;
import com.example.mvp.agent.mapper.LongTermMemoryCursorMapper;
import com.example.mvp.agent.mapper.LongTermMemoryMapper;
import com.example.mvp.agent.memory.LongTermMemoryJudge;
import com.example.mvp.agent.memory.LongTermMemoryLearner;
import com.example.mvp.agent.memory.LongTermMemoryLock;
import com.example.mvp.agent.memory.LongTermMemoryRepository;
import com.example.mvp.identity.session.ChatCompactionStore;
import com.example.mvp.identity.session.ChatMessageStore;
import com.example.mvp.identity.session.ChatSessionStore;
import com.example.mvp.identity.session.InMemoryChatCompactionStore;
import com.example.mvp.identity.session.InMemoryChatMessageStore;
import com.example.mvp.identity.session.InMemoryChatSessionStore;
import com.example.mvp.identity.session.MybatisChatCompactionStore;
import com.example.mvp.identity.session.MybatisChatMessageStore;
import com.example.mvp.identity.session.MybatisChatSessionStore;
import io.agentscope.core.model.Model;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 站 9：会话与并发的装配层 —— <b>按配置选实现</b>。
 *
 * <p>形状与站 5 的 {@code MvpStateStoreConfig} 一致（也是生产级客服系统的形状）：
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
@EnableScheduling   // ★ 站 32 阶段四：长期记忆的保留期清理需要定时器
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
     * ★ 站 11 阶段 B：会话存储 —— 与消息存储同一套选型口径。
     *
     * <p>为什么也做成双实现：「不装数据库也能跑起来」这条便利必须在<b>会话维度</b>
     * 同样成立 —— 否则默认形态下前端拿不到会话列表，B 阶段白做。</p>
     */
    @Bean
    public ChatSessionStore chatSessionStore(ChatProperties properties,
                                             ObjectProvider<ChatSessionMapper> mapperProvider) {
        String mode = properties.resolvedStore();
        if ("jdbc".equalsIgnoreCase(mode)) {
            ChatSessionMapper mapper = mapperProvider.getIfAvailable();
            if (mapper == null) {
                throw new IllegalStateException(
                        "mvp.chat-log.store=jdbc 需要数据源：请同时设置 mvp.datasource.enabled=true");
            }
            log.info("[session] store=jdbc（MyBatis-Plus，表 cs_session）");
            return new MybatisChatSessionStore(mapper);
        }
        log.info("[session] store=memory（进程内，重启不保留）");
        return new InMemoryChatSessionStore();
    }

    /**
     * ★ 站 11 阶段 B6：压缩留痕存储 —— 与会话存储同一套选型口径。
     */
    @Bean
    public ChatCompactionStore chatCompactionStore(ChatProperties properties,
                                                   ObjectProvider<ChatCompactionMapper> mapperProvider) {
        String mode = properties.resolvedStore();
        if ("jdbc".equalsIgnoreCase(mode)) {
            ChatCompactionMapper mapper = mapperProvider.getIfAvailable();
            if (mapper == null) {
                throw new IllegalStateException(
                        "mvp.chat-log.store=jdbc 需要数据源：请同时设置 mvp.datasource.enabled=true");
            }
            return new MybatisChatCompactionStore(mapper);
        }
        return new InMemoryChatCompactionStore();
    }

    /**
     * ★ 站 32 阶段一：<b>上下文预算中间件</b>（裁剪 + 压缩）。
     *
     * <p><b>它是一个 {@code MiddlewareBase} Bean ⇒ 治理装配器会自动把它挂进
     * {@code MvpGovernanceAssembler.applyTo}</b>（那个装配器收集容器里所有
     * {@code MiddlewareBase} Bean）—— 不用改工厂，也就不会漏挂。</p>
     *
     * <p><b>★ 站 32 阶段一改了什么</b>：以前这个 Bean 由
     * {@code mvp.memory.compaction.enabled} 控制注册（默认不注册）。
     * 现在<b>无条件注册</b>，因为它承担了两件事，而它们的开关不同：</p>
     * <ul>
     *   <li><b>裁剪</b>（把老工具结果换成占位）—— 纯本地、不调模型、不花钱
     *       ⇒ <b>默认开</b>（{@code mvp.memory.trim-enabled=false} 可关）；</li>
     *   <li><b>压缩</b>（调模型做摘要）—— 花钱 + 阻塞首字
     *       ⇒ <b>默认关</b>（{@code mvp.memory.compaction-enabled=true} 才开）。</li>
     * </ul>
     * <p>两道门都由<b>同一个总预算</b>派生（{@code mvp.memory.context-window-chars}）：
     * 裁剪门 0.5×、压缩门 0.8×、保留段 0.2×。</p>
     */
    @Bean
    public ContextCompactionMiddleware contextCompactionMiddleware(Model model,
                                                                   ChatCompactionStore store,
                                                                   MemoryProperties properties) {
        log.info("[context-budget] 一轮上下文预算 {} 字符：裁剪门 {} / 压缩门 {} / 保留段 {}；裁剪 {}，压缩 {}",
                properties.resolvedContextWindowChars(),
                properties.resolvedTrimTriggerChars(),
                properties.resolvedCompactionTriggerChars(),
                properties.resolvedKeepRecentChars(),
                properties.resolvedTrimEnabled() ? "开" : "关",
                properties.resolvedCompactionEnabled() ? "开" : "关");
        return new ContextCompactionMiddleware(model, store, properties);
    }

    /**
     * ★ 站 32 阶段二：<b>长期记忆的存储</b> —— 与消息/会话存储同一套选型口径。
     *
     * <p>默认 {@code memory}（进程内，重启不保留）；生产按 {@code mvp.chat-log.store=jdbc} 切到
     * {@link com.example.mvp.agent.memory.MybatisLongTermMemoryRepository}。</p>
     */
    @Bean
    public LongTermMemoryRepository longTermMemoryRepository(
            ChatProperties properties,
            ObjectProvider<LongTermMemoryMapper> memoryMapperProvider,
            ObjectProvider<LongTermMemoryCursorMapper> cursorMapperProvider,
            ObjectProvider<org.springframework.transaction.PlatformTransactionManager> txProvider) {
        String mode = properties.resolvedStore();
        LongTermMemoryMapper mapper = memoryMapperProvider.getIfAvailable();
        LongTermMemoryCursorMapper cursorMapper = cursorMapperProvider.getIfAvailable();
        if ("jdbc".equalsIgnoreCase(mode) && mapper != null && cursorMapper != null) {
            var txManager = txProvider == null ? null : txProvider.getIfAvailable();
            var template = txManager == null ? null : new org.springframework.transaction.support.TransactionTemplate(txManager);
            log.info("[memory] 长期记忆 store=jdbc（表 cs_long_term_memory）");
            return new com.example.mvp.agent.memory.MybatisLongTermMemoryRepository(
                    mapper, cursorMapper, template);
        }
        if ("jdbc".equalsIgnoreCase(mode)) {
            // ⚠️ 配了 jdbc 但没有数据源 —— 这是【配置错误】，要明确报出来，
            //    而不是静默退回 memory（那会让「以为落库了其实没落」）。
            throw new IllegalStateException(
                    "mvp.chat-log.store=jdbc 需要数据源：请同时设置 mvp.datasource.enabled=true");
        }
        log.info("[memory] 长期记忆 store=memory（进程内，重启不保留；生产建议 jdbc）");
        return new com.example.mvp.agent.memory.InMemoryLongTermMemoryRepository();
    }

    /**
     * ★ 站 32 阶段二：<b>长期记忆的锁</b>（用户级，单实例语义）。
     */
    @Bean
    public LongTermMemoryLock longTermMemoryLock() {
        return new LongTermMemoryLock();
    }

    /**
     * ★ 站 32 阶段二：<b>长期记忆裁决器</b>（调模型判「什么值得记」）。
     */
    @Bean
    public LongTermMemoryJudge longTermMemoryJudge(Model model,
                                                     com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        return new LongTermMemoryJudge(model, objectMapper);
    }

    /**
     * ★ 站 32 阶段二：<b>长期记忆学习器</b>（后台抽取）。
     *
     * <p>⚠️ 它<b>不注册成中间件</b>：写侧不参与推理，
     * 而是由 {@code ChatSessionService#recordUser} 异步触发（两条出口共用一个触发点）。</p>
     */
    /**
     * ★ 模块化重构：<b>记忆学习端口的实现</b>（identity 定义端口，agent 提供实现）。
     *
     * <p>⇒ 会话服务（identity）不再直接依赖 agent 的学习器 ⇒ 两个模块之间没有环。</p>
     */
    @Bean
    public com.example.mvp.identity.session.MemoryLearningPort memoryLearningPort(
            LongTermMemoryLearner learner) {
        return new com.example.mvp.agent.memory.LearningTrigger(learner);
    }

    @Bean
    public LongTermMemoryLearner longTermMemoryLearner(LongTermMemoryRepository repository,
                                                       ChatMessageStore messageStore,
                                                       LongTermMemoryJudge judge,
                                                       LongTermMemoryLock lock,
                                                       LongTermMemoryProperties properties) {
        log.info("[memory] 长期记忆：{}（抽取门槛 {} 条，记忆块上限 {} 字符）",
                properties.resolvedEnabled() ? "开" : "关",
                properties.resolvedExtractMinTurns(), properties.resolvedMaxChars());
        return new LongTermMemoryLearner(repository, messageStore, judge, lock, properties);
    }

    /**
     * ★ 站 32 阶段五：<b>「记住这件事」工具</b>（写侧的当场路径）。
     *
     * <p>★ 它<b>始终注册</b>（不是条件注册）：模型看不到这个工具时，
     * 它对用户说的「我记住了」就是一句空话；
     * 看得见但被拒绝时，它会如实说「当前无法保存」⇒ <b>诚实优先</b>。</p>
     */
    @Bean
    public RememberMemoryTool rememberMemoryTool(LongTermMemoryRepository repository,
                                                 LongTermMemoryProperties properties) {
        return new RememberMemoryTool(repository, properties);
    }

    /**
     * ★ 站 32 阶段三：<b>长期记忆注入中间件</b>（读侧）。
     *
     * <p>★ 它是一个 {@code MiddlewareBase} Bean ⇒ 治理装配器会自动挂上
     * （{@code MvpGovernanceAssembler} 收集容器里所有 {@code MiddlewareBase} Bean）。</p>
     *
     * <p>★ order = 111 ⇒ <b>在上下文压缩（110）之外</b> ⇒ 推理时先注入记忆、再压缩。
     * 记忆块插在「人设之后、第一条用户消息之前」，
     * 而压缩重建上行列表时会把框架前缀（system + 记忆块）原样带回 ⇒ 压缩不会切掉它。</p>
     */
    @Bean
    public UserMemoryMiddleware userMemoryMiddleware(LongTermMemoryRepository repository,
                                                     LongTermMemoryProperties properties) {
        log.info("[memory] 长期记忆注入：{}（注入上限 {} 字符）",
                properties.resolvedEnabled() ? "开" : "关", properties.resolvedMaxChars());
        return new UserMemoryMiddleware(repository, properties);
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
            Integer historyPageSize,
            String titleMode,
            Integer titleMaxLength) {

        /**
         * 默认并发上限 —— ★ 站 40：用户需求改为 <b>同时只允许 1 个会话在跑</b>。
         *
         * <p>【为什么从 5 改成 1】实测里多个对话并发时它们会互相干扰（回复被截断/串台），
         * 而真实客服场景中用户只会开一个会话咨询 ⇒ 与其让它们抢同一份状态，
         * 不如<b>后来的直接被拒</b>（11003），界面给一句「已有会话在进行中」。</p>
         */
        private static final int DEFAULT_MAX_CONCURRENT = 1;
        private static final int DEFAULT_LOCK_WAIT_SECONDS = 30;
        private static final int DEFAULT_PAGE_SIZE = 20;
        private static final int DEFAULT_TITLE_MAX_LENGTH = 30;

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

        /** ★ 阶段 B：标题模式（目前只有 truncate；model 留开关位）。 */
        public String resolvedTitleMode() {
            return titleMode == null || titleMode.isBlank() ? "truncate" : titleMode.trim();
        }

        /** ★ 阶段 B：标题最大字数（上限 128，与 cs_session.title 列宽一致）。 */
        public int resolvedTitleMaxLength() {
            return titleMaxLength == null || titleMaxLength <= 0
                    ? DEFAULT_TITLE_MAX_LENGTH : Math.min(titleMaxLength, 128);
        }
    }
}
