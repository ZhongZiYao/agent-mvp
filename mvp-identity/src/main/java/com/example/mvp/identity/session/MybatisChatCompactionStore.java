package com.example.mvp.identity.session;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.identity.entity.ChatCompactionDO;
import com.example.mvp.identity.mapper.ChatCompactionMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * MyBatis-Plus 实现 —— <b>生产用</b>（{@code mvp.chat-log.store=jdbc}）。
 */
public class MybatisChatCompactionStore implements ChatCompactionStore {

    private final ChatCompactionMapper mapper;

    public MybatisChatCompactionStore(ChatCompactionMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void record(ChatCompaction compaction) {
        if (compaction == null || compaction.sessionId() == null) {
            return;
        }
        mapper.insert(toDO(compaction));
    }

    @Override
    public Optional<ChatCompaction> latest(String sessionId, String userId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        LambdaQueryWrapper<ChatCompactionDO> query = new LambdaQueryWrapper<ChatCompactionDO>()
                .eq(ChatCompactionDO::getSessionId, sessionId);
        if (userId != null) {
            query.eq(ChatCompactionDO::getUserId, userId);
        }
        List<ChatCompactionDO> rows = mapper.selectList(query
                .orderByDesc(ChatCompactionDO::getCreateTime)
                .last("LIMIT 1"));
        return rows.isEmpty() ? Optional.empty() : Optional.of(toDomain(rows.get(0)));
    }

    @Override
    public List<ChatCompaction> listBySession(String sessionId, String userId, int limit) {
        if (sessionId == null) {
            return List.of();
        }
        int cap = limit <= 0 ? 20 : Math.min(limit, 200);
        LambdaQueryWrapper<ChatCompactionDO> query = new LambdaQueryWrapper<ChatCompactionDO>()
                .eq(ChatCompactionDO::getSessionId, sessionId);
        if (userId != null) {
            query.eq(ChatCompactionDO::getUserId, userId);
        }
        List<ChatCompactionDO> rows = mapper.selectList(query
                .orderByDesc(ChatCompactionDO::getCreateTime)
                .last("LIMIT " + cap));
        return rows.stream().map(MybatisChatCompactionStore::toDomain).toList();
    }

    @Override
    public int countBySession(String sessionId) {
        if (sessionId == null) {
            return 0;
        }
        Long count = mapper.selectCount(new LambdaQueryWrapper<ChatCompactionDO>()
                .eq(ChatCompactionDO::getSessionId, sessionId));
        return count == null ? 0 : count.intValue();
    }

    private static ChatCompactionDO toDO(ChatCompaction c) {
        ChatCompactionDO row = new ChatCompactionDO();
        row.setSessionId(c.sessionId());
        row.setUserId(c.userId());
        row.setGeneration(c.generation());
        row.setSummary(c.summary());
        row.setMaterialMsgCount(c.materialMsgCount());
        row.setMaterialChars(c.materialChars());
        row.setSummaryChars(c.summaryChars());
        row.setContextCharsBefore(c.contextCharsBefore());
        row.setContextCharsAfter(c.contextCharsAfter());
        row.setCreateTime(c.createdAtMs() == null ? LocalDateTime.now()
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(c.createdAtMs()), ZoneId.systemDefault()));
        return row;
    }

    private static ChatCompaction toDomain(ChatCompactionDO row) {
        return new ChatCompaction(row.getSessionId(), row.getUserId(),
                row.getGeneration() == null ? 0 : row.getGeneration(), row.getSummary(),
                row.getMaterialMsgCount() == null ? 0 : row.getMaterialMsgCount(),
                row.getMaterialChars() == null ? 0 : row.getMaterialChars(),
                row.getSummaryChars() == null ? 0 : row.getSummaryChars(),
                row.getContextCharsBefore() == null ? 0 : row.getContextCharsBefore(),
                row.getContextCharsAfter() == null ? 0 : row.getContextCharsAfter(),
                row.getCreateTime() == null ? null
                        : row.getCreateTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
    }
}
