package com.example.mvp.agent.memory;

import com.example.mvp.identity.session.MemoryLearningPort;

/**
 * ★ 模块化重构：<b>记忆学习端口的 agent 侧实现</b>。
 *
 * <p>★ 为什么不直接让 {@link LongTermMemoryLearner} 实现端口：
 * 端口的 {@code learn} 返回 {@code void}（会话服务不需要学习结果），
 * 而学习器返回 {@code LongTermMemoryOutcome} ⇒ 返回类型不协变 ⇒ 不能直接实现。
 * ⇒ 用一个薄适配器把「返回值」这一层差异吃掉。</p>
 */
public class LearningTrigger implements MemoryLearningPort {

    /** 真正的学习器（agent 模块内实现）。 */
    private final LongTermMemoryLearner learner;

    public LearningTrigger(LongTermMemoryLearner learner) {
        this.learner = learner;
    }

    @Override
    public void ensureCursor(String userId) {
        learner.ensureCursor(userId);
    }

    @Override
    public void learn(String userId) {
        learner.learn(userId);
    }
}
