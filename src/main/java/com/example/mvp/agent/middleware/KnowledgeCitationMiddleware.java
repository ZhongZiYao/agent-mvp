package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ActingInput;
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
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ★ 站 54：<b>知识引用标注与来源可核对</b>。
 *
 * <p><b>解决什么</b>：RAG 侧一直在做「能不能召回」，但<b>答复有没有出处</b>没人管 ——
 * 模型可以答得很像样，却引着一条不存在的政策，或者干脆不给出处。
 * 本件做两件事：① 在答复末尾附上<b>本轮真实召回</b>的来源；
 * ② 核对答复里的出处与数字断言是不是真的有召回支撑。</p>
 *
 * <p><b>为什么采集落 onActing 而不是 onReasoning</b>：{@code onReasoning} 拿到的
 * {@code messages()} 是整个会话上下文，里面还躺着<b>前几轮</b>的工具结果 ——
 * 照单解析会把上一个问题的出处挂到这一轮的回答上，<b>用户看到一堆与当前答案无关的出处，
 * 比没有出处更误导</b>。{@code onActing} 的事件流只含<b>本轮</b>真实发生的工具调用。</p>
 *
 * <p><b>工具结果文本必须先累积再解析</b>：{@link ToolResultTextDeltaEvent} 是<b>增量</b>，
 * 一条引用可能被切在两个分片之间，逐片解析会稳定地漏掉刚好被切开的那几条
 * ⇒ 按 {@code toolCallId} 累积到 {@link ToolResultEndEvent} 再解析。</p>
 *
 * <p><b>只认检索工具的输出</b>：解析格式取自 {@code search_policy} 的「- 【标题】…（来源：X）」
 * 这条固定形状，其它工具的输出不认 ⇒ 不会把订单号、标题之类的巧合文本当成出处。</p>
 *
 * <p>⚠️ <b>位置</b>：order 123 —— 在脱敏（125）<b>之内</b> ⇒ 引用块也会被脱敏处理；
 * 在数字接地（124）<b>之内</b> ⇒ 接地先改金额，再加引用块。</p>
 */
