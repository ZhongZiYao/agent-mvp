package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ★ 站 58：**出处不再给用户看，但出处仍被记录与核对**（站 54 的能力改道）。
 *
 * <h3>★ 站 58 改了什么（口径由用户定）</h3>
 * <p>站 54 把「参考来源」整块追加到答复末尾。实测两个问题：</p>
 * <ol>
 *   <li><b>重复刷屏</b>：<b>引用列表是中间件级字段</b>（单例 Bean）⇒ 跨轮、跨用户累积
 *       ⇒ 同一问题连问 3 轮，参考来源从 3 条涨到 6 条 ⇒
 *       <b>用户 A 的答复里会带上用户 B 这一轮召回的来源</b>；</li>
 *   <li><b>用户不需要看到文件路径</b>：「退款/kb-refund-arrival.md」对客服用户没有意义。</li>
 * </ol>
 * <p>⇒ 现在的口径（对齐 customer_work）：<b>出处不进答复正文</b>，
 * 进 {@code cs_message.answer_evidence}（这一列早就存在，只是没人写）；
 * 模型自己写在正文里的「（来源：X）」也<b>剥掉</b>（元信息不该出现在给用户看的答复里）。</p>
 *
 * <h3>仍然保留的两件事</h3>
 * <ul>
 *   <li><b>出处要可核对</b>：模型自述的出处不在本轮召回集合里 ⇒ 记进证据 + 计数告警
 *       （站 54 把它写成「（来源未核实）」给用户看，现在改为<b>只进证据</b>）；</li>
 *   <li><b>出处要能查</b>：本轮真实召回的标题与来源进证据载荷 ⇒ 后台/前端按需查看。</li>
 * </ul>
 *
 * <h3>★ 状态必须是【每轮一份】</h3>
 * <p>采集落在 {@link #onActing}（每轮迭代一次）、使用落在 {@link #onAgent}（每轮一次），
 * 两个钩子之间只能靠 {@link RuntimeContext} 传状态（它每轮对话一份，不是中间件级共享）。
 * <b>放字段 ⇒ 跨轮跨用户累积</b>（站 54 的那个 bug）。</p>
 *
 * <h3>★ 剥离必须两条出口口径一致</h3>
 * <p>同步出口看最终答复、流式出口看分片增量 ⇒ 只在最终答复里剥，
 * 流式用户仍看得到、落库与审计又是剥过的 ⇒「审计 == 用户所见」那条契约就断了。
 * ⇒ 流式路径用 {@link AttributionStripper.Stream} 做<b>尾部保持</b>后剥离。</p>
 */
public class KnowledgeCitationMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeCitationMiddleware.class);

    /** 提供引用的检索工具（只认它的输出格式）。 */
    static final String CITATION_TOOL = "search_policy";

    /** 本轮状态在 {@link RuntimeContext} 里的键（每轮对话一份）。 */
    static final String STATE_KEY = "mvp.knowledge-citation.state";

    /** 本轮证据载荷（JSON）在 {@link RuntimeContext} 里的键 —— <b>落库时由控制器取走</b>。 */
    public static final String EVIDENCE_KEY = "mvp.knowledge-citation.evidence";

    /** 工具输出里的一行引用：{@code - 【标题】正文…（来源：X，分类：…）}。 */
    private static final Pattern CITATION_LINE = Pattern.compile("- 【([^】]+)】(.*?)（来源：([^，）]+)");

    /**
     * 模型自述的出处：{@code （来源：X）} / {@code （出处：X）} / {@code （依据…：X）}。
     *
     * <p>★ 站 58：这类标注<b>不再给用户看</b> ⇒ 剥掉；但<b>先记下来</b> ——
     * 「模型说的是不是我们真召回过的那条」是站 54 立的能力，不能因为不展示就丢掉。</p>
     */
    private static final Pattern ATTRIBUTED_SOURCE =
            Pattern.compile("[（(]\\s*(?:(?:参考来源|来源|出处)|依据[^）)]{0,8})\\s*[:：]([^）)]*)[）)]");

    /** 一条引用：标题 + 来源文件 + 该条正文（用于断言核对）。 */
    public record Citation(String title, String source, String text) {
    }

    /** 模型自述的一条出处 + 它是否真被召回过。 */
    public record Attribution(String source, boolean verified) {
    }

    /** 模型自述、但本轮没召回过的出处条数（可观测 + 单测断言）。 */
    private final AtomicInteger unverifiedSources = new AtomicInteger();

    /** 被剥离的出处标注条数（可观测 + 单测断言）。 */
    private final AtomicInteger strippedCount = new AtomicInteger();

    @Override
    public int order() {
        return MvpMiddlewareOrders.KNOWLEDGE_CITATION;
    }

    /** 模型自述但没召回过的出处条数。 */
    public int unverifiedSourceCount() {
        return unverifiedSources.get();
    }

    /** 被剥离的出处标注条数。 */
    public int strippedCount() {
        return strippedCount.get();
    }

    // ------------------------------------------------------------------
    // 状态：每轮一份（放 RuntimeContext，不是字段）
    // ------------------------------------------------------------------

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        // 每次调用一份状态：中间件是单例，状态放字段会让并发会话互相串
        // ★ 站 58：站 54 把引用列表放在字段上 ⇒ 跨轮跨用户累积 ⇒ 参考来源越刷越多。
        TurnState state = new TurnState();
        if (ctx != null) {
            ctx.put(STATE_KEY, state);
        }
        return Flux.defer(() -> next.apply(input).concatMap(event -> observe(event, state, ctx)));
    }

    // ------------------------------------------------------------------
    // 采集：只认本轮真实发生的工具调用
    // ------------------------------------------------------------------

    @Override
    public Flux<AgentEvent> onActing(Agent agent, RuntimeContext ctx, ActingInput input,
                                     Function<ActingInput, Flux<AgentEvent>> next) {
        // 每个订阅一份累积器 ⇒ 同一会话的并发请求各走各的
        Map<String, StringBuilder> pending = new LinkedHashMap<>();
        TurnState state = ctx == null ? new TurnState() : stateOf(ctx);
        return Flux.defer(() -> next.apply(input)
                .doOnNext(event -> collect(event, pending, state)));
    }

    private static TurnState stateOf(RuntimeContext ctx) {
        TurnState state = ctx.get(STATE_KEY, TurnState.class);
        if (state == null) {
            state = new TurnState();
            ctx.put(STATE_KEY, state);
        }
        return state;
    }

    private void collect(AgentEvent event, Map<String, StringBuilder> pending, TurnState state) {
        if (event instanceof ToolResultTextDeltaEvent delta) {
            String text = delta.getDelta();
            if (text != null && !text.isEmpty()) {
                pending.computeIfAbsent(key(delta.getToolCallId(), delta.getToolCallName()),
                        k -> new StringBuilder()).append(text);
            }
            return;
        }
        if (event instanceof ToolResultEndEvent end) {
            StringBuilder buffer = pending.remove(key(end.getToolCallId(), end.getToolCallName()));
            if (buffer == null || !CITATION_TOOL.equals(end.getToolCallName())) {
                return;
            }
            parseCitations(buffer.toString(), state);
        }
    }

    /** 按 toolCallId 累积；没有 id 时退回工具名。 */
    private static String key(String toolCallId, String toolCallName) {
        return toolCallId != null && !toolCallId.isBlank() ? toolCallId : ("name:" + toolCallName);
    }

    /** 从工具输出里解析引用行。 */
    void parseCitations(String toolText, TurnState state) {
        if (toolText == null || toolText.isBlank()) {
            return;
        }
        for (String line : toolText.split("\n", -1)) {
            Matcher m = CITATION_LINE.matcher(line);
            if (m.find()) {
                state.citations.add(new Citation(m.group(1).trim(), m.group(3).trim(), m.group(2).trim()));
            }
        }
    }

    // ------------------------------------------------------------------
    // 出站：剥离出处标注 + 记录证据（不再追加来源块）
    // ------------------------------------------------------------------

    private Flux<AgentEvent> observe(AgentEvent event, TurnState state, RuntimeContext ctx) {
        try {
            if (event instanceof TextBlockDeltaEvent delta) {
                AttributionStripper.Stream stream = state.strippers.computeIfAbsent(
                        blockKey(delta.getSource(), delta.getBlockId()),
                        key -> new AttributionStripper.Stream());
                String released = stream.accept(delta.getDelta());
                if (released.isEmpty()) {
                    return Flux.empty();
                }
                TextBlockDeltaEvent stripped = new TextBlockDeltaEvent(
                        delta.getReplyId(), delta.getBlockId(), released);
                stripped.withSource(delta.getSource());
                return Flux.just(stripped);
            }
            if (event instanceof TextBlockEndEvent end) {
                AttributionStripper.Stream stream =
                        state.strippers.remove(blockKey(end.getSource(), end.getBlockId()));
                if (stream == null) {
                    return Flux.just(end);
                }
                String tail = stream.flush();
                if (tail.isEmpty()) {
                    return Flux.just(end);
                }
                TextBlockDeltaEvent flushed =
                        new TextBlockDeltaEvent(end.getReplyId(), end.getBlockId(), tail);
                flushed.withSource(end.getSource());
                return Flux.just(flushed, end);
            }
            if (event instanceof AgentResultEvent result) {
                return Flux.just(finalizeResult(result, state, ctx));
            }
            return Flux.just(event);
        } catch (Exception e) {
            log.warn("[citation] 出站处理异常，原样放行", e);
            return Flux.just(event);
        }
    }

    /** 最终答复：剥掉模型自述的出处标注，并把本轮证据写进 RuntimeContext（供落库）。 */
    private AgentEvent finalizeResult(AgentEvent event, TurnState state, RuntimeContext ctx) {
        Msg original = ((AgentResultEvent) event).getResult();
        if (original == null) {
            return event;
        }
        List<ContentBlock> blocks = original.getContent();
        if (blocks == null || blocks.isEmpty()) {
            return event;
        }
        boolean changed = false;
        List<ContentBlock> rebuilt = new ArrayList<>(blocks.size());
        for (ContentBlock block : blocks) {
            if (block instanceof TextBlock text) {
                String originalText = text.getText();
                if (originalText == null || originalText.isEmpty()) {
                    rebuilt.add(block);
                    continue;
                }
                // 先记模型自述了什么（剥掉之前），再剥
                recordAttributions(originalText, state);
                String stripped = AttributionStripper.strip(originalText);
                if (!stripped.equals(originalText)) {
                    rebuilt.add(TextBlock.builder().text(stripped).build());
                    changed = true;
                    continue;
                }
            }
            rebuilt.add(block);
        }
        if (ctx != null) {
            ctx.put(EVIDENCE_KEY, evidenceJson(state));
        }
        if (!changed) {
            return event;
        }
        // ★ 只换 content：id / metadata（含结束原因）/ usage 全部保留
        return new AgentResultEvent(original.withContent(rebuilt));
    }

    /** 记下模型自述的出处，并核对它是不是本轮真召回过的那条。 */
    private void recordAttributions(String text, TurnState state) {
        Matcher matcher = ATTRIBUTED_SOURCE.matcher(text);
        while (matcher.find()) {
            String source = matcher.group(1).trim();
            if (source.isEmpty()) {
                continue;
            }
            boolean verified = matchesSource(source, state.citations);
            if (!verified) {
                unverifiedSources.incrementAndGet();
                log.warn("[citation] 答复里的出处不在本轮召回集合中（只记证据，不给用户看）: {}", source);
            }
            state.attributions.add(new Attribution(source, verified));
        }
        int stripped = countAttributions(text);
        if (stripped > 0) {
            strippedCount.addAndGet(stripped);
            state.strippedTotal += stripped;
        }
    }

    private static int countAttributions(String text) {
        Matcher matcher = ATTRIBUTED_SOURCE.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    /**
     * 模型写的标识与某个召回来源是否对得上（<b>互相包含</b>，不是完全相等）。
     *
     * <p>★ 站 54 真机踩到：模型写 {@code 退款/kb-refund-arrival.md}，
     * 工具给的来源也是它 —— 但换个模型可能只写 {@code kb-refund-arrival.md}。
     * 完全相等会把<b>正确</b>的出处误判成不实陈述。</p>
     */
    static boolean matchesSource(String claimed, List<Citation> citations) {
        if (claimed == null || claimed.isBlank() || citations == null) {
            return false;
        }
        for (Citation citation : citations) {
            String source = citation.source();
            if (source.equals(claimed) || source.contains(claimed) || claimed.contains(source)) {
                return true;
            }
        }
        return false;
    }

    /** 本轮证据载荷（JSON）—— 落进 {@code cs_message.answer_evidence}。 */
    String evidenceJson(TurnState state) {
        StringBuilder json = new StringBuilder();
        json.append("{\"citations\":[");
        boolean first = true;
        Set<String> seen = new LinkedHashSet<>();
        for (Citation citation : state.citations) {
            String dedupKey = citation.title() + "|" + citation.source();
            if (!seen.add(dedupKey)) {
                continue;   // ★ 去重：同一份出处只记一次
            }
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"title\":\"").append(escape(citation.title()))
                    .append("\",\"source\":\"").append(escape(citation.source())).append("\"}");
        }
        json.append("],\"attributions\":[");
        first = true;
        for (Attribution attribution : state.attributions) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"source\":\"").append(escape(attribution.source()))
                    .append("\",\"verified\":").append(attribution.verified()).append('}');
        }
        json.append("],\"stripped\":").append(state.strippedTotal).append('}');
        return json.toString();
    }

    private static String escape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ");
    }

    /** 文本块在本次调用里的缓冲键（框架给每个块的 blockId 都是常量 "text"）。 */
    private static String blockKey(String source, String blockId) {
        return source == null ? blockId : source + "|" + blockId;
    }

    /** 一轮的状态 —— <b>每轮对话一份</b>（放 RuntimeContext，不是中间件字段）。 */
    private static final class TurnState {
        /** 本轮真实召回的引用（按出现顺序）。 */
        private final List<Citation> citations = Collections.synchronizedList(new ArrayList<>());
        /** 模型自述的出处。 */
        private final List<Attribution> attributions = Collections.synchronizedList(new ArrayList<>());
        /** 每个文本块的剥离器（尾部保持）。 */
        private final Map<String, AttributionStripper.Stream> strippers = new LinkedHashMap<>();
        /** 本轮剥掉的出处标注条数。 */
        private int strippedTotal;
    }
}
