package com.example.mvp.agent.middleware;

import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.ClassifierCallCounter;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.ChatUsage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 95：<b>分类器的 token 计量中间件</b>。
 *
 * <p>★ 它同时是一个「框架行为探针」：
 * <b>被取消（超时）的模型调用，框架到底会不会发 end 事件？</b>
 * ⇒ 「有没有收到 end 事件」直接体现为「token 有没有记上」⇒ 真机一测便知。</p>
 */
class ClassifierTokenMeterTest {

    private static RuntimeContext ctxWithCounter(ClassifierCallCounter counter) {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ctx.put(AgentContextKeys.CLASSIFIER_COUNTER, counter);
        return ctx;
    }

    private static ModelCallInput emptyInput() {
        return new ModelCallInput(List.of(), List.of(), null, null);
    }

    @Test
    @DisplayName("★ 站95-01：★ 模型调用结束 ⇒ token 被记进计数器（不依赖答复对象）")
    void tokensAreCountedFromModelCallEvent() {
        ClassifierCallCounter counter = new ClassifierCallCounter();
        RuntimeContext ctx = ctxWithCounter(counter);

        new ClassifierTokenMeter().onModelCall(null, ctx, emptyInput(),
                input -> Flux.just(new ModelCallEndEvent("r1", new ChatUsage(120, 35, 0.0))))
                .blockLast();

        assertEquals(155, counter.totalTokens(), "★ 120 + 35 应当被记上");
    }

    @Test
    @DisplayName("★ 站95-02：★ 没有 end 事件 ⇒ token 记不上（★ 这就是「失败路径是盲区」的机制）")
    void noEndEventMeansNoTokens() {
        ClassifierCallCounter counter = new ClassifierCallCounter();
        RuntimeContext ctx = ctxWithCounter(counter);

        new ClassifierTokenMeter().onModelCall(null, ctx, emptyInput(),
                input -> Flux.empty())
                .blockLast();

        assertEquals(0, counter.totalTokens(),
                "★ 收不到 end 事件就记不到 token ⇒ 失败路径（超时/异常）的 token 天然不可知");
        assertTrue(counter.totalTokens() == 0, "★ 这条断言是站 95 的核心结论");
    }

    @Test
    @DisplayName("★ 站95-03：★ 上下文里没有计数器 ⇒ 不许报错（分类器可能没挂计数器）")
    void missingCounterIsIgnored() {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();

        new ClassifierTokenMeter().onModelCall(null, ctx, emptyInput(),
                input -> Flux.just(new ModelCallEndEvent("r1", new ChatUsage(10, 5, 0.0))))
                .blockLast();
        // 不抛异常即通过
    }
}
