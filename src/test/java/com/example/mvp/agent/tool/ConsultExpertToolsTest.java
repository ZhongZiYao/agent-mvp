package com.example.mvp.agent.tool;

import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.ExpertCallCounter;
import com.example.mvp.agent.expert.ExpertAgentFactory;
import com.example.mvp.agent.expert.ExpertDefinition;
import com.example.mvp.agent.intent.IntentGroups;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 77：<b>派单工具</b>（多 Agent P1）。
 *
 * <p>三类断言：<b>路由</b>（谁能让谁派单）、<b>失败回退</b>（专家挂了不许连累对话）、
 * <b>禁止专家直接出网</b>（专家手里没有能对用户做什么的工具）。</p>
 */
class ConsultExpertToolsTest {

    /** 造一个只认 refund 意图的专家定义。 */
    private static ExpertDefinition refundExpert() {
        return new ExpertDefinition("退款专家", "refund", "你是退款专家。",
                List.of(IntentGroups.REFUND), List.of(new Object()));
    }

    /** 造一套「专家工厂 + 派单工具」（开关默认开）。 */
    private static ConsultExpertTools tools(ExpertAgentFactory factory) {
        return tools(factory, new com.example.mvp.config.ExpertProperties(Boolean.TRUE, 1, List.of()));
    }

    /** 造一套带自定义参数的「专家工厂 + 派单工具」。 */
    private static ConsultExpertTools tools(ExpertAgentFactory factory,
                                            com.example.mvp.config.ExpertProperties properties) {
        return new ConsultExpertTools(factory, properties);
    }

    private static RuntimeContext ctx(String intentName) {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        if (intentName != null) {
            ctx.put(AgentContextKeys.INTENT_NAME, intentName);
        }
        ctx.put(AgentContextKeys.EXPERT_COUNTER, new ExpertCallCounter());
        return ctx;
    }

    private static ExpertCallCounter counterOf(RuntimeContext ctx) {
        return (ExpertCallCounter) ctx.get(AgentContextKeys.EXPERT_COUNTER);
    }

    // ── ① 路由 ───────────────────────────────────────────────────

    @Test
    @DisplayName("★ 站77-01：★ 本轮意图不被受理 ⇒ 拒绝派单（不调专家）")
    void rejectsWhenIntentNotAccepted() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        Mockito.when(factory.definition("refund")).thenReturn(refundExpert());
        ReActAgent expert = Mockito.mock(ReActAgent.class);

        RuntimeContext ctx = ctx(IntentGroups.PRODUCT);
        String reply = tools(factory).consultExpert("refund", "订单能不能退", ctx);

