package com.example.mvp.agent.intent;

import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.ClassifierCallCounter;
import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.config.IntentProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 90：<b>分类器把自己的成本记进主链路的留痕</b>。
 *
 * <p>★ 这条测试为什么要【真的跑一遍分类器】而不是手动往上下文里塞计数器：
 * 手动塞只能证明「计数器 → 采集器」这一段通，
 * 证明不了「<b>分类器真的把耗时记下来了</b>」——
 * 而后者恰恰是「分类器的成本可见」这件事的全部。</p>
 */
class IntentClassifierCostTest {

    /** 覆写建 Agent 的那一步：返回空结果的假 Agent（不碰模型）。 */
    static class FakeClassifier extends IntentClassifier {
        private final Msg reply;

        FakeClassifier(IntentProperties properties,
                       ObjectProvider<MvpGovernanceAssembler> governanceProvider) {
            this(properties, governanceProvider, null);
        }

        FakeClassifier(IntentProperties properties,
                       ObjectProvider<MvpGovernanceAssembler> governanceProvider, Msg reply) {
            super(null, properties, governanceProvider);
            this.reply = reply;
        }

        @Override
        ReActAgent createAgent(MvpGovernanceAssembler governance, String intentSessionId) {
            ReActAgent agent = Mockito.mock(ReActAgent.class);
            Mockito.when(agent.call(Mockito.anyString(), Mockito.eq(IntentResult.class),
                            Mockito.any(RuntimeContext.class)))
                    .thenReturn(reply == null ? Mono.empty() : Mono.just(reply));
            return agent;
        }
    }

    private static IntentProperties enabledProperties() {
        return new IntentProperties(Boolean.TRUE, 5000, 2);
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<MvpGovernanceAssembler> governanceProvider() {
        MvpGovernanceAssembler governance = Mockito.mock(MvpGovernanceAssembler.class);
        Mockito.when(governance.contextFor(Mockito.anyString(), Mockito.anyString()))
                .thenReturn(RuntimeContext.builder().userId("u1").sessionId("s1").build());
        ObjectProvider<MvpGovernanceAssembler> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable()).thenReturn(governance);
        return provider;
    }

    @Test
    @DisplayName("★ 站90-05：★ 分类器跑过一次 ⇒ 它的调用次数与耗时被记进计数器")
    void classifierRecordsItsOwnCost() {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ClassifierCallCounter counter = new ClassifierCallCounter();
        ctx.put(AgentContextKeys.CLASSIFIER_COUNTER, counter);

        FakeClassifier classifier = new FakeClassifier(enabledProperties(), governanceProvider());
        IntentClassification result = classifier.classify("u1", "s1", "我要退款", ctx);

        assertEquals(1, counter.count(), "★ 分类器跑过一次 ⇒ 计数必须是 1");
        assertEquals(1, counter.failures(), "★ 假 Agent 返回空 ⇒ 这次没拿到结论 ⇒ 算失败");
        assertTrue(counter.totalMillis() >= 0, "★ 耗时必须被记下来");
        assertTrue(result != null, "★ 分类器必须返回一个结果（哪怕是降级）");
    }

    @Test
    @DisplayName("★ 站90-06：★ 分类器【关着】时不该被记成一次调用（成本分母不能歪）")
    void disabledClassifierIsNotRecorded() {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ClassifierCallCounter counter = new ClassifierCallCounter();
        ctx.put(AgentContextKeys.CLASSIFIER_COUNTER, counter);

        IntentProperties properties = new IntentProperties(Boolean.FALSE, 5000, 2);
        FakeClassifier classifier = new FakeClassifier(properties, governanceProvider());
        classifier.classify("u1", "s1", "我要退款", ctx);

        assertEquals(0, counter.count(),
                "★ 分类器关着 ⇒ 压根没调模型 ⇒ 不该被记成一次（更不该被记成失败）");
        assertEquals(0L, counter.totalMillis());
    }

    @Test
    @DisplayName("★ 站95-04：★ 分类器的派生会话里必须带着【同一个】计数器（否则中间件无处可记）")
    void derivedSessionCarriesTheCounter() {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ClassifierCallCounter counter = new ClassifierCallCounter();
        ctx.put(AgentContextKeys.CLASSIFIER_COUNTER, counter);

        FakeClassifier classifier = new FakeClassifier(enabledProperties(), governanceProvider()) {
            @Override
            ReActAgent createAgent(MvpGovernanceAssembler governance, String intentSessionId) {
                ReActAgent agent = Mockito.mock(ReActAgent.class);
                Mockito.when(agent.call(Mockito.anyString(), Mockito.eq(IntentResult.class),
                                Mockito.any(RuntimeContext.class)))
                        .thenAnswer(invocation -> {
                            RuntimeContext derived = invocation.getArgument(2);
                            Object holder = derived.get(AgentContextKeys.CLASSIFIER_COUNTER);
                            assertTrue(holder instanceof ClassifierCallCounter,
                                    "★ 分类器派生会话里必须有主链路的那个计数器"
                                            + "（★ 没有它，分类器自己的中间件就无处可记 token）");
                            return Mono.empty();
                        });
                return agent;
            }
        };
        classifier.classify("u1", "s1", "我要退款", ctx);
    }

    @Test
    @DisplayName("★ 站94-03：★ 分类器烧掉的 token 从答复里取出来记进计数器")
    void classifierRecordsItsTokens() {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ClassifierCallCounter counter = new ClassifierCallCounter();
        ctx.put(AgentContextKeys.CLASSIFIER_COUNTER, counter);

        Msg reply = Msg.builder().role(io.agentscope.core.message.MsgRole.ASSISTANT)
                .textContent("{}")
                .usage(new io.agentscope.core.model.ChatUsage(120, 35, 0.0))
                .build();
        FakeClassifier classifier = new FakeClassifier(enabledProperties(), governanceProvider(), reply);
        classifier.classify("u1", "s1", "我要退款", ctx);

        assertEquals(155, counter.totalTokens(),
                "★ 分类器的 token（prompt 120 + completion 35）必须被记下来");
    }

    @Test
    @DisplayName("★ 站90-07：★ 成功与否是从结果推导的（classified ⇒ 成功；fallback ⇒ 失败）")
    void successIsDerivedFromResult() {
        assertTrue(IntentClassifier.isSuccessful(
                        IntentClassification.classified("refund", java.util.List.of("base", "refund"))),
                "★ 分类器给出的结论 ⇒ 算成功");
        assertFalse(IntentClassifier.isSuccessful(
                        IntentClassification.fallback("timeout")),
                "★ 降级结果 ⇒ 算失败（它没给出结论）");
        assertFalse(IntentClassifier.isSuccessful(null), "★ 没有结果 ⇒ 算失败");
    }
}
