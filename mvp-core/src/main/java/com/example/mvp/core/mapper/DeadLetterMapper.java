package com.example.mvp.core.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.core.entity.DeadLetterDO;
import org.apache.ibatis.annotations.Mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
/**
 * ★ 站 68：cs_dead_letter 的数据访问。
 *
 * <p>⚠️ 管理端要跨用户看 ⇒ 这里<b>不做</b>用户过滤（过滤由接口层的管理员角色判定兜住）。</p>
 */
@Mapper
public interface DeadLetterMapper extends BaseMapper<DeadLetterDO> {

    /** 按状态列死信（管理端 ⇒ 绕过用户范围过滤，与退款审批同一套口径）。 */
    @Select("SELECT * FROM cs_dead_letter WHERE status = #{status} ORDER BY create_time DESC LIMIT #{limit}")
    @InterceptorIgnore(tenantLine = "true")
    List<DeadLetterDO> listByStatus(@Param("status") String status, @Param("limit") int limit);

    /** 同源同载荷的未处理死信（幂等判定用）。 */
    @Select("SELECT * FROM cs_dead_letter WHERE source = #{source} AND payload = #{payload} "
            + "AND status = 'PENDING' ORDER BY id DESC LIMIT 1")
    DeadLetterDO findPending(@Param("source") String source, @Param("payload") String payload);

    /** 失败次数 +1（重试耗尽前每次失败都记一次）。 */
    @Update("UPDATE cs_dead_letter SET attempts = attempts + 1, error = #{error}, update_time = now() "
            + "WHERE id = #{id}")
    int bumpAttempts(@Param("id") Long id, @Param("error") String error);
}