public class KnowledgeCitationMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeCitationMiddleware.class);

    /** 提供引用的检索工具（只认它的输出格式）。 */
    static final String CITATION_TOOL = "search_policy";

    /** 一条引用：标题 + 来源文件 + 该条正文（用于断言核对）。 */
    public record Citation(String title, String source, String text) {
    }

    /** 工具输出里的一行引用：{@code - 【标题】正文…（来源：X，分类：…）}。 */
    private static final Pattern CITATION_LINE = Pattern.compile("- 【([^】]+)】(.*?)（来源：([^，）]+)");

    /**
     * 模型自述的出处：{@code （来源：X）} / {@code （依据平台政策：X）} / {@code （出处：X）}。
     *
     * <p>★ 站 54 真机跑出来的教训：模型写来源的形状<b>不统一</b> ——
     * 实测答复里写的是「（依据平台政策：退款/kb-refund-arrival.md）」，
     * 只认「（来源：X）」就会<b>漏判</b>。所以形状要放宽。</p>
     */
    private static final Pattern ATTRIBUTED_SOURCE =
            Pattern.compile("[（(](?:来源|出处|依据[^）)]{0,8})：([^）)]*)[）)]");

    /**
     * <b>可核对标识</b>的形状：路径（{@code 退款/kb-refund-arrival.md}）或 kb- 开头的 id。
     *
     * <p>只有这种形状才拿去核对：像「（依据平台政策：七天无理由）」这种<b>规则名</b>不是可核对标识，
     * 拿它去比对召回集合必然对不上 ⇒ 会把正常表述误判成不实陈述。</p>
     */
    private static final Pattern CHECKABLE_ID = Pattern.compile("(/|\\.md\\b|^kb-)");

    /**
     * 答复里的数字型断言（金额除外 —— 金额由 {@code FactGroundingMiddleware} 负责）。
     *
     * <p>形状：数字 + 单位（个工作日 / 天 / 小时 / 分钟 / 折 / %）。</p>
     */
    private static final Pattern NUMERIC_CLAIM = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(个工作日|个工作日以内|天|小时|分钟|折|%)");

    /** 本轮召回到的引用（按出现顺序）。 */
    private final List<Citation> citations = Collections.synchronizedList(new ArrayList<>());

    /** 附了引用块的答复条数。 */
    private final java.util.concurrent.atomic.AtomicInteger annotated =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 模型自述了、但本轮没召回过的出处条数（不实陈述）。 */
    private final java.util.concurrent.atomic.AtomicInteger unverifiedSources =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 答复里的数字断言、在召回片段里找不到出处的条数（只告警，不改写）。 */
    private final java.util.concurrent.atomic.AtomicInteger unsupportedClaims =
            new java.util.concurrent.atomic.AtomicInteger();

    @Override
    public int order() {
        return MvpMiddlewareOrders.KNOWLEDGE_CITATION;
    }

    /** 本轮召回到的引用（可观测 + 单测断言）。 */
    public List<Citation> citations() {
        synchronized (citations) {
            return List.copyOf(citations);
        }
    }

    public int annotatedCount() {
        return annotated.get();
    }

    public int unverifiedSourceCount() {
        return unverifiedSources.get();
    }

    public int unsupportedClaimCount() {
        return unsupportedClaims.get();
    }

    // ------------------------------------------------------------------
    // 采集：只认本轮真实发生的工具调用
    // ------------------------------------------------------------------

    @Override
    public Flux<AgentEvent> onActing(Agent agent, RuntimeContext ctx, ActingInput input,
                                     Function<ActingInput, Flux<AgentEvent>> next) {
        // 每个订阅一份累积器 ⇒ 同一会话的并发请求各走各的，不会互相串入引用
        Map<String, StringBuilder> pending = new LinkedHashMap<>();
        return Flux.defer(() -> next.apply(input)
                .doOnNext(event -> collect(event, pending)));
    }

    private void collect(AgentEvent event, Map<String, StringBuilder> pending) {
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
            parseCitations(buffer.toString());
        }
    }

    /** 按 toolCallId 累积；没有 id 时退回工具名（同一工具的多次调用会被并到一起，保守起见只取第一条）。 */
    private static String key(String toolCallId, String toolName) {
        return toolCallId != null && !toolCallId.isBlank() ? toolCallId : ("name:" + toolName);
    }

    /** 从工具输出里解析引用行。 */
    void parseCitations(String toolText) {
        if (toolText == null || toolText.isBlank()) {
            return;
        }
        for (String line : toolText.split("\n", -1)) {
            Matcher m = CITATION_LINE.matcher(line);
            if (m.find()) {
                citations.add(new Citation(m.group(1).trim(), m.group(3).trim(), m.group(2).trim()));
            }
        }
    }

    // ------------------------------------------------------------------
    // 标注 + 核对：改写出站文本
    // ------------------------------------------------------------------

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        return Flux.defer(() -> next.apply(input)
                .concatMap(event -> {
                    if (event instanceof AgentResultEvent result && result.getResult() != null) {
                        Msg annotatedMsg = annotate(result.getResult());
                        if (annotatedMsg != null) {
                            return Flux.just(new AgentResultEvent(annotatedMsg));
                        }
                    }
                    return Flux.just(event);
                }));
    }

    /** 标注引用 + 核对出处；没有要改的地方时返回 null（调用方保留原事件）。 */
    private Msg annotate(Msg original) {
        List<Citation> found = citations();
        if (found.isEmpty()) {
            return null;
        }
        List<ContentBlock> blocks = original.getContent();
        if (blocks == null || blocks.isEmpty()) {
            return null;
        }
        boolean changed = false;
        List<ContentBlock> rebuilt = new ArrayList<>(blocks.size());
        for (ContentBlock block : blocks) {
            if (block instanceof TextBlock text) {
                String originalText = text.getText();
                String verified = verifyAttributedSources(originalText, found);
                // 数字断言（金额除外）是否在召回片段里有出处 —— 只告警不改写
                countUnsupportedClaims(verified, found);
                String withBlock = appendCitationBlock(verified, found);
                if (!withBlock.equals(originalText)) {
                    rebuilt.add(TextBlock.builder().text(withBlock).build());
                    changed = true;
                    continue;
                }
            }
            rebuilt.add(block);
        }
        if (!changed) {
            return null;
        }
        // ★ 只换 content，保留 id / metadata（含结束原因）/ usage
        return original.withContent(rebuilt);
    }

    /**
     * 核对模型自述的出处：不在本轮召回集合里的，标记为「来源未核实」。
     *
     * <p>为什么不能放过：用户看到「依据 XX 政策」会去查那条政策 ——
     * 查不到（因为压根没召回）比没有出处更糟。</p>
     */
    String verifyAttributedSources(String text, List<Citation> found) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        Set<String> sources = new LinkedHashSet<>();
        for (Citation citation : found) {
            sources.add(citation.source());
        }
        Matcher m = ATTRIBUTED_SOURCE.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        int last = 0;
        while (m.find()) {
            String source = m.group(1).trim();
            if (!CHECKABLE_ID.matcher(source).find()) {
                continue;   // 不是可核对标识（规则名/自然语言）⇒ 不判定
            }
            if (!matchesSource(source, sources)) {
                unverifiedSources.incrementAndGet();
                log.warn("[citation] 答复里的出处不在本轮召回集合中，标记为未核实: {}", source);
                out.append(text, last, m.start()).append("（来源未核实）");
                last = m.end();
            }
        }
        if (last == 0) {
            return text;
        }
        out.append(text, last, text.length());
        return out.toString();
    }

    /**
     * 模型写的标识与某个召回来源是否对得上。
     *
     * <p><b>用「互相包含」而不是「完全相等」</b>：★ 真机跑出来模型写的是
     * 「退款/kb-refund-arrival.md」，而工具给的来源是「退款/kb-refund-arrival.md」——
     * 但换个模型可能只写「kb-refund-arrival.md」。完全相等会把<b>正确</b>的出处
     * 误判成不实陈述 ⇒ 比不核对更糟。</p>
     */
    static boolean matchesSource(String claimed, Set<String> sources) {
        if (claimed == null || claimed.isBlank() || sources == null) {
            return false;
        }
        for (String source : sources) {
            if (source.equals(claimed) || source.contains(claimed) || claimed.contains(source)) {
                return true;
            }
        }
        return false;
    }

    /** 追加本轮召回的来源块。 */
    String appendCitationBlock(String text, List<Citation> found) {
        if (found.isEmpty()) {
            return text;
        }
        StringBuilder block = new StringBuilder();
        block.append("（参考来源：");
        for (int i = 0; i < found.size(); i++) {
            Citation citation = found.get(i);
            if (i > 0) {
                block.append("；");
            }
            block.append("《").append(citation.title()).append("》｜").append(citation.source());
        }
        block.append("）");
        String separator = (text == null || text.isEmpty()) ? "" : (text.endsWith("\n") ? "" : "\n");
        annotated.incrementAndGet();
        return (text == null ? "" : text) + separator + block;
    }

    /**
     * 核对答复里的数字断言：金额之外的时间窗/折数等，必须能在召回片段里找到出处。
     *
     * <p>⚠️ <b>只告警不改写</b>：词面匹配会有误报（「7 天」对「七天内」），
     * 改写用户可见文本的风险大于收益；数字<b>金额</b>的修正已由
     * {@code FactGroundingMiddleware} 用真值完成。</p>
     */
    int countUnsupportedClaims(String text, List<Citation> found) {
        if (text == null || text.isEmpty() || found.isEmpty()) {
            return 0;
        }
        StringBuilder haystack = new StringBuilder();
        for (Citation citation : found) {
            haystack.append(citation.text()).append('\n');
        }
        Matcher m = NUMERIC_CLAIM.matcher(text);
        int unsupported = 0;
        while (m.find()) {
            String claim = m.group();
            if (!haystack.toString().contains(claim)) {
                unsupported++;
            }
        }
        if (unsupported > 0) {
            unsupportedClaims.addAndGet(unsupported);
            log.warn("[citation] 答复里有 {} 处数字断言在召回片段中找不到出处", unsupported);
        }
        return unsupported;
    }
}
