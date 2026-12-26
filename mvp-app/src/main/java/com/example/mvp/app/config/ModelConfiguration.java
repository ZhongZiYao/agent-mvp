package com.example.mvp.app.config;

import com.example.mvp.agent.config.AgentProperties;
import com.example.mvp.agent.config.GuardProperties;
import com.example.mvp.agent.config.IntentProperties;
import com.example.mvp.agent.config.LongTermMemoryProperties;
import com.example.mvp.agent.config.MemoryProperties;
import com.example.mvp.agent.config.SensitiveWordProperties;
import com.example.mvp.agent.config.ChatConfig;
import com.example.mvp.agent.config.MvpStateStoreConfig;
import com.example.mvp.core.config.ModelConfig;
import com.example.mvp.identity.config.ChatProperties;
import com.example.mvp.agent.config.ChatConfig;
import com.example.mvp.agent.config.MvpStateStoreConfig;
import com.example.mvp.core.config.ModelConfig;
import com.example.mvp.identity.config.ChatProperties;
import com.example.mvp.core.config.RagProperties;
import com.example.mvp.core.config.RerankProperties;
import com.example.mvp.core.model.SwappableModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.example.mvp.identity.config.AdminBootstrapProperties;

/**
 * 模型 Bean 装配。
 *
 * <p><b>边界判定</b>：
 * <ul>
 *   <li>框架<b>直接给</b>：{@code Model} SPI、{@code OpenAIChatModel} 实现、{@code MiniMaxFormatter}、
 *       {@code GenerateOptions} —— 我们一行都不用写；</li>
 *   <li>我们<b>必须自建</b>：{@code @ConfigurationProperties} 绑定、端点/密钥的解析与兜底
 *       （框架的 {@code MiniMaxModelProvider} 走注册表路径，不适合「显式构造一个实例再注入」的用法）。</li>
 * </ul>
 *
 * <p><b>这个 Bean 返回的是 {@link SwappableModel}（自建装饰器）</b>，而不是裸的 {@code OpenAIChatModel}。
 * <b>外部注入点签名不变</b>（仍然是 {@code Model}），
 * 但底层模型可以在运行期热替换 —— 这正是生产级客服系统
 * {@code MutableDelegatingModel#swap} 的形状。
 *
 * <p><b>框架为什么不给这个</b>：core 里<b>一个 Model 装饰器基类都没有</b>
 * （没有 RetryModel / FallbackModel / DelegatingModel），
 * 只有 {@code Model} 这个 2 抽象方法的接口。所以「热替换」只能自己写。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
        ModelConfig.class,
        AgentProperties.class,
        // 站 5：状态存储选型参数（memory / redis）
        MvpStateStoreConfig.MvpStateProperties.class,
        // 站 9：会话落库与并发控制参数
        ChatProperties.class,
        // 站 11 阶段 B6：上下文压缩参数（默认关闭）
        MemoryProperties.class,
        // ★ 站 32 阶段二：长期记忆参数（默认关闭）
        LongTermMemoryProperties.class,
        // 站 13：治理护栏参数（循环守卫 + 工具护栏）
        GuardProperties.class,
        // ★ 站 55：出站内容风控参数（敏感词词表与兜底话术）
        SensitiveWordProperties.class,
        // 站 19：RAG 参数（向量库 / 嵌入模型 / 召回条数 / 阈值 / 切块）
        RagProperties.class,
        // 站 23：精排 + 证据闸门参数
        RerankProperties.class,
        // 站 28：知识管理面参数（对象存储 / 解析 / 消息通道）
        com.example.mvp.core.config.KnowledgeProperties.class,
        // ★ 站 71：意图识别参数（模型分类器，默认关）
        IntentProperties.class,
        // ★ 站 98：初始管理员名单（配置即授权，默认空 = 不给任何人额外权限）
        AdminBootstrapProperties.class,
        })
public class ModelConfiguration {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(ModelConfiguration.class);

    /**
     * 唯一的 Model Bean。
     *
     * <p><b>返回类型声明为具体类 {@link SwappableModel}</b>，而不是接口 {@code Model} ——
     * 这是个刻意的取舍：
     * <ul>
     *   <li>如果声明成 {@code Model}，再单独暴露一个 {@code SwappableModel} Bean，
     *       容器里就<b>有两个 Model 类型的候选</b>，
     *       注入 {@code Model} 时直接抛 {@code NoUniqueBeanDefinitionException}；</li>
     *   <li>而 {@code SwappableModel implements Model}，
     *       只暴露它一个，注入 {@code Model} 仍然唯一命中（子类型可注入父类型），</li>
     *   <li>同时需要 {@code swap} 的调用方可以直接注入 {@code SwappableModel}，
     *       不用 instanceof 向下转型。</li>
     * </ul>
     * 对照生产级客服系统：那边就是靠「唯一 Model Bean + 装饰器包在中间」这件事，
     * 让「热替换模型」不需要改任何调用方。
     */
    @Bean
    public SwappableModel model(ModelConfig config) {
        // ★ 站 61：启动时把【生效的】模型配置打一行 ——
        //
        //   为什么需要：配置里有三层「看起来是模型配置」的东西
        //   （application.yml 的默认值、仓库根目录 .env 的覆盖、进程环境变量），
        //   而它们【优先级不同】⇒ 光看 yml 会以为在跑 MiniMax，实际可能早就被 .env 换成本地模型了
        //   （本项目就踩过：.env 里 MVP_MODEL_BASE_URL 指向 Ollama ⇒ yml 的 minimax 默认值被覆盖）。
        //   ⇒ 「跑的是哪个模型」必须是【启动即知】的事，而不是靠翻配置猜。
        log.info("[model] 生效模型：provider={} model={} baseUrl={} apiKey={}",
                config.provider(), config.model(), config.baseUrl(),
                config.apiKey() == null || config.apiKey().isBlank() ? "未配置" : "已配置");
        return new SwappableModel(config.build());
    }
}
