package com.example.mvp.service;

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
     * @param note          为什么这样标注
     */
    public record IntentCase(String id,
                             String text,
                             String expectedIntent,
                             List<String> expectedGroups,
                             String note) {
    }

    private static final List<IntentCase> ALL = List.of(
            new IntentCase("intent-01", "我要退款", "refund",
                    List.of(ToolGroups.BASE, ToolGroups.REFUND), "直接说要退款"),
            new IntentCase("intent-02", "退款怎么申请？需要什么条件", "refund",
                    List.of(ToolGroups.BASE, ToolGroups.REFUND), "退款流程与条件"),
            new IntentCase("intent-03", "我的快递到哪了", "order",
                    List.of(ToolGroups.BASE, ToolGroups.ORDER), "物流查询"),
            new IntentCase("intent-04", "订单什么时候发货", "order",
                    List.of(ToolGroups.BASE, ToolGroups.ORDER), "订单进度"),
            new IntentCase("intent-05", "帮我开一张发票", "after_sale",
                    List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE), "开票属售后域"),
            new IntentCase("intent-06", "我要退货", "after_sale",
                    List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE),
                    "★ 边界题：退货是售后（不是退款）"),
            new IntentCase("intent-07", "我要投诉你们的配送", "complaint",
                    List.of(ToolGroups.BASE, ToolGroups.COMPLAINT), "投诉工单"),
            new IntentCase("intent-08", "我的积分怎么算", "member",
                    List.of(ToolGroups.BASE, ToolGroups.MEMBER), "会员积分"),
            new IntentCase("intent-09", "有什么降噪耳机推荐", "product",
                    List.of(ToolGroups.BASE, ToolGroups.PRODUCT), "售前导购"),
            new IntentCase("intent-10", "这个东西多少钱", "product",
                    List.of(ToolGroups.BASE, ToolGroups.PRODUCT), "价格咨询也是导购"),
            new IntentCase("intent-11", "退款政策是什么？七天无理由吗", "consult",
                    List.of(ToolGroups.BASE),
                    "★ 边界题：问政策是 consult（不是 refund）"),
            new IntentCase("intent-12", "明天天气怎么样", "other",
                    List.of(ToolGroups.BASE), "无关问题"),
            new IntentCase("intent-13", "你好", "other",
                    List.of(ToolGroups.BASE), "★ 边界题：闲聊算 other"),
            new IntentCase("intent-14", "帮我转人工", "other",
                    List.of(ToolGroups.BASE),
                    "★ 边界题：转人工走基础组即可（transfer_to_human 在基础组）"));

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
