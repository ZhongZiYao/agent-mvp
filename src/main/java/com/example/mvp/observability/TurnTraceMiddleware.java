package com.example.mvp.observability;

import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.middleware.ToolScopeMiddleware;
import io.agentscope.core.agent.Agent;
import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.ClassifierCallCounter;
import com.example.mvp.agent.ExpertCallCounter;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.ChatUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * ★ 站 72：<b>轮次级调用链留痕</b>。
 *
 * <h3>它补的是哪一个洞</h3>
 * <p>站 71 真机撞见：模型说「我这一轮没有开放订单列表和物流查询这两项功能」，
 * 而事实是<b>该用户当时还没有种子订单</b>，工具调用了但拿不到数据 ——
 * 模型给自己编了一个解释。<b>只看答复永远分不清这两种情况</b>。
 * ⇒ 这一站把「这一轮调了哪些工具、参数是什么、状态如何、耗时多少」落库，
 * 才有<b>归因的原料</b>。</p>
 *
 * <h3>★ 为什么它是【最外层】的中间件</h3>
 * <p>它要看到<b>整轮</b>：模型调用、工具执行、最终答复。
 * 而治理链里任何一件都可能改写内容（脱敏 / 内容风控 / 数字接地），
 * 所以它必须<b>比它们都靠外</b> ⇒ order 取最大值。</p>
 *
 * <h3>⚠️ 三个钩子各管一段</h3>
 * <ul>
 *   <li>{@code onActing}：<b>只有它能看到工具入参</b>（{@code ToolUseBlock.getInput()}）
 *       ⇒ 在这里登记「调了哪个工具、参数摘要」；</li>
 *   <li>{@code onAgent} 的事件流：拿<b>工具结果状态</b>（{@code ToolResultEndEvent}）、
 *       <b>token 用量</b>（{@code ModelCallEndEvent}）与<b>最终答复</b>（{@code AgentResultEvent}）；</li>
 *   <li>落库时机：<b>流的最后</b>（{@code doFinally}）——
 *       因为轮次级的汇总（token 合计、失败数、结束原因）在收的过程中根本不知道。</li>
 * </ul>
 *
 * <p>⚠️ <b>落库失败不许影响对话</b>：可观测性是锦上添花，观测数据丢了顶多少一条记录；
 * 对话挂了是用户可见的事故 ⇒ 异常只记日志。</p>
 */
