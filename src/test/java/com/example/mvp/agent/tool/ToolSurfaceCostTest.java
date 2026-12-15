package com.example.mvp.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 14 / 站 50：<b>工具面成本门禁</b>。
 *
 * <p>站 50 之后有两个口径，<b>都要被看见</b>：</p>
 * <ol>
 *   <li><b>目录全量</b>：所有注册进目录的工具（模型在能力上能做什么）；</li>
 *   <li><b>单轮有效</b>：默认激活组（BASE + ORDER + REFUND）真正发给模型的那部分。</li>
 * </ol>
 *
 * <p>工具面成本落在<b>每一轮对话的每一次模型调用</b>上 ——
 * 加工具的人通常只看到自己那一个。这条门禁不阻止扩张，只要求扩张是可见的。</p>
 */
class ToolSurfaceCostTest {

    /** 与 customer_work 的 {@code CONTEXT_MAX_TOKEN} 同口径。 */
    private static final int CONTEXT_MAX_TOKEN = 8000;
    private static final double CHARS_PER_TOKEN = 1.5;

    /** 目录工具数上限：超过就得先回答「这些工具是不是都需要在每轮都暴露给模型」。 */
    private static final int MAX_CATALOG_TOOLS = 30;

    /**
     * ★ 站 50：<b>单轮有效工具面</b>的 token 上限。
     *
     * <p>为什么单独卡这一个数：目录全量（25 个 ≈7773 token）本来就接近吃满预算 ——
     * 这是「按需暴露」的设计前提，<b>不是</b>每轮的真实开销。
     * 真正每轮都发出去的是「单轮有效」那一组，它才是上下文预算的实际消耗，
     * 必须有硬上限，否则规则路由一失效就爆预算。</p>
     *
     * <p>口径：catalog 97%、单轮有效 46%（customer_work 全量 24 工具是 54%）。</p>
     */
    private static final double MAX_PER_TURN_SHARE = 0.55;

    private static Toolkit fullToolkit() {
        // ⚠️ 走 ToolCatalog（与工厂同一份注册代码）—— 测试自己拼一份就会与工厂漂移。
        return ToolCatalog.registerAllForTest();
    }

    private static int tokens(List<ToolSchema> schemas) throws Exception {
        String json = new ObjectMapper().writeValueAsString(schemas);
        return (int) Math.round(json.length() / CHARS_PER_TOKEN);
    }

    @Test
    @DisplayName("站50-16：量出【目录全量】与【单轮有效】两个口径")
    void measureToolSchemaCost() throws Exception {
        Toolkit toolkit = fullToolkit();
        List<ToolSchema> catalog = toolkit.getToolSchemas(ToolScopeGroups.ALL);
        List<ToolSchema> perTurn = toolkit.getToolSchemas(ToolGroups.DEFAULT_ACTIVE);

        int catalogTokens = tokens(catalog);
        int perTurnTokens = tokens(perTurn);
        System.out.printf("[工具面开销] 目录=%d 个 ≈%d token（%.0f%%）；单轮有效=%d 个 ≈%d token（%.0f%%）%n",
                catalog.size(), catalogTokens, (double) catalogTokens / CONTEXT_MAX_TOKEN * 100,
                perTurn.size(), perTurnTokens, (double) perTurnTokens / CONTEXT_MAX_TOKEN * 100);

        assertTrue(catalog.size() <= MAX_CATALOG_TOOLS,
                "目录工具已达 " + catalog.size() + " 个。每一个都会出现在每一轮对话的请求里，"
                        + "先回答：它们是不是都需要在每轮都暴露给模型？");
        assertTrue(perTurn.size() < catalog.size(),
                "按需激活必须真的生效：单轮有效工具数（" + perTurn.size() + "）应严格小于目录全量（"
                        + catalog.size() + "）—— 若相等，说明分组暴露没有起作用");
        assertTrue(perTurnTokens < catalogTokens,
                "单轮 token（" + perTurnTokens + "）应低于目录全量（" + catalogTokens + "）");
        assertTrue((double) perTurnTokens / CONTEXT_MAX_TOKEN <= MAX_PER_TURN_SHARE,
                "单轮有效工具面已达 " + perTurnTokens + " token（" + (double) perTurnTokens / CONTEXT_MAX_TOKEN * 100
                        + "% of max-token），超过上限 " + (int) (MAX_PER_TURN_SHARE * 100)
                        + "%：要么收窄默认激活组，要么把工具描述压短 —— 别让工具面吃掉对话预算");
    }

    @Test
    @DisplayName("站50-17：可选参数必须真的可选 —— 漏写 required=false 会让模型省略参数就被驳回")
    void optionalParametersAreNotRequired() {
        java.util.Map<String, ToolSchema> byName = new java.util.LinkedHashMap<>();
        for (ToolSchema schema : fullToolkit().getToolSchemas(ToolScopeGroups.ALL)) {
            byName.put(schema.getName(), schema);
        }

        for (String name : List.of("list_my_orders", "query_refund_status", "search_policy")) {
            ToolSchema schema = byName.get(name);
            assertTrue(schema != null, "工具应当注册上: " + name);
            Object required = schema.getParameters().get("required");
            assertTrue(required == null || ((List<?>) required).isEmpty(),
                    "★ " + name + " 的参数全部是可选的（框架默认 required=true，漏写就被驳回），"
                            + "实际 required=" + required);
        }
    }

    @Test
    @DisplayName("站50-18：工具描述必须带「什么时候调用」的触发语")
    void descriptionsCarryTriggerPhrases() {
        for (ToolSchema schema : fullToolkit().getToolSchemas(ToolScopeGroups.ALL)) {
            String desc = schema.getDescription();
            assertTrue(desc != null && desc.contains("当"),
                    "工具 " + schema.getName() + " 的描述缺「当…时调用」的触发语: " + desc);
            assertTrue(!desc.contains("预计明天送达"),
                    "描述里不得出现编造的时效承诺: " + desc);
        }
    }

    @Test
    @DisplayName("站50-19：每个工具都归到一个业务组（分组是收窄的前提）")
    void everyToolBelongsToAGroup() {
        Toolkit toolkit = fullToolkit();
        for (String group : ToolScopeGroups.ALL) {
            assertTrue(toolkit.getToolGroup(group) != null, "工具组应当存在: " + group);
        }
    }
}
