package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ★ 站 14：<b>数字接地校验（grounding check）</b> —— 出网前把「模型写的数字」与
 * 「工具返回的真值」对齐。
 *
 * <h3>为什么需要它</h3>
 * <p>【实测，站 17】问「我的订单有哪些」，模型输出：</p>
 * <pre>
 * - SO2026120888471A03：已完成，0.00 元，显示器支架
 * </pre>
 * <p>而库里真值是 <b>299.00</b>（<code>psql</code> 实查确认）⇒
 * <b>工具返回的是对的，是模型把数字抄错了</b>（典型的 token 复制失误）。
 * <b>模型输出的数字是不可信输入</b>：它可能对、可能错，而且错得很像真的。</p>
 *
 * <p>业界的做法就叫 <b>grounding check</b>：
 * 「<b>检查答复里的每个数字/日期/ID 是否能在同一条 trace 的工具输出里找到</b>」——
 * 对 agent 来说，参考值本来就在 trace 里（工具输出），这是最便宜的一层校验
 * （纯字符串/数字匹配，<b>零模型调用</b>）。</p>
 *
 * <h3>本类做什么（刻意做窄）</h3>
 * <ul>
 *   <li>只校验「<b>订单号 → 订单金额</b>」这一对 —— 有真值可比的字段；</li>
 *   <li>只改「模型抄错的订单金额」→ 换成工具返回的真值；</li>
 *   <li>任何拿不准的情况<b>一律不动</b>（fail-safe：宁可放过，不可改坏）。</li>
 * </ul>
 *
 * <h3>⚠️ 三条「宁可放过」的纪律</h3>
 * <ol>
 *   <li><b>只信订单类工具</b>（{@link #AMOUNT_SOURCES}）：退款工具返回的是
 *       「<b>退款金额</b>」，不是订单金额 —— 拿它当真值会把答复改错；</li>
 *   <li><b>退款金额不参与校验</b>：同一行里金额前面出现「退款」二字时，
 *       那笔金额不是订单金额；</li>
 *   <li><b>没有真值就不改</b>：工具没被调用过、或者订单号对不上 ⇒ 原样放行。</li>
 * </ol>
 *
 * <h3>⚠️ 为什么校验【最终结果】而不是流里的每一片</h3>
 * <p>要在一片流里判断「订单号 + 金额」这对模式，得把窗口开到 40+ 字符
 * （首字延迟明显变长）；而最终结果是<b>一整段</b>，可以一次算清。
 * 代价是：<b>流式过程中可能短暂闪过一个错数字</b>，结束时被修正。
 * 这正是业界说的 <b>dual-track（双轨）</b>：
 * 「流给用户看，<b>落库/审计的是校验过的规范版本</b>」。</p>
 * <p>⇒ 出口侧统一为：done 帧带<b>权威终稿</b>，前端用它覆盖气泡，
 * 于是 <b>用户最终看到的 = 落库的 = 审计记录的</b>（同一份字符串）。</p>
 *
 * <h3>顺序</h3>
 * <p>order = {@link MvpMiddlewareOrders#FACT_GROUNDING}（124），
 * <b>比脱敏（125）更内</b> ⇒ 出站方向上本类先改、脱敏后掩。
 * 这样「修正」与「脱敏」都对同一段文本生效，顺序不会打架。</p>
 */
public class FactGroundingMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(FactGroundingMiddleware.class);

    /**
     * 订单号：与 {@code ToolParamValidator.ORDER_NO} 同一口径
     * （SO + 12~20 位数字/大写字母）。
     *
     * <p>【实测】站 17 那次抄错的订单号是 {@code SO2026120888471A03} ——
     * <b>尾段含字母</b>（播种器用 userId 尾段拼单号）。只认 {@code SO\d+} 的写法
     * 会<b>根本匹配不上</b>，校验会静默失效。</p>
     */
    private static final Pattern ORDER_NO = Pattern.compile("SO[0-9A-Z]{12,20}");

    /** 金额：{@code N.NN 元}（两位小数是金额的形状；件数/日期不匹配）。 */
    private static final Pattern AMOUNT = Pattern.compile("(\\d+\\.\\d{2})\\s*元");

    /**
     * 只有这几个工具的输出可以提供「订单金额」真值。
     *
     * <p>【读码】{@code query_refund_status} 返回的是「<b>退款金额</b>」——
     * 那是退款单的金额，不是订单金额。把它当真值会把答复里的订单金额改成退款金额，
     * <b>比不改更糟</b>。未知工具一律不信（fail-safe）。</p>
     *
     * <p>★ 站 52 扩到四个来源：{@code check_refund_eligibility} 的「可退金额上限」
     * 与 {@code check_price_protection} 的「下单金额」<b>都是订单金额</b>（前者取的就是
     * {@code order.getAmount()}），与原先两个来源同口径。</p>
     *
     * <p>仍然<b>不信</b>的两类（fail-safe，宁可不校验也不改错）：</p>
     * <ul>
     *   <li><b>退款单金额</b>（{@code query_refund_status} / {@code submit_refund_request}）：
     *       那是退款金额，不是订单金额；</li>
     *   <li><b>积分</b>（{@code query_points}）：积分不是金额，
     *       而且它落在「元」字形状之外，混进来只会制造假真值。</li>
     * </ul>
     */
    private static final Set<String> AMOUNT_SOURCES = Set.of(
            "query_order_status", "list_my_orders",
            "check_refund_eligibility", "check_price_protection");

    /** 「退款」二字在这个窗口内 ⇒ 这笔金额不是订单金额。 */
    private static final int REFUND_LOOKBACK = 12;

    /** 修正次数（可观测 + 单测断言）。 */
    private final AtomicInteger corrections = new AtomicInteger();

    /** 被修正过的答复（真机观测用）。 */
    private final List<String> correctedReplies = java.util.Collections.synchronizedList(new ArrayList<>());

    @Override
    public int order() {
        return MvpMiddlewareOrders.FACT_GROUNDING;
    }

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        return Flux.defer(() -> {
            TurnFacts facts = new TurnFacts();
            return next.apply(input).concatMap(event -> observe(event, facts));
        });
    }

    /** 观测一个事件：收集工具真值 / 修正最终答复。 */
    private Flux<AgentEvent> observe(AgentEvent event, TurnFacts facts) {
        try {
            // ① 工具结果 ⇒ 事实表（订单号 → 订单金额）
            if (event instanceof ToolResultTextDeltaEvent toolText) {
                facts.learn(toolText.getToolCallName(), toolText.getDelta());
                return Flux.just(event);
            }
            // ② 最终答复 ⇒ 接地校验 + 修正
            if (event instanceof AgentResultEvent result && result.getResult() != null) {
                Msg original = result.getResult();
                Msg corrected = correct(original, facts);
                if (corrected == null) {
                    return Flux.just(event);
                }
                return Flux.just(new AgentResultEvent(corrected));
            }
            return Flux.just(event);
        } catch (Exception e) {
            // ★ fail-open：校验器自己出错不该让对话中断
            log.warn("[fact] 接地校验异常，原样放行: {}", e.getMessage());
            return Flux.just(event);
        }
    }

    /**
     * 把答复里与真值冲突的金额换成真值。
     *
     * @return 修正后的消息；<b>没有冲突时返回 null</b>（调用方保留原事件）
     */
    private Msg correct(Msg original, TurnFacts facts) {
        if (facts.amounts.isEmpty()) {
            return null;
        }
        List<ContentBlock> blocks = original.getContent();
        if (blocks == null || blocks.isEmpty()) {
            return null;
        }
        boolean changed = false;
        int fixes = 0;
        List<ContentBlock> rebuilt = new ArrayList<>(blocks.size());
        for (ContentBlock block : blocks) {
            if (block instanceof TextBlock text) {
                FixResult fixed = fixText(text.getText(), facts.amounts);
                if (fixed.fixes() > 0) {
                    rebuilt.add(TextBlock.builder().text(fixed.text()).build());
                    changed = true;
                    fixes += fixed.fixes();
                    continue;
                }
            }
            rebuilt.add(block);
        }
        if (!changed) {
            return null;
        }
        corrections.addAndGet(fixes);
        Msg fixed = original.withContent(rebuilt);
        correctedReplies.add(fixed.getTextContent());
        log.warn("[fact] 发现模型抄错的金额，已按工具返回的真值修正: {}", fixed.getTextContent());
        // ★ 只换 content，保留 id / metadata（含结束原因）/ usage
        return fixed;
    }

    /**
     * 修正一段文本里的订单金额。
     *
     * <p><b>按行处理</b>：订单号与金额必须在同一行 —— 工具输出与模型答复都是
     * 「一行一单」的形状（{@code - SO…：已发货，金额，商品名}）。
     * 跨行匹配会把上一单的金额算到下一单头上。</p>
     *
     * <p><b>只改「有真值且不一致」的订单金额</b>；找不到真值、或者一致 ⇒ 原样返回。</p>
     */
    static FixResult fixText(String text, Map<String, String> facts) {
        if (text == null || text.isEmpty() || facts == null || facts.isEmpty()) {
            return new FixResult(text, 0);
        }
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(text.length());
        int fixes = 0;
        for (int i = 0; i < lines.length; i++) {
            FixResult fixed = fixLine(lines[i], facts);
            fixes += fixed.fixes();
            out.append(fixed.text());
            if (i < lines.length - 1) {
                out.append('\n');
            }
        }
        return fixes == 0 ? new FixResult(text, 0) : new FixResult(out.toString(), fixes);
    }

    /** 修正一行里的订单金额。 */
    static FixResult fixLine(String line, Map<String, String> facts) {
        List<AmountRef> refs = scan(line);
        if (refs.isEmpty()) {
            return new FixResult(line, 0);
        }
        StringBuilder out = new StringBuilder(line.length());
        int cursor = 0;
        int fixes = 0;
        for (AmountRef ref : refs) {
            String truth = facts.get(ref.orderNo());
            if (truth == null || truth.equals(ref.amount())) {
                continue;   // 没有真值 / 已经一致 ⇒ 不动
            }
            out.append(line, cursor, ref.start()).append(truth);
            cursor = ref.end();
            fixes++;
        }
        if (fixes == 0) {
            return new FixResult(line, 0);
        }
        out.append(line, cursor, line.length());
        return new FixResult(out.toString(), fixes);
    }

    /**
     * 修正结果。
     *
     * @param text  修正后的文本
     * @param fixes 改了几处金额（不是几条消息）
     */
    record FixResult(String text, int fixes) {
    }

    /**
     * 扫一行：找出每个订单号在本行内对应的<b>第一个非退款金额</b>。
     *
     * <p>「本行内」很重要：两个订单号之间才算同一单，
     * 否则第一单会认领第二单的金额。</p>
     */
    private static List<AmountRef> scan(String line) {
        List<AmountRef> refs = new ArrayList<>();
        List<int[]> orders = new ArrayList<>();
        Matcher orderMatcher = ORDER_NO.matcher(line);
        while (orderMatcher.find()) {
            orders.add(new int[]{orderMatcher.start(), orderMatcher.end()});
        }
        for (int i = 0; i < orders.size(); i++) {
            String orderNo = line.substring(orders.get(i)[0], orders.get(i)[1]);
            int regionEnd = (i + 1 < orders.size()) ? orders.get(i + 1)[0] : line.length();
            Matcher amountMatcher = AMOUNT.matcher(line);
            amountMatcher.region(orders.get(i)[1], regionEnd);
            while (amountMatcher.find()) {
                if (isRefundAmount(line, amountMatcher.start(1))) {
                    continue;   // 退款金额不是订单金额 ⇒ 跳过，继续找下一笔
                }
                refs.add(new AmountRef(orderNo, amountMatcher.start(1), amountMatcher.end(1),
                        amountMatcher.group(1)));
                break;
            }
        }
        return refs;
    }

    /**
     * 这笔金额是不是「退款金额」。
     *
     * <p>判据：金额前面一小段窗口里出现「退款」二字。
     * 【读码】退款工具的输出形如「…；退款金额：59.90 元」——
     * 拿它当订单金额真值会把答复改错。</p>
     */
    private static boolean isRefundAmount(String line, int amountStart) {
        int from = Math.max(0, amountStart - REFUND_LOOKBACK);
        return line.substring(from, amountStart).contains("退款");
    }

    /** 修正次数（可观测 + 单测断言）。 */
    public int corrections() {
        return corrections.get();
    }

    /** 被修正过的答复（真机观测用）。 */
    public List<String> correctedReplies() {
        return List.copyOf(correctedReplies);
    }

    /**
     * 一行里定位到的「订单号 + 金额」引用。
     *
     * @param orderNo 订单号
     * @param start   金额数字的起始下标
     * @param end     金额数字的结束下标
     * @param amount  金额数字（原文）
     */
    private record AmountRef(String orderNo, int start, int end, String amount) {
    }

    /**
     * 本轮的事实表（订单号 → 订单金额）。
     *
     * <p>【关键】工具结果是<b>流式</b>吐出来的（{@code ToolResultTextDeltaEvent}），
     * 一条工具输出可能被切成好几片 ⇒ <b>必须先累积再匹配</b>：
     * 逐片匹配的话，「订单号」与「金额」分属两片就永远配不上，
     * 真值学不到 ⇒ 校验静默失效（且不报任何错）。</p>
     */
    static final class TurnFacts {

        /** 订单号 → 订单金额。 */
        private final Map<String, String> amounts = new LinkedHashMap<>();

        /** 每个工具已累积的输出文本（工具名 → 正文）。 */
        private final Map<String, StringBuilder> toolText = new HashMap<>();

        /**
         * 从工具输出里学事实。
         *
         * @param toolName 工具名（只信 {@link #AMOUNT_SOURCES} 里的）
         * @param delta    这一片工具输出
         */
        void learn(String toolName, String delta) {
            if (toolName == null || !AMOUNT_SOURCES.contains(toolName)) {
                return;   // 不信的来源 ⇒ 不学（fail-safe）
            }
            if (delta == null || delta.isEmpty()) {
                return;
            }
            StringBuilder buffer = toolText.computeIfAbsent(toolName, k -> new StringBuilder());
            buffer.append(delta);
            learnFrom(buffer.toString());
        }

        /** 在已累积的完整文本里找「订单号 → 金额」。 */
        private void learnFrom(String text) {
            for (String line : text.split("\n", -1)) {
                for (AmountRef ref : scan(line)) {
                    // 先到先得（同一单的真值只有一份）
                    amounts.putIfAbsent(ref.orderNo(), ref.amount());
                }
            }
        }
    }
}
