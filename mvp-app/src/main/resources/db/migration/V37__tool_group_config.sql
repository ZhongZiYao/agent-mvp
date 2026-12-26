-- ★ 站 113（批次 C）：<b>技能（工具组）配置</b>。
--
-- ★ 为什么要有这张表：工具组（base/order/refund/after_sale/complaint/member/product）
--   以前是【写死在代码里】的常量 ⇒ 「停用退款工具」这种决定要改代码 + 发版。
--   ⇒ 落库之后，运营在管理台就能启停、设默认激活、绑意图。
--
-- ★ 这张表【没有 user_id】：它是全局配置，不属于任何用户
--   ⇒ 必须进 UserScopeLineHandler 的忽略名单（否则租户拦截器会补 user_id 条件）。
CREATE TABLE IF NOT EXISTS cs_tool_group_config (
    group_name      VARCHAR(64)  PRIMARY KEY,
    label           VARCHAR(64)  NOT NULL,
    -- ★ 启停：停用的组【不进默认激活、也不会被任何一轮的路由选中】
    --   ⇒ 模型看不到它的工具，也调不到。
    enabled         SMALLINT     NOT NULL DEFAULT 1,
    -- ★ 默认激活：每轮开始时先激活的组
    default_active  SMALLINT     NOT NULL DEFAULT 0,
    -- ★ 绑定的意图（jsonb 数组；空 = 不绑定）
    bound_intents   JSONB        NOT NULL DEFAULT '[]'::jsonb,
    -- ★ 组内工具清单（jsonb 数组；空 = 用代码里的注册结果）
    tools           JSONB        NOT NULL DEFAULT '[]'::jsonb,
    updated_by      VARCHAR(64),
    update_time     TIMESTAMP    NOT NULL DEFAULT now()
);

COMMENT ON TABLE  cs_tool_group_config IS '技能（工具组）配置（站 113）：启停 / 默认激活 / 绑定意图';
COMMENT ON COLUMN cs_tool_group_config.enabled        IS '0 = 停用（该组工具不再暴露给模型，也调不到）';
COMMENT ON COLUMN cs_tool_group_config.default_active IS '1 = 每轮开始时默认激活';
COMMENT ON COLUMN cs_tool_group_config.bound_intents  IS '绑定的意图（jsonb 数组）；★ 尚未接进路由判定（批次 D 意图树后生效）';

-- ★ 种下当前的 7 个组（值与代码里的 ToolGroups 一致 ⇒ 迁移后行为不变）
INSERT INTO cs_tool_group_config (group_name, label, enabled, default_active, tools) VALUES
    ('base',       '基础能力（检索 / 记忆 / 转人工）', 1, 1,
        '["search_policy","remember_memory","transfer_to_human"]'::jsonb),
    ('order',      '订单与物流',                     1, 1,
        '["query_order_status","list_my_orders","modify_address","cancel_order","urge_shipment","query_logistics_trace"]'::jsonb),
    ('refund',     '退款',                           1, 1,
        '["query_refund_status","check_refund_eligibility","submit_refund_request","collect_refund_info"]'::jsonb),
    ('after_sale', '售后（退货 / 换货 / 价保 / 发票）', 1, 0,
        '["query_after_sale_status","submit_return_request","submit_exchange_request","check_price_protection","request_invoice"]'::jsonb),
    ('complaint',  '投诉工单',                       1, 0,
        '["file_complaint","query_complaint"]'::jsonb),
    ('member',     '会员与账号',                     1, 0,
        '["query_points","query_member_level","resolve_account_issue"]'::jsonb),
    ('product',    '售前导购',                       1, 0,
        '["query_product","recommend_products","check_stock","query_promotions"]'::jsonb)
ON CONFLICT (group_name) DO NOTHING;
