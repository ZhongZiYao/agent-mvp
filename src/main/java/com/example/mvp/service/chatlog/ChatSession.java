package com.example.mvp.service.chatlog;

import java.time.Instant;

/**
 * 一个会话（领域对象）—— <b>站 11 阶段 B 接上 {@code cs_session} 表</b>。
 *
 * <p><b>与 {@code ChatMessageDO} 的区别同理</b>：本类是领域对象（业务层用），
 * DO 是表映射（MyBatis 用）。业务层不直接依赖 ORM 注解与表结构。</p>
 *
 * <h3>★ 关键设计：不预创建空会话</h3>
 * <p>会话行在<b>第一条用户消息到达时</b>才创建（参考 ragent：
 * 前端把「新的空对话窗口」表示成 {@code currentSessionId = null}，
 * 后端在第一条消息时生成会话号并落库）。
 * ⇒ 侧栏永远不会出现一堆「空会话」，前端重复点「新建对话」也不会产生垃圾数据。</p>
 *
 * @param sessionId   会话号（服务端生成，形如 {@code u-xxxx-yyyy}）
 * @param userId      归属用户（<b>归属判定的第一真相</b>，见 {@code ChatSessionService#ownsSession}）
 * @param title       会话标题（默认取首条用户消息的截断；可切模型生成）
 * @param channel     渠道：web / ws
 * @param status      ACTIVE / CLOSED
 * @param agentName   本轮使用的 Agent 名
 * @param createdAtMs 创建时间戳
 * @param updatedAtMs 最近活跃时间戳（会话列表按它倒序）
 */
public record ChatSession(
        String sessionId,
        String userId,
        String title,
        String channel,
        String status,
        String agentName,
        Long createdAtMs,
        Long updatedAtMs) {

    /** 状态：进行中。 */
    public static final String STATUS_ACTIVE = "ACTIVE";

    /** 状态：已关闭（软删）。 */
    public static final String STATUS_CLOSED = "CLOSED";

    /** 默认渠道。 */
    public static final String CHANNEL_WEB = "web";

    /** 标题兜底：首条消息为空时用这个。 */
    public static final String DEFAULT_TITLE = "新对话";

    /** 新建一个会话（未落库）。 */
    public static ChatSession open(String sessionId, String userId, String title) {
        long now = Instant.now().toEpochMilli();
        return new ChatSession(sessionId, userId,
                title == null || title.isBlank() ? DEFAULT_TITLE : title,
                CHANNEL_WEB, STATUS_ACTIVE, null, now, now);
    }

    /** 换标题。 */
    public ChatSession withTitle(String newTitle) {
        return new ChatSession(sessionId, userId,
                newTitle == null || newTitle.isBlank() ? DEFAULT_TITLE : newTitle,
                channel, status, agentName, createdAtMs, updatedAtMs);
    }

    /** 关闭（软删）。 */
    public ChatSession closed() {
        return new ChatSession(sessionId, userId, title, channel, STATUS_CLOSED,
                agentName, createdAtMs, Instant.now().toEpochMilli());
    }

    /** 是否已关闭。 */
    public boolean isClosed() {
        return STATUS_CLOSED.equals(status);
    }
}
