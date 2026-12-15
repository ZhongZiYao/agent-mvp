package com.example.mvp.agent.middleware;

import com.example.mvp.agent.tool.ToolGroups;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 50：工具面按需激活的规则路由与收窄。
 */
class ToolScopeMiddlewareTest {

    @Test
    @DisplayName("站50-10：关键词命中业务组，基础组始终保留")
    void rulesRouteToGroups() {
        List<String> refund = ToolScopeMiddleware.scopeOf("我要退款，订单 SO202612150001");
        assertTrue(refund.contains(ToolGroups.REFUND), "应激活退款组：" + refund);
        assertTrue(refund.contains(ToolGroups.BASE), "基础组始终保留：" + refund);

        List<String> complaint = ToolScopeMiddleware.scopeOf("我要投诉你们的配送");
        assertTrue(complaint.contains(ToolGroups.COMPLAINT), "应激活投诉组：" + complaint);

        List<String> product = ToolScopeMiddleware.scopeOf("这个商品有货吗？推荐一款降噪耳机");
        assertTrue(product.contains(ToolGroups.PRODUCT), "应激活商品组：" + product);
    }

    @Test
    @DisplayName("站50-11：命中不了的输入落到默认组（基础 + 订单 + 退款）")
    void fallbackToDefaultGroups() {
        List<String> groups = ToolScopeMiddleware.scopeOf("你好");
        assertTrue(groups.contains(ToolGroups.BASE));
        assertTrue(groups.contains(ToolGroups.ORDER));
        assertTrue(groups.contains(ToolGroups.REFUND));
        assertFalse(groups.contains(ToolGroups.PRODUCT), "没命中就不该激活商品组");
    }

    @Test
    @DisplayName("站50-12：收窄只留保留组的工具（真实注册：组里有工具才谈得上收窄）")
    void narrowKeepsOnlyKeptGroups() {
        // 走 ToolCatalog 注册（与工厂同一份代码）——手工建空组的话组里没有工具，收窄无从发生
        Toolkit toolkit = com.example.mvp.agent.tool.ToolCatalog.registerAllForTest();

        List<ToolSchema> tools = toolkit.getToolSchemas(com.example.mvp.agent.tool.ToolScopeGroups.ALL);
        List<ToolSchema> narrowed = ToolScopeMiddleware.narrow(toolkit, tools, List.of(ToolGroups.REFUND));
        assertTrue(narrowed != null, "应当收窄出不同的工具面");

        Set<String> names = new LinkedHashSet<>();
        narrowed.forEach(t -> names.add(t.getName()));
        assertTrue(names.contains("check_refund_eligibility"), "保留组内的工具应留下：" + names);
        assertTrue(names.contains("transfer_to_human"), "基础组应始终保留：" + names);
        assertFalse(names.contains("query_order_status"), "不在保留组的工具应被收窄掉：" + names);
        assertNull(ToolScopeMiddleware.narrow(toolkit, List.of(), List.of(ToolGroups.ORDER)),
                "空工具面不该抛错");
    }
}
