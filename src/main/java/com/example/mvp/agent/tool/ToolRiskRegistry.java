package com.example.mvp.agent.tool;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 工具风险登记表（站 51）。
 *
 * <p><b>这张表是「加工具的人必须做一件事」的载体</b>：每加一个工具，就要在这里给它定级。
 * {@code ToolRiskCoverageTest} 会把「已注册工具」与「已定级工具」逐个比对，
 * <b>漏登记会让门禁变红</b> —— 加工具的人通常只看到自己那一个，
 * 而风险分级是全体工具共同承担的属性。</p>
 *
 * <p>⚠️ <b>未登记的工具按 {@link ToolRisk#WRITE_COMMIT} 处理</b>（放行但强留痕），
 * 而不是按最严的 {@code NEEDS_HUMAN} 处理 —— 后者会让「忘了定级」变成
 * 「工具静默消失」，比「工具多放了」更难排查。</p>
 */
public final class ToolRiskRegistry {

    private static final Map<String, ToolRisk> LEVELS = new LinkedHashMap<>();

    static {
        // —— 只读：查状态、查政策、查推荐 ——
        level(ToolRisk.READ,
                "query_order_status", "list_my_orders", "query_logistics_trace",
                "query_refund_status", "search_policy",
                // ★ 站 60：售后申请的用户侧查询（只读，与 query_refund_status 同口径）
                "query_after_sale_status",
                "check_refund_eligibility", "check_price_protection",
                "query_complaint", "query_points", "query_member_level",
                "resolve_account_issue",
                "query_product", "recommend_products", "check_stock", "query_promotions");

        // —— 登记类写：落一条申请/工单，人工可复核、可重提 ——
        level(ToolRisk.WRITE_DRAFT,
                "submit_refund_request", "submit_return_request", "submit_exchange_request",
                "request_invoice", "file_complaint", "urge_shipment",
                "collect_refund_info", "remember_memory", "transfer_to_human");

        // —— 改业务状态：已生效但可逆 ——
        level(ToolRisk.WRITE_COMMIT,
                "modify_address");

        // —— 不可逆：取消订单会终结这单的权利，默认不对模型暴露 ——
        level(ToolRisk.NEEDS_HUMAN,
                "cancel_order");
    }

    private static void level(ToolRisk risk, String... tools) {
        for (String tool : tools) {
            LEVELS.put(tool, risk);
        }
    }

    private ToolRiskRegistry() {
    }

    /** 查工具等级；未登记时返回 {@link ToolRisk#WRITE_COMMIT}（放行但强留痕）。 */
    public static ToolRisk of(String toolName) {
        if (toolName == null) {
            return ToolRisk.WRITE_COMMIT;
        }
        ToolRisk risk = LEVELS.get(toolName);
        return risk == null ? ToolRisk.WRITE_COMMIT : risk;
    }

    /** 这个工具是否登记过等级（门禁测试用）。 */
    public static boolean isRegistered(String toolName) {
        return toolName != null && LEVELS.containsKey(toolName);
    }

    /** 已登记的工具名（门禁测试用）。 */
    public static Set<String> registeredTools() {
        return LEVELS.keySet();
    }
}
