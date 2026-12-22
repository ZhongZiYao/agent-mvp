package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.intent.IntentGroups;
import com.example.mvp.agent.intent.IntentSnippets;
import com.example.mvp.agent.tool.ToolCatalog;
import com.example.mvp.agent.tool.ToolGroups;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.ToolGroup;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 75：<b>意图片段 ↔ 工具面 的对齐</b>（提示词与工具面必须同源）。
 *
 * <p>站 74 的教训：提示词里写什么，和工具面里真有什么，<b>必须是一回事</b>。
 * 手写映射会漂移、按当轮收窄清单会让模型变瞎 ⇒ 这一站改成
 * 「按当轮意图取片段，片段只点该意图组内的工具」。</p>
 */
class ToolScopePromptTest {

    private static Toolkit toolkit() {
        return ToolCatalog.registerAllForTest();
    }

    /** 某个组里的工具名集合。 */
    private static Set<String> toolsOf(Toolkit toolkit, String group) {
        ToolGroup toolGroup = toolkit.getToolGroup(group);
        if (toolGroup == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(toolGroup.getTools());
    }

    /** 片段里出现的工具名（片段文本里带下划线的标识符）。 */
    private static Set<String> toolNamesIn(String text) {
        Set<String> names = new LinkedHashSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[a-z][a-z0-9]*(?:_[a-z0-9]+)+")
                .matcher(text);
        while (m.find()) {
            names.add(m.group());
        }
        return names;
    }

    @Test
    @DisplayName("★ 站75-01：★ 片段点名的每个工具都必须在【该意图的工具组】里（对齐的核心）")
    void snippetToolsBelongToIntentGroup() {
        Toolkit toolkit = toolkit();
        // 意图 → 它对应的工具组（与 IntentGroups 的映射一致）
        String[][] pairs = {
                {IntentGroups.CONSULT, ToolGroups.BASE},
                {IntentGroups.ORDER, ToolGroups.ORDER},
                {IntentGroups.REFUND, ToolGroups.REFUND},
                {IntentGroups.AFTER_SALE, ToolGroups.AFTER_SALE},
                {IntentGroups.COMPLAINT, ToolGroups.COMPLAINT},
                {IntentGroups.MEMBER, ToolGroups.MEMBER},
                {IntentGroups.PRODUCT, ToolGroups.PRODUCT},
        };
        Set<String> allToolNames = toolsOf(toolkit, ToolGroups.BASE);
        for (String group : List.of(ToolGroups.ORDER, ToolGroups.REFUND, ToolGroups.AFTER_SALE,
                ToolGroups.COMPLAINT, ToolGroups.MEMBER, ToolGroups.PRODUCT)) {
            allToolNames.addAll(toolsOf(toolkit, group));
        }
        // ★ 站 77：派单工具（consult_expert）由【主工厂】单独注册
        //   （它是 Spring bean，ToolCatalog 的测试注册表里没有）
        //   ⇒ 「已知工具集」必须合并它，否则片段提到派单工具会被误判成「不存在」。
        allToolNames.add(com.example.mvp.agent.tool.ToolCatalog.CONSULT_EXPERT_TOOL);

        for (String[] pair : pairs) {
            String intent = pair[0];
            String group = pair[1];
            Set<String> groupTools = toolsOf(toolkit, group);
            Set<String> mentioned = toolNamesIn(IntentSnippets.of(intent));
            Set<String> allowed = new LinkedHashSet<>(groupTools);
            allowed.addAll(toolsOf(toolkit, ToolGroups.BASE));   // 基础组恒在
            // ★ 站 77：派单工具注册在退款组（主工厂注册，测试注册表里没有 ⇒ 按常量补上）
            if (com.example.mvp.agent.tool.ToolCatalog.CONSULT_EXPERT_GROUP.equals(group)) {
                allowed.add(com.example.mvp.agent.tool.ToolCatalog.CONSULT_EXPERT_TOOL);
            }
            for (String name : mentioned) {
                assertTrue(allToolNames.contains(name),
                        "★ 片段里提到的工具压根不存在：" + intent + " → " + name);
                assertTrue(allowed.contains(name),
                        "★ 片段点名了【当轮调不到】的工具（不在该意图组也不在基础组）："
                                + intent + " → " + name + "（该组=" + groupTools + "）");
            }
        }
    }

    @Test
    @DisplayName("★ 站75-02：★ 无关问题片段不得点名任何工具（工具面里根本没有，靠机制不靠措辞）")
    void otherSnippetMentionsNoTool() {
        Set<String> mentioned = toolNamesIn(IntentSnippets.of(IntentGroups.OTHER));
        assertTrue(mentioned.isEmpty(),
                "★ 无关问题片段不应点名工具：" + mentioned);
    }

    @Test
    @DisplayName("★ 站75-03：通用片段（降级用）只能点【基础组】的工具（基础组恒在 ⇒ 一定调得动）")
    void genericSnippetOnlyMentionsBaseGroupTools() {
        Toolkit toolkit = toolkit();
        Set<String> base = toolsOf(toolkit, ToolGroups.BASE);
        Set<String> mentioned = toolNamesIn(IntentSnippets.GENERIC);
        for (String name : mentioned) {
            assertTrue(base.contains(name),
                    "★ 通用片段只能点基础组里的工具（降级时工具面由规则决定，只有基础组恒在）：" + name);
        }
    }

    @Test
    @DisplayName("站75-04：每个意图都有片段（不能有意图漏了片段）")
    void everyIntentHasSnippet() {
        for (String intent : IntentGroups.ALL) {
            String snippet = IntentSnippets.of(intent);
            assertNotEquals(IntentSnippets.GENERIC, snippet,
                    "★ 意图没有自己的片段（落到了通用片段）：" + intent);
        }
        assertEquals(IntentSnippets.GENERIC, IntentSnippets.of("不存在的意图"));
    }

    @Test
    @DisplayName("★ 站75-05：★ 系统提示词里那 5 条【手写】诉求映射必须已经消失")
    void handwrittenMappingIsGone() {
        String prompt = MvpAgentFactory.systemPrompt(toolkit());
        assertFalse(prompt.contains("开票 / 开发票 / 要发票 → request_invoice"),
                "★ 手写映射还在（它会与工具面漂移）");
        assertFalse(prompt.contains("- 退货 / 退换 → submit_return_request"),
                "★ 手写映射还在（它会与工具面漂移）");
        assertFalse(prompt.contains("- 催发货 / 什么时候发货 → urge_shipment"),
                "★ 手写映射还在（它会与工具面漂移）");
    }

    @Test
    @DisplayName("★ 站75-06：★ 提示词里的占位锚点必须与 IntentSnippets 的常量一致（两处字面量不能漂）")
    void placeholderAnchorsMatchConstants() {
        String prompt = MvpAgentFactory.systemPrompt(toolkit());
        assertTrue(prompt.contains(IntentSnippets.INTENT_SECTION_BEGIN),
                "★ 提示词里没有「本轮意图」的开始标记");
        assertTrue(prompt.contains(IntentSnippets.INTENT_SECTION_END),
                "★ 提示词里没有「本轮意图」的结束标记");
    }

    @Test
    @DisplayName("★ 站75-07：分类器结论 ⇒ 对应片段被填进提示词的占位段")
    void classifierIntentFillsSection() {
        String prompt = MvpAgentFactory.systemPrompt(toolkit());
        String filled = ToolScopeMiddleware.fillIntentSection(
                prompt, IntentSnippets.of(IntentGroups.REFUND));
        assertTrue(filled.contains("本轮是【退款】"), "★ 退款片段没被填进去");
        assertFalse(filled.contains(IntentSnippets.INTENT_SECTION_END + "\n【工具选择】"),
                "★ 占位段没被替换干净");
    }

    @Test
    @DisplayName("站75-08：找不到占位段 ⇒ 原样返回（不乱改）")
    void promptWithoutSectionIsUntouched() {
        String prompt = "只有一句系统提示，没有本轮意图段。";
        assertEquals(prompt, ToolScopeMiddleware.fillIntentSection(prompt, IntentSnippets.GENERIC));
    }

    @Test
    @DisplayName("★ 站75-09：★ 无关问题 ⇒ 工具面只留基础组（机制，不是提示词措辞）")
    void otherIntentKeepsOnlyBaseGroup() {
        // 分类器明确判 other ⇒ 工具面只有 BASE
        List<String> groups = List.of(ToolGroups.BASE);
        Toolkit toolkit = toolkit();
        toolkit.setActiveGroups(groups);
        List<ToolSchema> exposed = ToolScopeMiddleware.narrow(toolkit, toolkit.getToolSchemas(), groups);
        Set<String> names = new LinkedHashSet<>();
        for (ToolSchema s : exposed) {
            names.add(s.getName());
        }
        // 业务组工具一个都不该出现
        assertFalse(names.contains("list_my_orders"), "★ 无关问题不该看见订单工具：" + names);
        assertFalse(names.contains("submit_refund_request"), "★ 无关问题不该看见退款工具：" + names);
        assertTrue(names.contains("transfer_to_human"), "★ 基础组恒在（还能转人工）：" + names);
    }

    @Test
    @DisplayName("★ 站75-11：★ 路由来源标签的三条口径（other / 有结论 / 失败 / 无分类器）")
    void routingSourceLabels() {
        List<String> rule = List.of(ToolGroups.BASE, ToolGroups.ORDER, ToolGroups.REFUND);

        // 明确判无关 ⇒ classifier + 只留基础组
        ToolScopeMiddleware.Routing other = ToolScopeMiddleware.routeOf(
                IntentClassification.classified(IntentGroups.OTHER, List.of()), rule);
        assertEquals("classifier", other.source);
        assertEquals(List.of(ToolGroups.BASE), other.groups);

        // 明确结论 ⇒ classifier + 它的组
        ToolScopeMiddleware.Routing hit = ToolScopeMiddleware.routeOf(
                IntentClassification.classified(IntentGroups.REFUND,
                        List.of(ToolGroups.BASE, ToolGroups.REFUND)), rule);
        assertEquals("classifier", hit.source);
        assertEquals(List.of(ToolGroups.BASE, ToolGroups.REFUND), hit.groups);

        // 分类失败 ⇒ rule-fallback + 回落规则组
        ToolScopeMiddleware.Routing fallback = ToolScopeMiddleware.routeOf(
                IntentClassification.fallback("boom"), rule);
        assertEquals("rule-fallback", fallback.source);
        assertEquals(rule, fallback.groups);

        // 没有分类器 ⇒ rule
        ToolScopeMiddleware.Routing pure = ToolScopeMiddleware.routeOf(null, rule);
        assertEquals("rule", pure.source);
        assertEquals(rule, pure.groups);
    }

    @Test
    @DisplayName("★ 站75-10：★ 明确判 other 与「分类失败」必须分开（一个收窄，一个回落规则）")
    void otherAndFallbackAreDifferent() {
        IntentClassification other = IntentClassification.classified(IntentGroups.OTHER, List.of());
        IntentClassification fallback = IntentClassification.fallback("boom");
        assertEquals(IntentClassification.Source.CLASSIFIER, other.source());
        assertEquals(IntentClassification.Source.FALLBACK, fallback.source());
        assertFalse(other.usable(), "★ other 没有工具组（⇒ 走「只留基础组」这条分支）");
        assertFalse(fallback.usable(), "★ 降级也没有工具组（⇒ 回落规则）");
    }
}
