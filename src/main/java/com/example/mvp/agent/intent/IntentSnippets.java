package com.example.mvp.agent.intent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ★ 站 75：<b>意图 → 提示词片段</b>（该类诉求该怎么答）。
 *
 * <h3>它替代了什么</h3>
 * <p>系统提示词里原先<b>手写</b>了一段「诉求 → 工具名」映射
 * （「开票 / 开发票 / 要发票 → request_invoice」…）。
 * 那段有三个毛病：</p>
 * <ol>
 *   <li><b>会漂移</b>：工具改名/新增，提示词不会跟着变（工具面是自动生成的，提示词不是）；</li>
 *   <li><b>会不一致</b>：提示词点名的工具当轮未必可调 ⇒ 模型去调被框架拒
 *       （★ 这正是站 74 想解决的问题，但它把清单整个收窄反而更糟）；</li>
 *   <li><b>不分场景</b>：所有意图看到同一段规则，而「退款」与「投诉」的答复策略完全不同。</li>
 * </ol>
 * <p>⇒ 这一站改成：<b>按当轮意图取片段</b>，片段只点【该意图组内】的工具名
 * ⇒ 与工具面<b>同源</b>（意图 → 组 → 工具），一致性由构造保证，而不是靠人肉维护。</p>
 *
 * <h3>★ 对照 ragent</h3>
 * <p>ragent 的意图树节点带 {@code promptSnippet}（该意图的答题规则片段），
 * 与 {@code mcpToolId}（挂工具）、{@code requireConfirm}（人工确认）一起，
 * 构成「<b>一棵树四处生效</b>」。本类就是那个 {@code promptSnippet} 的最小实现。</p>
 *
 * <h3>⚠️ 纪律：片段里出现的工具名必须真的在该意图组里</h3>
 * <p>否则又会回到「提示词点名的工具当轮调不到」的老问题 ⇒
 * {@code IntentSnippetAlignmentTest} 把这条钉成断言。</p>
 */
public final class IntentSnippets {

    /**
     * 提示词里「本轮意图」段的<b>开始标记</b>。
     *
     * <p>⚠️ {@code MvpAgentFactory} 里生成占位段时用的是<b>字面量</b>（不是 import 本常量），
     * 目的是避免 {@code agent} 包与 {@code intent} 包互相依赖
     * （{@code IntentClassifier} 已经 import 了 {@code MvpGovernanceAssembler}）。
     * <b>两处字面量必须一致</b> ⇒ {@code IntentSnippetAlignmentTest} 盯着这件事。</p>
     */
    public static final String INTENT_SECTION_BEGIN = "【本轮意图】";

    /** 提示词里「本轮意图」段的<b>结束标记</b>。 */
    public static final String INTENT_SECTION_END = "【/本轮意图】";

    /** 意图 → 片段。 */
    private static final Map<String, String> SNIPPETS = new LinkedHashMap<>();

    /**
     * 降级时用的通用片段：<b>不点名任何工具</b>。
     *
     * <p>为什么不能点名：降级意味着「不知道用户要干什么」，
     * 而工具面此时是<b>规则路由</b>的结果（默认三组）⇒
     * 点名某个工具可能与当轮工具面不一致 ⇒ 只能给不点名的通用规则。</p>
     */
    public static final String GENERIC = """
            本轮未能确定用户诉求：涉及用户具体数据的问题，先用工具查真实数据再回答；
            需要办理的事项，找对应的登记入口工具登记申请单（本平台只登记、不执行）；
            无法确定时，用 transfer_to_human 转人工。""";

    static {
        SNIPPETS.put(IntentGroups.CONSULT, """
                本轮是【政策咨询】：只用 search_policy 查售后政策原文。
                查不到原文就如实说「知识库里查不到」，并建议转人工；不要凭印象转述规则、时效与金额。""");
        SNIPPETS.put(IntentGroups.ORDER, """
                本轮是【订单与物流】：先查真实数据再回答 ——
                list_my_orders（有哪些订单）、query_order_status（单笔状态与金额）、query_logistics_trace（快递轨迹）。
                要改地址 / 取消订单 / 催发货，用 modify_address / cancel_order / urge_shipment，
                调之前先确认用户的具体订单与诉求。""");
        SNIPPETS.put(IntentGroups.REFUND, """
                本轮是【退款】：
                1. ★ 缺订单号或退款原因时，【必须先调 collect_refund_info 收集】——
                   它会告诉你还缺哪一项、该怎么问，而且【收集进度会落库】；
                   ★ 不要自己凭空追问 —— 自己问的话进度不落库，用户下一轮会被重复问同样的问题。
                2. 收集齐了：check_refund_eligibility 判断资格，通过后 submit_refund_request 登记申请；
                   查进度用 query_refund_status。
                   ★ 若你判断不了资格条件或进度（规则记不清、结果互相矛盾），
                     可以把【这个具体的子问题】派给退款专家（consult_expert）判断，
                     拿到结论后由你统一答复用户 —— 专家只做只读判断，不会替你做动作。
                ★ 只登记申请单、不执行退款，不要承诺到账时间。""");
        SNIPPETS.put(IntentGroups.AFTER_SALE, """
                本轮是【售后】（退货 / 换货 / 价保 / 发票 / 售后进度）：
                登记入口分别是 submit_return_request / submit_exchange_request / check_price_protection / request_invoice，
                查进度用 query_after_sale_status。
                ★ 只登记申请单，最终是否通过由人工复核，不要替平台承诺结果。""");
        SNIPPETS.put(IntentGroups.COMPLAINT, """
                本轮是【投诉】：用 file_complaint 登记工单（写清诉求类型），用 query_complaint 查进度。
                登记成功只代表「已受理、待处理」，不要承诺处理时限与结果。""");
        SNIPPETS.put(IntentGroups.MEMBER, """
                本轮是【会员与账号】：query_points 查积分、query_member_level 查等级、
                resolve_account_issue 处理账号异常。
                查不到就说查不到，不要报具体数字；涉及账户安全的一律转人工。""");
        SNIPPETS.put(IntentGroups.PRODUCT, """
                本轮是【售前导购】：query_product 查商品、recommend_products 推同类、
                check_stock 查库存、query_promotions 查优惠。
                商品名、型号、价格、库存一律用工具返回的原文，不要凭印象编。""");
        SNIPPETS.put(IntentGroups.OTHER, """
                本轮是【与服务范围无关的问题】（天气、闲聊等）：不要调用任何业务工具。
                一句话说明本平台只处理订单、物流、退款、售后、投诉、会员与商品相关的问题，并建议转人工。""");
    }

    private IntentSnippets() {
    }

    /**
     * 取某个意图的片段。
     *
     * @param intent 意图；不认识（或为空）时返回 {@link #GENERIC}
     */
    public static String of(String intent) {
        if (intent == null) {
            return GENERIC;
        }
        String snippet = SNIPPETS.get(intent.trim().toLowerCase());
        return snippet == null ? GENERIC : snippet;
    }

    /** 全部有片段的意图（供测试遍历）。 */
    public static Iterable<String> intents() {
        return SNIPPETS.keySet();
    }
}
