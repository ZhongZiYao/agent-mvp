package com.example.mvp.agent.slot;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.agent.entity.SlotFillingProgressDO;
import com.example.mvp.agent.mapper.SlotFillingProgressMapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.exception.ServiceException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;

/**
 * 槽位进度落库实现（站 50）。
 *
 * <p>读写都按 {@code progress_key + user_id} 过滤 —— 与 {@code OrderService} /
 * {@code RefundService} 同一数据范围口径（站 11：没有这一行就是水平越权）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class MybatisSlotFillingStore implements SlotFillingStore {

    private final SlotFillingProgressMapper mapper;
    private final ObjectMapper objectMapper;

    @Autowired
    public MybatisSlotFillingStore(SlotFillingProgressMapper mapper, ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public SlotFillingService.Progress find(String key, String userId) {
        if (key == null || key.isBlank() || userId == null || userId.isBlank()) {
            return null;
        }
        SlotFillingProgressDO row = mapper.selectOne(new LambdaQueryWrapper<SlotFillingProgressDO>()
                .eq(SlotFillingProgressDO::getProgressKey, key)
                .eq(SlotFillingProgressDO::getUserId, userId));
        if (row == null) {
            return null;
        }
        SlotFillingService.Progress progress = new SlotFillingService.Progress();
        progress.mutable().putAll(fromJson(row.getCollected()));
        progress.asking(row.getAsking());
        return progress;
    }

    @Override
    public void save(String key, String userId, String sessionId, String formName,
                     SlotFillingService.Progress progress) {
        SlotFillingProgressDO row = mapper.selectOne(new LambdaQueryWrapper<SlotFillingProgressDO>()
                .eq(SlotFillingProgressDO::getProgressKey, key)
                .eq(SlotFillingProgressDO::getUserId, userId));
        boolean insert = row == null;
        if (insert) {
            row = new SlotFillingProgressDO();
            row.setProgressKey(key);
            row.setUserId(userId);
            row.setSessionId(sessionId);
            row.setFormName(formName);
            row.setCreateTime(LocalDateTime.now());
        }
        row.setCollected(toJson(new LinkedHashMap<>(progress.collected())));
        row.setAsking(progress.asking());
        row.setUpdateTime(LocalDateTime.now());
        if (insert) {
            mapper.insert(row);
        } else {
            mapper.updateById(row);
        }
    }

    @Override
    public void delete(String key, String userId) {
        if (key == null || key.isBlank() || userId == null || userId.isBlank()) {
            return;
        }
        mapper.delete(new LambdaQueryWrapper<SlotFillingProgressDO>()
                .eq(SlotFillingProgressDO::getProgressKey, key)
                .eq(SlotFillingProgressDO::getUserId, userId));
    }

    private String toJson(LinkedHashMap<String, String> values) {
        try {
            return objectMapper.writeValueAsString(values);
        } catch (Exception e) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "槽位进度序列化失败");
        }
    }

    private LinkedHashMap<String, String> fromJson(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return new LinkedHashMap<>(objectMapper.readValue(json,
                    new TypeReference<LinkedHashMap<String, String>>() {
                    }));
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }
}
