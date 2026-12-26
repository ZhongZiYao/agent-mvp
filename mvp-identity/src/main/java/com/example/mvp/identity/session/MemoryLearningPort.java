package com.example.mvp.identity.session;

/**
 * ★ 模块化重构：<b>长期记忆学习的端口</b>（定义在【使用方】identity）。
 *
 * <h3>为什么要有它</h3>
 * <p>会话服务（identity）要在「消息落库后」触发长期记忆学习，而学习器在 agent 模块。
 * 直接依赖就是 {@code identity → agent}，而 agent 又依赖 identity（记忆要读会话消息）
 * ⇒ <b>模块成环</b>。</p>
 * <p>⇒ 端口定义在使用方（identity），实现在 agent（{@code LearningTrigger}）⇒
 * 依赖方向变成 agent → identity，与全序一致。</p>
 *
 * <h3>为什么是 void</h3>
 * <p>学习结果（{@code LongTermMemoryOutcome}）是 agent 侧的概念，
 * 会话服务不需要知道 ⇒ 端口只暴露「做两件事」：建游标、后台学习。</p>
 */
public interface MemoryLearningPort {

    /**
     * 入口建游标（消息落库之前必须存在，否则第一次学习拿不到边界）。
     */
    void ensureCursor(String userId);

    /**
     * 后台学习（不在用户的响应路径上）。
     */
    void learn(String userId);
}
