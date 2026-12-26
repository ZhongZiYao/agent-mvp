package com.example.mvp.agent.intent;

import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.middleware.InjectionGuardMiddleware;
import com.example.mvp.agent.tool.ToolGroups;
import com.example.mvp.agent.config.IntentProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 71：意图分类器。
 *
 * <p>这几条测的是<b>分类器的安全属性</b>（不带业务工具、只挂注入防护）
 * 与<b>降级语义</b>（任何异常都不能让对话链路更糟）。</p>
 */
class IntentClassifierTest {

    /** 开启分类器的参数。 */
    private static IntentProperties on() {
        return new IntentProperties(Boolean.TRUE, 3000, 2);
    }

    /** 关闭分类器的参数。 */
    private static IntentProperties off() {
        return new IntentProperties(Boolean.FALSE, 3000, 2);
    }

    @Test
    @DisplayName("★ 站71-06：分类器 Agent 【不带任何业务工具】（否则模型在分类阶段就能改数据）")
    void classifierCarriesNoBusinessTools() {
        IntentClassifier classifier = new IntentClassifier(new PlainModel(), on(), provider(null));
        ReActAgent agent = classifier.createAgent(MvpTestFixtures.governance(MvpTestFixtures.props()), "intent:s1");

        java.util.Set<String> tools = agent.getToolkit().getToolNames();
        assertTrue(tools.isEmpty(),
                "★ 分类器手里不该有任何工具（业务工具会让分类变成一次业务动作）：" + tools);
    }

    @Test
    @DisplayName("★ 站71-07：分类器【不挂会破坏结构化输出的那几件】，但入站注入防护必须挂")
    void classifierMountsOnlyInjectionGuard() {
        IntentClassifier classifier = new IntentClassifier(new PlainModel(), on(), provider(null));
        ReActAgent agent = classifier.createAgent(MvpTestFixtures.governance(MvpTestFixtures.props()), "intent:s1");

        List<?> middlewares = agent.getMiddlewares();
        // ⚠️ 框架会自己注入 GracefulShutdownMiddleware（见 MvpGovernanceAssembler 的说明），
        //   所以断言不能写成「只有一件」，而要断言【项目自己的那几件一个都没挂】。
        List<Class<?>> forbidden = List.of(
                com.example.mvp.agent.middleware.KnowledgeCitationMiddleware.class,   // 会往 JSON 里塞出处块
                com.example.mvp.agent.middleware.SensitiveWordMiddleware.class,       // 会按用户可见文本的口径拦摘要
                com.example.mvp.agent.middleware.SelfCorrectionMiddleware.class,     // 会改写模型输出
                com.example.mvp.agent.middleware.RedactionMiddleware.class,
                com.example.mvp.agent.middleware.FactGroundingMiddleware.class,
                com.example.mvp.agent.middleware.ToolScopeMiddleware.class,
                com.example.mvp.agent.middleware.AuditTrailMiddleware.class);
        for (Class<?> c : forbidden) {
            for (Object m : middlewares) {
                assertFalse(c.isInstance(m),
                        "★ 分类器不该挂 " + c.getSimpleName() + "（会破坏结构化输出），实际链：" + middlewares);
            }
        }
        boolean hasGuard = middlewares.stream().anyMatch(m -> m instanceof InjectionGuardMiddleware);
        assertTrue(hasGuard, "★ 入站注入防护必须挂（用户原文进分类器）：" + middlewares);
    }

    @Test
    @DisplayName("★ 站71-08：模型调用结构化输出工具 ⇒ 分类命中且组正确")
    void structuredOutputProducesIntent() {
        StructuredModel model = new StructuredModel(Map.of("intent", "refund", "summary", "用户要退款"));
        IntentClassifier classifier = new IntentClassifier(model, on(),
                provider(MvpTestFixtures.governance(MvpTestFixtures.props())));

        IntentClassification result = classifier.classify("u1", "s1", "这东西我不想要了，能退吗");

        assertEquals(IntentClassification.Source.CLASSIFIER, result.source(),
                "★ 应命中分类器，实际=" + result.source() + " reason=" + result.reason());
        assertEquals(IntentGroups.REFUND, result.intent());
        assertTrue(result.groups().contains(ToolGroups.REFUND), "应激活退款组：" + result.groups());
        assertTrue(result.groups().contains(ToolGroups.BASE), "基础组必须保留：" + result.groups());
    }

    @Test
    @DisplayName("★ 站71-09：模型没调结构化输出工具 ⇒ 降级（不是抛错，更不是瞎猜一个组）")
    void plainTextAnswerFallsBack() {
        IntentClassifier classifier = new IntentClassifier(new PlainModel(), on(),
                provider(MvpTestFixtures.governance(MvpTestFixtures.props())));

        IntentClassification result = classifier.classify("u1", "s1", "我要退款");

        assertEquals(IntentClassification.Source.FALLBACK, result.source());
        assertTrue(result.groups().isEmpty(), "降级结果必须没有组（调用方据此回落规则）：" + result.groups());
        assertFalse(result.usable());
    }

    @Test
    @DisplayName("★ 站71-10：开关关闭 ⇒ 降级（默认关是本项目的纪律，不是 bug）")
    void disabledClassifierFallsBack() {
        IntentClassifier classifier = new IntentClassifier(new PlainModel(), off(),
                provider(MvpTestFixtures.governance(MvpTestFixtures.props())));

        IntentClassification result = classifier.classify("u1", "s1", "我要退款");

        assertEquals(IntentClassification.Source.FALLBACK, result.source());
        assertEquals("disabled", result.reason());
    }

