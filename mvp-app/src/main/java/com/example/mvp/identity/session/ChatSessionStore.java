package com.example.mvp.identity.session;

import java.util.List;
import java.util.Optional;

/**
 * 会话存储 SPI —— <b>站 11 阶段 B</b>。
 *
 * <p>形状与 {@link ChatMessageStore} 一致：<b>memory（默认，零依赖）/ jdbc（生产）</b> 两个实现，
 * 由 {@code ChatConfig} 按 {@code mvp.chat-log.store} 选型。
 * 「不装数据库也能跑起来」这条便利因此在会话维度同样成立 ——
 * 默认形态下会话列表照样能用（进程内），只是重启不保留。</p>
 *
 * <h3>★ 归属判定的第一真相在这里</h3>
 * <p>{@link #find} 返回的 {@code userId} 是会话归属的<b>权威值</b>：
 * 只要会话行存在，归属就以它为准，<b>哪怕这个会话一条消息都没有</b> ——
 * 否则「空会话谁都能认领」就是一个越权洞。</p>
 */
public interface ChatSessionStore {

    /** 按会话号精确查。 */
    Optional<ChatSession> find(String sessionId);

    /**
     * 幂等保存：不存在则插入，存在则更新（标题 / 状态 / 活跃时间）。
     *
     * <p>实现要按 {@code sessionId} 判重 —— 同一会话并发首条消息时，
     * 外层已由会话串行锁（{@code ChatSessionService#open}）串行化，
     * 但实现仍不应假设「一定不会撞」。</p>
     */
    ChatSession save(ChatSession session);

    /** 该用户的会话列表（按最近活跃倒序）。 */
    List<ChatSession> listByUser(String userId, int limit);

    /** 只更新活跃时间 —— 每条消息都会调（会话列表靠它排序）。 */
    void touch(String sessionId);

    /**
     * 关闭会话（软删：status = CLOSED）。
     *
     * @return 是否真的关掉了（会话不存在或不属于该用户时返回 false）
     */
    boolean close(String sessionId, String userId);
}
