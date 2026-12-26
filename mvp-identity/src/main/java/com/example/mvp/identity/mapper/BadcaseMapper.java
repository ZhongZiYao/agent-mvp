package com.example.mvp.identity.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.identity.entity.BadcaseDO;
import org.apache.ibatis.annotations.Mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
/**
 * ★ 站 68：cs_badcase 的数据访问。
 *
 * <p>⚠️ 管理端要跨用户看 ⇒ 这里<b>不做</b>用户过滤（过滤由接口层的管理员角色判定兜住）。</p>
 */
@Mapper
public interface BadcaseMapper extends BaseMapper<BadcaseDO> {

    /**
     * 管理端：按状态列坏案例（OPEN 优先）。
     *
     * <p>★ 必须 {@code @InterceptorIgnore(tenantLine = "true")} —— 否则用户范围过滤
     * 会让管理端只看得到自己的记录（与 {@code RefundMapper} 同一套口径）。</p>
     */
    @Select("SELECT * FROM cs_badcase WHERE status = #{status} ORDER BY create_time DESC LIMIT #{limit}")
    @InterceptorIgnore(tenantLine = "true")
    List<BadcaseDO> listByStatus(@Param("status") String status, @Param("limit") int limit);

    /**
     * ★ 站 73：管理端取<b>全量</b>坏案例（算飞轮指标用）。
     *
     * <p>⚠️ 必须 {@code @InterceptorIgnore(tenantLine = "true")}：
     * 飞轮指标是<b>运营指标</b>（跨用户的），而 {@code cs_badcase} 有 {@code user_id}
     * ⇒ 不关掉过滤就只能看到当前用户自己的坏案例。</p>
     */
    @Select("SELECT * FROM cs_badcase ORDER BY id")
    @InterceptorIgnore(tenantLine = "true")
    List<BadcaseDO> listAllForMetrics();
}
