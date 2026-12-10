package com.example.mvp.agent.middleware;

import com.example.mvp.config.MemoryProperties;
import com.example.mvp.service.chatlog.ChatCompaction;
import com.example.mvp.service.chatlog.ChatCompactionStore;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * ★ 站 11 阶段 B6：<b>上下文压缩</b>（长对话有界）。
 *
 * <h3>做法与参照</h3>
 * <p>参照 ragent 的 {@code AgentContextCompactionMiddleware}：<b>自己写一个 core 的
 * {@link MiddlewareBase}，挂在 ReActAgent 上</b> —— <b>不换 HarnessAgent</b>，
 * 装配层零改动（本项目的 ReActAgent 装配、治理链、权限上下文全都不受影响）。</p>
 *
 * <h3>触发与动作</h3>
 * <ol>
 *   <li>在 {@code onReasoning}（推理前）取上下文：{@code RuntimeContext.resolveAgentState(...).contextMutable()}；</li>
 *   <li>总字符数超过阈值（{@code mvp.memory.compaction-trigger-chars}，默认 8000）才动手；</li>
 *   <li>把「除最近 N 条之外」的历史消息交给<b>模型做一次摘要</b>；</li>
 *   <li>用摘要消息替换被压掉的部分（<b>以 USER 角色回填并声明有损</b>，
 *       与 customer_work 的压缩口径一致）；</li>
 *   <li>压缩留痕落库（{@code cs_agent_context_compaction}），<b>最新一条的摘要 = 会话摘要</b>。</li>
 * </ol>
 *
 * <h3>⚠️ 三条必须守住的纪律</h3>
 * <ul>
 *   <li><b>摘要落库前必须脱敏</b>：压缩的是历史消息，里面可能有手机号 ——
 *       复用 {@link RedactionMiddleware#mask}（同一个纯函数，不另写一套规则）；</li>
 *   <li><b>压缩失败要能退回</b>：摘要失败时退化为「按条截断」（不调模型、至少把体积压下来），
 *       而不是让整轮对话失败；</li>
 *   <li><b>默认关闭</b>：压缩要调模型（花钱 + 延迟），短对话完全不需要。</li>
 * </ul>
 */
public class ContextCompactionMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(ContextCompactionMiddleware.class);

    /**
     * order：落在治理链的【入站拦截（120）之内、工具审计（100）之外】——
     * 入站拦截看到的必须是用户原话（不能是摘要），压缩则要贴着模型调用发生。
     */
    public static final int ORDER = 110;

    /** 摘要消息的前缀 —— 让模型知道「这是历史摘要，可能有损」。 */
    private static final String SUMMARY_PREFIX = "【历史对话摘要（自动压缩，可能有损）】";

    private final Model model;
    private final ChatCompactionStore store;
    private final MemoryProperties properties;

    public ContextCompactionMiddleware(Model model, ChatCompactionStore store, MemoryProperties properties) {
        this.model = model;
        this.store = store;
        this.properties = properties;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext context, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        return Flux.defer(() -> {
            AgentState state = RuntimeContext.resolveAgentState(context, agent);
            if (state == null) {
                return next.apply(input);
            }
            List<Msg> messages = state.contextMutable();
            if (messages == null || messages.isEmpty()) {
                return next.apply(input);
            }
            int before = totalChars(messages);
            if (before <= properties.resolvedCompactionTriggerChars()) {
                return next.apply(input);
            }
            return compress(messages, input, context, before).flatMapMany(next);
        });
    }

    /**
     * 压缩：摘要 → 替换 → 留痕；失败退化为按条截断。
     */
    private Mono<ReasoningInput> compress(List<Msg> messages, ReasoningInput input,
                                          RuntimeContext context, int charsBefore) {
        int keep = properties.resolvedCompactionKeepMessages();
        int prefixLen = prefixLength(messages);
        int materialEnd = messages.size() - keep;
        if (materialEnd <= prefixLen) {
            // 可压的部分不足 —— 不动
            return Mono.just(input);
        }
        List<Msg> material = new ArrayList<>(messages.subList(prefixLen, materialEnd));
        List<Msg> head = new ArrayList<>(messages.subList(0, prefixLen));
        List<Msg> tail = new ArrayList<>(messages.subList(materialEnd, messages.size()));

        String prompt = buildPrompt(material);
        GenerateOptions options = GenerateOptions.builder()
                .temperature(0.2)
                .maxTokens(properties.resolvedCompactionSummaryMaxChars() / 2)
                .build();

        return Mono.fromCallable(() -> {
            List<ChatResponse> responses = model
                    .stream(List.of(Msg.builder().role(MsgRole.USER).textContent(prompt).build()),
                            List.of(), options)
                    .collectList()
                    .block();
            String summaryText = extractText(responses);
            // ★ 摘要没正常结束（被长度截断）⇒ 放弃压缩，保留原上下文
            if (summaryText == null) {
                return null;
            }
            return summaryText;
        })
                .subscribeOn(Schedulers.boundedElastic())
                .map(rawSummary -> {
                    if (rawSummary == null) {
                        // ★ 摘要被截断 ⇒ 放弃压缩（不改状态、不留痕、不算这次压缩）
                        return input;
                    }
                    // ★ 摘要落库前脱敏（复用出站脱敏的同一个纯函数）
                    String summary = RedactionMiddleware.mask(rawSummary.trim());
                    // ★★ 守卫：压缩后必须【真的变小】。
                    //   压掉的原文很短时，摘要反而更长 ⇒ 白花一次模型调用还把上下文撑大。
                    //   这时【放弃压缩】：不改状态、不留痕、不算这次压缩。
                    int materialChars = totalChars(material);
                    if (summary.length() >= materialChars) {
                        log.info("[compaction] 摘要不比原文短（{} vs {} 字符），放弃压缩：sessionId={}",
                                summary.length(), materialChars, context.getSessionId());
                        return input;
                    }
                    Msg summaryMsg = Msg.builder()
                            .role(MsgRole.USER)
                            .textContent(SUMMARY_PREFIX + "\n" + summary)
                            .build();

                    List<Msg> rebuilt = new ArrayList<>(head);
                    rebuilt.add(summaryMsg);
                    rebuilt.addAll(tail);

                    // 写回状态（下一轮模型看到的就是压缩后的上下文）
                    messages.clear();
                    messages.addAll(rebuilt);

                    int charsAfter = totalChars(rebuilt);
                    store.record(new ChatCompaction(
                            context.getSessionId(), context.getUserId(),
                            store.countBySession(context.getSessionId()) + 1,
                            summary, material.size(), materialChars, summary.length(),
                            charsBefore, charsAfter, Instant.now().toEpochMilli()));
                    log.info("[compaction] sessionId={} {} → {} 字符（摘要 {} 字）",
                            context.getSessionId(), charsBefore, charsAfter, summary.length());

                    return new ReasoningInput(rebuilt, input.tools(), input.options());
                })
                .onErrorResume(e -> {
                    // ★ 压缩失败不能拖垮整轮对话 —— 退化为按条截断
                    log.warn("[compaction] 摘要失败，退回按条截断：sessionId={} {}",
                            context.getSessionId(), e.toString());
                    return Mono.fromCallable(() -> truncateInPlace(messages, input));
                });
    }

    /**
     * 回退：把超长的单条消息截断（不动消息条数，只砍正文）。
     * 不调模型、不会失败 —— 至少能把上下文体积压下来。
     */
    private ReasoningInput truncateInPlace(List<Msg> messages, ReasoningInput input) {
        int max = properties.resolvedCompactionMaxMessageChars();
        List<Msg> rebuilt = new ArrayList<>(messages.size());
        for (Msg msg : messages) {
            String text = msg.getTextContent();
            if (text == null || text.length() <= max) {
                rebuilt.add(msg);
                continue;
            }
            rebuilt.add(msg.withContent(List.of(TextBlock.builder()
                    .text(text.substring(0, max) + "…（已截断）").build())));
        }
        messages.clear();
        messages.addAll(rebuilt);
        return new ReasoningInput(rebuilt, input.tools(), input.options());
    }

    /** 前导的框架消息（system 等）不参与压缩。 */
    private static int prefixLength(List<Msg> messages) {
        int i = 0;
        while (i < messages.size() && messages.get(i).getRole() != MsgRole.USER) {
            i++;
        }
        return i;
    }

    /** 待压缩消息 → 摘要 prompt。 */
    private String buildPrompt(List<Msg> material) {
        StringBuilder sb = new StringBuilder();
        sb.append("下面是一段客服对话的历史记录。请压缩成不超过 ")
                .append(properties.resolvedCompactionSummaryMaxChars())
                .append(" 字的事实性摘要。\n")
                .append("要求：保留订单号、金额、时间、用户诉求、已给出的结论等关键事实；"
                        + "不要编造，不要评价，只写事实。\n\n");
        for (Msg msg : material) {
            sb.append(msg.getRole() == MsgRole.ASSISTANT ? "助手：" : "用户：")
                    .append(msg.getTextContent())
                    .append('\n');
        }
        return sb.toString();
    }

    /**
     * 模型响应 → 文本，<b>并检查这一轮是否正常结束</b>（★ 站 32，照 ragent 的做法）。
     *
     * <p>★ 为什么必须检查：摘要是<b>用模型生成的一段文字</b>，
     * 它自己也会撞输出上限（{@code compaction-summary-max-chars}）⇒
     * <b>半截摘要会被当成完整摘要用</b> ⇒ 上下文被替换成一段残缺的历史 ⇒
     * 模型之后拿着「残缺的历史」推理，错的还不知道错在哪。</p>
     *
     * <p>★ ragent 的同一处防护：{@code AgentConversationSummarizer:181}
     * —— {@code if (!FINISH_REASON_STOP.equals(finishReason)) { 放弃本次压缩 }}。</p>
     *
     * @return 正常结束时的摘要文本；<b>被截断时返回 null</b>（调用方应放弃本次压缩）
     */
    private static String extractText(List<ChatResponse> responses) {
        if (responses == null || responses.isEmpty()) {
            return null;
        }
        // ★ 最后一个响应才是这一轮的终态（流式下前面的是增量片段）
        ChatResponse last = responses.get(responses.size() - 1);
        String finishReason = last.getFinishReason();
        if (finishReason != null && !FINISH_REASON_STOP.equalsIgnoreCase(finishReason)) {
            log.warn("[compaction] 摘要未正常结束（finishReason={}），放弃本次压缩", finishReason);
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (ChatResponse response : responses) {
            List<ContentBlock> blocks = response.getContent();
            if (blocks == null) {
                continue;
            }
            for (ContentBlock block : blocks) {
                if (block instanceof TextBlock text) {
                    sb.append(text.getText());
                }
            }
        }
        return sb.toString();
    }

    /** 框架在「正常结束」时给的 finish_reason。 */
    private static final String FINISH_REASON_STOP = "stop";

    /** 模型响应 → 文本（旧版实现，保留给不关心结束原因的场景）。 */
    private static String extractTextUnchecked(List<ChatResponse> responses) {
        if (responses == null || responses.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (ChatResponse response : responses) {
            List<ContentBlock> blocks = response.getContent();
            if (blocks == null) {
                continue;
            }
            for (ContentBlock block : blocks) {
                if (block instanceof TextBlock text) {
                    sb.append(text.getText());
                }
            }
        }
        return sb.toString();
    }

    /** 上下文总字符数。 */
    private static int totalChars(List<Msg> messages) {
        int total = 0;
        for (Msg msg : messages) {
            String text = msg.getTextContent();
            if (text != null) {
                total += text.length();
            }
        }
        return total;
    }
}
