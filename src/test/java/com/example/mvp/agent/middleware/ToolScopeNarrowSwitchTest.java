package com.example.mvp.agent.middleware;

import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.intent.IntentGroups;
import com.example.mvp.agent.tool.ToolGroups;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 83：<b>工具面按需收窄的开关</b>。
 *
 * <p>为什么要有这个开关：站 67 的「按需暴露」与站 71 的「意图分类路由」
 * <b>从来没有被量化过</b> ⇒ 有了它，评测才能做 A/B 对照
 * （收窄 vs 默认激活组：省多少 token、伤不伤答案）。</p>
 */
class ToolScopeNarrowSwitchTest {

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("s1").build();
    }

    private static AgentInput input(String text) {
        return new AgentInput(List.of(Msg.builder().role(MsgRole.USER).textContent(text).build()));
    }

    @Test
    @DisplayName("★ 站83-01：★ 开关开 ⇒ 按分类器给的组收窄")
    void narrowOnUsesClassifierGroups() {
        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        com.example.mvp.agent.intent.IntentClassifier classifier =
                Mockito.mock(com.example.mvp.agent.intent.IntentClassifier.class);
        // ★ 站 90：中间件现在调的是【带主上下文】的重载（分类器要把自己的耗时记进主链路留痕）
        Mockito.when(classifier.classify(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(IntentClassification.classified(IntentGroups.PRODUCT,
                        List.of(ToolGroups.BASE, ToolGroups.PRODUCT)));
        middleware.setClassifier(classifier);
        middleware.setScopeNarrowEnabled(true);

        RuntimeContext ctx = ctx();
        middleware.onAgent(null, ctx, input("有什么降噪耳机推荐"), i -> Flux.empty()).blockLast();

        assertEquals(List.of(ToolGroups.BASE, ToolGroups.PRODUCT), ctx.get(ToolScopeMiddleware.CTX_SCOPE),
                "★ 开关开 ⇒ 用分类器给的组");
        assertEquals("classifier", ctx.get(ToolScopeMiddleware.CTX_ROUTING_SOURCE, String.class));
    }

    @Test
    @DisplayName("★ 站83-02：★ 开关关 ⇒ 退回【默认激活组】（不做按需收窄）")
    void narrowOffUsesDefaultActiveGroups() {
        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        com.example.mvp.agent.intent.IntentClassifier classifier =
                Mockito.mock(com.example.mvp.agent.intent.IntentClassifier.class);
        // ★ 站 90：中间件现在调的是【带主上下文】的重载（分类器要把自己的耗时记进主链路留痕）
        Mockito.when(classifier.classify(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(IntentClassification.classified(IntentGroups.PRODUCT,
                        List.of(ToolGroups.BASE, ToolGroups.PRODUCT)));
        middleware.setClassifier(classifier);
        middleware.setScopeNarrowEnabled(false);

        RuntimeContext ctx = ctx();
        middleware.onAgent(null, ctx, input("有什么降噪耳机推荐"), i -> Flux.empty()).blockLast();

        assertEquals(ToolGroups.DEFAULT_ACTIVE, ctx.get(ToolScopeMiddleware.CTX_SCOPE),
                "★ 开关关 ⇒ 退回默认激活组（基础+订单+退款）");
        assertEquals("rule-narrow-off", ctx.get(ToolScopeMiddleware.CTX_ROUTING_SOURCE, String.class),
                "★ 来源标签要能区分「没收窄」");
    }

    @Test
    @DisplayName("★ 站83-03：★ 开关关时工具面【更大】⇒ 这就是 A/B 要量的那件事")
    void narrowOffExposesMoreGroups() {
        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        com.example.mvp.agent.intent.IntentClassifier classifier =
                Mockito.mock(com.example.mvp.agent.intent.IntentClassifier.class);
        // ★ 站 90：中间件现在调的是【带主上下文】的重载（分类器要把自己的耗时记进主链路留痕）
        Mockito.when(classifier.classify(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(IntentClassification.classified(IntentGroups.PRODUCT,
                        List.of(ToolGroups.BASE, ToolGroups.PRODUCT)));
        middleware.setClassifier(classifier);

        RuntimeContext on = ctx();
        middleware.setScopeNarrowEnabled(true);
        middleware.onAgent(null, on, input("有什么降噪耳机推荐"), i -> Flux.empty()).blockLast();

        RuntimeContext off = ctx();
        middleware.setScopeNarrowEnabled(false);
        middleware.onAgent(null, off, input("有什么降噪耳机推荐"), i -> Flux.empty()).blockLast();

        List<?> onGroups = on.get(ToolScopeMiddleware.CTX_SCOPE, List.class);
        List<?> offGroups = off.get(ToolScopeMiddleware.CTX_SCOPE, List.class);
        assertTrue(offGroups.size() > onGroups.size(),
                "★ 不收窄 ⇒ 暴露的组更多：" + offGroups + " vs " + onGroups);
    }
}
