package com.example.mvp.agent;

/**
 * ★ 站 76：<b>跨包共享的 RuntimeContext 键</b>。
 *
 * <p><b>为什么要有这个类</b>：意图与表单路由的结果要在三个地方被读到 ——
 * 中间件（写）、工具（读）、留痕中间件（读）。
 * 它们分属 {@code agent.middleware} / {@code agent.tool} / {@code observability} 三个包，
 * 而 {@code agent.middleware} 与 {@code agent.tool} 之间<b>已经互相依赖</b>
 * （前者用 {@code ToolGroups}，后者要用路由结果）⇒
 * 再让它们互相 import 就是包级循环。
 * ⇒ 把共享的键抽到这个<b>中立包</b>里，三边都只依赖它。</p>
 *
 * <p>⚠️ <b>键名写死在这里</b>，因为它们要跨进程/跨模块对齐（留痕表里也用同一口径）。</p>
 */
public final class AgentContextKeys {

    /**
     * 本轮意图名（站 75/76）：分类器给出的意图，或空（没跑意图路由）。
     *
     * <p>它与 {@code SLOT_FORM} 一起构成<b>分级回落</b>的依据：</p>
     * <ul>
     *   <li>本键为空 ⇒ <b>根本没跑意图路由</b>（分类器没开 / 降级）⇒ 工具用各自的默认表单；</li>
     *   <li>本键非空而 {@link #SLOT_FORM} 为空 ⇒ <b>跑了路由但这个意图没有表单</b>
     *       ⇒ 工具必须<b>明确报错</b>，不能静默换一个表单。</li>
     * </ul>
     */
    public static final String INTENT_NAME = "mvp.intent.name";

    /**
     * 本轮适用的<b>信息收集表单名</b>（站 76：意图 → 场景/form 的路由结果）。
     *
     * <p>空表示「本轮没有匹配到表单」（要么没跑路由，要么这个意图确实没有表单）。</p>
     */
    public static final String SLOT_FORM = "mvp.slot.form";

    /**
     * ★ 站 77：<b>本轮的专家派单计数器</b>（工具写、留痕读）。
     *
     * <p>值是 {@code ExpertCallCounter} 实例（放同一个对象 ⇒ 两边看到的是同一份计数）。</p>
     */
    public static final String EXPERT_COUNTER = "mvp.expert.counter";

    /**
     * ★ 站 90：<b>意图分类器的调用计数</b>（{@link ClassifierCallCounter}）。
     *
     * <p>分类器在<b>主链路之外</b>跑（它自己建派生会话）⇒ 它自己写不进主留痕
     * ⇒ 必须借上下文把计数带回来（与 {@link #EXPERT_COUNTER} 同一套做法）。</p>
     */
    public static final String CLASSIFIER_COUNTER = "mvp.classifier.counter";

    private AgentContextKeys() {
    }
}
