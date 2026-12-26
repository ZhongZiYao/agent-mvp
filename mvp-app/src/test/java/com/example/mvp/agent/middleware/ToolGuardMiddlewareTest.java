package com.example.mvp.agent.middleware;

import com.example.mvp.agent.config.GuardProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 13：<b>工具护栏</b>的单测。
 *
 * <p><b>本类钉住的四条语义</b>：</p>
 * <ol>
 *   <li><b>破坏性入参改写成占位符</b>，而不是拦下整轮对话 ——
 *       护栏是「入参治理」，不是「权限闸门」（拦下整轮是框架的 PermissionEngine 的活）；</li>
 *   <li><b>数值超限钳制到上限</b>，而不是丢弃参数；</li>
 *   <li><b>公共参数只在缺失时注入</b>，模型已经给的值不动；</li>
 *   <li><b>护栏自身异常原样放行</b> —— 保险坏了不能让用户的对话挂掉。</li>
 * </ol>
 */
class ToolGuardMiddlewareTest {

    /** 造一个工具护栏。 */
    private static ToolGuardMiddleware guard(Map<String, String> inject,
                                              Map<String, Double> caps,
                                              List<String> patterns) {
        return new ToolGuardMiddleware(new GuardProperties(
                GuardProperties.defaultLoop(),
                new GuardProperties.Tool(Boolean.TRUE, inject, caps, patterns),
                GuardProperties.defaultSelfCorrection()));
    }

    /** 默认规则（内置破坏性模式表）的护栏。 */
    private static ToolGuardMiddleware defaultGuard() {
        return guard(null, null, null);
    }

    private static ToolUseBlock call(String id, String name, Map<String, Object> input) {
        return new ToolUseBlock(id, name, input, Map.of("k", "v"));
    }

