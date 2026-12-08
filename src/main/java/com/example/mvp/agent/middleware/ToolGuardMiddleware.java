package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.config.GuardProperties;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * ★ 站 13：<b>工具护栏</b> —— 在工具真正执行前改写它的入参。
 *
 * <h3>它落在 onActing 段</h3>
 * <p>{@link #onActing} 是「工具即将执行」的那一段，在这一段里改写 {@link ActingInput}
 * 里的工具入参，<b>改完的入参就是工具真正收到的那一份</b>。这是中间件唯一能拦住
 * 「模型拿着危险参数去调工具」的位置。</p>
 *
 * <h3>三种改写动作</h3>
 * <ol>
 *   <li><b>公共参数注入</b>：把渠道 / 来源等公共上下文注入到工具入参（<b>仅当缺失该键时</b>）；</li>
 *   <li><b>数值上限钳制</b>：对指定数值参数（如退款金额）做上限保护，超限改写为上限值并告警；</li>
 *   <li><b>破坏性入参拦截</b>：字符串入参命中危险模式时改写为安全占位并告警。</li>
 * </ol>
 *
 * <h3>⚠️ 注入/钳制的前提：参数名必须在工具 schema 里</h3>
 * <p>框架在工具执行前会按<b>自动生成的 JSON Schema</b> 校验入参
 * （{@code required} + {@code type}），校验不过就<b>根本不会执行工具</b>，
 * 而是生成一条参数校验错误回灌给模型。
 * 所以：<b>往一个没有声明该参数的工具里注入参数 = 让这次调用直接失败</b>。
 * 本项目的 {@code query_order_status} 只有 {@code orderId} 一个参数，
 * 所以注入与钳制默认是空表 —— <b>它们是给「有这类参数的工具」准备的旋钮</b>，
 * 不是无脑打开就能生效的开关。</p>
 *
 * <h3>异常一律原样放行</h3>
 * <p>护栏自己出错时<b>不打断主链路</b>：护栏是「多一层保险」，
 * 保险坏了就把原样放过去，而不是让用户的对话直接挂掉。</p>
 *
 * <p><b>对照 customer_work</b>：那边是 {@code ToolGuardMiddleware} +
 * {@code ToolCallRewriteCore}（公共内核），本项目把内核内联进一个类 ——
 * 少一层间接，但规则与顺序语义完全一致。</p>
 */
public class ToolGuardMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(ToolGuardMiddleware.class);

    /** 命中破坏性入参时改写成的占位符。 */
    static final String DESTRUCTIVE_PLACEHOLDER = "[BLOCKED_BY_TOOL_GUARD]";

    private final boolean enabled;
    private final Map<String, String> injectParams;
    private final Map<String, Double> numericCaps;
    /** 破坏性入参正则（预编译，不区分大小写）。 */
    private final List<Pattern> destructivePatterns;

    /** 命中破坏性入参的累计次数（可观测 + 单测断言）。 */
    private final AtomicInteger destructiveHits = new AtomicInteger();
    /** 被钳制的数值次数。 */
    private final AtomicInteger clampedValues = new AtomicInteger();
    /** 被注入的公共参数次数。 */
    private final AtomicInteger injectedParams = new AtomicInteger();

    public ToolGuardMiddleware(GuardProperties properties) {
        GuardProperties.Tool cfg = properties.resolvedTool();
        this.enabled = cfg.resolvedEnabled();
        this.injectParams = new LinkedHashMap<>(cfg.resolvedInjectParams());
        this.numericCaps = new LinkedHashMap<>(cfg.resolvedNumericCaps());
        List<Pattern> compiled = new ArrayList<>();
        for (String p : cfg.resolvedDestructivePatterns()) {
            if (p != null && !p.isBlank()) {
                try {
                    compiled.add(Pattern.compile(p, Pattern.CASE_INSENSITIVE));
                } catch (Exception e) {
                    // 配错的正则不能让应用起不来 —— 记一条日志，跳过这一条规则。
                    log.error("[tool-guard] 破坏性模式正则非法，已跳过: {}", p, e);
                }
            }
        }
        this.destructivePatterns = compiled;
        // ★ 启动期把生效配置回显一行（与循环守卫同一理由：让「护栏开没开、规则表多大」一眼可见）
        log.info("[guard] 工具护栏：enabled={} 注入参数={} 数值上限={} 破坏性规则={} 条",
                enabled, injectParams.size(), numericCaps.size(), destructivePatterns.size());
    }

    @Override
    public int order() {
        return MvpMiddlewareOrders.TOOL_GUARD;
    }

    @Override
    public Flux<AgentEvent> onActing(Agent agent, RuntimeContext ctx, ActingInput input,
                                     Function<ActingInput, Flux<AgentEvent>> next) {
        if (!enabled) {
            return next.apply(input);
        }
        try {
            List<ToolUseBlock> calls = input == null ? null : input.toolCalls();
            if (calls == null || calls.isEmpty()) {
                return next.apply(input);
            }
            List<ToolUseBlock> rewritten = new ArrayList<>(calls.size());
            boolean changed = false;
            for (ToolUseBlock use : calls) {
                ToolUseBlock guarded = guard(use);
                if (guarded != null) {
                    rewritten.add(guarded);
                    changed = true;
                } else {
                    rewritten.add(use);
                }
            }
            // 只有真的改写了才构造新的 ActingInput：没改就原样传下去，
            // 免得「无改动」也把工具调用换了个对象（下游看到的 id/metadata 应当保持原样）。
            if (changed) {
                return next.apply(new ActingInput(rewritten));
            }
        } catch (Exception e) {
            // 护栏自身异常 → 原样放行，不打断主链路
            log.error("[tool-guard] 护栏内部异常，原样放行", e);
        }
        return next.apply(input);
    }

    /**
     * 改写一个工具调用；<b>无改动则返回 null</b>（调用方据此保留原对象）。
     */
    ToolUseBlock guard(ToolUseBlock use) {
        if (use == null) {
            return null;
        }
        Map<String, Object> in = use.getInput() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(use.getInput());
        boolean changed = false;

        // ① 公共参数注入：只在缺失时补，模型已经给的不动
        for (Map.Entry<String, String> e : injectParams.entrySet()) {
            if (!in.containsKey(e.getKey())) {
                in.put(e.getKey(), e.getValue());
                injectedParams.incrementAndGet();
                changed = true;
                log.info("[tool-guard] 工具 {} 注入公共参数 {}", use.getName(), e.getKey());
            }
        }

        // ② 数值上限钳制
        for (Map.Entry<String, Double> cap : numericCaps.entrySet()) {
            Double value = toDouble(in.get(cap.getKey()));
            if (value != null && value > cap.getValue()) {
                log.warn("[tool-guard] 工具 {} 参数 {}={} 超过上限 {}，已钳制",
                        use.getName(), cap.getKey(), value, cap.getValue());
                in.put(cap.getKey(), cap.getValue());
                clampedValues.incrementAndGet();
                changed = true;
            }
        }

        // ③ 破坏性入参拦截（注入后的参数一并纳入扫描范围）
        changed |= rewriteDestructiveParams(use.getName(), in);

        if (!changed) {
            return null;
        }
        return rebuild(use, in);
    }

    /**
     * 就地改写入参 map 中命中破坏性判定的字符串值为安全占位，返回是否发生改动。
     */
    private boolean rewriteDestructiveParams(String toolName, Map<String, Object> input) {
        boolean changed = false;
        for (Map.Entry<String, Object> entry : new LinkedHashMap<>(input).entrySet()) {
            Object raw = entry.getValue();
            if (raw instanceof CharSequence cs) {
                String text = cs.toString();
                if (matchesAny(text)) {
                    log.error("[tool-guard] 工具 {} 参数 {} 命中破坏性模式，已改写为占位符",
                            toolName, entry.getKey());
                    input.put(entry.getKey(), DESTRUCTIVE_PLACEHOLDER);
                    destructiveHits.incrementAndGet();
                    changed = true;
                }
            }
        }
        return changed;
    }

    /**
     * 用改写后的入参重建工具调用块。
     *
     * <p><b>必须保留 id / metadata / state</b>：id 是模型与工具结果配对的依据
     * （{@code tool_call_id}），state 挂着审批/挂起状态。丢了它们，
     * 改写后的调用就与模型这一轮的意图对不上了。</p>
     */
    private static ToolUseBlock rebuild(ToolUseBlock use, Map<String, Object> input) {
        Map<String, Object> metadata = use.getMetadata() == null ? Map.of() : use.getMetadata();
        ToolUseBlock rebuilt = new ToolUseBlock(use.getId(), use.getName(), input, metadata);
        if (use.getState() != null) {
            rebuilt = rebuilt.withState(use.getState());
        }
        return rebuilt;
    }

    /** 字符串是否命中任一破坏性模式。 */
    private boolean matchesAny(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (Pattern p : destructivePatterns) {
            if (p.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    private static Double toDouble(Object raw) {
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        if (raw != null) {
            try {
                return Double.parseDouble(raw.toString());
            } catch (NumberFormatException ignore) {
                return null;
            }
        }
        return null;
    }

    /** 命中破坏性入参的累计次数（可观测 + 单测断言）。 */
    public int destructiveHits() {
        return destructiveHits.get();
    }

    /** 被钳制的数值次数。 */
    public int clampedValues() {
        return clampedValues.get();
    }

    /** 被注入的公共参数次数。 */
    public int injectedParams() {
        return injectedParams.get();
    }
}
