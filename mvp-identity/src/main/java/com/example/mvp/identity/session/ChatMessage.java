package com.example.mvp.identity.session;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 一条聊天消息（领域对象）。
 *
 * <p><b>与 {@code ChatMessageDO} 的区别</b>：本类是<b>领域对象</b>（业务层用），
 * DO 是<b>表映射</b>（MyBatis 用）。分开是为了让业务层不直接依赖 ORM 注解与表结构
 * —— 换存储实现时业务代码不动。</p>
 *
 * @param id           自增主键（<b>同时是历史翻页的游标</b>；未落库时为 null）
 * @param messageId    业务消息号（幂等 / 归属校验）
 * @param sessionId    会话号
 * @param userId       用户标识
 * @param role         USER / ASSISTANT
 * @param content      正文（<b>出站已脱敏</b>）
 * @param finishReason 结束原因（框架写进消息元数据；用户消息为 null）
 * @param createdAtMs  创建时间戳
 * @param answerEvidence ★ 站 58：本轮答复的<b>出处证据</b>（JSON）；<b>只落库，不进答复正文</b>
 */
public record ChatMessage(
        Long id,
        String messageId,
        String sessionId,
        String userId,
        String role,
        String content,
        String finishReason,
        Long createdAtMs,
        String answerEvidence) {

    /**
     * ★ 站 58：<b>旧签名保留</b> —— 加一个分量会让所有 {@code new ChatMessage(...)} 调用点编译不过，
     * 而这一列对绝大多数调用点是无意义的。
     */
    public ChatMessage(Long id, String messageId, String sessionId, String userId,
                       String role, String content, String finishReason, Long createdAtMs) {
        this(id, messageId, sessionId, userId, role, content, finishReason, createdAtMs, null);
    }

    /** 角色：用户。 */
    public static final String ROLE_USER = "USER";

    /** 角色：助手。 */
    public static final String ROLE_ASSISTANT = "ASSISTANT";

    /** 新建一条未落库的用户消息。 */
    public static ChatMessage user(String sessionId, String userId, String content) {
        return new ChatMessage(null, newMessageId(), sessionId, userId,
                ROLE_USER, content, null, Instant.now().toEpochMilli());
    }

    /** 新建一条未落库的助手消息。 */
    public static ChatMessage assistant(String sessionId, String userId,
                                        String content, String finishReason) {
        return assistant(sessionId, userId, content, finishReason, null);
    }

    /** 新建一条未落库的助手消息（带出处证据 —— ★ 站 58）。 */
    public static ChatMessage assistant(String sessionId, String userId,
                                        String content, String finishReason, String answerEvidence) {
        return new ChatMessage(null, newMessageId(), sessionId, userId,
                ROLE_ASSISTANT, content, finishReason, Instant.now().toEpochMilli(), answerEvidence);
    }

    /** 回填主键（落库后）。 */
    public ChatMessage withId(Long newId) {
        return new ChatMessage(newId, messageId, sessionId, userId,
                role, content, finishReason, createdAtMs, answerEvidence);
    }

    /** 业务消息号：时间戳 + 随机后缀，天然有序且不重复。 */
    private static String newMessageId() {
        return "m" + Instant.now().toEpochMilli()
                + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    /** 常用查询结果的不可变包装（避免调用方改到内部集合）。 */
    public static List<ChatMessage> copyOf(List<ChatMessage> messages) {
        return messages == null ? List.of() : List.copyOf(messages);
    }
}
