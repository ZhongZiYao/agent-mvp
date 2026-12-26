package com.example.mvp.agent.middleware;

import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.ClassifierCallCounter;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.ChatUsage;
import reactor.core.publisher.Flux;

import java.util.function.Function;

/**
 * ★ 站 95：<b>分类器的 token 计量</b>（覆盖失败路径）。
 *
 * <h3>★ 为什么需要它</h3>
 * <p>站 94 从<b>答复的 usage</b> 里取分类器的 token ⇒ 只有<b>成功路径</b>拿得到
 * ⇒ 而<b>超时/异常路径压根没有答复</b> ⇒ 那条路径烧掉的 token 一个都记不下来
 * （★ 而失败路径恰恰是最贵的：白等 5 秒）。</p>
 *
 * <p>⇒ 这一站改从<b>模型调用事件</b>里取：{@code ModelCallEndEvent} 带 usage
 * ⇒ <b>不依赖答复对象</b>。</p>
 *
 * <h3>★ 它同时是一个「框架行为探针」</h3>
 * <p>★ <b>被取消（超时）的模型调用，框架到底会不会发 end 事件？</b>
 * 本中间件把「有没有收到 end 事件」直接体现为「token 有没有记上」
 * ⇒ 于是真机一测就能知道：
 * <b>失败路径的 token 到底能不能测</b>。</p>
 */
public class ClassifierTokenMeter implements MiddlewareBase {

    /** 最外层：先把 usage 收走，别的件再改内容。 */
    @Override
    public int order() {
        return 165;
    }

    @Override
    public Flux<AgentEvent> onModelCall(Agent agent, RuntimeContext ctx, ModelCallInput input,
                                        Function<ModelCallInput, Flux<AgentEvent>> next) {
        return next.apply(input).doOnNext(event -> {
            if (!(event instanceof ModelCallEndEvent end)) {
                return;
            }
            ChatUsage usage = end.getUsage();
            if (usage == null || ctx == null) {
                return;
            }
            Object holder = ctx.get(AgentContextKeys.CLASSIFIER_COUNTER);
            if (holder instanceof ClassifierCallCounter counter) {
                counter.addTokens(usage.getInputTokens() + usage.getOutputTokens());
            }
        });
    }
}
