package com.example.mvp.identity.session;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.identity.entity.ChatMessageDO;
import com.example.mvp.identity.mapper.ChatMessageMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * MyBatis-Plus 实现 —— <b>生产用</b>（{@code mvp.chat-log.store=jdbc}）。
 *
 * <p><b>游标翻页的 SQL 形状</b>：</p>
 * <pre>
 *   WHERE session_id = ? AND id &lt; ? ORDER BY id DESC LIMIT ?
 * </pre>
 * <p>靠 {@code idx_session_cursor (session_id, id)} 索引支撑 ——
 * <b>走索引、不回表扫描</b>。返回前反转为升序，便于直接渲染。</p>
 */
public class MybatisChatMessageStore implements ChatMessageStore {

    private final ChatMessageMapper mapper;

    public MybatisChatMessageStore(ChatMessageMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ChatMessage append(ChatMessage message) {
        ChatMessageDO row = toDO(message);
        mapper.insert(row);
        // ★ insert 后 MyBatis-Plus 已回填自增主键 —— 它就是后续翻页的游标
        return message.withId(row.getId());
    }

    @Override
    public Optional<ChatMessage> findByMessageId(String messageId) {
        if (messageId == null || messageId.isBlank()) {
            return Optional.empty();
        }
        ChatMessageDO row = mapper.selectOne(new LambdaQueryWrapper<ChatMessageDO>()
                .eq(ChatMessageDO::getMessageId, messageId));
        return Optional.ofNullable(row).map(MybatisChatMessageStore::toDomain);
    }

    @Override
    public List<ChatMessage> findBySession(String sessionId, Long beforeId, int limit) {
        int cap = limit <= 0 ? 50 : Math.min(limit, 200);

        LambdaQueryWrapper<ChatMessageDO> query = new LambdaQueryWrapper<ChatMessageDO>()
                .eq(ChatMessageDO::getSessionId, sessionId)
                .orderByDesc(ChatMessageDO::getId)
                .last("LIMIT " + cap);   // ⚠️ cap 是 int 且已 clamp，不存在注入面

        if (beforeId != null) {
            // ★ 游标：只取比 beforeId 更早的
            query.lt(ChatMessageDO::getId, beforeId);
        }

        List<ChatMessageDO> rows = mapper.selectList(query);
        List<ChatMessage> out = new ArrayList<>(rows.size());
        for (ChatMessageDO row : rows) {
            out.add(toDomain(row));
        }
        // DB 是 id DESC 取的（最新在前），反转成升序便于直接渲染
        java.util.Collections.reverse(out);
        return List.copyOf(out);
    }

    @Override
    public boolean existsUserMessage(String sessionId, String userId) {
        if (sessionId == null || userId == null) {
            return false;
        }
        // ★ 精确判定：数据库里一次 COUNT，不再翻页找
        return mapper.selectCount(new LambdaQueryWrapper<ChatMessageDO>()
                .eq(ChatMessageDO::getSessionId, sessionId)
                .eq(ChatMessageDO::getUserId, userId)) > 0;
    }

    @Override
    public long countBySession(String sessionId) {
        return mapper.selectCount(new LambdaQueryWrapper<ChatMessageDO>()
                .eq(ChatMessageDO::getSessionId, sessionId));
    }

    /** 领域对象 → DO。 */
    private static ChatMessageDO toDO(ChatMessage message) {
        ChatMessageDO row = new ChatMessageDO();
        row.setMessageId(message.messageId());
        row.setSessionId(message.sessionId());
        row.setUserId(message.userId());
        row.setRole(message.role());
        row.setContent(message.content());
        row.setFinishReason(message.finishReason());
        // ★ 站 58：出处证据落这一列（只落库，不进答复正文）
        row.setAnswerEvidence(message.answerEvidence());
        row.setCreateTime(message.createdAtMs() == null
                ? LocalDateTime.now()
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(message.createdAtMs()), ZoneId.systemDefault()));
        return row;
    }

    /** DO → 领域对象。 */
    private static ChatMessage toDomain(ChatMessageDO row) {
        Long createdAtMs = row.getCreateTime() == null
                ? null
                : row.getCreateTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        return new ChatMessage(row.getId(), row.getMessageId(), row.getSessionId(),
                row.getUserId(), row.getRole(), row.getContent(),
                row.getFinishReason(), createdAtMs, row.getAnswerEvidence());
    }

    @Override
    public Long findLatestUserMessageId(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        ChatMessageDO row = mapper.selectOne(new LambdaQueryWrapper<ChatMessageDO>()
                .eq(ChatMessageDO::getUserId, userId)
                .eq(ChatMessageDO::getRole, ChatMessage.ROLE_USER)
                .orderByDesc(ChatMessageDO::getId)
                .last("LIMIT 1"));
        return row == null ? null : row.getId();
    }

    @Override
    public List<ChatMessage> findUserMessagesAfter(String userId, Long afterId, int limit) {
        if (userId == null || userId.isBlank()) {
            return List.of();
        }
        int cap = limit <= 0 ? 50 : Math.min(limit, 200);
        LambdaQueryWrapper<ChatMessageDO> query = new LambdaQueryWrapper<ChatMessageDO>()
                .eq(ChatMessageDO::getUserId, userId)
                .eq(ChatMessageDO::getRole, ChatMessage.ROLE_USER)
                .orderByAsc(ChatMessageDO::getId)
                .last("LIMIT " + cap);
        if (afterId != null) {
            query.gt(ChatMessageDO::getId, afterId);
        }
        List<ChatMessageDO> rows = mapper.selectList(query);
        List<ChatMessage> out = new ArrayList<>(rows.size());
        for (ChatMessageDO row : rows) {
            out.add(toDomain(row));
        }
        return List.copyOf(out);
    }

    @Override
    public List<ChatMessage> findRecentByUser(String userId, Long beforeId, int limit) {
        if (userId == null || userId.isBlank()) {
            return List.of();
        }
        int cap = limit <= 0 ? 50 : Math.min(limit, 200);
        LambdaQueryWrapper<ChatMessageDO> query = new LambdaQueryWrapper<ChatMessageDO>()
                .eq(ChatMessageDO::getUserId, userId)
                .in(ChatMessageDO::getRole, ChatMessage.ROLE_USER, ChatMessage.ROLE_ASSISTANT)
                .orderByDesc(ChatMessageDO::getId)
                .last("LIMIT " + cap);
        if (beforeId != null) {
            query.lt(ChatMessageDO::getId, beforeId);
        }
        List<ChatMessageDO> rows = mapper.selectList(query);
        List<ChatMessage> out = new ArrayList<>(rows.size());
        for (ChatMessageDO row : rows) {
            out.add(toDomain(row));
        }
        java.util.Collections.reverse(out);
        return List.copyOf(out);
    }
}
