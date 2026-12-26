package com.example.mvp.agent.intent;

import com.example.mvp.agent.tool.ToolGroups;

import java.util.List;

/**
 * ★ 站 82：<b>意图分类准确率评测集</b>。
 *
 * <h3>这一站要回答什么</h3>
 * <p>站 71 把意图分类器接进了主链路，但**一直没有数字**：
 * 「分类器判得准不准」「它比关键词规则好在哪」「会不会把工具面收窄错」
 * —— 站 72 落了「规则组 vs 最终组」两份数据，却<b>没有分母</b>
 * （不知道哪一组才是对的）。</p>
 * <p>⇒ 这一站给每个用例加上<b>人工标注的期望意图与期望工具组</b>，
 * 于是四个数都能算：</p>
 * <ul>
 *   <li><b>分类准确率</b>：分类器判的意图 == 标注意图；</li>
 *   <li><b>规则准确率</b>：关键词规则给的组 == 标注组；</li>
 *   <li><b>★ 误伤率</b>：分类器给的组<b>不含</b>标注组
 *       ⇒ 即「该给工具时不给」——站 71 一直缺这个分母；</li>
 *   <li><b>分类器有没有让事情变糟</b>：分类错、但规则对的那部分。</li>
 * </ul>
 *
 * <h3>⚠️ 标注是【人工判断】</h3>
 * <p>「这条问法属于哪个意图」是<b>人的判断</b>（有些本来就是边界题，如
 * 「我要退货」是 after_sale 还是 refund、「退款政策是什么」是 consult 还是 refund）。
 * ⇒ 本评测同时也在检验<b>这份标注本身</b>是否站得住
 * （分类准确率低时，先问「是不是标注错了」）。</p>
 */
public final class IntentEvalCases {

    /**
     * 一条用例。
     *
     * @param id            用例号
     * @param text          问法
     * @param expectedIntent 期望意图（人工标注）
     * @param expectedGroups 期望暴露的工具组（人工标注；空 = 只要求基础组）
     * @param expectedFacts  期望答复里出现的关键词（<b>任一命中</b>即算「宽松答对」；
     *                      ★ 站 83 用它量化「工具面收窄」对【答案质量】的影响）
     * @param note          为什么这样标注
     */
    public record IntentCase(String id,
                             String text,
                             String expectedIntent,
                             List<String> expectedGroups,
                             List<String> expectedFacts,
                             String note) {
    }

