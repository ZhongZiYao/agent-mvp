package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * ★ 站 51：<b>工具结果 PII 整形</b> —— 喂给模型的那份工具结果里不夹带个人信息。
 *
 * <p><b>与出站脱敏的分工</b>：{@code RedactionMiddleware} 管的是
 * <b>发给用户的那份文本</b>；本件管的是<b>喂给模型的那份工具结果</b>。
 * 后者之前完全没处理 —— 用户在「退款原因」「投诉内容」里写的手机号，
 * 会原样进入上下文并被模型回显。</p>
 *
 * <p><b>为什么落 onReasoning 而不是 onActing</b>：{@code onActing} 改事件流只改前端看到的，
 * <b>改不了写回 AgentState、并在下一轮喂给模型的 ToolResultBlock</b> ——
 * 防护会完全落空（customer_work 在同一个坑上踩过）。
 * {@code onReasoning} 拿到的正是本次模型调用的完整消息列表，在这里改写才真正改变模型看到的内容。</p>
 *
 * <p><b>不另写一套规则</b>：直接复用 {@code RedactionMiddleware.mask(...)}（同一套手机号掩码），
 * 与长期记忆落库用的是同一个纯函数。</p>
 *
 * <p>⚠️ 本件是<b>瞬态</b>的：只改喂给模型的那份消息，<b>不改落库的那份</b> ——
 * 这是有意的（落库那份要留原始证据），但说清楚：它保证的是「模型看不到 PII」，
 * 不是「PII 从系统里消失」。</p>
 */
public class ToolResultMaskingMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(ToolResultMaskingMiddleware.class);

    /** 被整形过的工具结果条数（可观测 + 单测断言）。 */
    private final AtomicInteger maskedResults = new AtomicInteger();

    public ToolResultMaskingMiddleware() {
    }

    @Override
    public int order() {
        return MvpMiddlewareOrders.TOOL_RESULT_MASKING;
    }

    /** 被整形过的工具结果条数（真机观测 + 单测断言）。 */
    public int maskedResults() {
        return maskedResults.get();
    }

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        if (input == null || input.messages() == null || input.messages().isEmpty()) {
            return next.apply(input);
        }
        try {
            boolean changed = false;
            List<Msg> messages = new ArrayList<>(input.messages().size());
            for (Msg msg : input.messages()) {
                Msg masked = maskMessage(msg);
                changed |= masked != null;
                messages.add(masked == null ? msg : masked);
            }
            if (!changed) {
                return next.apply(input);
            }
            return next.apply(new ReasoningInput(messages, input.tools(), input.options()));
        } catch (Exception e) {
            log.warn("[tool-mask] 工具结果整形异常，原样放行", e);
            return next.apply(input);
        }
    }

    /** 掩码一条消息里的工具结果；没有需要改的地方时返回 null（调用方保留原消息）。 */
    private Msg maskMessage(Msg msg) {
        if (msg == null) {
            return null;
        }
        List<ToolResultBlock> results = msg.getContentBlocks(ToolResultBlock.class);
        if (results.isEmpty()) {
            return null;
        }
        boolean changed = false;
        List<ContentBlock> blocks = new ArrayList<>();
        for (ContentBlock block : msg.getContent()) {
            if (block instanceof ToolResultBlock result) {
                ToolResultBlock masked = maskResult(result);
                if (masked != null) {
                    blocks.add(masked);
                    changed = true;
                    continue;
                }
            }
            blocks.add(block);
        }
        if (!changed) {
            return null;
        }
        return Msg.builder()
                .id(msg.getId())
                .name(msg.getName())
                .role(msg.getRole())
                .content(blocks)
                .metadata(msg.getMetadata())
                .build();
    }

    /** 掩码一个工具结果；没有 PII 时返回 null。 */
    private ToolResultBlock maskResult(ToolResultBlock result) {
        List<ContentBlock> output = result.getOutput();
        if (output == null || output.isEmpty()) {
            return null;
        }
        boolean changed = false;
        List<ContentBlock> masked = new ArrayList<>(output.size());
        for (ContentBlock block : output) {
            if (block instanceof TextBlock text) {
                String original = text.getText();
                String safe = RedactionMiddleware.mask(original);
                if (!safe.equals(original)) {
                    changed = true;
                    masked.add(TextBlock.builder().text(safe).build());
                    continue;
                }
            }
            masked.add(block);
        }
        if (!changed) {
            return null;
        }
        maskedResults.incrementAndGet();
        return new ToolResultBlock(result.getId(), result.getName(), masked,
                result.getMetadata(), result.getState());
    }
}