    @Test
    @DisplayName("★ 站71-11：模型给出不认识的意图 ⇒ 降级（不映射到相近的组）")
    void unknownIntentFallsBack() {
        StructuredModel model = new StructuredModel(Map.of("intent", "weather", "summary", "问天气"));
        IntentClassifier classifier = new IntentClassifier(model, on(),
                provider(MvpTestFixtures.governance(MvpTestFixtures.props())));

        IntentClassification result = classifier.classify("u1", "s1", "明天天气怎么样");

        assertEquals(IntentClassification.Source.FALLBACK, result.source());
        assertTrue(result.groups().isEmpty());
    }

    @Test
    @DisplayName("站71-12：空输入 / 没有装配器 ⇒ 降级，不抛异常")
    void degenerateInputsFallBack() {
        IntentClassifier classifier = new IntentClassifier(new PlainModel(), on(), provider(null));

        assertEquals(IntentClassification.Source.FALLBACK, classifier.classify("u1", "s1", "  ").source());
        assertEquals(IntentClassification.Source.FALLBACK, classifier.classify("u1", "s1", null).source());
        assertEquals("no-governance-assembler",
                classifier.classify("u1", "s1", "我要退款").reason());
    }

    @Test
    @DisplayName("站71-13：分类会话号与真实会话隔离（intent: 前缀）")
    void intentSessionIsIsolated() {
        assertEquals("intent:", IntentClassifier.INTENT_SESSION_PREFIX);
    }

    // ── 测试替身 ──────────────────────────────────────────────────────

    /** 一个只回纯文本的假模型（模拟「模型没调结构化输出工具」）。 */
    static final class PlainModel implements Model {
        @Override
        public reactor.core.publisher.Flux<ChatResponse> stream(List<Msg> messages,
                                                                 List<ToolSchema> tools,
                                                                 GenerateOptions options) {
            return reactor.core.publisher.Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("我想退款").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "plain";
        }
    }

    /**
     * 一个「按框架注入的结构化输出工具回话」的假模型。
     *
     * <p>它按运行时拿到的 schema 反推该填什么，<b>不硬编码字段名</b> ——
     * 框架改了 schema 形状，这里会跟着变，而不是悄悄失配。</p>
     */
    static final class StructuredModel implements Model {
        private final Map<String, Object> payload;

        StructuredModel(Map<String, Object> payload) {
            this.payload = payload;
        }

        @Override
        public reactor.core.publisher.Flux<ChatResponse> stream(List<Msg> messages,
                                                                 List<ToolSchema> tools,
                                                                 GenerateOptions options) {
            ToolSchema target = null;
            for (ToolSchema t : tools) {
                if (t.getName() != null && t.getName().contains("generate_response")) {
                    target = t;
                    break;
                }
            }
            if (target == null) {
                throw new IllegalStateException("框架没有注入结构化输出工具，实际工具集：" + tools);
            }
            Map<String, Object> input = fill(target.getParameters(), payload);
            return reactor.core.publisher.Flux.just(ChatResponse.builder()
                    .content(List.of(new ToolUseBlock("call-1", target.getName(), input)))
                    .build());
        }

        @Override
        public String getModelName() {
            return "structured";
        }

        @SuppressWarnings("unchecked")
        static Map<String, Object> fill(Map<String, Object> schema, Map<String, Object> payload) {
            Map<String, Object> out = new LinkedHashMap<>();
            Object propsObj = schema == null ? null : schema.get("properties");
            if (!(propsObj instanceof Map)) {
                out.put("response", String.valueOf(payload));
                return out;
            }
            Map<String, Object> props = (Map<String, Object>) propsObj;
            boolean direct = payload.keySet().stream().anyMatch(props::containsKey);
            if (!direct) {
                // 顶层只有一个「对象型」属性（常见形状：{"response": {"intent": ..., "summary": ...}}）
                for (Map.Entry<String, Object> e : props.entrySet()) {
                    if (e.getValue() instanceof Map && ((Map<String, Object>) e.getValue()).containsKey("properties")) {
                        out.put(e.getKey(), fill((Map<String, Object>) e.getValue(), payload));
                        return out;
                    }
                }
            }
            for (Map.Entry<String, Object> e : props.entrySet()) {
                Object sub = e.getValue();
                if (payload.containsKey(e.getKey())) {
                    Object v = payload.get(e.getKey());
                    if (sub instanceof Map && v instanceof Map) {
                        out.put(e.getKey(), fill((Map<String, Object>) sub, (Map<String, Object>) v));
                    } else {
                        out.put(e.getKey(), v);
                    }
                } else if (sub instanceof Map) {
                    out.put(e.getKey(), fill((Map<String, Object>) sub, Map.of()));
                } else {
                    out.put(e.getKey(), "");
                }
            }
            return out;
        }
    }

    /** 一个只给固定值的 ObjectProvider（测试里不用真的 Spring 容器）。 */
    static <T> ObjectProvider<T> provider(T value) {
        return new ObjectProvider<>() {
            @Override
            public T getObject(Object... args) {
                return value;
            }

            @Override
            public T getObject() {
                return value;
            }

            @Override
            public T getIfAvailable() {
                return value;
            }

            @Override
            public T getIfUnique() {
                return value;
            }

            @Override
            public Stream<T> stream() {
                return value == null ? Stream.empty() : Stream.of(value);
            }
        };
    }
}
