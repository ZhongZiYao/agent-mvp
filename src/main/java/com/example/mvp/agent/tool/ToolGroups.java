package com.example.mvp.agent.tool;

import java.util.List;

/**
 * 工具分组（站 50）。
 *
 * <p><b>为什么分组</b>：工具面成本落在<b>每一轮对话的每一次模型调用</b>上。
 * 工具目录从 6 个涨到 20+ 个之后，如果每轮全量暴露，
 * 工具 schema 就会吃掉大半个上下文预算（生产级客服系统在 24 工具时是 54%）。
 *
 * <p>解法不是「少做工具」，而是<b>目录全量、暴露按需</b>：
 * 所有工具都注册进目录（模型知道能做什么），
 * 但每轮只把当前相关的<b>组</b>暴露给模型（工具面可控）。
 * 这与生产级客服系统的 {@code ToolRegistrar} + {@code JevToolScopeMiddleware} 同构。</p>
 */
public final class ToolGroups {

    /** 始终激活的基础组：知识检索、长期记忆、转人工（任何一轮都可能需要）。 */
    public static final String BASE = "base";

    /** 订单与物流：查询 / 改址 / 取消 / 催发货。 */
    public static final String ORDER = "order";

    /** 退款：资格校验 / 登记申请 / 查进度 / 信息收集。 */
    public static final String REFUND = "refund";

    /** 售后：退货 / 换货 / 价保 / 发票。 */
    public static final String AFTER_SALE = "after_sale";

    /** 投诉工单。 */
    public static final String COMPLAINT = "complaint";

    /** 会员与账号：积分 / 等级 / 账户问题。 */
    public static final String MEMBER = "member";

    /** 售前导购：商品 / 推荐 / 库存 / 优惠。 */
    public static final String PRODUCT = "product";

    /** 默认激活组：先覆盖最常发生的两类，其余按需激活。 */
    public static final List<String> DEFAULT_ACTIVE = List.of(BASE, ORDER, REFUND);

    /**
     * ★ 站 105：<b>全部工具分组</b>（管理台总览用；★ 默认激活的只有上面那几个）。
     */
    public static final List<String> ALL = List.of(
            BASE, ORDER, REFUND, AFTER_SALE, COMPLAINT, MEMBER, PRODUCT);

    private ToolGroups() {
    }
}
