package com.example.mvp.agent.intent;

import com.example.mvp.agent.tool.ToolGroups;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 71：<b>意图 → 工具组</b> 的映射。
 *
 * <h3>为什么单独一层映射，而不是让模型直接输出工具组名</h3>
 * <p>模型直接输出工具组名，等于把「模型看到的组名」和「代码里的组名」绑在一起：
 * 改一个组名就要同时改提示词，而提示词与组名的漂移<b>不会报错</b>（模型照旧输出旧名字，
 * 映射查不到 → 静默落到空组 → 工具面被收窄到只剩基础组）。
 * 中间这层「意图」是<b>业务语汇</b>（退款 / 投诉 / 会员），组名是<b>实现细节</b>
 * （{@code ToolGroups.REFUND}），两者可以各自演进。</p>
 *
 * <h3>为什么 {@code consult} 映射到基础组而不是空</h3>
 * <p>「咨询」在客服语境里主要就是问政策 ⇒ 知识检索工具。
 * 而知识检索本来就在基础组里，所以 {@code consult} ⇒ 基础组。</p>
 *
 * <p>⚠️ 对照 customer_work：那边的 {@code expertsForIntent} 是「意图 → 专家 Agent」
 * 的纯函数，本类是同构的「意图 → 专家」在 agent-mvp 里的对应物 ——
 * 这边的专家就是<b>工具组</b>。差别是本项目的工具组是<b>目录全量、暴露按需</b>，
 * 所以「选专家」在这里等于「选暴露哪几组工具」。</p>
 */
public final class IntentGroups {

    /** 政策咨询（对应知识检索）。 */
    public static final String CONSULT = "consult";

    /** 订单与物流。 */
    public static final String ORDER = "order";

    /** 退款。 */
    public static final String REFUND = "refund";

    /** 售后（退货 / 换货 / 价保 / 发票）。 */
    public static final String AFTER_SALE = "after_sale";

    /** 投诉与工单。 */
    public static final String COMPLAINT = "complaint";

    /** 会员与账号。 */
    public static final String MEMBER = "member";

    /** 售前导购与商品。 */
    public static final String PRODUCT = "product";

    /** 以上都不是 / 分类未命中。 */
    public static final String OTHER = "other";

    /** 允许的意图全集 —— 提示词与单测都以它为准，避免两处各写一份清单。 */
    public static final List<String> ALL = List.of(
            CONSULT, ORDER, REFUND, AFTER_SALE, COMPLAINT, MEMBER, PRODUCT, OTHER);

    /** 意图 → 业务工具组（不含基础组）。 */
    private static final Map<String, List<String>> BUSINESS_GROUPS = Map.of(
            CONSULT, List.of(ToolGroups.BASE),
            ORDER, List.of(ToolGroups.ORDER),
            REFUND, List.of(ToolGroups.REFUND),
            AFTER_SALE, List.of(ToolGroups.AFTER_SALE),
            COMPLAINT, List.of(ToolGroups.COMPLAINT),
            MEMBER, List.of(ToolGroups.MEMBER),
            PRODUCT, List.of(ToolGroups.PRODUCT));

    private IntentGroups() {
    }

    /**
     * 意图是否是本项目承认的意图值。
     *
     * <p>模型可能回 {@code "退款"}、{@code "REFUND"}、{@code "refund "} 这类变体，
     * 这里统一按小写 + 去空白比对，<b>认不出来就当没命中</b>（落 other 兜底）。</p>
     */
    public static boolean isKnown(String intent) {
        return intent != null && ALL.contains(intent.trim().toLowerCase());
    }

    /**
     * 意图 → 业务工具组（不含基础组）。
     *
     * @return 业务组；未知意图或 {@code other} 返回空列表（调用方据此回落关键词规则）
     */
    public static List<String> businessGroupsOf(String intent) {
        if (intent == null) {
            return List.of();
        }
        return BUSINESS_GROUPS.getOrDefault(intent.trim().toLowerCase(), List.of());
    }

    /**
     * 意图 → 本轮应当暴露的工具组（含基础组）。
     *
     * <p><b>为什么基础组恒在最前</b>：基础组是知识检索 / 长期记忆 / 转人工 ——
     * 「查政策」「记住这个」「转人工」在任何一轮都可能是对的。
     * 关键词规则版一直这么做（{@code scopeOf} 无条件先加基础组），
     * 分类器版必须同口径，否则模型在「退款」这类意图下会<b>看不见转人工</b>
     * —— 用户说「我不退款了，我要人工」，模型手里没有转人工工具，只能继续闲聊。</p>
     *
     * @return 工具组；未知意图或 {@code other} 返回空列表（调用方据此回落关键词规则）
     */
    public static List<String> scopeOf(String intent) {
        List<String> business = businessGroupsOf(intent);
        if (business.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(business.size() + 1);
        // ⚠️ 基础组不重复：{@code consult} 本身就映射到基础组，
        //   无条件再插一次会得到 [base, base] —— 功能上无害（集合语义），
        //   但【日志与观测里会看到重复项】，站 72 的调用链对比会被噪声干扰。
        if (!business.contains(ToolGroups.BASE)) {
            out.add(ToolGroups.BASE);
        }
        out.addAll(business);
        return out;
    }
}
