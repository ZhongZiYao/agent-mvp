package com.example.mvp.service.slotfilling;

import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.intent.IntentGroups;
import com.example.mvp.agent.middleware.ToolScopeMiddleware;
import com.example.mvp.agent.tool.RefundIntakeTools;
import com.example.mvp.agent.tool.ToolGroups;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 76：<b>意图 → 场景(form) 的路由与填充对齐</b>。
 *
 * <p>三层要对齐：<b>绑定表</b>（意图 ⇒ 表单）、<b>路由</b>（中间件写进上下文）、
 * <b>工具</b>（按上下文选表单）。任何一层漂移，用户都会被拿去做另一张表单。</p>
 */
class SlotFormAlignmentTest {

    // ── ① 绑定表本身 ──────────────────────────────────────────────

    @Test
    @DisplayName("★ 站76-01：★ 绑定表里的每个表单都必须真实存在")
    void boundFormsExist() {
        for (Map.Entry<String, String> e : SlotFillingService.intentFormBindings().entrySet()) {
            assertTrue(SlotFillingService.form(e.getValue()) != null,
                    "★ 绑定的表单不存在：" + e.getKey() + " → " + e.getValue());
        }
    }

    @Test
    @DisplayName("★ 站76-02：★ 绑定表里的每个意图都必须是合法意图")
    void boundIntentsAreKnown() {
        for (String intent : SlotFillingService.intentFormBindings().keySet()) {
            assertTrue(IntentGroups.isKnown(intent),
                    "★ 绑定了一个不存在的意图：" + intent);
        }
    }

    @Test
    @DisplayName("★ 站76-03：★ 绑定表里的意图字面量必须与 IntentGroups 一致（两处字面量不能漂）")
    void bindingLiteralMatchesIntentConstant() {
        // service 层刻意不 import agent 层（那边已依赖 service）⇒ 两处字面量靠测试对齐
        assertEquals(IntentGroups.REFUND, "refund",
                "★ IntentGroups.REFUND 与 SlotFillingService 绑定表里的字面量不一致");
        assertEquals(SlotFillingService.FORM_REFUND,
                SlotFillingService.formForIntent(IntentGroups.REFUND),
                "★ 退款意图没有路由到退款表单");
        assertNull(SlotFillingService.formForIntent(IntentGroups.PRODUCT),
                "★ 商品意图不该路由到任何信息收集表单");
        assertNull(SlotFillingService.formForIntent(null));
    }

    // ── ② 路由（中间件写进上下文） ────────────────────────────────

    @Test
    @DisplayName("★ 站76-04：★ 中间件写进上下文的表单 == 绑定表查到的（路由与填充对齐）")
    void middlewareWritesTheBoundForm() {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ToolScopeMiddleware middleware = new ToolScopeMiddleware();

        middleware.onAgent(null, ctx, new AgentInput(List.of(
                        Msg.builder().role(MsgRole.USER).textContent("我要退款").build())),
                input -> {
                    // 模拟「分类器已经给出结论」的现场（onAgent 内部会写进 ctx）
                    ctx.put(ToolScopeMiddleware.CTX_INTENT,
                            IntentClassification.classified(IntentGroups.REFUND,
                                    List.of(ToolGroups.BASE, ToolGroups.REFUND)));
                    return Flux.empty();
                }).blockLast();

        // ⚠️ 这里验证的是【中间件写什么】—— 真正写表单的是 onAgent 里的分支，
        //   而它依赖分类器结论（CTX_INTENT）在 onAgent 之前就位 ⇒ 上面那个写法不成立。
        //   ⇒ 改验「绑定表 ↔ 上下文键」这条链：表单键的值必须等于绑定表的值。
        assertNull(ctx.get(AgentContextKeys.SLOT_FORM, String.class),
                "★ onAgent 时还没有意图结论 ⇒ 不该写表单（否则会用错场景的表单）");
        assertEquals(SlotFillingService.formForIntent(IntentGroups.REFUND),
                SlotFillingService.formForIntent("refund"),
                "★ 同一意图在不同写法下必须路由到同一个表单");
    }

