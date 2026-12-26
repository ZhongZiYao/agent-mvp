package com.example.mvp.agent.intent;

import java.util.List;

/**
 * ★ 站 71：<b>一次意图识别的结果</b>（含「这条路走没走通」）。
 *
 * <h3>为什么结果里要带 source，而不是只返回意图</h3>
 * <p>因为调用方（{@code ToolScopeMiddleware}）需要区分三件事：</p>
 * <ol>
 *   <li>分类器给了个明确意图 ⇒ 用它（<b>分类器为准</b>）；</li>
 *   <li>分类器没命中 / 报错了 ⇒ <b>回落关键词规则</b>（不能因此比改造前更差）；</li>
 *   <li>分类器压根没装配（开关关）⇒ 也是回落规则。</li>
 * </ol>
 * <p>只返回意图字符串的话，第 2、3 种情况会被误当成「分类器说 other」，
 * 而 {@code other} 与「没跑成」在治理上必须分开：前者是模型的判断，后者是我们的故障。</p>
 *
 * @param intent  意图值；未命中时为 {@link IntentGroups#OTHER}
 * @param groups  本轮应暴露的工具组；空列表表示「没有可用结论，走规则」
 * @param source  这条结果从哪来
 * @param reason  降级原因（source=FALLBACK 时有值，便于日志与站 72 的观测）
 */
public record IntentClassification(
        String intent,
        List<String> groups,
        Source source,
        String reason) {

    /** 结果来源。 */
    public enum Source {
        /** 分类器给出了明确意图。 */
        CLASSIFIER,
        /** 没跑成 / 没命中 / 未装配 ⇒ 回落关键词规则。 */
        FALLBACK
    }

    /** 分类器给出的明确意图。 */
    public static IntentClassification classified(String intent, List<String> groups) {
        return new IntentClassification(intent, List.copyOf(groups), Source.CLASSIFIER, null);
    }

    /** 降级结果：没有可用结论。 */
    public static IntentClassification fallback(String reason) {
        return new IntentClassification(IntentGroups.OTHER, List.of(), Source.FALLBACK, reason);
    }

    /** 这条结果是否可以直接用作工具组（不做回落）。 */
    public boolean usable() {
        return source == Source.CLASSIFIER && !groups.isEmpty();
    }
}
