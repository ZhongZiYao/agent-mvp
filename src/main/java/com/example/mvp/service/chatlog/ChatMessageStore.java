package com.example.mvp.service.chatlog;

import java.util.List;
import java.util.Optional;

/**
 * 聊天消息存储 SPI —— <b>持久化扩展点</b>。
 *
 * <p>形状照 customer_work 的 {@code ChatMessageStore}：
 * 默认 {@link InMemoryChatMessageStore}（进程内），
 * 生产按配置切到 {@link MybatisChatMessageStore}。</p>
 *
 * <h3>★ 游标翻页为什么用 {@code beforeId}</h3>
 * <p>「加载更多历史消息」如果用 {@code OFFSET}，在消息表变大后会越来越慢，
 * 而且<b>翻页期间有新消息插入会导致重复/漏读</b>。
 * 用自增主键做游标（{@code WHERE session_id = ? AND id < ? ORDER BY id DESC LIMIT ?}）
 * 是标准解法 —— <b>它只依赖 id 的单调性，不受插入影响</b>。</p>
 */
public interface ChatMessageStore {

    /**
     * 追加一条消息。
     *
     * @return 回填了自增主键的副本（<b>主键就是后续翻页的游标</b>）
     */
    ChatMessage append(ChatMessage message);

    /** 按业务消息号精确查询（幂等与归属校验用）。 */
    Optional<ChatMessage> findByMessageId(String messageId);

    /**
     * 查会话历史（游标翻页）。
     *
     * @param sessionId 会话号
     * @param beforeId  游标：只取 id 小于该值的更早消息；{@code null} 表示取最新一页
     * @param limit     本页最大条数
     * @return 按 id <b>升序</b>排列的该页消息（便于直接渲染）
     */
    List<ChatMessage> findBySession(String sessionId, Long beforeId, int limit);

    /** 会话的消息总数。 */
    long countBySession(String sessionId);
}
