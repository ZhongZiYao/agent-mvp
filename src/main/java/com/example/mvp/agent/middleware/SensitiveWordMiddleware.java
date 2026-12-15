package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.agent.sensitive.SensitiveWordMatcher;
import com.example.mvp.config.SensitiveWordProperties;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * ★ 站 55：<b>出站内容风控（敏感词拦截）</b>。
 *
 * <p><b>解决什么</b>：前面所有治理件管的都是「<b>事实对不对</b>」——
 * 金额有没有真值、引用有没有召回过、手机号有没有脱敏；
 * 缺的是「<b>内容能不能出网</b>」。模型可能顺着用户的诱导说出违规内容，
 * 也可能被知识库里的脏文本带偏 —— 答复一旦出网，责任就是我们的。</p>
 *
 * <h3>与 {@code RedactionMiddleware} 的分工（不合并）</h3>
 * <p>两者防的<b>不是同一类威胁</b>：</p>
 * <ul>
 *   <li>脱敏件管<b>隐私</b>：个人信息不能出网。处置是<b>掩码</b>，位置与长度都不变，
 *       答复仍然可用；</li>
 *   <li>本件管<b>合规</b>：违规内容不能出网。处置是<b>拦下或打码</b>，
 *       拦下时整条答复换成兜底话术。</li>
 * </ul>
 * <p>合并的坏处很具体：脱敏的<b>等长</b>约束（切分点依赖「原文第 N 字 = 掩码后第 N 字」）
 * 会把「整条替换」这件事变成不可能 —— 而合规拦截必须能整条替换。
 * 反过来，敏感词不需要等长这件事，也不能反过来约束脱敏件。<b>各守各的不变量。</b></p>
 *
 * <h3>为什么只做出站</h3>
 * <p>站 55 的口径来自差距表 B3：「加一个敏感词表 + <b>出站拦截</b>」。
 * 入站（用户自己说的话）属于<b>内容审核的产品决策</b>，不是安全控制：
 * 用户在自己的对话里写了点什么，是他的自由；<b>我们的系统替他说了什么</b>才是责任。
 * customer_work 两侧都做，是因为那边有<b>双向</b>内容合规的硬要求
 * （{@code SensitiveWordHitDirection.INBOUND/OUTBOUND}）—— 那边的口径不能直接搬。</p>
 *
 * <h3>位置：{@link MvpMiddlewareOrders#SENSITIVE_WORD}（126）</h3>
 * <ul>
 *   <li><b>比审计（150）更内</b> ⇒ 审计留痕里记的是<b>拦下/打码之后</b>的内容，
 *       不会出现「审计表里躺着一段违规原文」这种更糟的情况；</li>
 *   <li><b>比脱敏（125）更外</b> ⇒ 检查的是<b>用户真正看到的那段文本</b>
 *       （已经过脱敏），而且<b>治理件自己追加的内容也在检查范围内</b> ——
 *       比如引用标注件补在答复末尾的「（参考来源：…）」，它来自知识库，
 *       同样可能是脏的。</li>
 * </ul>
 *
 * <h3>流式路径：滑窗 + 等长掩码</h3>
 * <p>只改最终答复等于<b>假性生效</b>（站 4 的老坑）：接入层把
 * {@code TextBlockDeltaEvent} 逐片推给前端，最终结果那条事件反而被丢弃。
 * 所以本件两条路都管。</p>
 * <p>流式要解决的是「词被切在两个分片之间」：逐片扫描必漏。
 * 本件用<b>精确前缀滑窗</b> —— 只留下「还可能是某个词前缀」的尾巴，
 * 其余立即放行（正常文本通常是 0 延迟）。掩码<b>逐字等长</b>，
 * 保证「原文第 N 字 = 掩码后第 N 字」，切分点才不会错位。</p>
 *
 * <p><b>⚠️ 已知局限（不掩盖，写在文档里）</b>：命中之前的文字<b>已经出网了</b>，
 * 收不回来。本件的处置是「立刻停止后续输出 + 补一条兜底话术」，
 * 把伤害面收敛到命中点之后。要一个字都不漏只能整段缓冲后再发 ——
 * 那是「没有流式」的代价，应当在接入层关流式，而不是由中间件替所有人做这个取舍
 * （customer_work 在同一个限制上也是这么处置的）。</p>
 *
 * <p><b>fail-closed</b>：过滤器自身故障时<b>不放行未过滤内容</b> ——
 * 流式丢掉那一片，最终答复整条换成兜底话术。这与脱敏件的 fail-open 刻意相反：
 * 漏脱敏一次是隐私风险，漏敏感词一次是合规事故。</p>
 */
public class SensitiveWordMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(SensitiveWordMiddleware.class);

    private final boolean enabled;
    private final SensitiveWordMatcher matcher;
    private final String blockedReply;

    /** 被整条拦下的答复/文本块条数（可观测 + 单测断言）。 */
    private final AtomicInteger blockedCount = new AtomicInteger();

    /** 被打码放行的答复/文本块条数（可观测 + 单测断言）。 */
    private final AtomicInteger maskedCount = new AtomicInteger();

    /** 命中的词面（真机观测 + 单测断言）。 */
    private final List<String> hits = Collections.synchronizedList(new ArrayList<>());

    public SensitiveWordMiddleware(SensitiveWordProperties properties) {
        this(properties, null);
    }

    /**
     * 指定匹配器的构造 —— <b>只给单测用</b>（造一个「过滤器自身会抛异常」的替身，
     * 用来验证 fail-closed 那条路真的存在）。
     *
     * <p>生产路径一律用 {@link #SensitiveWordMiddleware(SensitiveWordProperties)}，
     * 匹配器由词表生成。</p>
     */
    SensitiveWordMiddleware(SensitiveWordProperties properties, SensitiveWordMatcher matcher) {
        SensitiveWordProperties props = properties == null ? SensitiveWordProperties.defaults() : properties;
        this.enabled = props.resolvedEnabled();
        this.matcher = matcher != null
                ? matcher
                : new SensitiveWordMatcher(props.resolvedBlockWords(), props.resolvedMaskWords());
        this.blockedReply = props.resolvedBlockedReply();
    }

    @Override
    public int order() {
        return MvpMiddlewareOrders.SENSITIVE_WORD;
    }

    /** 被整条拦下的条数。 */
    public int blockedCount() {
        return blockedCount.get();
    }

    /** 被打码放行的条数。 */
    public int maskedCount() {
        return maskedCount.get();
    }

    /** 命中的词面（按出现顺序）。 */
    public List<String> hits() {
        synchronized (hits) {
            return List.copyOf(hits);
        }
    }

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        if (!enabled) {
            return next.apply(input);
        }
        // Flux.defer：钩子在订阅时才执行；缓冲状态也必须是【一次调用一份】，
        // 共享一份会让并发会话互相偷对方的正文。
        return Flux.defer(() -> {
            Map<String, BlockGuard> guards = new LinkedHashMap<>();
            return next.apply(input)
                    .concatMap(event -> filterEvent(event, guards))
                    // 流末兜底：上游异常地没发块结束时，已缓冲的正文仍必须过滤后放出
                    .concatWith(Flux.defer(() -> flushRemaining(guards)));
        });
    }

    /**
     * 出站事件分流：流式增量走滑窗，块结束走 flush，最终结果走整段过滤。
     *
     * <p><b>整段包在 try 里</b>：过滤器自身故障时<b>绝不放行未过滤的内容</b> ——
     * 流式丢掉那一片，最终答复整条换成兜底话术。</p>
     */
    private Flux<AgentEvent> filterEvent(AgentEvent event, Map<String, BlockGuard> guards) {
        try {
            if (event instanceof TextBlockDeltaEvent delta) {
                return filterDelta(delta, guards);
            }
            if (event instanceof TextBlockEndEvent end) {
                return flushBlock(end, guards);
            }
            if (event instanceof AgentResultEvent result) {
                return Flux.just(filterResult(result));
            }
            return Flux.just(event);
        } catch (Exception e) {
            // fail-closed：内容风控漏一次是合规事故，宁可少说也不要说错。
            log.error("[sensitive-word] 出站过滤异常（fail-closed），code=SENSITIVE_FILTER_FAIL", e);
            if (event instanceof TextBlockDeltaEvent) {
                return Flux.empty();   // 丢掉这一片，不放行原文
            }
            if (event instanceof AgentResultEvent result && result.getResult() != null) {
                blockedCount.incrementAndGet();
                // 用 withContent 而不是重建 Msg —— 重建会丢掉 id 与元数据
                // （框架把「结束原因」就存在元数据里，重建会静默退回「正常结束」）。
                return Flux.just(new AgentResultEvent(result.getResult().withContent(
                        List.of(TextBlock.builder().text(blockedReply).build()))));
            }
            return Flux.just(event);
        }
    }

    // ------------------------------------------------------------------
    // 最终答复：整段扫描
    // ------------------------------------------------------------------

    private AgentEvent filterResult(AgentResultEvent event) {
        Msg original = event.getResult();
        if (original == null) {
            return event;
        }
        Msg filtered = filterMsg(original);
        return filtered == null ? event : new AgentResultEvent(filtered);
    }

    /**
     * 过滤一条最终答复。
     *
     * <p><b>档位取「整条消息里最强的那一档」</b>：多个文本块里只要有一个 BLOCK 命中，
     * 整条答复就换成兜底话术 —— 不能因为前面有个 MASK 块就把一条 BLOCK 放过去。</p>
     */
    private Msg filterMsg(Msg original) {
        List<ContentBlock> blocks = original.getContent();
        if (blocks == null || blocks.isEmpty()) {
            return null;
        }
        SensitiveWordMatcher.Action decision = null;
        List<SensitiveWordMatcher.Hit> allHits = new ArrayList<>();
        for (ContentBlock block : blocks) {
            if (block instanceof TextBlock text) {
                SensitiveWordMatcher.Result result = matcher.scan(text.getText());
                if (result.hasHit()) {
                    decision = stronger(decision, result.decision());
                    allHits.addAll(result.hits());
                }
            }
        }
        if (decision == null) {
            return null;
        }
        recordHits(allHits);
        if (decision == SensitiveWordMatcher.Action.BLOCK) {
            blockedCount.incrementAndGet();
            log.warn("[sensitive-word] 最终答复命中 BLOCK 档敏感词，整条替换为兜底话术");
            return original.withContent(List.of(TextBlock.builder().text(blockedReply).build()));
        }

        maskedCount.incrementAndGet();
        List<ContentBlock> rebuilt = new ArrayList<>(blocks.size());
        boolean changed = false;
        for (ContentBlock block : blocks) {
            if (block instanceof TextBlock text) {
                SensitiveWordMatcher.Result result = matcher.scan(text.getText());
                String masked = matcher.mask(text.getText(), result.hits());
                if (!masked.equals(text.getText())) {
                    rebuilt.add(TextBlock.builder().text(masked).build());
                    changed = true;
                    continue;
                }
            }
            rebuilt.add(block);
        }
        return changed ? original.withContent(rebuilt) : null;
    }

    // ------------------------------------------------------------------
    // 流式正文：滑窗 + 等长掩码
    // ------------------------------------------------------------------

    private Flux<AgentEvent> filterDelta(TextBlockDeltaEvent delta, Map<String, BlockGuard> guards) {
        BlockGuard guard = guards.computeIfAbsent(blockKey(delta.getSource(), delta.getBlockId()),
                key -> new BlockGuard(delta.getSource(), delta.getReplyId(), delta.getBlockId()));
        if (guard.blocked) {
            // 已经拦下：后续原文一律丢弃，避免「拦了一半还在继续吐」
            return Flux.empty();
        }
        String text = delta.getDelta();
        if (text == null || text.isEmpty()) {
            return Flux.empty();
        }
        guard.raw.append(text);
        String raw = guard.raw.toString();
        SensitiveWordMatcher.Result result = matcher.scan(raw);
        if (result.blocked()) {
            guard.blocked = true;
            guard.raw.setLength(0);
            blockedCount.incrementAndGet();
            recordHits(result.hits());
            log.warn("[sensitive-word] 流式正文命中 BLOCK 档敏感词，停止输出并补兜底话术");
            return Flux.just(guard.delta(blockedReply));
        }
        if (result.masked() && !guard.maskReported) {
            guard.maskReported = true;
            maskedCount.incrementAndGet();
            recordHits(result.hits());
            log.warn("[sensitive-word] 流式正文命中 MASK 档敏感词，已打码");
        }
        // ⚠️ 掩码是【等长】的 ⇒ masked 与 raw 一一对应 ⇒ 可以按同一个位置切分。
        String masked = matcher.mask(raw, result.hits());
        int retain = matcher.retainLength(raw);
        String emit = masked.substring(0, masked.length() - retain);
        guard.raw.delete(0, raw.length() - retain);
        return emit.isEmpty() ? Flux.empty() : Flux.just(guard.delta(emit));
    }

    /** 块结束：把缓冲区里留的尾巴过滤后补发，再放行结束事件 —— 不 flush 就会吞掉正文末尾几个字。 */
    private Flux<AgentEvent> flushBlock(TextBlockEndEvent end, Map<String, BlockGuard> guards) {
        BlockGuard guard = guards.remove(blockKey(end.getSource(), end.getBlockId()));
        if (guard == null || guard.blocked || guard.raw.length() == 0) {
            return Flux.just(end);
        }
        String raw = guard.raw.toString();
        SensitiveWordMatcher.Result result = matcher.scan(raw);
        if (result.blocked()) {
            blockedCount.incrementAndGet();
            recordHits(result.hits());
            log.warn("[sensitive-word] 文本块收尾时命中 BLOCK 档敏感词，补兜底话术");
            return Flux.just(guard.delta(blockedReply), end);
        }
        if (result.masked() && !guard.maskReported) {
            guard.maskReported = true;
            maskedCount.incrementAndGet();
            recordHits(result.hits());
        }
        return Flux.just(guard.delta(matcher.mask(raw, result.hits())), end);
    }

    /** 流末兜底：上游异常地没发块结束时，已缓冲的正文仍必须过滤后放出（fail-closed）。 */
    private Flux<AgentEvent> flushRemaining(Map<String, BlockGuard> guards) {
        List<AgentEvent> remaining = new ArrayList<>();
        for (BlockGuard guard : guards.values()) {
            if (guard.blocked || guard.raw.length() == 0) {
                continue;
            }
            String raw = guard.raw.toString();
            SensitiveWordMatcher.Result result;
            try {
                result = matcher.scan(raw);
            } catch (Exception e) {
                // fail-closed：过滤器故障 ⇒ 这一段宁可换成兜底话术，也不放行原文
                log.error("[sensitive-word] 流末过滤异常（fail-closed），code=SENSITIVE_FILTER_FAIL", e);
                blockedCount.incrementAndGet();
                remaining.add(guard.delta(blockedReply));
                continue;
            }
            if (result.blocked()) {
                blockedCount.incrementAndGet();
                recordHits(result.hits());
                remaining.add(guard.delta(blockedReply));
                continue;
            }
            if (result.masked() && !guard.maskReported) {
                guard.maskReported = true;
                maskedCount.incrementAndGet();
                recordHits(result.hits());
            }
            remaining.add(guard.delta(matcher.mask(raw, result.hits())));
        }
        guards.clear();
        return Flux.fromIterable(remaining);
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    /** 两个档位取更严的那个。 */
    private static SensitiveWordMatcher.Action stronger(SensitiveWordMatcher.Action left,
                                                       SensitiveWordMatcher.Action right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left == SensitiveWordMatcher.Action.BLOCK || right == SensitiveWordMatcher.Action.BLOCK
                ? SensitiveWordMatcher.Action.BLOCK
                : SensitiveWordMatcher.Action.MASK;
    }

    private void recordHits(List<SensitiveWordMatcher.Hit> found) {
        if (found == null || found.isEmpty()) {
            return;
        }
        for (SensitiveWordMatcher.Hit hit : found) {
            hits.add(hit.word());
        }
    }

    /**
     * 文本块在本次调用里的缓冲键。
     *
     * <p>框架给每个文本块的 blockId 都是常量 {@code "text"}，
     * 所以只按 blockId 分会把不同来源的正文混进同一份缓冲；
     * 子智能体转发进来的事件带 {@code getSource()}，按来源另起一份。</p>
     */
    private static String blockKey(String source, String blockId) {
        return source == null ? blockId : source + "|" + blockId;
    }

    /** 一个文本块的缓冲状态 —— 一次调用一份，不共享。 */
    private final class BlockGuard {

        private final String source;
        private final String replyId;
        private final String blockId;
        /** 原始文本（未打码）—— 尾巴能不能拼成词取决于未来的字符，所以必须留原文。 */
        private final StringBuilder raw = new StringBuilder();
        private boolean blocked;
        private boolean maskReported;

        private BlockGuard(String source, String replyId, String blockId) {
            this.source = source;
            this.replyId = replyId;
            this.blockId = blockId;
        }

        /** 放出的增量：来源与原事件一致（三参构造不带 source，改写一次就「洗白」成主智能体的正文）。 */
        private TextBlockDeltaEvent delta(String text) {
            TextBlockDeltaEvent delta = new TextBlockDeltaEvent(replyId, blockId, text);
            delta.withSource(source);
            return delta;
        }
    }
}
