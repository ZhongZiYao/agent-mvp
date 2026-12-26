package com.example.mvp.identity.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.identity.entity.ChatSessionDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 会话 Mapper —— MyBatis-Plus 的 {@link BaseMapper} 已给全常用 CRUD。
 *
 * <p><b>⚠️ 注入前提</b>：{@code @MapperScan("com.example.mvp.dao.mapper")} 要扫到本包
 * （见 {@code MvpApplication}）。</p>
 */
@Mapper
public interface ChatSessionMapper extends BaseMapper<ChatSessionDO> {

    /**
     * ★ 站 101：<b>管理员看全量会话</b>（跨用户）。
     *
     * <p>★ <b>必须忽略用户范围过滤</b>：用户侧端点 {@code /api/conversations}
     * 按当前登录用户过滤（那是「我的会话」）⇒ 管理端要看全量就得显式绕过
     * ⇒ 绕过之后<b>必须靠 {@code @RequireAdmin} 守住</b>（这两件事是一对，缺一不可）。</p>
     *
     * <p>★ 轮次口径 = <b>USER 消息数</b>（一条用户消息 = 一轮）；消息数 = 全部消息数。</p>
     */
    @Select("<script>"
            + "select s.session_id, s.user_id, s.title, s.channel, s.status, s.agent_name, "
            + "s.create_time, s.update_time, "
            + "(select count(*) from cs_message m where m.session_id = s.session_id and m.role = 'USER') as turns, "
            + "(select count(*) from cs_message m where m.session_id = s.session_id) as messages "
            + "from cs_session s where 1 = 1 "
            + "<if test='keyword != null and keyword.length() > 0'>"
            + "and (s.session_id ilike '%' || #{keyword} || '%' "
            + "  or s.user_id ilike '%' || #{keyword} || '%' "
            + "  or s.title ilike '%' || #{keyword} || '%')"
            + "</if>"
            + "order by s.update_time desc, s.id desc "
            + "limit #{limit} offset #{offset}"
            + "</script>")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> adminPage(@Param("limit") int limit,
                                         @Param("offset") int offset,
                                         @Param("keyword") String keyword);

    /** 与 {@link #adminPage} 同口径的总条数。 */
    @Select("<script>"
            + "select count(*) from cs_session s where 1 = 1 "
            + "<if test='keyword != null and keyword.length() > 0'>"
            + "and (s.session_id ilike '%' || #{keyword} || '%' "
            + "  or s.user_id ilike '%' || #{keyword} || '%' "
            + "  or s.title ilike '%' || #{keyword} || '%')"
            + "</if>"
            + "</script>")
    @InterceptorIgnore(tenantLine = "true")
    long countAdmin(@Param("keyword") String keyword);
}