public class TurnTraceMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(TurnTraceMiddleware.class);

    /** 采集器在 RuntimeContext 里的 key。 */
    public static final String CTX_COLLECTOR = "mvp.trace.collector";

    /** HTTP 请求 traceId 在 RuntimeContext 里的 key（由装配器写入）。 */
    public static final String CTX_HTTP_TRACE_ID = "mvp.http.traceId";

    private TurnTraceSink sink;

    /**
     * 注入落库口（可选）。
     *
     * <p>没有落库口（数据源没开）⇒ 本中间件只采集不落库，
     * <b>不影响对话</b> —— 可观测性不该成为应用的启动依赖。</p>
     */
    public void setSink(TurnTraceSink sink) {
        this.sink = sink;
    }

    @Override
    public int order() {
        return MvpMiddlewareOrders.TURN_TRACE;
    }

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        TurnTraceCollector collector = new TurnTraceCollector(
                UUID.randomUUID().toString().replace("-", ""),
                ctx == null ? null : ctx.getSessionId(),
                ctx == null ? null : ctx.getUserId(),
                ctx == null ? null : ctx.get(CTX_HTTP_TRACE_ID, String.class));
        if (ctx != null) {
            ctx.put(CTX_COLLECTOR, collector);
            // ★ 站 77：派单计数器放进上下文 ⇒ 派单工具写、这里读 ⇒ 同一份计数
            ctx.put(AgentContextKeys.EXPERT_COUNTER, new ExpertCallCounter());
            // ★ 站 90：分类器计数器同理（分类器跑在派生会话里 ⇒ 只能借上下文带计数回来）
            ctx.put(AgentContextKeys.CLASSIFIER_COUNTER, new ClassifierCallCounter());
        }
        return next.apply(input)
                .doOnNext(event -> collect(event, collector))
                .doOnError(collector::onError)
                .doFinally(signal -> flush(ctx, collector));
    }

    @Override
    public Flux<AgentEvent> onActing(Agent agent, RuntimeContext ctx, ActingInput input,
                                     Function<ActingInput, Flux<AgentEvent>> next) {
        TurnTraceCollector collector = collectorOf(ctx);
        if (collector != null && input != null && input.toolCalls() != null) {
            for (ToolUseBlock block : input.toolCalls()) {
                collector.onToolCall(block.getId(), block.getName(),
                        TurnTraceCollector.digestArgs(block.getInput()));
            }
        }
        // ⚠️ ★ 站 72 实测踩到：工具结果事件（ToolResultEndEvent）出现在【acting 这一层的流】里，
        //   **不一定冒泡到 agent 层的事件流** ⇒ 只在 agent 层收状态会永远收到 UNKNOWN
        //   （单测先红了：工具明明 SUCCESS，记录里却是 UNKNOWN）。
        //   ⇒ 两处都收：acting 层是【必然】收到，agent 层是兜底。
        //   重复收到也无害：同一个 toolCallId 命中同一条记录，覆盖即可（幂等）。
        return next.apply(input)
                .doOnNext(event -> {
                    if (collector != null && event instanceof ToolResultEndEvent e) {
                        collector.onToolResult(e.getToolCallId(), stateName(e.getState()), null);
                    }
                });
    }

    /**
     * ★ 站 85：<b>从模型输入里捞工具失败的原因</b>。
     *
     * <p>★ <b>为什么必须从这儿捞</b>：框架的 {@code ToolResultEndEvent}
     * <b>只有状态、没有错误正文</b> ⇒ 落库的 {@code error} 列一直是空的
     * ⇒ 工具失败时<b>看不出原因</b>。
     * 而错误正文就在<b>下一轮模型输入的消息</b>里
     * （{@code ToolResultBlock} 的 output，状态为 {@code ERROR}）✓。</p>
     *
     * <p>⚠️ 只在 {@code ERROR} 状态时取：正常结果不是错误，别把正常输出写进 error 列。</p>
     */
    @Override
    public Flux<AgentEvent> onModelCall(Agent agent, RuntimeContext ctx, ModelCallInput input,
                                        Function<ModelCallInput, Flux<AgentEvent>> next) {
        TurnTraceCollector collector = collectorOf(ctx);
        if (collector != null && input != null && input.messages() != null) {
            for (Msg msg : input.messages()) {
                if (msg == null) {
                    continue;
                }
                for (ToolResultBlock block : msg.getContentBlocks(ToolResultBlock.class)) {
                    if (block.getState() == ToolResultState.ERROR) {
                        collector.onToolError(block.getId(), errorTextOf(block));
                    }
                }
            }
        }
        return next.apply(input);
    }

    /** 工具结果块里的正文（拼成一段）。 */
    private static String errorTextOf(ToolResultBlock block) {
        StringBuilder sb = new StringBuilder();
        List<ContentBlock> output = block.getOutput();
        if (output == null) {
            return "";
        }
        for (ContentBlock content : output) {
            if (content instanceof TextBlock text) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(text.getText());
            }
        }
        return sb.toString();
    }

    /** 从事件流里收「工具结果 / token / 最终答复」。 */
    private void collect(AgentEvent event, TurnTraceCollector collector) {
        if (event instanceof ToolResultEndEvent e) {
            collector.onToolResult(e.getToolCallId(), stateName(e.getState()), null);
        } else if (event instanceof ModelCallEndEvent e) {
            ChatUsage usage = e.getUsage();
            collector.onModelCall(usage == null ? null : usage.getInputTokens(),
                    usage == null ? null : usage.getOutputTokens());
        } else if (event instanceof AgentResultEvent e) {
            Msg result = e.getResult();
            if (result != null) {
                String reason = result.getGenerateReason() == null
                        ? null : result.getGenerateReason().name();
                collector.onAnswer(result.getTextContent(), reason);
            }
        }
    }

    /** 落库（失败只记日志，绝不影响对话）。 */
    private void flush(RuntimeContext ctx, TurnTraceCollector collector) {
        TurnTraceSink local = sink;
        if (local == null) {
            return;
        }
        try {
            // ⚠️ 路由信息在【工具面中间件】里写进上下文，而那是在本中间件【之后】跑的
            //   （本中间件最外）⇒ 只能等流结束再回头读 —— 这也是为什么落库在 doFinally。
            if (ctx != null) {
                List<String> groups = ctx.get(ToolScopeMiddleware.CTX_SCOPE, List.class);
                List<String> ruleGroups = ctx.get(ToolScopeMiddleware.CTX_RULE_SCOPE, List.class);
                IntentClassification intent = ctx.get(ToolScopeMiddleware.CTX_INTENT, IntentClassification.class);
                // ★ 站 75：来源标签直接读 onAgent 算好的，【不再自己判一遍】
                //   （★ 真机实测漂过：分类器明确判 other，留痕却记成 rule-fallback）
                String source = ctx.get(ToolScopeMiddleware.CTX_ROUTING_SOURCE, String.class);
                collector.routing(source == null ? "rule" : source,
                        intent == null ? null : intent.intent(), groups, ruleGroups);
                // ★ 站 77：专家派单统计
                Object counter = ctx.get(AgentContextKeys.EXPERT_COUNTER);
                if (counter instanceof ExpertCallCounter expertCounter) {
                    collector.experts(expertCounter.count(), expertCounter.failures(),
                            expertCounter.totalMillis());
                }
                // ★ 站 78：本轮总耗时（派单 vs 不派单的耗时成本对比要用）
                collector.costMs(collector.elapsedMs());
                // ★ 站 90：分类器自己的耗时与调用次数（★ 它此前完全不可见）
                Object classifierHolder = ctx.get(AgentContextKeys.CLASSIFIER_COUNTER);
                if (classifierHolder instanceof ClassifierCallCounter classifierCounter) {
                    collector.classifier(classifierCounter.count(), classifierCounter.failures(),
                            classifierCounter.totalMillis());
                    // ★ 站 94：分类器自己的 token（它不在主链路的 token 计数里）
                    collector.classifierTokens(classifierCounter.totalTokens());
                }
            }
            local.save(collector);
        } catch (Exception e) {
            log.warn("[trace] 轮次留痕落库失败（不影响对话）：{}", e.toString());
        }
    }

    /** 工具结果状态 → 字符串（枚举名）。 */
    private static String stateName(ToolResultState state) {
        return state == null ? "UNKNOWN" : state.name();
    }

    /** 取本轮的采集器（取不到就是「没在采集」，不该报错）。 */
    static TurnTraceCollector collectorOf(RuntimeContext ctx) {
        return ctx == null ? null : ctx.get(CTX_COLLECTOR, TurnTraceCollector.class);
    }
}
