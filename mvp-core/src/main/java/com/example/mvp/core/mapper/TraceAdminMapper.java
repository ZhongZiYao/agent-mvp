package com.example.mvp.core.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 107：<b>链路追踪</b>的管理端查询（★ 跨用户全量 ⇒ 绕过用户范围过滤）。
 *
 * <p>★ 数据源是<b>已有的两张轨迹表</b>（{@code cs_turn_trace} / {@code cs_tool_call_trace}）
 * ⇒ 这一站零新增埋点。</p>
 */
@Mapper
public interface TraceAdminMapper {

    /** 按会话聚合的运行列表（★ 最近优先）。 */
    @Select("<script>"
            + "select session_id, "
            + "max(user_id) as user_id, "
            + "count(*) as turns, "
            + "sum(model_calls) as model_calls, "
            + "sum(tool_calls) as tool_calls, "
            + "sum(tool_failures) as tool_failures, "
            + "sum(prompt_tokens) as prompt_tokens, "
            + "sum(completion_tokens) as completion_tokens, "
            + "avg(cost_ms)::numeric(10,1) as avg_cost_ms, "
            + "max(create_time) as last_time "
            + "from cs_turn_trace "
            + "where 1 = 1 "
            + "<if test='userId != null and userId.length() > 0'>and user_id ilike '%' || #{userId} || '%'</if>"
            + "group by session_id "
            + "order by max(create_time) desc "
            + "limit #{limit} offset #{offset}"
            + "</script>")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> pageSessions(@Param("limit") int limit,
                                            @Param("offset") int offset,
                                            @Param("userId") String userId);

    /** 符合条件的会话数（★ 与列表同口径）。 */
    @Select("<script>"
            + "select count(distinct session_id) from cs_turn_trace where 1 = 1 "
            + "<if test='userId != null and userId.length() > 0'>and user_id ilike '%' || #{userId} || '%'</if>"
            + "</script>")
    @InterceptorIgnore(tenantLine = "true")
    long countSessions(@Param("userId") String userId);

    /** 某个会话的每一轮。 */
    @Select("select turn_id, http_trace_id, user_id, routing_source, routing_intent, "
            + "routing_groups, model_calls, tool_calls, tool_failures, "
            + "prompt_tokens, completion_tokens, cost_ms, classifier_ms, classifier_tokens, "
            + "answer_length, error, create_time "
            + "from cs_turn_trace where session_id = #{sessionId} order by create_time asc")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> turnsOf(@Param("sessionId") String sessionId);

    /** 某个会话的工具调用明细。 */
    @Select("select turn_id, tool_name, args_digest, status, cost_ms, error, create_time "
            + "from cs_tool_call_trace where session_id = #{sessionId} order by create_time asc")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> toolCallsOf(@Param("sessionId") String sessionId);
}
