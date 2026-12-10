package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.LongTermMemoryConsentDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * ★ 站 32 阶段四：长期记忆的用户开关 Mapper。
 */
@Mapper
public interface LongTermMemoryConsentMapper extends BaseMapper<LongTermMemoryConsentDO> {

    /**
     * 幂等写入开关状态。
     *
     * <p>用 {@code ON CONFLICT DO UPDATE} 而不是 {@code DO NOTHING} ——
     * 用户「改开关」时必须真的改到，不能因为行已存在就静默跳过。</p>
     */
    @Update("INSERT INTO cs_long_term_memory_consent (user_id, enabled, updated_at) "
            + "VALUES (#{userId}, #{enabled}, now()) "
            + "ON CONFLICT (user_id) DO UPDATE SET enabled = #{enabled}, updated_at = now()")
    int upsert(@Param("userId") String userId, @Param("enabled") boolean enabled);
}
