package com.example.mvp.identity.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.identity.entity.UserAccountPO;
import com.example.mvp.identity.entity.UserAdminVO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 用户账户 Mapper。
 *
 * <p>{@code BaseMapper} 已覆盖增删改查；按用户名查用
 * {@code selectOne(new LambdaQueryWrapper<UserAccountPO>().eq(UserAccountPO::getUsername, name))}。</p>
 *
 * <h3>★ 站 98：管理台要的几个查询放在这里</h3>
 * <p><b>★ 所有管理侧查询都【不返回 password_hash】</b>
 * ⇒ 管理台是全量视角的入口 ⇒ 密码哈希不进任何接口。</p>
 */
@Mapper
public interface UserAccountMapper extends BaseMapper<UserAccountPO> {

    /**
     * 分页列账号（★ 不含密码哈希）。
     *
     * @param limit   每页条数
     * @param offset  偏移
     * @param keyword 关键字（登录名 / 昵称 / userId，模糊匹配；空 = 全部）
     */
    @Select("<script>"
            + "select user_id, username, nickname, role, status, create_time, update_time "
            + "from cs_user where 1 = 1 "
            + "<if test='keyword != null and keyword != \"\"'>"
            + "and (username ilike '%' || #{keyword} || '%' "
            + "  or nickname ilike '%' || #{keyword} || '%' "
            + "  or user_id ilike '%' || #{keyword} || '%')"
            + "</if>"
            + "order by create_time desc, id desc "
            + "limit #{limit} offset #{offset}"
            + "</script>")
    List<UserAdminVO> pageAdmins(@Param("limit") int limit,
                                  @Param("offset") int offset,
                                  @Param("keyword") String keyword);

    /** 总条数（与 {@link #pageAdmins} 同口径）。 */
    @Select("<script>"
            + "select count(*) from cs_user where 1 = 1 "
            + "<if test='keyword != null and keyword != \"\"'>"
            + "and (username ilike '%' || #{keyword} || '%' "
            + "  or nickname ilike '%' || #{keyword} || '%' "
            + "  or user_id ilike '%' || #{keyword} || '%')"
            + "</if>"
            + "</script>")
    long countAdmins(@Param("keyword") String keyword);

    /** 当前有多少管理员（★ 自举判定 & 防止删掉最后一个）。 */
    @Select("select count(*) from cs_user where role = 'ADMIN'")
    long countAdminRole();

    /**
     * ★ <b>自举管理员</b>：系统里还没有管理员时，把这个账号提上去。
     *
     * <p>★ 为什么用一条 SQL 判定：两个并发注册可能同时看到「没有管理员」
     * ⇒ 都把自己提上去 ⇒ 出现两个初始管理员。
     * ⇒ 这条 SQL 用 {@code not exists} + {@code and role = 'USER'} 做条件更新
     * ⇒ <b>并发下只有一个能成功</b>。</p>
     */
    @Update("update cs_user set role = 'ADMIN', update_time = now() "
            + "where user_id = #{userId} and role = 'USER' "
            + "and not exists (select 1 from cs_user where role = 'ADMIN')")
    int bootstrapAdmin(@Param("userId") String userId);

    /** 改角色。 */
    @Update("update cs_user set role = #{role}, update_time = now() where user_id = #{userId}")
    int updateRole(@Param("userId") String userId, @Param("role") String role);

    /** 改昵称。 */
    @Update("update cs_user set nickname = #{nickname}, update_time = now() where user_id = #{userId}")
    int updateNickname(@Param("userId") String userId, @Param("nickname") String nickname);

    /** 改密码哈希。 */
    @Update("update cs_user set password_hash = #{hash}, session_epoch = session_epoch + 1, "
            + "update_time = now() where user_id = #{userId}")
    int updatePasswordHash(@Param("userId") String userId, @Param("hash") String hash);

    /** 删账号。 */
    @Delete("delete from cs_user where user_id = #{userId}")
    int deleteByUserId(@Param("userId") String userId);

    /** 账号状态（ACTIVE / DISABLED）。 */
    @Update("update cs_user set status = #{status}, update_time = now() where user_id = #{userId}")
    int updateStatus(@Param("userId") String userId, @Param("status") String status);

    /** 最后活跃时间（★ 暂用 create_time 兜底 ⇒ 真正的活跃时间要看会话表）。 */
    @Select("select max(create_time) from cs_turn_trace where user_id = #{userId}")
    LocalDateTime lastActiveTime(@Param("userId") String userId);
}
