package com.example.mvp.agent.tool;

import io.agentscope.core.tool.Toolkit;

/**
 * 工具目录装配（站 50）。
 *
 * <p><b>为什么单独抽一个类</b>：工具面成本测试要量「目录全量」与「单轮有效」两个口径，
 * 如果测试自己拼一遍 Toolkit，<b>就会和工厂漂移</b>（工厂加了工具、测试没加 ⇒ 门禁测不到）。
 * 工厂与测试都走这一份注册代码。</p>
 */
public final class ToolCatalog {

    private ToolCatalog() {
    }

    /**
     * ★ 站 77：<b>派单工具的名字</b>。
     *
     * <p>⚠️ 为什么提成常量：主工厂注册它、意图片段提到它、对齐测试断言它
     * —— 三处若各写一份字面量，漂移了<b>没人会发现</b>
     * （★ 站77 的对齐测试就为此红过两次）。</p>
     */
    public static final String CONSULT_EXPERT_TOOL = "consult_expert";

    /**
     * ★ 站 77：<b>派单工具注册在哪个工具组</b>。
     *
     * <p>挂退款组 ⇒ 只有退款意图下它才在工具面里
     * ⇒ 「不要每轮都派」由工具面保证，而不是靠提示词叮嘱。</p>
     */
    public static final String CONSULT_EXPERT_GROUP = ToolGroups.REFUND;

    /**
     * 注册一套「无数据源」的工具（只用于测试量工具面）。
     *
     * <p>工具对象全传 null 服务 ⇒ 工具走降级路径，但<b>schema 照样生成</b> ——
     * 工具面成本量的是 schema，与有没有数据源无关。</p>
     */
    public static Toolkit registerAllForTest() {
        Toolkit toolkit = new Toolkit();
        registerAll(toolkit,
                new OrderTools(null),
                new LogisticsTools(null, null),
                new RefundTools(null, null, null),
                new RefundRequestTools(null, null),
                new RefundIntakeTools(null),
                new KnowledgeTools(null),
                null,
                new HandoffTools(null),
                new AfterSaleTools(null, null),
                new ComplaintTools(null),
                new MemberTools(null),
                new OrderActionTools(null),
                new ProductTools(null));
        return toolkit;
    }

    /**
     * 注册全部工具与工具组。
     *
     * @param toolkit         目标 Toolkit
     * @param orderTools      订单查询
     * @param logisticsTools  物流查询
     * @param refundTools     退款进度查询
     * @param refundRequestTools 退款资格校验 + 申请登记
     * @param refundIntakeTools  退款信息收集（多轮）
     * @param knowledgeTools  政策检索
     * @param memoryTools     长期记忆
     * @param handoffTools    转人工
     */
    public static void registerAll(Toolkit toolkit,
                                   OrderTools orderTools,
                                   LogisticsTools logisticsTools,
                                   RefundTools refundTools,
                                   RefundRequestTools refundRequestTools,
                                   RefundIntakeTools refundIntakeTools,
                                   KnowledgeTools knowledgeTools,
                                   RememberMemoryTool memoryTools,
                                   HandoffTools handoffTools,
                                   AfterSaleTools afterSaleTools,
                                   ComplaintTools complaintTools,
                                   MemberTools memberTools,
                                   OrderActionTools orderActionTools,
                                   ProductTools productTools) {

        toolkit.createToolGroup(ToolGroups.BASE, "基础能力：政策检索 / 长期记忆 / 转人工", true);
        toolkit.createToolGroup(ToolGroups.ORDER, "订单与物流：查询 / 改址 / 取消 / 催发货", true);
        toolkit.createToolGroup(ToolGroups.REFUND, "退款：资格校验 / 登记申请 / 查进度 / 信息收集", true);
        toolkit.createToolGroup(ToolGroups.AFTER_SALE, "售后：退货 / 换货 / 价保 / 发票", false);
        toolkit.createToolGroup(ToolGroups.COMPLAINT, "投诉工单：建单 / 查单", false);
        toolkit.createToolGroup(ToolGroups.MEMBER, "会员与账号：积分 / 等级 / 账户问题", false);
        toolkit.createToolGroup(ToolGroups.PRODUCT, "售前导购：商品 / 推荐 / 库存 / 优惠", false);

        if (orderTools != null) {
            toolkit.registration().tool(orderTools).group(ToolGroups.ORDER).apply();
        }
        if (logisticsTools != null) {
            toolkit.registration().tool(logisticsTools).group(ToolGroups.ORDER).apply();
        }
        if (refundTools != null) {
            toolkit.registration().tool(refundTools).group(ToolGroups.REFUND).apply();
        }
        if (refundRequestTools != null) {
            toolkit.registration().tool(refundRequestTools).group(ToolGroups.REFUND).apply();
        }
        if (refundIntakeTools != null) {
            toolkit.registration().tool(refundIntakeTools).group(ToolGroups.REFUND).apply();
        }
        if (knowledgeTools != null) {
            toolkit.registration().tool(knowledgeTools).group(ToolGroups.BASE).apply();
        }
        if (memoryTools != null) {
            toolkit.registration().tool(memoryTools).group(ToolGroups.BASE).apply();
        }
        if (handoffTools != null) {
            toolkit.registration().tool(handoffTools).group(ToolGroups.BASE).apply();
        }
        if (afterSaleTools != null) {
            toolkit.registration().tool(afterSaleTools).group(ToolGroups.AFTER_SALE).apply();
        }
        if (complaintTools != null) {
            toolkit.registration().tool(complaintTools).group(ToolGroups.COMPLAINT).apply();
        }
        if (memberTools != null) {
            toolkit.registration().tool(memberTools).group(ToolGroups.MEMBER).apply();
        }
        if (orderActionTools != null) {
            toolkit.registration().tool(orderActionTools).group(ToolGroups.ORDER).apply();
        }
        if (productTools != null) {
            toolkit.registration().tool(productTools).group(ToolGroups.PRODUCT).apply();
        }
        // 默认激活：基础组 + 订单 + 退款；其余组由 ToolScopeMiddleware 按本轮内容动态激活。
        toolkit.setActiveGroups(ToolGroups.DEFAULT_ACTIVE);
    }
}
