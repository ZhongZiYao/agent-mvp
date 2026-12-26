package com.example.mvp.identity.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.identity.entity.AuditLogDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 14：审计日志 Mapper —— {@code cs_audit_log}。
 *
 * <p>写入时 {@code user_id} 由 DAO 层的用户范围拦截器自动补（见 {@code AuditLogDO} 的说明）。</p>
 */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLogDO> {

    /**
     * ★ 站 101：<b>管理员看对话链路审计</b>（跨用户）。
     *
     * <p>★ 这是<b>与配置变更审计不同的两笔账</b>：
     * 这一笔答「<b>这一轮对话发生了什么</b>」，
     * 配置变更审计答「<b>谁在什么时候改了什么</b>」⇒ 两者要能并排看。</p>
     */
    @Select("<script>"
            + "select id, trace_id, session_id, user_id, action, detail, create_time "
            + "from cs_audit_log where 1 = 1 "
            + "<if test='action != null and action.length() > 0'>and action = #{action}</if>"
            + "<if test='keyword != null and keyword.length() > 0'>"
            + "and (trace_id ilike '%' || #{keyword} || '%' "
            + "  or session_id ilike '%' || #{keyword} || '%' "
            + "  or user_id ilike '%' || #{keyword} || '%' "
            + "  or detail ilike '%' || #{keyword} || '%')"
            + "</if>"
            + "order by create_time desc, id desc "
            + "limit #{limit} offset #{offset}"
            + "</script>")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> adminPage(@Param("limit") int limit,
                                         @Param("offset") int offset,
                                         @Param("action") String action,
                                         @Param("keyword") String keyword);

    /**
     * ★ 站 101：已出现过的动作类型（去重、升序）。
     *
     * <p>★ 给筛选下拉用：<b>别让用户去猜动作字符串</b>
     * ⇒ 口径由数据自己给出。</p>
     */
    @Select("select distinct action from cs_audit_log where action is not null order by action")
    @InterceptorIgnore(tenantLine = "true")
    List<String> adminActions();

    /** 与 {@link #adminPage} 同口径的总条数。 */
    @Select("<script>"
            + "select count(*) from cs_audit_log where 1 = 1 "
            + "<if test='action != null and action.length() > 0'>and action = #{action}</if>"
            + "<if test='keyword != null and keyword.length() > 0'>"
            + "and (trace_id ilike '%' || #{keyword} || '%' "
            + "  or session_id ilike '%' || #{keyword} || '%' "
            + "  or user_id ilike '%' || #{keyword} || '%' "
            + "  or detail ilike '%' || #{keyword} || '%')"
            + "</if>"
            + "</script>")
    @InterceptorIgnore(tenantLine = "true")
    long countAdmin(@Param("action") String action, @Param("keyword") String keyword);
}