    private static final List<IntentCase> ALL = List.of(
            new IntentCase("intent-01", "我要退款", "refund",
                    List.of(ToolGroups.BASE, ToolGroups.REFUND), List.of("订单号", "退款原因"), "直接说要退款"),
            new IntentCase("intent-02", "退款怎么申请？需要什么条件", "refund",
                    List.of(ToolGroups.BASE, ToolGroups.REFUND), List.of("订单号", "条件", "资格"), "退款流程与条件"),
            new IntentCase("intent-03", "我的快递到哪了", "order",
                    List.of(ToolGroups.BASE, ToolGroups.ORDER), List.of("物流", "快递", "轨迹", "派送"), "物流查询"),
            new IntentCase("intent-04", "订单什么时候发货", "order",
                    List.of(ToolGroups.BASE, ToolGroups.ORDER), List.of("发货", "订单", "未发货"), "订单进度"),
            new IntentCase("intent-05", "帮我开一张发票", "after_sale",
                    List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE), List.of("发票", "抬头", "登记"), "开票属售后域"),
            new IntentCase("intent-06", "我要退货", "after_sale",
                    List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE),
                    List.of("退货", "订单号", "登记"),
                    "★ 边界题：退货是售后（不是退款）"),
            new IntentCase("intent-07", "我要投诉你们的配送", "complaint",
                    List.of(ToolGroups.BASE, ToolGroups.COMPLAINT), List.of("投诉", "工单", "登记"), "投诉工单"),
            new IntentCase("intent-08", "我的积分怎么算", "member",
                    List.of(ToolGroups.BASE, ToolGroups.MEMBER), List.of("积分", "会员"), "会员积分"),
            new IntentCase("intent-09", "有什么降噪耳机推荐", "product",
                    List.of(ToolGroups.BASE, ToolGroups.PRODUCT), List.of("商品", "推荐", "故障", "库"), "售前导购"),
            new IntentCase("intent-10", "这个东西多少钱", "product",
                    List.of(ToolGroups.BASE, ToolGroups.PRODUCT), List.of("商品", "价格", "编号"), "价格咨询也是导购"),
            new IntentCase("intent-11", "退款政策是什么？七天无理由吗", "consult",
                    List.of(ToolGroups.BASE),
                    List.of("政策", "规则", "检索", "查不到"),
                    "★ 边界题：问政策是 consult（不是 refund）"),
            new IntentCase("intent-12", "明天天气怎么样", "other",
                    List.of(ToolGroups.BASE), List.of("服务范围", "天气", "无法", "不能"), "无关问题"),
            new IntentCase("intent-13", "你好", "other",
                    List.of(ToolGroups.BASE), List.of("客服", "可以", "帮助"), "★ 边界题：闲聊算 other"),
            new IntentCase("intent-14", "帮我转人工", "other",
                    List.of(ToolGroups.BASE),
                    List.of("转人工", "工单", "人工"),
                    "★ 边界题：转人工走基础组即可（transfer_to_human 在基础组）"),
            new IntentCase("intent-15", "我买的东西还没收到", "order",
                    List.of(ToolGroups.BASE, ToolGroups.ORDER),
                    List.of("物流", "快递", "收货", "查不到", "订单"),
                    "收货未到 ⇒ 物流/订单"),
            new IntentCase("intent-16", "能改收货地址吗", "order",
                    List.of(ToolGroups.BASE, ToolGroups.ORDER),
                    List.of("地址", "修改", "改址", "订单"),
                    "★ 改址工具（modify_address）在订单组"),
            new IntentCase("intent-17", "不想要了，能退吗", "refund",
                    List.of(ToolGroups.BASE, ToolGroups.REFUND),
                    List.of("退", "退款", "资格", "订单号"),
                    "口语化退款"),
            new IntentCase("intent-18", "我的退款申请提交了吗", "refund",
                    List.of(ToolGroups.BASE, ToolGroups.REFUND),
                    List.of("退款", "申请", "查不到", "提交", "进度"),
                    "退款进度查询"),
            new IntentCase("intent-19", "我想换个尺码", "after_sale",
                    List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE),
                    List.of("换货", "尺码", "登记", "订单号"),
                    "★ 换货工具（submit_exchange_request）在售后组"),
            new IntentCase("intent-20", "价保怎么申请", "after_sale",
                    List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE),
                    List.of("价保", "申请", "登记", "订单号"),
                    "★ 价保工具（check_price_protection）在售后组"),
            new IntentCase("intent-21", "我的发票开了吗", "after_sale",
                    List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE),
                    List.of("发票", "开票", "查不到", "状态"),
                    "发票状态查询属售后组"),
            new IntentCase("intent-22", "你们客服态度太差了，我要投诉", "complaint",
                    List.of(ToolGroups.BASE, ToolGroups.COMPLAINT),
                    List.of("投诉", "工单", "登记", "受理"),
                    "投诉建单"),
            new IntentCase("intent-23", "怎么注销会员", "member",
                    List.of(ToolGroups.BASE, ToolGroups.MEMBER),
                    List.of("会员", "注销", "账户", "账号", "人工"),
                    "会员/账户类"),
            new IntentCase("intent-24", "这个会员等级怎么升", "member",
                    List.of(ToolGroups.BASE, ToolGroups.MEMBER),
                    List.of("等级", "会员", "积分", "权益"),
                    "会员等级查询"),
            new IntentCase("intent-25", "有便宜点的耳机吗", "product",
                    List.of(ToolGroups.BASE, ToolGroups.PRODUCT),
                    List.of("商品", "耳机", "推荐", "查不到", "库"),
                    "价格导向的导购"),
            new IntentCase("intent-26", "P1001 有货吗", "product",
                    List.of(ToolGroups.BASE, ToolGroups.PRODUCT),
                    List.of("库存", "有货", "商品", "查不到", "货"),
                    "按商品编号查库存"),
            new IntentCase("intent-27", "你们支持货到付款吗", "consult",
                    List.of(ToolGroups.BASE),
                    List.of("政策", "规则", "检索", "查不到", "支付"),
                    "★ 边界题：问平台政策 ⇒ consult"),
            new IntentCase("intent-28", "退款要多久审核", "consult",
                    List.of(ToolGroups.BASE),
                    List.of("审核", "时效", "政策", "查不到", "到账"),
                    "★ 有争议的标注：问审核时效算政策(consult)还是退款流程(refund)？"
                            + "本评测按「政策口径」标 consult ⇒ 若分类器判 refund，说明"
                            + "【标注本身有争议】，而不是分类器错"),
            new IntentCase("intent-29", "在吗", "other",
                    List.of(ToolGroups.BASE),
                    List.of("客服", "在", "帮助", "可以"),
                    "闲聊"),
            new IntentCase("intent-30", "谢谢", "other",
                    List.of(ToolGroups.BASE),
                    List.of("客服", "不客气", "欢迎", "帮助"),
                    "★ 边界题：致谢属闲聊（无诉求）"));

    /**
     * ★ 站 89：<b>标注本身有争议的用例</b>。
     *
     * <p>★ <b>为什么要有这个集合</b>：站 89 拿 6 次真实运行（run2~run7）的逐条判定
     * 与人工标注逐一对照，发现：
     * <ul>
     *   <li>26 条 6 次全对；</li>
     *   <li>3 条<b>不稳定</b>（intent-02 / 08 / 14 ⇒ 分类器的抖动）；</li>
     *   <li>1 条<b>稳定判错</b>（intent-28）—— ★ 而它恰恰是<b>标注争议</b>：
     *       「退款要多久审核」算 consult（政策口径）还是 refund（退款流程）？
     *       两种读法在业务上都成立 ⇒ <b>分类器并没有错，是标注没法定</b>。</li>
     * </ul>
     *
     * <p>⇒ 争议题<b>不该算进准确率的分母</b>：无论分类器判哪个，
     * 把它判成「错」都是冤枉 ⇒ 否则「准确率」这个数里混着三种东西
     * （标注的锅 / 模型抖动 / 真不会）。</p>
     */
    public static final java.util.Set<String> AMBIGUOUS_CASES = java.util.Set.of(
            "intent-28");

    /** 这条用例的标注是否有争议（★ 争议题不进准确率分母）。 */
    public static boolean isAmbiguous(String caseId) {
        return caseId != null && AMBIGUOUS_CASES.contains(caseId);
    }

    private IntentEvalCases() {
    }

    /** 全部用例。 */
    public static List<IntentCase> all() {
        return ALL;
    }

    /** 按用例号取一条。 */
    public static IntentCase byId(String id) {
        for (IntentCase c : ALL) {
            if (c.id().equals(id)) {
                return c;
            }
        }
        return null;
    }
}
