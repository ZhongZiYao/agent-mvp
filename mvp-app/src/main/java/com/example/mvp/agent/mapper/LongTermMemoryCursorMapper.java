package com.example.mvp.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.agent.entity.LongTermMemoryCursorDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * ★ 站 32 阶段二：长期记忆游标 Mapper。
 *
 * <p>⚠️ 这张表<b>在</b> DAO 层用户过滤的白名单里（主键就是 user_id，没有 user_id 列）。</p>
 */
@Mapper
public interface LongTermMemoryCursorMapper extends BaseMapper<LongTermMemoryCursorDO> {

    /** 幂等建游标行（重复调用不报错）。 */
    @Insert("INSERT INTO cs_long_term_memory_cursor (user_id, last_message_id) "
            + "VALUES (#{userId}, NULL) ON CONFLICT (user_id) DO NOTHING")
    int insertIfAbsent(@Param("userId") String userId);

    /**
     * ★ CAS 推进游标 —— <b>多实例下的正确性保证</b>。
     *
     * <p>只有「当前值仍是我读到的那个值」才推进成功；
     * 别人推进过了 ⇒ 影响行数 0 ⇒ 本批放弃。</p>
     *
     * @param expected 期望的旧值（null = 还没有推进过）
     */
    @Update("UPDATE cs_long_term_memory_cursor SET last_message_id = #{next}, update_time = now() "
            + "WHERE user_id = #{userId} "
            + "AND (last_message_id = #{expected,jdbcType=VARCHAR} "
            + "     OR (last_message_id IS NULL AND #{expected,jdbcType=VARCHAR} IS NULL))")
    int advance(@Param("userId") String userId,
                @Param("expected") String expected,
                @Param("next") String next);
}
