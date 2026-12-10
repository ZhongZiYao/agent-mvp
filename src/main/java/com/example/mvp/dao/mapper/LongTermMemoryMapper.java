package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.LongTermMemoryDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * ★ 站 32 阶段二：长期记忆 Mapper。
 *
 * <p>⚠️ 这张表<b>不在</b> DAO 层用户过滤的白名单里 ⇒ 拦截器会自动补
 * {@code AND user_id = 当前身份} ⇒ 下面这些 SQL 里显式写的
 * {@code user_id = #{userId}} 会变成<b>两个</b>条件（都成立）⇒ 合法且更保险。</p>
 */
@Mapper
public interface LongTermMemoryMapper extends BaseMapper<LongTermMemoryDO> {

    /**
     * 失效一条记忆（<b>不物理删</b>：留着行，才能查「什么时候被删的」）。
     *
     * @return 影响行数（必须是 1，否则说明这行不存在或已失效）
     */
    @Update("UPDATE cs_long_term_memory SET invalid_at = now(), update_time = now() "
            + "WHERE user_id = #{userId} AND id = #{id} AND invalid_at IS NULL")
    int invalidate(@Param("userId") String userId, @Param("id") Long id);

    /**
     * 改写一条记忆的正文（<b>不改 create_time</b> ⇒ 它在容量淘汰时仍按原始写入顺序排队）。
     */
    @Update("UPDATE cs_long_term_memory SET content = #{content}, category = #{category}, "
            + "source_type = #{sourceType}, source_message_id = #{sourceMessageId}, "
            + "expressed_at = #{expressedAt}, update_time = now() "
            + "WHERE user_id = #{userId} AND id = #{id} AND invalid_at IS NULL")
    int updateContent(@Param("userId") String userId, @Param("id") Long id,
                       @Param("content") String content,
                       @Param("category") String category,
                       @Param("sourceType") String sourceType,
                       @Param("sourceMessageId") String sourceMessageId,
                       @Param("expressedAt") java.time.LocalDateTime expressedAt);
}
