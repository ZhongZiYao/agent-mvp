package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.config.GuardProperties;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * ★ 站 13：<b>循环守卫</b> —— 智能体绕圈时，让运维看得见、让用户有话可听。
 *
 * <h3>它补的两个洞</h3>
 * <ol>
 *   <li><b>轮次耗尽事件零消费</b>：框架在迭代用尽时发 {@link ExceedMaxItersEvent}
 *       并生成一段收尾回复 —— 所以用户<b>不会收到空白</b>，但那段话由模型自己写，
 *       <b>不会告诉用户接下来怎么办</b>。用户已经等了 N 次模型调用（{@code maxIters} 默认 5），
 *       结果是一句含糊的道歉，然后没有下文。</li>
 *   <li><b>没有任何死循环征兆检测</b>：同一个工具用同样的参数反复调用，
 *       是模型没能从工具结果里学到东西的典型信号，而<b>每一轮都是一次真实的模型调用 + 一次业务后端访问</b>。
 *       在撞上 {@code maxIters} 之前，这件事完全无人知晓。</li>
 * </ol>
 *
 * <h3>★ 计数为什么落在 onActing，而不是事件流（站 13 最实测的一条结论）</h3>
 * <p>customer_work 的 {@code LoopGuardMiddleware} 是「全部落在 onAgent 事件流里」的：
 * 用 {@code ToolCallStartEvent} 记工具名、用 {@code ToolCallDeltaEvent} 累积参数、
 * 用 {@code ToolCallEndEvent} 按「名 + 参数」计次。<b>本项目照抄会踩坑</b>，实测（探针 + 字节码）：</p>
 * <ul>
 *   <li>框架<b>只在工具块带原始 JSON 内容时</b>才发 {@code ToolCallDeltaEvent}
 *       （{@code ReActAgent$CallExecution#ModelCallBlockLifecycle} 里判的是
 *       {@code ToolUseBlock.getContent().isEmpty()}）；</li>
 *   <li>模型一次性给全参数时（OpenAI 兼容的非流式工具调用、假模型）<b>没有 delta 事件</b>，
 *       于是「参数」这一半永远是空串 ⇒ 签名退化成<b>只按工具名</b>计数；</li>
 *   <li>而「只按工具名」会<b>把正常业务误报成循环</b>：用户连查 5 个订单是同一个工具、
 *       5 个不同参数。误报几次之后这个指标就没人看了。</li>
 * </ul>
 * <p>所以本项目的计数落在 <b>{@link #onActing}</b> 段：那里拿得到<b>完整的入参 map</b>
 * （{@code ActingInput#toolCalls()}），签名里的参数<b>永远是准的</b>，
 * 不依赖模型是否以原始 JSON 片段流式返回。</p>
 *
 * <h3>跨迭代的计数状态放在 RuntimeContext 里</h3>
 * <p>{@code onActing} 是<b>每轮迭代调一次</b>的，要跨迭代累计就得有一份「本轮对话」的共享状态。
 * 框架给的 {@link RuntimeContext#get(String)} / {@link RuntimeContext#put(String, Object)}
 * 正好是干这个的：它<b>每轮对话一份</b>（不是中间件级共享 ⇒ 并发会话不会互相串）。
 * <br>⚠️ 刻意<b>不</b>放 {@code AgentState}：那是按会话持久化的，
 * 放进去计数会<b>跨轮次残留</b>（下一轮对话接着上一轮的数继续数）。</p>
 *
 * <h3>重复调用为什么只告警不拦截</h3>
 * <p>拦下重复调用需要让模型知道「别再这样调了」，而中间件改事件流
 * <b>改不了写回 {@code AgentState}、下一轮喂给模型的内容</b>。
 * 真正能影响模型的是 {@code onReasoning} 里的瞬态消息注入，但那条路的效果<b>取决于模型听不听劝</b>，
 * 无法在单测里验证 —— 做了也只是「看起来做了」。
 * 因此这里<b>如实只做检测与告警</b>，把引导留给后续单独评估。</p>
 *
 * <h3>顺序：必须比脱敏更内</h3>
 * <p>{@link MvpMiddlewareOrders#LOOP_GUARD}（115）<b>比</b> {@link MvpMiddlewareOrders#REDACTION}（125）<b>更内</b>，
 * 理由与 customer_work 一致：脱敏件按块缓冲正文、<b>块结束时才整段放出</b>。
 * 如果循环守卫比脱敏更外，它补的说明增量会在「块已经结束之后」才插进来 ——
 * 脱敏件等不到下一次放行，说明会被拖到流末才出现。
 * <b>排反了不会报任何错</b>，只是说明出现在错误的位置。</p>
 *
 * <p><b>对照 customer_work</b>：那边的 {@code LoopGuardMiddleware} 还要在轮次用尽时
 * <b>建一张转人工工单</b>；本项目还没有工单能力（站 14 的候选之一），
 * 所以这里<b>只做观测 + 去向说明</b>，不假装自己能转人工。</p>
 */
public class LoopGuardMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(LoopGuardMiddleware.class);

    /** 重复调用告警的错误码。 */
    private static final String CODE_REPEATED = "AGENT-TOOL-CALL-REPEATED";
    /** 轮次耗尽的错误码。 */
    private static final String CODE_EXHAUSTED = "AGENT-ITERS-EXHAUSTED";
    /** 单独补发说明时所用文本块的标识：与框架自己的块区分开。 */
    private static final String NOTICE_BLOCK_ID = "loop-guard-notice";
    /** 本轮计数状态在 {@link RuntimeContext} 里的键。 */
    private static final String STATE_KEY = "mvp.loop-guard.state";

    private final boolean enabled;
    private final int repeatedThreshold;
    /** 去向说明；配成空白即表示不追加，两处补发都据此跳过。 */
    private final boolean noticeEnabled;
    private final AnswerAppendix notice;

    /** 重复调用告警次数（可观测 + 单测断言）。 */
    private final AtomicInteger repeatedWarnings = new AtomicInteger();
    /** 轮次耗尽次数（可观测 + 单测断言）。 */
    private final AtomicInteger exhaustedCount = new AtomicInteger();

    public LoopGuardMiddleware(GuardProperties properties) {
        GuardProperties.Loop cfg = properties.resolvedLoop();
        this.enabled = cfg.resolvedEnabled();
        this.repeatedThreshold = cfg.resolvedRepeatedThreshold();
        String noticeText = cfg.resolvedExhaustedNotice();
        this.noticeEnabled = noticeText != null && !noticeText.isBlank();
        this.notice = new AnswerAppendix(noticeText, NOTICE_BLOCK_ID);
        // ★ 启动期把生效配置回显一行：站 10 踩过「配置命名空间对不上 ⇒ 开关永远不生效
        //   且不报任何错」，这里让「护栏到底开没开、阈值多少」一眼可见。
        log.info("[guard] 循环守卫：enabled={} 重复阈值={} 去向说明={}",
                enabled, repeatedThreshold, noticeEnabled ? "已配置" : "未配置（只记日志，不给用户看）");
    }

    @Override
    public int order() {
        return MvpMiddlewareOrders.LOOP_GUARD;
    }

    // ==================================================================
    // 段一：onActing —— 计数「同一工具 + 同一参数」重复了几次
    // ==================================================================

    @Override
    public Flux<AgentEvent> onActing(Agent agent, RuntimeContext ctx, ActingInput input,
                                     Function<ActingInput, Flux<AgentEvent>> next) {
        if (!enabled) {
            return next.apply(input);
        }
        try {
            List<ToolUseBlock> calls = input == null ? null : input.toolCalls();
            if (calls != null && !calls.isEmpty()) {
                TurnState state = stateOf(ctx);
                for (ToolUseBlock use : calls) {
                    countCall(agentName(agent), ctx, use, state);
                }
            }
        } catch (Exception e) {
            // fail-open：守卫自身故障不该让对话中断 —— 它的定位是观测，不是闸门
            log.error("[loop-guard] 计数异常，原样放行, code={}", CODE_REPEATED, e);
        }
        return next.apply(input);
    }

    /**
     * 一次工具调用完成：按「工具名 + 入参」计次。
     *
     * <p><b>入参一并计入签名是关键</b> —— 同一个工具用<b>不同</b>参数连查五个订单是正常业务，
     * 只按工具名计数会把它误报成循环。</p>
     *
     * <p><b>只在恰好触达阈值的那一次告警</b>：继续涨下去每轮报一次，会把日志刷成噪音。</p>
     */
    private void countCall(String agentLabel, RuntimeContext ctx, ToolUseBlock use, TurnState state) {
        if (use == null || use.getName() == null) {
            return;
        }
        String signature = signatureOf(use);
        int times = state.callCounts.merge(signature, 1, Integer::sum);
        if (times != repeatedThreshold) {
            return;
        }
        repeatedWarnings.incrementAndGet();
        log.error("[loop-guard] 同一工具同一参数重复调用, code={}, agent={}, session={}, tool={}, times={}",
                CODE_REPEATED, agentLabel, sessionId(ctx), use.getName(), times);
    }

    /**
     * 签名 = 工具名 + <b>按键排序</b>后的入参。
     *
     * <p>排序是必要的：{@code input} 是 {@link Map}，两次相同语义的调用
     * 可能给出不同的键顺序；不排序就会把同一个调用算成两个。</p>
     */
    static String signatureOf(ToolUseBlock use) {
        StringBuilder sb = new StringBuilder(use.getName()).append('|');
        Map<String, Object> input = use.getInput();
        if (input == null || input.isEmpty()) {
            return sb.toString();
        }
        input.keySet().stream().sorted().forEach(key ->
                sb.append(key).append('=').append(String.valueOf(input.get(key))).append(';'));
        return sb.toString();
    }

    // ==================================================================
    // 段二：onAgent —— 轮次耗尽 + 去向说明
    // ==================================================================

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        if (!enabled) {
            return next.apply(input);
        }
        // 每次调用一份状态：中间件是单例，状态放字段会让并发会话互相串。
        // 放在 RuntimeContext 里是为了让 onActing 段（每轮迭代调一次）也能拿到同一份。
        TurnState state = new TurnState();
        if (ctx != null) {
            ctx.put(STATE_KEY, state);
        }
        return Flux.defer(() -> next.apply(input).concatMap(event -> observe(agent, ctx, event, state)));
    }

    /**
     * 观测一个事件，必要时改写它。
     *
     * <p>fail-open：守卫自身故障<b>不该让对话中断</b>。</p>
     */
    private Flux<AgentEvent> observe(Agent agent, RuntimeContext ctx, AgentEvent event, TurnState state) {
        try {
            if (event instanceof ExceedMaxItersEvent exceeded) {
                onExhausted(agentName(agent), ctx, exceeded, state);
                return Flux.just(event);
            }
            if (event instanceof TextBlockStartEvent blockStart) {
                state.openTextBlock = blockStart;
                return Flux.just(event);
            }
            if (event instanceof TextBlockDeltaEvent textDelta) {
                if (textDelta.getDelta() != null && !textDelta.getDelta().isEmpty()) {
                    state.textStreamed = true;
                }
                return Flux.just(event);
            }
            if (event instanceof TextBlockEndEvent blockEnd) {
                state.openTextBlock = null;
                return streamNoticeBeforeBlockEnd(blockEnd, state);
            }
            if (event instanceof AgentResultEvent result && state.exhausted) {
                return appendNotice(result, state);
            }
            return Flux.just(event);
        } catch (Exception e) {
            log.error("[loop-guard] 守卫内部异常，原样放行, code={}", CODE_EXHAUSTED, e);
            return Flux.just(event);
        }
    }

    /**
     * 本轮对话的共享状态：从 {@link RuntimeContext} 取，取不到就新建一份。
     *
     * <p>取不到只有两种情况：① 没有 ctx（理论上不会）；② 框架在迭代之间换了 ctx 实例
     * （那么跨迭代累计就退化成「每轮各自数」）—— <b>这两种情况下守卫都只是少报，不会误报</b>。</p>
     */
    private TurnState stateOf(RuntimeContext ctx) {
        if (ctx == null) {
            return new TurnState();
        }
        Object existing = ctx.get(STATE_KEY);
        if (existing instanceof TurnState state) {
            return state;
        }
        TurnState state = new TurnState();
        ctx.put(STATE_KEY, state);
        return state;
    }

    /**
     * 轮次用尽：记指标与日志，并给用户一段去向说明。
     *
     * <p><b>本项目没有工单能力</b>，所以这里<b>不假装自己能转人工</b> ——
     * 只把「这一轮转不出来」这件事记下来，并在答复末尾告诉用户可以怎么办。</p>
     */
    private void onExhausted(String agentName, RuntimeContext ctx, ExceedMaxItersEvent event, TurnState state) {
        state.exhausted = true;
        exhaustedCount.incrementAndGet();
        log.error("[loop-guard] 轮次用尽, code={}, agent={}, session={}, maxIters={}, currentIter={}, distinctToolCalls={}",
                CODE_EXHAUSTED, agentName, sessionId(ctx), event.getMaxIters(), event.getCurrentIter(),
                state.callCounts.size());
    }

    /**
     * 流式消费方看到的说明：补进收尾文本块，赶在它结束之前。
     *
     * <p>补在块结束之前，而不是结束之后：脱敏件按块缓冲、块结束才放行，
     * 结束之后再追加就等不到放行了。</p>
     */
    private Flux<AgentEvent> streamNoticeBeforeBlockEnd(TextBlockEndEvent blockEnd, TurnState state) {
        if (!state.exhausted || state.noticeStreamed || !noticeEnabled) {
            return Flux.just(blockEnd);
        }
        state.noticeStreamed = true;
        return Flux.just(notice.into(blockEnd.getReplyId(), blockEnd.getBlockId()), blockEnd);
    }

    /**
     * 只读最终结果的消费方（{@code call()}：同步接口）看到的说明：追加到收尾回复上。
     *
     * <p>流式已经补过、或者本轮一个字都没吐过 ⇒ 只改最终结果；
     * 否则流式用户看不到这段说明，得再补一个完整块。</p>
     */
    private Flux<AgentEvent> appendNotice(AgentResultEvent result, TurnState state) {
        if (state.resultRewritten || !noticeEnabled) {
            return Flux.just(result);
        }
        state.resultRewritten = true;
        AgentResultEvent rewritten = new AgentResultEvent(notice.appendTo(result.getResult()));
        if (state.noticeStreamed || !state.textStreamed) {
            return Flux.just(rewritten);
        }
        state.noticeStreamed = true;
        return Flux.fromIterable(notice.closingBlock(state.openTextBlock)).concatWith(Flux.just(rewritten));
    }

    /** 重复调用告警次数（可观测 + 单测断言）。 */
    public int repeatedWarnings() {
        return repeatedWarnings.get();
    }

    /** 轮次耗尽次数（可观测 + 单测断言）。 */
    public int exhaustedCount() {
        return exhaustedCount.get();
    }

    private static String sessionId(RuntimeContext ctx) {
        return ctx == null ? null : ctx.getSessionId();
    }

    private static String agentName(Agent agent) {
        return agent == null ? "?" : agent.getName();
    }

    /**
     * 一轮对话的观测状态。
     *
     * <p>放在 {@link RuntimeContext} 里 ⇒ <b>每轮对话一份</b>，
     * 并发会话各数各的（中间件是单例，状态绝不能放字段）。</p>
     */
    private static final class TurnState {
        /** 签名 → 次数。 */
        private final Map<String, Integer> callCounts = new HashMap<>();
        /** 本轮是否轮次用尽。 */
        private boolean exhausted;
        /** 本轮是否流出过非空正文：流式消费方据此决定还看不看最终结果。 */
        private boolean textStreamed;
        /** 已开始、尚未结束的文本块；收尾模型中途失败时它会一直悬空。 */
        private TextBlockStartEvent openTextBlock;
        /** 说明是否已经以增量的形式补过（两处补发各一次，不重复）。 */
        private boolean noticeStreamed;
        /** 最终结果是否已经改写过。 */
        private boolean resultRewritten;
    }
}
