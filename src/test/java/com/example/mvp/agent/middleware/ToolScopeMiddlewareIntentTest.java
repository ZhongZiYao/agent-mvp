package com.example.mvp.agent.middleware;

import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.intent.IntentClassifier;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 71：工具面路由 = 关键词规则 + 模型分类器。
 *
 * <p>这几条钉的是<b>三条路由口径</b>：分类器有结论时以它为准、
 * 没结论时回落规则、<b>任何情况下都不能让对话链路更糟</b>。</p>
 */
class ToolScopeMiddlewareIntentTest {

    private static AgentInput input(String text) {
        return new AgentInput(List.of(Msg.builder().role(MsgRole.USER).textContent(text).build()));
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("s1").build();
    }

    @Test
    @DisplayName("★ 站71-14：分类器有结论 ⇒ 以分类器为准（能补规则的漏，也能纠规则的误）")
    void classifierWinsWhenItHasConclusion() {
        IntentClassifier classifier = Mockito.mock(IntentClassifier.class);
        // ★ 站 90：中间件现在调的是【带主上下文】的重载（分类器要把自己的耗时记进主链路留痕）
        Mockito.when(classifier.classify(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(IntentClassification.classified(IntentGroups.REFUND,
                        List.of(ToolGroups.BASE, ToolGroups.REFUND)));

        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        middleware.setClassifier(classifier);

        RuntimeContext ctx = ctx();
        // 这句话里【没有】任何路由关键词 ⇒ 纯规则版会落到默认组（基础+订单+退款）
        middleware.onAgent(null, ctx, input("这东西我不想要了，能退吗"), i -> Flux.empty()).blockLast();

        assertEquals(List.of(ToolGroups.BASE, ToolGroups.REFUND), ctx.get(ToolScopeMiddleware.CTX_SCOPE),
                "★ 分类器的组必须生效");
        assertEquals(IntentClassification.Source.CLASSIFIER,
                ctx.get(ToolScopeMiddleware.CTX_INTENT, IntentClassification.class).source());
    }

    @Test
    @DisplayName("★ 站71-15：分类器没结论 ⇒ 回落关键词规则（不能比改造前更差）")
    void fallsBackToRulesWhenClassifierHasNoConclusion() {
        IntentClassifier classifier = Mockito.mock(IntentClassifier.class);
        // ★ 站 90：中间件现在调的是【带主上下文】的重载（分类器要把自己的耗时记进主链路留痕）
        Mockito.when(classifier.classify(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(IntentClassification.fallback("no-structured-output"));

        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        middleware.setClassifier(classifier);

        RuntimeContext ctx = ctx();
        middleware.onAgent(null, ctx, input("我要投诉你们的配送"), i -> Flux.empty()).blockLast();

        List<String> scope = ctx.get(ToolScopeMiddleware.CTX_SCOPE);
        assertTrue(scope.contains(ToolGroups.COMPLAINT), "★ 规则路由必须仍然生效：" + scope);
        assertEquals(IntentClassification.Source.FALLBACK,
                ctx.get(ToolScopeMiddleware.CTX_INTENT, IntentClassification.class).source());
    }

    @Test
    @DisplayName("★ 站71-16：分类器抛异常 ⇒ 不能让对话链路更糟（回落规则，不中断本轮）")
    void classifierFailureDoesNotBreakTheTurn() {
        IntentClassifier classifier = Mockito.mock(IntentClassifier.class);
        // ★ 站 90：中间件现在调的是【带主上下文】的重载（分类器要把自己的耗时记进主链路留痕）
        Mockito.when(classifier.classify(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenThrow(new IllegalStateException("boom"));

        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        middleware.setClassifier(classifier);

        RuntimeContext ctx = ctx();
        middleware.onAgent(null, ctx, input("我要退款，订单 SO202612150001"), i -> Flux.empty()).blockLast();

        List<String> scope = ctx.get(ToolScopeMiddleware.CTX_SCOPE);
        assertTrue(scope != null && scope.contains(ToolGroups.REFUND),
                "★ 分类器炸了也要走规则（本轮不能没有工具面）：" + scope);
    }

    @Test
    @DisplayName("★ 站71-17：没有分类器 ⇒ 行为与站 67 逐字一致（上下文里不留意图结果）")
    void withoutClassifierBehaviourIsUnchanged() {
        ToolScopeMiddleware middleware = new ToolScopeMiddleware();

        RuntimeContext ctx = ctx();
        middleware.onAgent(null, ctx, input("我要退款，订单 SO202612150001"), i -> Flux.empty()).blockLast();

        List<String> scope = ctx.get(ToolScopeMiddleware.CTX_SCOPE);
        assertTrue(scope.contains(ToolGroups.REFUND), "规则路由照旧：" + scope);
        assertNull(ctx.get(ToolScopeMiddleware.CTX_INTENT, IntentClassification.class),
                "★ 没有分类器就不该有意图结果（否则观测方会把「没跑分类」误读成「分类判了 other」）");
    }
}
