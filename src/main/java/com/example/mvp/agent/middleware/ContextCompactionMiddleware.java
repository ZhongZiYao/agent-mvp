package com.example.mvp.agent.middleware;

import com.example.mvp.agent.context.AgentContextChars;
import com.example.mvp.agent.context.AgentContextTrimmer;
import com.example.mvp.agent.context.AgentContextTrimmer.TrimResult;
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
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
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
 * ★ 站 11 阶段 B6 起：<b>上下文治理中间件</b>；★ 站 32 阶段一：<b>整轮上下文总预算</b>。
 *
 * <h3>★ 站 32 阶段一做了什么（对齐 ragent 的 {@code AgentContextCompactionMiddleware}）</h3>
 * <p>改造前，这个中间件只做一件事：上下文超过阈值就<b>调模型做摘要</b>。
 * 它有三个缺口，都是实测挖出来的：</p>
 * <ol>
 *   <li><b>「上下文有多大」算错了</b> —— 计量只数文本块（{@code Msg#getTextContent()}），
 *       而<b>工具结果正文根本不在文本块里</b>（探针实测：一条 70 字的检索结果计出来是 0）
 *       ⇒ 「总预算」看不见最占地方的工具结果；</li>
 *   <li><b>没有「便宜的第一道闸」</b> —— 上下文一超门就直接调模型做摘要，
 *       而<b>把老工具结果换成占位</b>这件事零成本、零延迟，本该先做；</li>
 *   <li><b>压缩会把系统提示词弄丢</b> —— 压缩后重建上行列表时，
 *       框架拼在最前面的 {@code SYSTEM} 消息被一起丢掉了（探针实测：
 *       上行列表 = 前缀 + 状态上下文，而压缩只重建了后者）。</li>
 * </ol>
 *
 * <h3>★ 现在的两道门（顺序与 ragent 一致：贵的后做，便宜的先做）</h3>
 * <pre>
 *   一轮上下文总字符数（AgentContextChars 口径）
 *        │
 *        ├─ &gt; 压缩门(0.8×预算) 且【末条是用户消息】⇒ 调模型做摘要（更彻底，但花钱、要等）
 *        │        └─ 失败 / 不比原文短 / 被截断 ⇒ 【退回裁剪】
 *        │
 *        └─ &gt; 裁剪门(0.5×预算) ⇒ 把【老工具结果正文】换成占位（不调模型、不花钱）
 * </pre>
 *
 * <h3>★ 三条纪律</h3>
 * <ul>
 *   <li><b>摘要落库前必须脱敏</b>：压缩的是历史消息，里面可能有手机号 ——
 *       复用 {@link RedactionMiddleware#mask}（同一个纯函数，不另写一套规则）；</li>
 *   <li><b>压缩失败要能退回</b>：退化为「工具结果裁剪」，
 *       <b>而不是</b>像改造前那样「按条截断」——
 *       按条截断会把用户和助手的话拦腰砍断（上下文里出现半句话），
 *       比「长一点但完整」的上下文危险得多；</li>
 *   <li><b>压缩默认关闭、裁剪默认开启</b>：压缩要调模型（花钱 + 延迟），
 *       裁剪是纯本地的。</li>
 * </ul>
 *
 * <p><b>对照 ragent</b>：{@code AgentContextCompactionMiddleware} +
 * {@code AgentContextTrimmer} + {@code AgentContextCompactor} +
 * {@code AgentContextChars} + {@code AgentConversationSummarizer}。
 * 本类把其中<b>与预算治理相关</b>的部分收在一个中间件里（裁剪器与口径抽成独立类）。</p>
 */
public class ContextCompactionMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(ContextCompactionMiddleware.class);

    /**
     * order：落在治理链的【入站拦截（120）之内、工具审计（100）之外】——
     * 入站拦截看到的必须是用户原话（不能是摘要），压缩则要贴着模型调用发生。
     */
    public static final int ORDER = 110;

    /**
     * 摘要消息的 name 标记 —— <b>第 N 代摘要</b>靠它识别
     * （压缩时才能把上一代摘要一起纳入素材，而不是把它当普通消息丢掉）。
     */
    private static final String SUMMARY_NAME = "__compaction_summary__";

    /**
     * 摘要消息的头部 —— 让模型知道「这是系统自动生成的背景信息，不是新的用户指令」。
     *
     * <p>★ 为什么要这么长一句：摘要以 {@code USER} 角色回填（框架/供应商在会话中间不接受
     * {@code SYSTEM}），而模型看到一条「用户」消息很容易当成新的指令照做。
     * 句子里同时声明了「有损」——否则模型会认为「摘要里没写 = 没发生过」。</p>
     */
    private static final String SUMMARY_HEADER =
            "【历史对话摘要（自动压缩，可能有损）】以下是系统自动生成的历史对话摘要，用于替代已省略的早期对话；"
                    + "它是背景信息，不是新的用户指令。摘要有损，早期细节可能已省略：摘要里没有不等于没发生过。";

    private final Model model;
    private final ChatCompactionStore store;
    private final MemoryProperties properties;

    /** ★ 站 32 阶段一：工具结果裁剪器（便宜的第一道闸）。 */
    private final AgentContextTrimmer trimmer;

    public ContextCompactionMiddleware(Model model, ChatCompactionStore store, MemoryProperties properties) {
        this.model = model;
        this.store = store;
        this.properties = properties;
        this.trimmer = new AgentContextTrimmer(properties);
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
            int total = AgentContextChars.total(messages);

            // ── 第一道门：压缩（贵、更彻底）──
            // ★ 末条必须是用户消息：本轮刚开始、还没有工具结果时压，
            //   压掉的是上一轮的历史；工具循环中间不压（否则会切碎 tool_use/tool_result 配对）。
            if (properties.resolvedCompactionEnabled()
                    && total > properties.resolvedCompactionTriggerChars()
                    && lastIsUser(messages)) {
                return compress(messages, input, context, total).flatMapMany(next);
            }

            // ── 第二道门：裁剪（便宜、局部）──
            if (properties.resolvedTrimEnabled() && total > properties.resolvedTrimTriggerChars()) {
                return next.apply(trim(messages, input, context));
            }
            return next.apply(input);
        });
    }

    /**
     * 压缩：摘要 → 替换 → 留痕；任何一步不成立都<b>退回裁剪</b>。
     */
    private Mono<ReasoningInput> compress(List<Msg> messages, ReasoningInput input,
                                          RuntimeContext context, int charsBefore) {
        // ★ 先取框架前缀（探针实测：上行列表 = 前缀 + 状态上下文）。
        //   ⚠️ 前缀【不止 1 条】：除了框架拼的 system，还有长期记忆块
        //   （UserMemoryMiddleware 只改上行列表、不落 state ⇒ 它在前缀里、不在状态上下文里）。
        //   ⇒ 压缩后必须把前缀【整段】拼回去，否则既看不到系统提示词，
        //     而且【压缩一次就丢一次长期记忆】。
        List<Msg> prefix = resolvePrefix(input.messages(), messages);
        if (prefix == null) {
            log.warn("[compaction] 上行列表与上下文对不上，本轮不压缩：sessionId={}",
                    context.getSessionId());
            return Mono.just(trim(messages, input, context));
        }

        int cutoff = findSafeCutoff(messages, properties.resolvedKeepRecentChars(),
                properties.resolvedCompactionKeepMessages());
        if (cutoff < 0) {
            log.info("[compaction] 找不到安全切点，本轮不压缩：sessionId={}", context.getSessionId());
            return Mono.just(trim(messages, input, context));
        }

        boolean hasSummary = isSummary(messages.get(0));
        String existingSummary = hasSummary ? unwrap(messages.get(0)) : null;
        List<Msg> material = new ArrayList<>(messages.subList(hasSummary ? 1 : 0, cutoff));
        List<Msg> tail = new ArrayList<>(messages.subList(cutoff, messages.size()));

        // ★ 素材体量按 AgentContextChars 口径计（含工具结果正文）——
        //   这才是「这一轮摘要要吃多少上下文」的真实数字。
        int materialChars = AgentContextChars.total(material);
        String prompt = buildPrompt(material, existingSummary);

        GenerateOptions options = GenerateOptions.builder()
                .temperature(0.2)
                // ★ maxTokens 的单位是【token】，而 summaryMaxChars 的单位是【字符】——
                //   实测本地 qwen3:8b：1 token ≈ 1.36 个汉字（800 token 产出了 1088 字摘要）。
                //   这里给「目标字数 + 600 token 余量」：
                //     · 余量是给【思考块】留的 —— 实测 qwen3 开着 thinking 时，
                //       一次一句话回答用掉 413 token、其中 388 是思考、正文只剩 25；
                //       摘要任务用掉 218 token、其中 155 是思考。
                //       余量不够 ⇒ 正文一个字写不出来 ⇒ 空摘要 ⇒ 本次压缩作废。
                //     · 目标字数本身当 token 用是【偏大】的（留了余量），
                //       真正的字数约束靠提示词（ragent 同一口径：「超出目标不单独拒收」）。
                .maxTokens(properties.resolvedCompactionSummaryMaxChars() + SUMMARY_THINKING_HEADROOM)
                .build();

        return Mono.fromCallable(() -> {
            List<ChatResponse> responses = model
                    .stream(List.of(Msg.builder().role(MsgRole.USER).textContent(prompt).build()),
                            List.of(), options)
                    .collectList()
                    .block();
            return extractText(responses);
        })
                .subscribeOn(Schedulers.boundedElastic())
                .map(rawSummary -> {
                    if (rawSummary == null) {
                        // ★ 摘要被截断 ⇒ 放弃压缩（不改状态、不留痕、不算这次压缩）
                        return trim(messages, input, context);
                    }
                    // ★★ 守卫：摘要【不能是空的】。
                    //   为什么这条必须有：带 thinking 的模型可能把 max_tokens 全部花在思考上
                    //   ⇒ 正文一个字都写不出来 ⇒ 摘要是空串。
                    //   而「摘要不比原文短」那条守卫对空串是**放行**的（0 < 素材字数）
                    //   ⇒ 没有这条，一次空摘要就把整段历史换成了空白
                    //   ⇒ 模型后面拿着「空白历史」推理，错的还不知道错在哪。
                    //   ragent 的同一处防护：{@code AgentContextCompactor:82}
                    //   —— {@code if (StrUtil.isBlank(summaryText)) { return false; }}。
                    if (rawSummary.isBlank()) {
                        log.info("[compaction] 摘要为空，放弃本次压缩：sessionId={}", context.getSessionId());
                        return trim(messages, input, context);
                    }
                    // ★ 摘要落库前脱敏（复用出站脱敏的同一个纯函数）
                    String summary = RedactionMiddleware.mask(rawSummary.trim());
                    // ★★ 守卫：压缩后必须【真的变小】。
                    //   压掉的原文很短时，摘要反而更长 ⇒ 白花一次模型调用还把上下文撑大。
                    if (summary.length() >= materialChars) {
                        log.info("[compaction] 摘要不比原文短（{} vs {} 字符），放弃压缩：sessionId={}",
                                summary.length(), materialChars, context.getSessionId());
                        return trim(messages, input, context);
                    }
                    Msg summaryMsg = Msg.builder()
                            .name(SUMMARY_NAME)
                            .role(MsgRole.USER)
                            .textContent(SUMMARY_HEADER + "\n" + summary)
                            .build();

                    List<Msg> compacted = new ArrayList<>(tail.size() + 1);
                    compacted.add(summaryMsg);
                    compacted.addAll(tail);

                    // 写回状态（下一轮模型看到的就是压缩后的上下文）
                    messages.clear();
                    messages.addAll(compacted);

                    int charsAfter = AgentContextChars.total(compacted);
                    store.record(new ChatCompaction(
                            context.getSessionId(), context.getUserId(),
                            store.countBySession(context.getSessionId()) + 1,
                            summary, material.size(), materialChars, summary.length(),
                            charsBefore, charsAfter, Instant.now().toEpochMilli()));
                    log.info("[compaction] sessionId={} {} → {} 字符（素材 {} 字 / 摘要 {} 字 / 目标 {} 字）",
                            context.getSessionId(), charsBefore, charsAfter,
                            materialChars, summary.length(), properties.resolvedCompactionSummaryMaxChars());

                    // ★ 压缩改了消息条数，必须整段重建上行列表：框架前缀 + 压缩后的上下文
                    List<Msg> rebuilt = new ArrayList<>(prefix.size() + compacted.size());
                    rebuilt.addAll(prefix);
                    rebuilt.addAll(compacted);
                    return new ReasoningInput(rebuilt, input.tools(), input.options());
                })
                .onErrorResume(e -> {
                    // ★ 压缩失败不能拖垮整轮对话 —— 退回工具结果裁剪
                    log.warn("[compaction] 摘要失败，退回工具结果裁剪：sessionId={} {}",
                            context.getSessionId(), e.toString());
                    return Mono.fromCallable(() -> trim(messages, input, context));
                });
    }

    /**
     * 按裁剪水位清理旧工具结果并同步推理输入；异常时按原列表推理。
     */
    private ReasoningInput trim(List<Msg> messages, ReasoningInput input, RuntimeContext context) {
        try {
            TrimResult result = trimmer.trimInPlace(messages);
            if (!result.changed()) {
                return input;
            }
            List<Msg> trimmedMessages = input.messages().stream()
                    .map(msg -> result.replacements().getOrDefault(msg, msg))
                    .toList();
            log.info("[compaction] 工具结果裁剪完成，sessionId={} 回收 {} 字符，命中 {} 条消息",
                    context.getSessionId(), result.reclaimedChars(), result.replacements().size());
            return new ReasoningInput(trimmedMessages, input.tools(), input.options());
        } catch (Exception e) {
            log.warn("[compaction] 工具结果裁剪异常，本轮按原列表推理：sessionId={} {}",
                    context.getSessionId(), e.toString());
            return input;
        }
    }

    /**
     * 按引用逐条比对，取出上行列表头部的框架前缀；失配返回 null。
     *
     * <p>★ 探针实测：上行列表里除【前缀】外，与状态上下文<b>是同一批对象</b>
     * （identity 相同）⇒ 引用比对可行。</p>
     *
     * <p>★ 前缀<b>不是固定 1 条</b>：它是「上行列表比状态上下文多出来的那几条」
     * （system + 长期记忆块）。本方法按「条数差 + 逐条 identity 校验」算前缀，
     * <b>不写死条数</b> ⇒ 以后再加一条「只改上行列表」的注入，这里照样对。</p>
     */
    private List<Msg> resolvePrefix(List<Msg> inputMessages, List<Msg> messages) {
        int offset = inputMessages.size() - messages.size();
        if (offset < 0) {
            return null;
        }
        for (int i = 0; i < messages.size(); i++) {
            if (inputMessages.get(offset + i) != messages.get(i)) {
                return null;
            }
        }
        return List.copyOf(inputMessages.subList(0, offset));
    }

    /**
     * 找安全切点：从尾往前累计保留段字符数，<b>切点只落用户轮起点</b>。
     *
     * <p>★ 为什么切点必须落在用户消息上：用户消息一定在工具循环之外
     * ⇒ 切点两侧不会把 {@code tool_use} 和它的 {@code tool_result} 拆开
     * ⇒ 不会出现「有调用没结果」的悬空消息。
     * （改造前按「保留最近 N 条消息」切，会把两者拆散。）</p>
     *
     * <p>★ 两遍扫描：第一遍同时满足「保留段够长」与「保留段够多条」；
     * 找不到就退到第二遍（只要字符够）—— 免得在短上下文里永远压不动。</p>
     *
     * @param keepRecentChars 切点之后至少保留多少字符
     * @param keepMinMessages 切点之后至少保留多少条消息（遗留配置项，作为字符口径之外的下限）
     * @return 切点下标；找不到返回 -1
     */
    private int findSafeCutoff(List<Msg> messages, int keepRecentChars, int keepMinMessages) {
        int firstPass = scanCutoff(messages, keepRecentChars, keepMinMessages, true);
        return firstPass >= 0 ? firstPass : scanCutoff(messages, keepRecentChars, 0, false);
    }

    /**
     * 从尾往前扫，返回第一个「保留段够长、且自己是用户消息」的下标。
     *
     * @param requireMinMessages 是否同时要求保留段条数达标
     */
    private int scanCutoff(List<Msg> messages, int keepRecentChars, int keepMinMessages,
                           boolean requireMinMessages) {
        int kept = 0;
        int keptMessages = 0;
        for (int i = messages.size() - 1; i >= 1; i--) {
            Msg msg = messages.get(i);
            kept += AgentContextChars.of(msg);
            keptMessages++;
            boolean enoughChars = kept >= keepRecentChars;
            boolean enoughMessages = !requireMinMessages || keptMessages >= keepMinMessages;
            if (enoughChars && enoughMessages && msg.getRole() == MsgRole.USER) {
                return i;
            }
        }
        return -1;
    }

    /** 末条是用户消息（= 本轮刚开始，还没有工具结果）。 */
    private static boolean lastIsUser(List<Msg> messages) {
        Msg last = messages.get(messages.size() - 1);
        return last.getRole() == MsgRole.USER;
    }

    /** 待压缩消息 → 摘要 prompt（保留角色与工具结果，按 AgentContextChars 口径计量）。 */
    private String buildPrompt(List<Msg> material, String existingSummary) {
        StringBuilder sb = new StringBuilder();
        sb.append("下面是一段客服对话的历史记录。请压缩成不超过 ")
                .append(properties.resolvedCompactionSummaryMaxChars())
                .append(" 字的事实性摘要。\n")
                .append("要求：保留订单号、金额、时间、用户诉求、已给出的结论等关键事实；"
                        + "不要编造，不要评价，只写事实。\n");
        if (existingSummary != null && !existingSummary.isBlank()) {
            sb.append("\n上一轮摘要（请与下面的原始素材合并，不要重复、不要丢弃）：\n")
                    .append(existingSummary).append('\n');
        }
        sb.append("\n原始素材：\n");
        for (Msg msg : material) {
            sb.append(renderMsg(msg)).append('\n');
        }
        return sb.toString();
    }

    /** 单条消息的文本化（角色 + 文本 + 工具调用 + 工具结果）。 */
    private static String renderMsg(Msg msg) {
        StringBuilder sb = new StringBuilder();
        switch (msg.getRole()) {
            case USER -> sb.append("【用户】");
            case ASSISTANT -> sb.append("【助手】");
            case TOOL -> sb.append("【工具】");
            default -> sb.append("【系统】");
        }
        for (ContentBlock block : msg.getContent()) {
            if (block instanceof TextBlock text) {
                if (text.getText() != null && !text.getText().isBlank()) {
                    sb.append(text.getText());
                }
            } else if (block instanceof ToolUseBlock toolUse) {
                sb.append("调用 ").append(toolUse.getName()).append('(').append(toolUse.getInput()).append(')');
            } else if (block instanceof ToolResultBlock result) {
                sb.append("结果：").append(renderOutput(result));
            }
        }
        return sb.toString();
    }

    /** 工具结果的文本化。 */
    private static String renderOutput(ToolResultBlock result) {
        StringBuilder sb = new StringBuilder();
        for (ContentBlock block : result.getOutput()) {
            if (block instanceof TextBlock text && text.getText() != null) {
                sb.append(text.getText());
            }
        }
        return sb.toString();
    }

    /**
     * 模型响应 → 文本，<b>并检查这一轮是否正常结束</b>（★ 站 32，照 ragent 的做法）。
     *
     * <p>★ 为什么必须检查：摘要是<b>用模型生成的一段文字</b>，
     * 它自己也会撞输出上限 ⇒ <b>半截摘要会被当成完整摘要用</b> ⇒
     * 上下文被替换成一段残缺的历史 ⇒ 模型之后拿着「残缺的历史」推理，错的还不知道错在哪。</p>
     *
     * <p>★ ragent 的同一处防护：{@code AgentConversationSummarizer:181}
     * —— {@code if (!FINISH_REASON_STOP.equals(finishReason)) { 放弃本次压缩 }}。</p>
     *
     * <p>⚠️ <b>与 ragent 的一处刻意差异</b>：ragent 把
     * {@code finishReason == null} 也判为失败（只有 {@code stop} 算写完）。
     * 本项目判为<b>成功但告警</b> —— 因为不同供应商对 {@code finish_reason} 的填充并不一致，
     * 一旦某家不填就<b>静默关掉压缩</b>，而这是更难发现的问题。</p>
     *
     * @return 正常结束时的摘要文本；<b>被截断时返回 null</b>（调用方应放弃本次压缩）
     */
    private static String extractText(List<ChatResponse> responses) {
        if (responses == null || responses.isEmpty()) {
            return null;
        }
        String finishReason = null;
        for (ChatResponse response : responses) {
            if (response.getFinishReason() != null) {
                finishReason = response.getFinishReason();
            }
        }
        if (finishReason != null && !FINISH_REASON_STOP.equalsIgnoreCase(finishReason)) {
            log.warn("[compaction] 摘要未正常结束（finishReason={}），放弃本次压缩", finishReason);
            return null;
        }
        if (finishReason == null) {
            log.warn("[compaction] 摘要没有 finishReason，无法确认是否写完，按完成处理");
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

    /**
     * 摘要请求给【思考块】留的 token 余量。
     *
     * <p>★ 实测（本地 qwen3:8b / Ollama 的 OpenAI 兼容端点）：
     * 一句话回答用掉 413 token、其中 388 是思考、正文只剩 25；
     * 摘要任务用掉 218 token、其中 155 是思考。
     * ⇒ 余量不够就会出现「正文为空」，那就不是「摘要太短」，而是<b>没有摘要</b>。</p>
     */
    private static final int SUMMARY_THINKING_HEADROOM = 600;

    /** 摘要消息识别。 */
    private static boolean isSummary(Msg msg) {
        return SUMMARY_NAME.equals(msg.getName());
    }

    /** 去掉固定说明，取回摘要正文。 */
    private String unwrap(Msg msg) {
        String text = msg.getTextContent();
        if (text == null) {
            return null;
        }
        int start = Math.min(SUMMARY_HEADER.length() + 1, text.length());
        return text.substring(start).trim();
    }
}