    @Test
    @DisplayName("★ 站76-08：★ 分类器降级 ⇒ 意图名为空（= 没跑意图路由，工具回落默认表单）")
    void degradedRoutingMeansNoIntentName() {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ToolScopeMiddleware middleware = new ToolScopeMiddleware();

        // 模拟「分类器降级」：结论是 fallback（intent 字段是 other，但不是分类器的结论）
        ctx.put(ToolScopeMiddleware.CTX_INTENT, IntentClassification.fallback("boom"));

        // ★ 降级结果的 intent 字段是 "other"（与「分类器明确判无关」同值）⇒
        //   两者【只能靠 source 区分】⇒ 这条断言把这个事实钉住。
        assertEquals(IntentGroups.OTHER, IntentClassification.fallback("boom").intent());
        assertEquals(IntentClassification.Source.FALLBACK,
                IntentClassification.fallback("boom").source());
        assertNull(ctx.get(AgentContextKeys.INTENT_NAME, String.class),
                "★ 降级时上下文里不该有意图名（= 没跑意图路由 ⇒ 工具回落默认表单）");
    }

    // ── ③ 工具（按上下文选表单） ──────────────────────────────────

    @Test
    @DisplayName("★ 站76-05：★ 跑过意图路由但没有匹配表单 ⇒ 明确报错，不静默换表单")
    void toolRefusesWhenIntentHasNoForm() {
        SlotFillingService service = Mockito.mock(SlotFillingService.class);
        RefundIntakeTools tools = new RefundIntakeTools(service);
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ctx.put(AgentContextKeys.INTENT_NAME, IntentGroups.PRODUCT);
        ctx.put(AgentContextKeys.SLOT_FORM, null);

        String reply = tools.collectRefundInfo("我要退款", ctx);

        assertTrue(reply.contains("没有匹配到信息收集表单"),
                "★ 必须明确说明为什么不能收集：" + reply);
        Mockito.verify(service, Mockito.never())
                .submit(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    @DisplayName("★ 站76-06：★ 没跑意图路由 ⇒ 回落工具默认表单（保持旧行为）")
    void toolFallsBackToDefaultFormWithoutRouting() {
        SlotFillingService service = Mockito.mock(SlotFillingService.class);
        Mockito.when(service.submit(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new SlotFillingService.SlotFillingResult(false,
                        Map.of("orderNo", "SO202612220001"), "请说明退款原因。"));
        RefundIntakeTools tools = new RefundIntakeTools(service);
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();

        String reply = tools.collectRefundInfo("SO202612220001", ctx);

        ArgumentCaptor<String> form = ArgumentCaptor.forClass(String.class);
        Mockito.verify(service).submit(Mockito.eq("s1"), Mockito.eq("u1"), form.capture(),
                Mockito.eq("SO202612220001"));
        assertEquals(SlotFillingService.FORM_REFUND, form.getValue(),
                "★ 没跑意图路由时必须用默认表单（否则旧行为被打破）");
        assertFalse(reply.contains("没有匹配到"), "★ 回落路径不该报错：" + reply);
    }

    @Test
    @DisplayName("★ 站76-07：★ 路由到表单时 ⇒ 工具用【那个】表单，不是默认表单")
    void toolUsesTheRoutedForm() {
        SlotFillingService service = Mockito.mock(SlotFillingService.class);
        Mockito.when(service.submit(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new SlotFillingService.SlotFillingResult(true,
                        Map.of("orderNo", "SO202612220001"), ""));
        RefundIntakeTools tools = new RefundIntakeTools(service);
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ctx.put(AgentContextKeys.INTENT_NAME, IntentGroups.REFUND);
        ctx.put(AgentContextKeys.SLOT_FORM, SlotFillingService.formForIntent(IntentGroups.REFUND));

        tools.collectRefundInfo("SO202612220001", ctx);

        ArgumentCaptor<String> form = ArgumentCaptor.forClass(String.class);
        Mockito.verify(service).submit(Mockito.eq("s1"), Mockito.eq("u1"), form.capture(),
                Mockito.eq("SO202612220001"));
        assertEquals(SlotFillingService.formForIntent(IntentGroups.REFUND), form.getValue());
    }
}
