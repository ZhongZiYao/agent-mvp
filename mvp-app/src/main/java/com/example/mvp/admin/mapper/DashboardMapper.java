package com.example.mvp.admin.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 97：<b>管理看板的聚合查询</b>。
 *
 * <h3>★ 数据源只有已有的调用轨迹</h3>
 * <p>{@code cs_turn_trace}（轮次级：耗时 / token / 工具次数 / 降级 / 分类器成本）
 * 与 {@code cs_tool_call_trace}（工具级：调了什么 / 状态 / 错误正文）
 * ⇒ <b>不新增任何埋点</b>，看板只是把已有的留痕<b>聚合</b>出来。</p>
 *
 * <h3>★ 为什么全部 {@code @InterceptorIgnore}</h3>
 * <p>管理台要看<b>全量</b>（不然「现在怎么样」只能看到自己那一小块）
 * ⇒ 绕过用户范围过滤，由控制器上的 {@code @RequireAdmin} 挡住
 * ⇒ <b>只有管理员能看全量</b>（普通用户调不到这些端点）。</p>
 *
 * <h3>★ 这个类必须在 {@code com.example.mvp.dao.mapper} 包里</h3>
 * <p>本项目的 {@code @MapperScan} 只扫那一个包 ⇒ 放别处 Bean 不会被注册（★ 本站踩过）。</p>
 */
@Mapper
public interface DashboardMapper {

    /** 核心 KPI（一行）。 */
    @Select("select count(*) as turns, "
            + "avg(cost_ms) as avg_cost_ms, "
            + "avg(prompt_tokens + completion_tokens) as avg_tokens, "
            + "avg(tool_calls) as avg_tool_calls, "
            + "sum(tool_failures) as tool_failures, "
            + "sum(case when routing_source = 'rule-fallback' then 1 else 0 end) as degraded, "
            + "avg(classifier_ms) as avg_classifier_ms, "
            + "avg(classifier_tokens) as avg_classifier_tokens, "
            + "sum(case when error is not null and error <> '' then 1 else 0 end) as error_turns, "
            + "count(distinct session_id) as sessions "
            + "from cs_turn_trace")
    @InterceptorIgnore(tenantLine = "true")
    Map<String, Object> overview();

    /** 意图分布（分类器给了结论的轮次）。 */
    @Select("select routing_intent as intent, count(*) as turns, "
            + "avg(cost_ms) as avg_cost_ms "
            + "from cs_turn_trace "
            + "where routing_intent is not null and routing_intent <> '' "
            + "group by routing_intent order by turns desc")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> intents();

    /** 工具调用统计（按工具名聚合 + 失败数）。 */
    @Select("select tool_name as tool_name, count(*) as calls, "
            + "sum(case when status = 'ERROR' then 1 else 0 end) as errors, "
            + "avg(cost_ms) as avg_cost_ms "
            + "from cs_tool_call_trace group by tool_name order by calls desc")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> tools();

    /**
     * ★ 工具错误 Top N（★ 站 85 之后 error 列真的有内容了 ⇒ 这里第一次能看）。
     *
     * <p>⚠️ 按 {@code left(error, 120)} 聚合：完整堆栈各不相同，
     * 直接按全文 group by 会得到一堆「只出现一次」的组 ⇒ 看板就没用了。</p>
     */
    @Select("select left(error, 120) as error_digest, count(*) as occurrences, "
            + "min(tool_name) as sample_tool "
            + "from cs_tool_call_trace "
            + "where error is not null and error <> '' "
            + "group by left(error, 120) order by occurrences desc limit 10")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> toolErrors();

    /** 按天的趋势（最近 N 天）。 */
    @Select("select date_trunc('day', create_time) as day, count(*) as turns, "
            + "avg(cost_ms) as avg_cost_ms, "
            + "avg(prompt_tokens + completion_tokens) as avg_tokens "
            + "from cs_turn_trace group by date_trunc('day', create_time) "
            + "order by day desc limit 30")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> timeline();
}
