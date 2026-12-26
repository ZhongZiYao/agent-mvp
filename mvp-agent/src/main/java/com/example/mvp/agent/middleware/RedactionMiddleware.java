package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 站 3/4：自建治理中间件 —— <b>出站脱敏</b>。
 *
 * <p><b>它在链上的位置</b>：{@link MvpMiddlewareOrders#REDACTION}（125）——
 * 比审计（150）<b>更内</b>，比输入拦截（120）更外。</p>
 *
 * <h3>★ 站 16：从「整块缓冲」改成「尾部保持（hold-back）」——打字机效果回来了</h3>
 *
 * <p><b>站 3/4 的做法</b>：按 text block 缓冲正文，<b>块结束时整段脱敏后一次放出</b>。
 * 隐私上是最稳的（任何跨块的 PII 都不可能漏），但代价是
 * <b>「打字机效果消失 —— 正文整块到达」</b>。</p>
 *
 * <p><b>站 16 实测到的现象</b>：SSE 帧在 {@code t+9.5s} <b>一次性</b>到达（delta 与 done 相差 16ms），
 * 用户看到的就是「等半天，啪一下全出来」。</p>
 *
 * <p><b>业界怎么做</b>（调研，四个独立项目踩过同一个坑）：</p>
 * <ul>
 *   <li>「流式过滤器的正确性不变量」：<b>输出不得依赖输入被怎样切块</b> ——
 *       任意切分下，拼接后的流式输出必须与「一次性过滤整段」<b>逐字节相同</b>。
 *       踩坑记录：LiteLLM #41611、Mastra #23783、LangChain #35011、NeMo Guardrails #2375
 *       （都是「逐块扫，跨块的敏感值漏出去」）。</li>
 *   <li>两种设计：<b>① 整块缓冲</b>（不漏，但丢掉流式）vs <b>② 尾部保持</b>
 *       （只留「未决的尾巴」，其余照常流）。业界（RosH sieve / DevManue Aho-Corasick 滑窗 /
 *       ADK Java holdback）都选 ②。</li>
 * </ul>
 *
 * <p><b>本类的算法（②）</b>：</p>
 * <ol>
 *   <li>维护一个<b>原始文本</b>缓冲（必须是原始的：尾部的匹配与否取决于未来的字符）；</li>
 *   <li>每来一个 delta：追加 → 对<b>整段缓冲</b>脱敏 → 放行<b>脱敏后</b>的前
 *       {@code len - HOLD_BACK} 个字符 → 原始缓冲只删掉已放行的部分；</li>
 *   <li>{@code HOLD_BACK = 16}：掩码模式的最大匹配长度（11 位手机号）+ 前后文余量。
 *       <b>为什么 16 够</b>：一个匹配若起点在已放行区内、却要伸进未放行区，
 *       它就<b>完整地落在缓冲里</b>（起点 ≥ len-16 ⇒ 终点 &lt; len）⇒ 已被整段脱敏命中；
 *       反过来，起点在未放行区的匹配下一轮再处理 ⇒ <b>不会漏</b>。</li>
 *   <li>块结束：把剩下的尾部脱敏后放行。</li>
 * </ol>
 *
 * <p><b>⚠️ 前提：掩码必须保持长度</b>（11 位数字 → {@code 138****8000}，仍是 11 个字符）。
 * 否则「脱敏后前缀」与「原始前缀」不再一一对应，切分点就错了。
 * 代码里对此有<b>运行时兜底</b>（长度变了就不放行，等块结束 ⇒ fail-closed），
 * 另有门禁测试钉住（站 16-05）。</p>
 *
 * <h3>站 4 修掉的漏洞仍然有效</h3>
 * <p>初版只改写 {@link AgentResultEvent}（最终答复），完全没碰
 * {@link TextBlockDeltaEvent}（流式正文分片）——
 * 结果流式出口把未脱敏的手机号原样吐给了用户。
 * <b>本类两条路都管</b>，且流式路径的输出与整块脱敏<b>逐字节一致</b>（站 16-06 的性质测试钉住）。</p>
 *
 * <p><b>改写答复消息的正确姿势</b>：用 {@link Msg#withContent(List)}，
 * <b>不要</b>用 {@code Msg.builder()} 重建。后者会把 {@code id}、{@code usage}、
 * {@code timestamp} 丢掉，元数据也得手工补 —— 而框架把「结束原因」就存在元数据里，
 * 重建会静默退回"正常结束"。{@code withContent} 只换 content，其余原样保留。</p>
 */
public class RedactionMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(RedactionMiddleware.class);

    /** 中国大陆手机号：11 位，1 开头且第二位 3-9。两侧不允许再接数字，避免误伤长数字串。 */
    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /**
     * 尾部保留窗口（字符）。
     *
     * <p>= 掩码模式的最大匹配长度（11）+ 前后文余量（5）。
     * 调小它会让「跨块的手机号」有可能漏；调大只增加一点首字延迟。</p>
     */
    static final int HOLD_BACK = 16;

    /** 单个文本块的缓冲上限：防止异常模型生成无限正文占满堆；超限块 fail-closed，不释放已缓存原文。 */
    private static final int MAX_BLOCK_CHARS = 1_048_576;

    private final int order;

    /** 被改写过的答复条数（真机观测用）。 */
    private final List<String> maskedReplies = java.util.Collections.synchronizedList(new ArrayList<>());

    /** 被脱敏过的流式块数（真机观测用）。 */
    private final List<String> maskedBlocks = java.util.Collections.synchronizedList(new ArrayList<>());

    public RedactionMiddleware() {
        this(MvpMiddlewareOrders.REDACTION);
    }

    public RedactionMiddleware(int order) {
        this.order = order;
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        // Flux.defer：中间件的钩子是在<b>订阅时</b>才执行的，不是注册时。
        // 写成 eager 的写法会在装配阶段就执行一遍 —— 那时装配还没完成。
        //
        // 缓冲状态 StreamState 也必须在这里新建：
        // 它是【一次调用一份】，不是【一个中间件一份】。
        // 共享一份会让并发调用互相偷对方的正文。
        return Flux.defer(() -> {
            StreamState state = new StreamState();
            return next.apply(input)
                    .concatMap(event -> redactEvent(event, state))
                    // 流末兜底：上游异常地没发块结束时，已缓冲的正文仍必须脱敏后放出。
                    .concatWith(Flux.defer(() -> flushRemaining(state)));
        });
    }

    /**
     * 改写出站事件：<b>最终答复</b>与<b>流式正文分片</b>两条路都管。
     *
     * <p>这是站 4 修掉的漏洞所在 —— 初版只管第一条路，
     * 于是流式出口把未脱敏的手机号原样吐给了用户。</p>
     */
    private Flux<AgentEvent> redactEvent(AgentEvent event, StreamState state) {
        try {
            // —— 流式正文分片：追加进缓冲，放行「已确定安全」的前缀 ——
            if (event instanceof TextBlockDeltaEvent delta) {
                TextBlockBuffer buffer = state.blocks.computeIfAbsent(
                        blockKey(delta.getSource(), delta.getBlockId()),
                        key -> new TextBlockBuffer(delta.getSource(), delta.getReplyId(), delta.getBlockId()));
                if (buffer.overflowed) {
                    return Flux.empty();
                }
                if (buffer.text.length() + delta.getDelta().length() > MAX_BLOCK_CHARS) {
                    buffer.overflowed = true;
                    buffer.text.setLength(0);
                    log.error("[redaction] outbound text block exceeds limit and was dropped, blockId={}",
                            delta.getBlockId());
                    return Flux.empty();
                }
                buffer.text.append(delta.getDelta());
                return releaseSafePrefix(buffer);
            }

            // —— 文本块结束：把剩下的尾部脱敏后放出 ——
            if (event instanceof TextBlockEndEvent end) {
                TextBlockBuffer buffer = state.blocks.remove(blockKey(end.getSource(), end.getBlockId()));
                if (buffer == null) {
                    return Flux.just(end);
                }
                String rest = maskWithContext(buffer.text.toString(), buffer.lastReleasedChar);
                if (rest.isEmpty()) {
                    return Flux.just(end);
                }
                if (!rest.equals(buffer.text.toString())) {
                    maskedBlocks.add(rest);
                }
                return Flux.just(buffer.delta(rest), end);
            }

            // —— 最终答复：改写结果消息 ——
            if (event instanceof AgentResultEvent result) {
                Msg original = result.getResult();
                Msg masked = redact(original);
                if (masked == null) {
                    return Flux.just(event);
                }
                maskedReplies.add(masked.getTextContent());
                log.info("[redaction] outbound reply redacted");
                return Flux.just(new AgentResultEvent(masked));
            }

            return Flux.just(event);
        } catch (Exception e) {
            // 流式正文的原文不能因脱敏器异常而旁路出站（fail-closed）。
            log.error("[redaction] outbound stream masking failed, event dropped, code=REDACT_STREAM_ERROR", e);
            return event instanceof TextBlockDeltaEvent ? Flux.empty() : Flux.just(event);
        }
    }

    /**
     * 放行「已确定安全」的前缀（<b>尾部保持</b>）。
     *
     * <p>关键三点，缺一不可：</p>
     * <ol>
     *   <li><b>脱敏要作用于整段缓冲</b>，不是只脱敏要放行的那一段 ——
     *       否则「横跨放行点」的手机号前半截会以未脱敏形态出去。</li>
     *   <li><b>保留的必须是原始文本</b>（不是脱敏后的）：尾部能不能匹配取决于未来的字符。</li>
     *   <li><b>掩码必须保持长度</b>：否则「脱敏前缀」与「原始前缀」不再一一对应。
     *       长度变了就<b>本轮不放行</b>（fail-closed），等块结束时整段处理。</li>
     * </ol>
     */
    private Flux<AgentEvent> releaseSafePrefix(TextBlockBuffer buffer) {
        String raw = buffer.text.toString();
        int limit = raw.length() - HOLD_BACK;
        if (limit <= 0) {
            // 还没攒够一个窗口 —— 继续攒（用户感受到的延迟就是这 16 个字符的时间）
            return Flux.empty();
        }

        // ★ 规则一（也是唯一必需的一条）：**放行边界不得落在【完整匹配】中间**。
        //   踩过这个坑的四个项目（LiteLLM #41611 / Mastra #23783 / LangChain #35011 /
        //   NeMo Guardrails #2375）症状都是同一个：切分点把一个敏感值劈成两半，
        //   前半截已经出网、后半截再也匹不上 ⇒ 泄漏。
        //   ⇒ 若 limit 落在某个完整匹配 [s,e) 里，就把边界退到 s（整个匹配留在尾巴里，
        //     下一轮连同上下文一起脱敏）。
        int p = limit;
        Matcher matcher = MOBILE.matcher(raw);
        while (matcher.find()) {
            int start = matcher.start();
            int end = matcher.end();
            if (start < p && p < end) {
                p = start;
                break;   // 更早的匹配都在 s 之前，不会与新的边界冲突
            }
        }
        if (p <= 0) {
            return Flux.empty();
        }

        // ★ 规则二：脱敏要作用于**整段缓冲**，且要带上**已放行部分的最后一个字符**。
        //   前者：只脱敏前缀会漏掉「横跨边界」的匹配；
        //   后者：lookbehind（`(?<!\d)`）依赖边界前一个字符 ——
        //   丢掉它，尾巴里的手机号可能被误判成「没有前导数字」而多掩一次，
        //   与整块脱敏的结果就不一致了（切分不变性被破坏）。
        String masked = maskWithContext(raw, buffer.lastReleasedChar);
        if (masked.length() != raw.length()) {
            // 掩码改变了长度 ⇒ 切分点不可信 ⇒ 不放行（fail-closed）
            log.warn("[redaction] mask changed text length, holding back this round, blockId={}", buffer.blockId);
            return Flux.empty();
        }
        String released = masked.substring(0, p);
        buffer.lastReleasedChar = raw.charAt(p - 1);
        buffer.text.delete(0, p);
        if (released.isEmpty()) {
            return Flux.empty();
        }
        if (!released.equals(raw.substring(0, p))) {
            maskedBlocks.add(released);
        }
        return Flux.just(buffer.delta(released));
    }

    /**
     * 流末兜底：上游异常地没发块结束时，已缓冲的正文仍必须脱敏后放出。
     * <b>fail-closed：绝不吐原文，也绝不静默吞掉尾巴。</b>
     */
    private Flux<AgentEvent> flushRemaining(StreamState state) {
        List<AgentEvent> remaining = new ArrayList<>();
        for (TextBlockBuffer buffer : state.blocks.values()) {
            if (buffer.overflowed || buffer.text.length() == 0) {
                continue;
            }
            String masked = mask(buffer.text.toString());
            if (!masked.equals(buffer.text.toString())) {
                maskedBlocks.add(masked);
            }
            remaining.add(buffer.delta(masked));
        }
        state.blocks.clear();
        return Flux.fromIterable(remaining);
    }

    /**
     * 文本块在本次调用里的缓冲键。
     *
     * <p>框架给每个文本块的 blockId 都是常量 {@code "text"}，
     * 所以只按 blockId 分会把不同来源的正文混进同一份缓冲。
     * 子智能体转发进来的事件带 {@code getSource()}，按来源另起一份。</p>
     */
    private static String blockKey(String source, String blockId) {
        return source == null ? blockId : source + "|" + blockId;
    }

    /** 返回脱敏后的新消息；无需改动则返回 {@code null}（调用方据此保留原事件）。 */
    private Msg redact(Msg original) {
        if (original == null) {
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
                String masked = mask(text.getText());
                if (!masked.equals(text.getText())) {
                    rebuilt.add(TextBlock.builder().text(masked).build());
                    changed = true;
                    continue;
                }
            }
            rebuilt.add(block);
        }
        if (!changed) {
            return null;
        }
        // withContent：只换 content，id / name / role / metadata / timestamp / usage 全部保留
        return original.withContent(rebuilt);
    }

    /**
     * 带上下文脱敏：把「已放行部分的最后一个字符」接在缓冲前面一起脱敏，
     * 保住 lookbehind（{@code (?<!\d)}）的判断依据。
     *
     * <p>那个字符本身不是数字（否则它会成为 lookbehind 的一部分）⇒ 脱敏不会改它 ⇒
     * 去掉首字符是安全的。</p>
     */
    private static String maskWithContext(String raw, Character lastReleasedChar) {
        if (lastReleasedChar == null) {
            return mask(raw);
        }
        String masked = mask(lastReleasedChar + raw);
        return masked.length() == raw.length() + 1 ? masked.substring(1) : masked;
    }

    /**
     * 把手机号替换成前三后四的掩码。
     *
     * <p><b>⚠️ 必须保持长度</b>：11 位 → {@code 138****8000}，仍是 11 个字符。
     * 流式路径靠「脱敏后前缀与原始前缀 1:1 对应」来切分放行点；
     * 长度一变，切分就错了（代码里有 fail-closed 兜底，但不该依赖它）。</p>
     *
     * <p>★ <b>站 32 阶段二起改为 public</b>：长期记忆的落库与摘要的落库都要用它，
     * 而它们不在这个包里 ⇒ <b>同一个脱敏纯函数，不另写一套规则</b>。</p>
     */
    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        Matcher matcher = MOBILE.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        matcher.reset();
        StringBuilder out = new StringBuilder(text.length());
        while (matcher.find()) {
            String phone = matcher.group();
            // ⚠️ 必须用 appendReplacement：非匹配部分（matcher 的 start..end 之间）由它复制，
            //   漏掉的话整段正文都会丢 —— 只剩下匹配到的那几段。
            matcher.appendReplacement(out, Matcher.quoteReplacement(
                    phone.substring(0, 3) + "****" + phone.substring(7)));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** 被脱敏过的答复（真机观测用）。 */
    public List<String> maskedReplies() {
        return List.copyOf(maskedReplies);
    }

    /** 被脱敏过的流式正文块（真机观测用）。 */
    public List<String> maskedBlocks() {
        return List.copyOf(maskedBlocks);
    }

    /** 一次调用一份的缓冲状态 —— 不是中间件级共享。 */
    private static final class StreamState {
        private final Map<String, TextBlockBuffer> blocks = new LinkedHashMap<>();
    }

    /** 一个文本块的整块缓冲（原始文本）。 */
    private static final class TextBlockBuffer {
        private final String source;
        private final String replyId;
        private final String blockId;
        /** 原始文本（未脱敏）—— 尾部的匹配与否取决于未来的字符，所以必须留原文。 */
        private final StringBuilder text = new StringBuilder();
        /**
         * 已放行部分的<b>最后一个字符</b>（lookbehind 上下文）。
         *
         * <p>没有它，尾巴里的手机号会因为「看不到前一个字符」而被误判 ⇒ 与整块脱敏不一致。</p>
         */
        private Character lastReleasedChar;
        private boolean overflowed;

        private TextBlockBuffer(String source, String replyId, String blockId) {
            this.source = source;
            this.replyId = replyId;
            this.blockId = blockId;
        }

        /** 放出的安全增量：来源与原事件一致（三参构造不带 source，改写一次就「洗白」成主智能体的正文）。 */
        private TextBlockDeltaEvent delta(String masked) {
            TextBlockDeltaEvent delta = new TextBlockDeltaEvent(replyId, blockId, masked);
            delta.withSource(source);
            return delta;
        }
    }
}
