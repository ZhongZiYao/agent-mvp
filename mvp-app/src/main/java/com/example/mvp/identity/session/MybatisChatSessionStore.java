package com.example.mvp.identity.session;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.identity.entity.ChatSessionDO;
import com.example.mvp.identity.mapper.ChatSessionMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * MyBatis-Plus 实现 —— <b>生产用</b>（{@code mvp.chat-log.store=jdbc}）。
 *
 * <p>会话列表的查询形状（走 {@code idx_user_update} 索引）：</p>
 * <pre>
 *   WHERE user_id = ? AND status &lt;&gt; 'CLOSED' ORDER BY update_time DESC LIMIT ?
 * </pre>
 */
public class MybatisChatSessionStore implements ChatSessionStore {

    private final ChatSessionMapper mapper;

    public MybatisChatSessionStore(ChatSessionMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<ChatSession> find(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        ChatSessionDO row = mapper.selectOne(new LambdaQueryWrapper<ChatSessionDO>()
                .eq(ChatSessionDO::getSessionId, sessionId));
        return Optional.ofNullable(row).map(MybatisChatSessionStore::toDomain);
    }

    @Override
    public ChatSession save(ChatSession session) {
        if (session == null || session.sessionId() == null || session.sessionId().isBlank()) {
            throw new IllegalArgumentException("会话号为空，无法保存会话");
        }
        ChatSessionDO existing = mapper.selectOne(new LambdaQueryWrapper<ChatSessionDO>()
                .eq(ChatSessionDO::getSessionId, session.sessionId()));

        if (existing == null) {
            ChatSessionDO row = toDO(session);
            mapper.insert(row);
            return toDomain(row);
        }

        // ⚠️ 归属以先到者为准 —— 不允许「换个 userId 把别人的会话认领过来」
        existing.setTitle(session.title());
        existing.setStatus(session.status());
        existing.setAgentName(session.agentName());
        existing.setUpdateTime(LocalDateTime.now());
        mapper.updateById(existing);
        return toDomain(existing);
    }

    @Override
    public List<ChatSession> listByUser(String userId, int limit) {
        if (userId == null || userId.isBlank()) {
            return List.of();
        }
        int cap = limit <= 0 ? 20 : Math.min(limit, 200);
        List<ChatSessionDO> rows = mapper.selectList(new LambdaQueryWrapper<ChatSessionDO>()
                .eq(ChatSessionDO::getUserId, userId)
                .ne(ChatSessionDO::getStatus, ChatSession.STATUS_CLOSED)
                .orderByDesc(ChatSessionDO::getUpdateTime)
                .last("LIMIT " + cap));   // ⚠️ cap 是 int 且已 clamp，不存在注入面
        return rows.stream().map(MybatisChatSessionStore::toDomain).toList();
    }

    @Override
    public void touch(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        ChatSessionDO patch = new ChatSessionDO();
        patch.setUpdateTime(LocalDateTime.now());
        // ⚠️ update_time 有触发器自动维护；这里显式写是为了 memory/jdbc 两种实现行为一致
        mapper.update(patch, new LambdaQueryWrapper<ChatSessionDO>()
                .eq(ChatSessionDO::getSessionId, sessionId));
    }

    @Override
    public boolean close(String sessionId, String userId) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()) {
            return false;
        }
        ChatSessionDO patch = new ChatSessionDO();
        patch.setStatus(ChatSession.STATUS_CLOSED);
        // 归属条件直接写进 where —— 不是自己的会话一条都改不到
        return mapper.update(patch, new LambdaQueryWrapper<ChatSessionDO>()
                .eq(ChatSessionDO::getSessionId, sessionId)
                .eq(ChatSessionDO::getUserId, userId)) > 0;
    }

    private static ChatSessionDO toDO(ChatSession session) {
        ChatSessionDO row = new ChatSessionDO();
        row.setSessionId(session.sessionId());
        row.setUserId(session.userId());
        row.setTitle(session.title());
        row.setChannel(session.channel() == null ? ChatSession.CHANNEL_WEB : session.channel());
        row.setStatus(session.status() == null ? ChatSession.STATUS_ACTIVE : session.status());
        row.setAgentName(session.agentName());
        row.setCreateTime(toLocal(session.createdAtMs()));
        row.setUpdateTime(toLocal(session.updatedAtMs()));
        return row;
    }

    private static ChatSession toDomain(ChatSessionDO row) {
        return new ChatSession(row.getSessionId(), row.getUserId(), row.getTitle(),
                row.getChannel(), row.getStatus(), row.getAgentName(),
                toMillis(row.getCreateTime()), toMillis(row.getUpdateTime()));
    }

    private static LocalDateTime toLocal(Long epochMs) {
        return epochMs == null
                ? LocalDateTime.now()
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault());
    }

    private static Long toMillis(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
