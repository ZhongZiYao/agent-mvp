package com.example.mvp.agent.tool;

import com.example.mvp.service.KnowledgeService;
import com.example.mvp.service.LogisticsTraceService;
import com.example.mvp.service.OrderService;
import com.example.mvp.service.RefundService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 14：<b>工具面成本门禁</b>（照搬 customer_work 的 {@code ToolSurfaceCostTest} 思路）。
 *
 * <p><b>守的是什么</b>：每加一个工具，代价落在<b>每一轮对话的每一次模型调用</b>上，
 * 而加工具的人通常只看到自己那一个。这条门禁不阻止扩张，只要求<b>扩张是被看见的</b> ——
 * 突破上限时先回答一句「这些工具是不是都需要在每轮都暴露给模型」。</p>
 *
 * <p>口径与 customer_work 一致：{@code ObjectMapper.writeValueAsString(schemas)}
 * + 中文 1.5 字符/token 粗估。</p>
 */
class ToolSurfaceCostTest {

    /** 与 customer_work 的 {@code CONTEXT_MAX_TOKEN} 同口径。 */
    private static final int CONTEXT_MAX_TOKEN = 8000;
    private static final double CHARS_PER_TOKEN = 1.5;

    /** 工具数量上限：站 14 第一批是 5 个，上限留到 8 —— 再加就得先回答上面那句话。 */
    private static final int MAX_TOOLS = 8;

    private static Toolkit fullToolkit() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new OrderTools(null));
        toolkit.registerTool(new LogisticsTools(null, null));
        toolkit.registerTool(new RefundTools(null, null));
        toolkit.registerTool(new KnowledgeTools(null));
        return toolkit;
    }

    @Test
    @DisplayName("站14-07：量出工具面的规模与上下文占比")
    void measureToolSchemaCost() throws Exception {
        List<ToolSchema> schemas = fullToolkit().getToolSchemas(List.of());
        String json = new ObjectMapper().writeValueAsString(schemas);
        int chars = json.length();
        int tokens = (int) Math.round(chars / CHARS_PER_TOKEN);
        double share = (double) tokens / CONTEXT_MAX_TOKEN;

        System.out.printf("[工具面开销] 工具数=%d schema 字符=%d 估算 token≈%d 占 max-token(%d) 约 %.0f%%%n",
                schemas.size(), chars, tokens, CONTEXT_MAX_TOKEN, share * 100);

        assertEquals(5, schemas.size(),
                "站 14 第一批应当是 5 个工具（订单 2 + 物流 1 + 退款 1 + 政策 1），实际: "
                        + schemas.stream().map(ToolSchema::getName).toList());
    }

    @Test
    @DisplayName("站14-08：工具数量有上限，扩张必须是被看见的")
    void toolCountStaysBounded() {
        List<ToolSchema> schemas = fullToolkit().getToolSchemas(List.of());
        assertTrue(schemas.size() <= MAX_TOOLS,
                "工具已达 " + schemas.size() + " 个。每一个都会出现在每一轮对话的请求里，"
                        + "先回答：它们是不是都需要在每轮都暴露给模型？");
    }

    @Test
    @DisplayName("站14-09：可选参数必须真的可选 —— 漏写 required=false 会让模型省略参数就被驳回")
    void optionalParametersAreNotRequired() {
        Map<String, ToolSchema> byName = fullToolkit().getToolSchemas(List.of()).stream()
                .collect(java.util.stream.Collectors.toMap(ToolSchema::getName, s -> s));

        for (String name : List.of("list_my_orders", "query_refund_status", "search_policy")) {
            ToolSchema schema = byName.get(name);
            assertTrue(schema != null, "工具应当注册上: " + name);
            Object required = schema.getParameters().get("required");
            assertTrue(required == null || ((List<?>) required).isEmpty(),
                    "★ " + name + " 的参数全部是可选的（框架默认 required=true，漏写就被驳回），"
                            + "实际 required=" + required);
        }

        // 唯一必填的是查订单状态与查物流的订单号
        assertEquals(List.of("orderId"),
                byName.get("query_order_status").getParameters().get("required"));
        assertEquals(List.of("orderId"),
                byName.get("query_logistics_trace").getParameters().get("required"));
    }

    @Test
    @DisplayName("站14-10：工具描述必须带「什么时候调用」的触发语（模型选工具的主要依据）")
    void descriptionsCarryTriggerPhrases() {
        for (ToolSchema schema : fullToolkit().getToolSchemas(List.of())) {
            String desc = schema.getDescription();
            assertTrue(desc != null && desc.contains("当"),
                    "工具 " + schema.getName() + " 的描述缺「当…时调用」的触发语: " + desc);
            assertFalse(desc.contains("预计明天送达"),
                    "描述里不得出现编造的时效承诺: " + desc);
        }
    }
}
