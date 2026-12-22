package com.example.mvp.agent.intent;

/**
 * ★ 站 71：<b>意图分类器的结构化输出</b>。
 *
 * <h3>为什么必须是结构化输出</h3>
 * <p>分类结果要驱动「本轮暴露哪些工具组」这种<b>机器决策</b>。
 * 如果让模型回一句话，解析口径会飘 —— "用户想退款" / "退款" / "REFUND" / "应该是退款吧"
 * 都要靠正则去猜；猜错的那一次就是<b>该给工具时不给</b>（模型看不见退款工具，只能闲聊）。
 * 走框架的 {@code call(msg, Class, ctx)}，模型必须按 Schema 产出，
 * 解析不成就落 {@code other} 兜底 —— <b>口径由代码定，不由模型自由发挥</b>。</p>
 *
 * <h3>⚠️ 为什么只有两个字段（对照 customer_work）</h3>
 * <p>customer_work 的 {@code IntentResult} 有四个：intent / orderId / urgent / summary。
 * 本项目只保留两个：</p>
 * <ul>
 *   <li>{@code intent} —— 唯一有消费方的字段（决定工具组）；</li>
 *   <li>{@code summary} —— 一句话留痕，给站 72 的调用链观测用（不进答复正文）。</li>
 * </ul>
 * <p>{@code orderId} 与 {@code urgent} <b>没有消费方就不做</b>：
 * 没有消费方的字段只会变成「模型必须填、填了没人用」的噪声，
 * 还会把结构化输出的失败率抬上去（字段越多，模型填不全的概率越大）。</p>
 *
 * @param intent  意图分类，取值见 {@link IntentGroups#ALL}
 * @param summary 一句话概括用户诉求（只留痕，不进答复正文）
 */
public record IntentResult(
        String intent,
        String summary) {
}
