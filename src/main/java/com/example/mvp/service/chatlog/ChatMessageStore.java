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

    /**
     * ★ 站 11：这个会话里有没有该用户的消息 —— <b>归属判定的唯一依据</b>。
     *
     * <p>刻意做成精确查询（数据库里 {@code EXISTS / COUNT}），
     * 而不是「翻最近 N 条找一找」：后者在长会话里会误判
     * （自己的消息都在更早的位置时返回 false），而归属判定一旦有假阴性，
     * 用户会「自己的会话打不开」；有假阳性就是越权。
     *
     * @param sessionId 会话号
     * @param userId    用户标识
     * @return 该会话里存在属于该用户的消息
     */
    boolean existsUserMessage(String sessionId, String userId);

    /**
     * ★ 站 32 阶段六：<b>某个用户最新一条用户消息的 id</b> —— 「当前水位」。
     *
     * <p>用途：<b>清空全部记忆</b>时要把游标推进到这里，
     * 让「正在飞行的后台抽取」提交时 CAS 失败 ⇒ 它那批不会把记忆写回来。</p>
     *
     * @return 最新一条用户消息的自增 id；没有消息时返回 null
     */
    Long findLatestUserMessageId(String userId);

    /**
     * ★ 站 32 阶段二：<b>某个用户游标之后的发言</b> —— 长期记忆后台学习的素材。
     *
     * <p>只取 {@code USER} 角色：长期记忆记的是「用户说过的事实」，
     * 助手的话是产品的输出，不是用户的事实。</p>
     *
     * @param userId  用户
     * @param afterId 游标：只取 id 严格大于它的（null = 从头取）
     * @param limit   最多取几条
     * @return 按 id <b>升序</b>排列
     */
    List<ChatMessage> findUserMessagesAfter(String userId, Long afterId, int limit);

    /**
     * ★ 站 32 阶段二：<b>某个用户最近的往来消息</b>（USER + ASSISTANT）—— 裁决时的背景。
     *
     * <p>为什么要有背景：只给「这批新说的话」，模型无从判断
     * 「他说的是这次的临时要求，还是一贯的偏好」⇒ 需要看到前文。</p>
     *
     * @param beforeId 只取 id 严格小于它的（null = 取最新）
     * @param limit    最多取几条
     * @return 按 id <b>升序</b>排列
     */
    List<ChatMessage> findRecentByUser(String userId, Long beforeId, int limit);
}