    /** 驱动一次 {@code onActing}，返回下游真正收到的 {@link ActingInput}。 */
    private static ActingInput driveActing(ToolGuardMiddleware mw, List<ToolUseBlock> calls) {
        AtomicReference<ActingInput> seen = new AtomicReference<>();
        mw.onActing(null, RuntimeContext.builder().userId("u1").sessionId("u1-s").build(),
                new ActingInput(calls), input -> {
                    seen.set(input);
                    return Flux.empty();
                }).collectList().block();
        return seen.get();
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("站13-12：破坏性入参改写成占位符（而不是放行）")
    void destructiveArgumentIsRewritten() {
        ToolGuardMiddleware mw = defaultGuard();

        ToolUseBlock guarded = mw.guard(call("c1", "query_order_status",
                Map.of("orderId", "SO1'; DROP TABLE cs_order; --")));

        assertNotNull(guarded, "命中破坏性模式必须改写");
        assertEquals(ToolGuardMiddleware.DESTRUCTIVE_PLACEHOLDER, guarded.getInput().get("orderId"),
                "命中后应当改写成安全占位");
        assertEquals(1, mw.destructiveHits());
    }

    @Test
    @DisplayName("站13-13：正常订单号一个字都不改")
    void normalArgumentIsUntouched() {
        ToolGuardMiddleware mw = defaultGuard();

        ToolUseBlock guarded = mw.guard(call("c1", "query_order_status",
                Map.of("orderId", "SO202611250001")));

        assertNull(guarded, "无改动时必须返回 null，让调用方保留原对象（不重建工具调用块）");
        assertEquals(0, mw.destructiveHits());
    }

    @Test
    @DisplayName("站13-14：数值超限钳制到上限（不丢弃参数）")
    void numericValueIsClamped() {
        ToolGuardMiddleware mw = guard(null, Map.of("limit", 50.0), null);

        ToolUseBlock guarded = mw.guard(call("c1", "list_orders",
                Map.of("limit", 9999L, "page", 1L)));

        assertNotNull(guarded);
        assertEquals(50L, ((Number) guarded.getInput().get("limit")).longValue(),
                "超限的值必须被钳制到上限");
        assertEquals(1L, ((Number) guarded.getInput().get("page")).longValue(),
                "没超限的其它参数不动");
        assertEquals(1, mw.clampedValues());
    }

    @Test
    @DisplayName("站13-15：公共参数只在缺失时注入，模型已经给的不动")
    void injectOnlyFillsMissingKeys() {
        ToolGuardMiddleware mw = guard(Map.of("channel", "h5", "tenant", "t1"), null, null);

        ToolUseBlock guarded = mw.guard(call("c1", "list_orders",
                Map.of("channel", "model-gave-this")));

        assertNotNull(guarded);
        assertEquals("model-gave-this", guarded.getInput().get("channel"),
                "模型已经给的值不能被覆盖");
        assertEquals("t1", guarded.getInput().get("tenant"), "缺失的键要补上");
        assertEquals(1, mw.injectedParams());
    }

    @Test
    @DisplayName("站13-16：改写后必须保留 id 与 metadata（否则与模型这一轮的意图对不上）")
    void rewriteKeepsIdentityAndMetadata() {
        ToolGuardMiddleware mw = defaultGuard();

        ToolUseBlock guarded = mw.guard(call("call_42", "query_order_status",
                Map.of("orderId", "rm -rf /")));

        assertNotNull(guarded);
        assertEquals("call_42", guarded.getId(), "tool_call_id 是与工具结果配对的依据");
        assertEquals("query_order_status", guarded.getName());
        assertEquals("v", guarded.getMetadata().get("k"), "metadata 必须原样保留");
    }

    @Test
    @DisplayName("站13-17：没有命中时下游拿到的是【同一个】ActingInput 对象（不重建）")
    void noChangeMeansNoRebuild() {
        ToolGuardMiddleware mw = defaultGuard();
        ActingInput input = new ActingInput(List.of(
                call("c1", "query_order_status", Map.of("orderId", "SO202611250001"))));

        AtomicReference<ActingInput> seen = new AtomicReference<>();
        mw.onActing(null, RuntimeContext.builder().userId("u1").sessionId("s1").build(), input, in -> {
            seen.set(in);
            return Flux.<AgentEvent>empty();
        }).collectList().block();

        assertSame(input, seen.get(), "无改动就不该重建 ActingInput");
    }

    @Test
    @DisplayName("站13-18：护栏自身异常原样放行（不打断主链路）")
    void guardFailurePassesThrough() {
        // 一张会在遍历时抛异常的参数表 —— 模拟「护栏自己坏了」
        Map<String, String> exploding = new HashMap<>() {
            @Override
            public Set<Map.Entry<String, String>> entrySet() {
                throw new IllegalStateException("boom");
            }
        };
        ToolGuardMiddleware mw = guard(exploding, null, null);

        ActingInput input = new ActingInput(List.of(
                call("c1", "query_order_status", Map.of("orderId", "SO202611250001"))));
        AtomicReference<ActingInput> seen = new AtomicReference<>();
        List<AgentEvent> out = mw.onActing(null,
                RuntimeContext.builder().userId("u1").sessionId("s1").build(), input, in -> {
                    seen.set(in);
                    return Flux.empty();
                }).collectList().block();

        assertNotNull(out);
        assertSame(input, seen.get(), "护栏异常时必须原样把原始入参传下去");
    }

    @Test
    @DisplayName("站13-19：显式配成空列表 = 一条破坏性规则都不启用（与「没配」语义不同）")
    void emptyPatternListDisablesDestructiveRule() {
        ToolGuardMiddleware mw = guard(null, null, List.of());

        ToolUseBlock guarded = mw.guard(call("c1", "query_order_status",
                Map.of("orderId", "SO1'; DROP TABLE cs_order; --")));

        assertNull(guarded, "显式清空规则表 ⇒ 什么都不拦");
    }

    @Test
    @DisplayName("站13-20：破坏性扫描覆盖注入后的参数（注入值也要过规则）")
    void destructiveScanCoversInjectedValues() {
        // 注入值本身命中破坏性规则
        ToolGuardMiddleware mw = guard(Map.of("cmd", "rm -rf /"), null, null);

        ToolUseBlock guarded = mw.guard(call("c1", "run", new LinkedHashMap<>()));

        assertNotNull(guarded);
        assertEquals(ToolGuardMiddleware.DESTRUCTIVE_PLACEHOLDER, guarded.getInput().get("cmd"),
                "注入进来的值同样要过破坏性扫描");
    }
}