        assertTrue(reply.contains("不能派单"), "★ 必须明确拒绝：" + reply);
        Mockito.verify(expert, Mockito.never()).call(Mockito.anyString(), Mockito.any(RuntimeContext.class));
        assertEquals(0, counterOf(ctx).count(), "★ 被拒绝的派单不该计入派单次数");
    }

    @Test
    @DisplayName("★ 站77-02：★ 意图未知（没跑意图路由）⇒ 拒绝派单")
    void rejectsWhenIntentUnknown() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        Mockito.when(factory.definition("refund")).thenReturn(refundExpert());

        RuntimeContext ctx = ctx(null);
        String reply = tools(factory).consultExpert("refund", "订单能不能退", ctx);

        assertTrue(reply.contains("不能派单"), "★ 没跑意图路由时不该放行派单：" + reply);
    }

    @Test
    @DisplayName("★ 站77-03：未知域 ⇒ 明确说明有哪些专家")
    void rejectsUnknownDomain() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        Mockito.when(factory.definition("refund")).thenReturn(refundExpert());
        Mockito.when(factory.domains()).thenReturn(List.of("refund"));

        RuntimeContext ctx = ctx(IntentGroups.REFUND);
        String reply = tools(factory).consultExpert("shipping", "查物流", ctx);

        assertTrue(reply.contains("没有名为"), "★ 必须说明没有这个专家：" + reply);
        assertTrue(reply.contains("refund"), "★ 应告诉模型可用专家：" + reply);
    }

    @Test
    @DisplayName("★ 站77-04：空问题 ⇒ 拒绝派单（专家要的是「一个具体子问题」）")
    void rejectsEmptyQuestion() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        Mockito.when(factory.definition("refund")).thenReturn(refundExpert());

        RuntimeContext ctx = ctx(IntentGroups.REFUND);
        String reply = tools(factory).consultExpert("refund", "  ", ctx);

        assertTrue(reply.contains("question 不能为空"), "★ 必须说明问题为空：" + reply);
    }

    @Test
    @DisplayName("★ 站77-05：★ 路由通过 ⇒ 真的调专家，并把结论交回（并计数）")
    void dispatchesToExpert() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        ExpertDefinition def = refundExpert();
        Mockito.when(factory.definition("refund")).thenReturn(def);
        ReActAgent expert = Mockito.mock(ReActAgent.class);
        Msg answer = Msg.builder().role(MsgRole.ASSISTANT).textContent("订单 SO1 符合退款条件。").build();
        Mockito.when(expert.call(Mockito.anyString(), Mockito.any(RuntimeContext.class))).thenReturn(Mono.just(answer));
        Mockito.when(factory.build(Mockito.eq(def), Mockito.anyString())).thenReturn(expert);

        RuntimeContext ctx = ctx(IntentGroups.REFUND);
        String reply = tools(factory).consultExpert("refund", "订单 SO1 能退吗", ctx);

        assertTrue(reply.contains("退款专家的结论"), "★ 应带回专家结论：" + reply);
        assertTrue(reply.contains("符合退款条件"), "★ 结论正文要透传：" + reply);
        assertTrue(reply.contains("统一答复"), "★ 要提醒主 Agent 自己出网：" + reply);
        assertEquals(1, counterOf(ctx).count(), "★ 派单次数要计入留痕");
        assertEquals(0, counterOf(ctx).failures());
    }

    @Test
    @DisplayName("★ 站78-04：★ 派单开关关掉 ⇒ 明确拒绝（站 78 的对照组就靠它）")
    void dispatchDisabledIsRefused() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        Mockito.when(factory.definition("refund")).thenReturn(refundExpert());
        ConsultExpertTools tools = tools(factory,
                new com.example.mvp.config.ExpertProperties(Boolean.FALSE, 1, List.of()));

        RuntimeContext ctx = ctx(IntentGroups.REFUND);
        String reply = tools.consultExpert("refund", "订单 SO1 能退吗", ctx);

        assertTrue(reply.contains("未启用"), "★ 开关关时必须明确说未启用：" + reply);
        assertEquals(0, counterOf(ctx).count(), "★ 被开关挡下的派单不该计入派单次数");
    }

    @Test
    @DisplayName("★ 站80-01：★ 单轮派单次数达上限 ⇒ 拒绝（成本护栏：一次派单实测 +4.2 秒）")
    void dispatchCallCapIsEnforced() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        Mockito.when(factory.definition("refund")).thenReturn(refundExpert());

        RuntimeContext ctx = ctx(IntentGroups.REFUND);
        counterOf(ctx).record("refund", 4200, true);   // 本轮已经派过一次

        String reply = tools(factory).consultExpert("refund", "订单 SO1 能退吗", ctx);

        assertTrue(reply.contains("上限"), "★ 必须说明已达上限：" + reply);
        assertEquals(1, counterOf(ctx).count(), "★ 被护栏挡下的派单不该再计数");
    }

    @Test
    @DisplayName("★ 站80-02：★ 意图不在白名单 ⇒ 拒绝（收紧「不该派却派了」）")
    void intentWhitelistIsEnforced() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        Mockito.when(factory.definition("refund")).thenReturn(refundExpert());

        // ★ 用【专家受理、但白名单不含】的意图 ⇒ 正好证明白名单这道门先于受理校验生效
        RuntimeContext ctx = ctx(IntentGroups.REFUND);
        String reply = tools(factory, new com.example.mvp.config.ExpertProperties(
                Boolean.TRUE, 1, List.of(IntentGroups.PRODUCT))).consultExpert("refund", "能退吗", ctx);

        assertTrue(reply.contains("白名单"), "★ 必须说明不在白名单：" + reply);
        assertEquals(0, counterOf(ctx).count());
    }

    @Test
    @DisplayName("站80-03：白名单为空 ⇒ 不限制（只受次数护栏约束）")
    void emptyWhitelistMeansUnrestricted() {
        com.example.mvp.config.ExpertProperties p =
                new com.example.mvp.config.ExpertProperties(Boolean.TRUE, 1, List.of());
        assertTrue(p.allowsIntent(IntentGroups.REFUND), "★ 空白名单 = 不限制");
        assertTrue(p.allowsIntent(null), "★ 空白名单时连意图为空也不拦");
    }

    @Test
    @DisplayName("★ 站80-04：★ 默认关（站 79 实测无增益 ⇒ 不默认启用）")
    void dispatchIsOffByDefault() {
        com.example.mvp.config.ExpertProperties p =
                new com.example.mvp.config.ExpertProperties(null, 1, List.of());
        assertFalse(p.resolvedDispatchEnabled(), "★ 派单默认必须是关的");
        assertEquals(1, p.resolvedDispatchMaxCallsPerTurn(), "★ 单轮派单上限默认 1 次");
        assertEquals(1, new com.example.mvp.config.ExpertProperties(null, null, List.of())
                .resolvedDispatchMaxCallsPerTurn(), "★ 上限配置非法时退回默认 1");
    }

    // ── ② 失败回退 ───────────────────────────────────────────────

    @Test
    @DisplayName("★ 站77-06：★ 专家抛异常 ⇒ 工具不抛异常，明确说明并让主 Agent 自己答")
    void fallsBackWhenExpertThrows() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        ExpertDefinition def = refundExpert();
        Mockito.when(factory.definition("refund")).thenReturn(def);
        ReActAgent expert = Mockito.mock(ReActAgent.class);
        Mockito.when(expert.call(Mockito.anyString(), Mockito.any(RuntimeContext.class)))
                .thenReturn(Mono.error(new IllegalStateException("boom")));
        Mockito.when(factory.build(Mockito.eq(def), Mockito.anyString())).thenReturn(expert);

        RuntimeContext ctx = ctx(IntentGroups.REFUND);
        String reply = tools(factory).consultExpert("refund", "订单 SO1 能退吗", ctx);

        assertTrue(reply.contains("调用失败"), "★ 必须明确说失败：" + reply);
        assertTrue(reply.contains("自己回答"), "★ 必须让主 Agent 接着自己答：" + reply);
        assertEquals(1, counterOf(ctx).failures(), "★ 失败要计入留痕");
    }

    @Test
    @DisplayName("★ 站77-07：★ 专家无结论（空/超时）⇒ 明确说明，不编")
    void fallsBackWhenExpertHasNoAnswer() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        ExpertDefinition def = refundExpert();
        Mockito.when(factory.definition("refund")).thenReturn(def);
        ReActAgent expert = Mockito.mock(ReActAgent.class);
        Mockito.when(expert.call(Mockito.anyString(), Mockito.any(RuntimeContext.class))).thenReturn(Mono.empty());
        Mockito.when(factory.build(Mockito.eq(def), Mockito.anyString())).thenReturn(expert);

        RuntimeContext ctx = ctx(IntentGroups.REFUND);
        String reply = tools(factory).consultExpert("refund", "订单 SO1 能退吗", ctx);

        assertTrue(reply.contains("没有给出结论"), "★ 必须说明没有结论：" + reply);
        assertEquals(1, counterOf(ctx).failures());
    }

    // ── ③ 禁止专家直接出网（结构性保证） ──────────────────────────

    @Test
    @DisplayName("★ 站77-08：★ 退款专家的工具面里【没有】转人工 / 登记 / 收集（结构上不可能直接出网）")
    void expertHasNoUserFacingTools() {
        // ★ 断言【真实工厂用的那一份工具集】（ExpertAgentFactory.refundExpertTools）
        //   而不是测试里另造一份 ⇒ 工厂那边混进有副作用的工具，这里立刻红。
        List<String> toolNames = new ArrayList<>();
        for (Object tool : com.example.mvp.agent.expert.ExpertAgentFactory
                .refundExpertTools(null, null, null)) {
            for (Method m : tool.getClass().getMethods()) {
                io.agentscope.core.tool.Tool annotation = m.getAnnotation(io.agentscope.core.tool.Tool.class);
                if (annotation != null && !annotation.name().isBlank()) {
                    toolNames.add(annotation.name());
                }
            }
        }
        assertFalse(toolNames.contains("transfer_to_human"),
                "★ 专家绝不能有转人工（那会直接对用户做动作）：" + toolNames);
        assertFalse(toolNames.contains("submit_refund_request"),
                "★ 专家绝不能有登记（那是面向用户的副作用）：" + toolNames);
        assertFalse(toolNames.contains("collect_refund_info"),
                "★ 专家绝不能有信息收集（会写进度）：" + toolNames);
        assertFalse(toolNames.contains("remember_memory"),
                "★ 专家绝不能有长期记忆（会写用户数据）：" + toolNames);
        assertTrue(toolNames.contains("query_refund_status"), "★ 专家要有只读查询：" + toolNames);
        assertTrue(toolNames.contains("check_refund_eligibility"), "★ 专家要有资格判断：" + toolNames);
    }

    @Test
    @DisplayName("★ 站77-09：★ 专家的结论只是【交回主 Agent】，措辞里明确它没替用户说话")
    void expertConclusionIsNotUserFacing() {
        ExpertAgentFactory factory = Mockito.mock(ExpertAgentFactory.class);
        ExpertDefinition def = refundExpert();
        Mockito.when(factory.definition("refund")).thenReturn(def);
        ReActAgent expert = Mockito.mock(ReActAgent.class);
        Msg answer = Msg.builder().role(MsgRole.ASSISTANT).textContent("可以退。").build();
        Mockito.when(expert.call(Mockito.anyString(), Mockito.any(RuntimeContext.class))).thenReturn(Mono.just(answer));
        Mockito.when(factory.build(Mockito.eq(def), Mockito.anyString())).thenReturn(expert);

        String reply = tools(factory).consultExpert("refund", "能退吗", ctx(IntentGroups.REFUND));

        assertTrue(reply.contains("没有替你回复用户"), "★ 必须说明专家没有替用户说话：" + reply);
        assertTrue(reply.contains("没有替你做任何动作"), "★ 必须说明专家没有替用户做动作：" + reply);
    }
}
