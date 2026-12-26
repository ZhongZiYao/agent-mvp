package com.example.mvp.agent;

import com.example.mvp.agent.state.InMemoryAgentStateStore;
import com.example.mvp.agent.config.AgentProperties;
import com.example.mvp.agent.config.GuardProperties;
import com.example.mvp.agent.config.SensitiveWordProperties;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.AgentStateStore;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 站 2 测试夹具。
 *
 * <p><b>为什么需要它</b>：站 2 要验证的全是「装配层语义」，
 * 而装配层的语义<b>只在模型被调用的那一刻才可见</b>
 * （{@code GenerateOptions} 是框架合并完的结果，在调用前拿不到）。
 * 所以必须有一个能<b>把入参截获下来</b>的假模型。
 *
 * <p>这与站 0 的 {@code ScriptedModel} 思路一致：
 * <b>用假模型确定性地钉住框架行为，不烧 token、不看网络。</b>
 */
public final class MvpTestFixtures {

    private MvpTestFixtures() {
    }

    /**
     * 默认装配参数。
     *
     * <p>刻意把 {@code maxRetries=2} 与 {@code modelMaxAttempts=5} 设成<b>不同值</b>：
     * 两者同时生效路径只有一个，谁生效看数字就知道了。
     */
    public static AgentProperties props() {
        return new AgentProperties(
                5,      // maxIters
                2,      // maxRetries
                5,      // modelMaxAttempts
                60,     // modelTimeoutSeconds
                500,    // modelInitialBackoffMillis
                2.0d,   // modelBackoffMultiplier
                false,  // useModelExecutionConfig
                "OVERWRITE",
                "DEFAULT",
                List.of(), null);
    }

    /** 打开 {@code modelExecutionConfig} 的装配参数。 */
    public static AgentProperties propsWithExecutionConfig() {
        return new AgentProperties(
                5, 2, 5, 60, 500, 2.0d,
                true,                "OVERWRITE",
                "DEFAULT",
                List.of(), null);
    }

    /** 治理装配器（无可插拔中间件）。 */
    public static MvpGovernanceAssembler governance(AgentProperties properties) {
        return governance(properties, GuardProperties.defaults());
    }

    /** 治理装配器（可指定护栏参数）。 */
    public static MvpGovernanceAssembler governance(AgentProperties properties, GuardProperties guardProperties) {
        return governance(properties, guardProperties, SensitiveWordProperties.defaults());
    }

    /**
     * 治理装配器（可指定护栏参数与敏感词参数）。
     *
     * <p>★ 站 55：敏感词参数也走这一个入口 —— 否则测试里会出现
     * 「装配时用了哪套词表」说不清的情况（治理件只接在一条路上的老坑）。</p>
     */
    public static MvpGovernanceAssembler governance(AgentProperties properties,
                                                     GuardProperties guardProperties,
                                                     SensitiveWordProperties sensitiveWordProperties) {
        return new MvpGovernanceAssembler(properties, guardProperties, sensitiveWordProperties, null);
    }

    /**
     * 护栏参数：循环守卫<b>开启</b>、阈值 3、轮次用尽时<b>给用户看</b>一段说明。
     *
     * <p>默认的 {@link GuardProperties#defaults()} 里说明是<b>空串</b> ——
     * 单测不该被一段系统提示污染断言。要验「说明真的会补到用户看的那条路上」时用本方法。</p>
     */
    public static GuardProperties guardPropsWithNotice(String exhaustedNotice) {
        return new GuardProperties(
                new GuardProperties.Loop(Boolean.TRUE, Integer.valueOf(3), exhaustedNotice),
                GuardProperties.defaultTool(),
                GuardProperties.defaultSelfCorrection());
    }

    /**
     * 造一个装配好的 Agent 工厂 —— <b>测试里【统一】走这一个入口</b>。
     *
     * <p><b>为什么要有它</b>：站 7 给 {@code MvpAgentFactory} 加了
     * {@code OrderService}（可选依赖）之后，构造签名变了，
     * 而测试里有 <b>十几处</b>直接 {@code new MvpAgentFactory(...)}。
     * <b>每次改签名就要改十几处</b> —— 这是典型的「测试与实现耦合过深」。</p>
     *
     * <p>收口到这里之后，<b>再改工厂签名只需改这一处</b>。</p>
     *
     * @param model 模型
     */
    public static MvpAgentFactory factory(Model model) {
        return factory(model, new InMemoryAgentStateStore());
    }

    /** 同上，但可指定状态存储实现（站 5 的 Redis profile 用）。 */
    public static MvpAgentFactory factory(Model model, AgentStateStore stateStore) {
        AgentProperties props = props();
        return new MvpAgentFactory(model, props, governance(props), stateStore);
    }

    /**
     * 截获 {@code GenerateOptions} 的假模型：永远返回一个文本答复。
     *
     * <p>它回答的是站 2 最核心的那个问题：
     * <b>框架到底把什么执行参数交给了模型？</b>
     */
    public static final class CapturingModel implements Model {
        private final AtomicReference<GenerateOptions> captured = new AtomicReference<>();
        private int calls = 0;

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            calls++;
            captured.set(options);
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("好的。").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "capturing";
        }

        /** 模型实际收到的 GenerateOptions。 */
        public GenerateOptions captured() {
            return captured.get();
        }

        /** 被调用次数。 */
        public int calls() {
            return calls;
        }
    }
}
