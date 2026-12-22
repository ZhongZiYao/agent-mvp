package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.TurnTraceDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 轮次级调用链（站 72）。
 *
 * <p>⚠️ <b>查询必须显式带 session_id</b>：主键查询（{@code selectById}）在有 tenant line 时
 * 会被自动补 {@code user_id}（站 28 的坑：补的位置不对会报列不存在或查不到），
 * 而这里要按「会话」查一串 ⇒ 用自定义 {@code @Select}。
 * 用户隔离仍然生效 —— tenant line 会自动给这条 SQL 补 {@code AND user_id = ?}。</p>
 */
@Mapper
public interface TurnTraceMapper extends BaseMapper<TurnTraceDO> {

    /**
     * 显式 INSERT（不用 {@code BaseMapper#insert}）。
     *
     * <p>⚠️ <b>为什么绕开 tenant line</b>：落库发生在 <b>Agent 的线程</b>上
     * （{@code boundedElastic}），那条链路的身份上下文未必在；
     * 而 {@code BaseMapper#insert} 会被自动补一列 {@code user_id}，
     * 与本方法自己写的 {@code user_id} 列<b>重复</b> ⇒ PG 报「列被指定多次」
     * （★ 站 28 / 站 70 踩过同款：INSERT 被自动补列）。
     * ⇒ 这里显式写全部列，并标注 {@code @InterceptorIgnore(tenantLine = "true")}，
     * <b>身份由调用方显式给足</b>（采集器里的 userId）。</p>
     */
    @Insert("insert into cs_turn_trace (turn_id, http_trace_id, session_id, user_id, "
            + "routing_source, routing_intent, routing_groups, rule_groups, "
            + "model_calls, tool_calls, tool_failures, prompt_tokens, completion_tokens, "
            + "finish_reason, answer_digest, answer_length, error, "
            + "expert_calls, expert_failures, expert_total_ms, cost_ms, create_time, "
            + "classifier_calls, classifier_ms, classifier_tokens) "
            + "values (#{turnId}, #{httpTraceId}, #{sessionId}, #{userId}, "
            + "#{routingSource}, #{routingIntent}, #{routingGroups}, #{ruleGroups}, "
            + "#{modelCalls}, #{toolCalls}, #{toolFailures}, #{promptTokens}, #{completionTokens}, "
            + "#{finishReason}, #{answerDigest}, #{answerLength}, #{error}, "
            + "#{expertCalls}, #{expertFailures}, #{expertTotalMs}, #{costMs}, now(), "
            + "#{classifierCalls}, #{classifierMs}, #{classifierTokens})")
    @InterceptorIgnore(tenantLine = "true")
    int insertTrace(TurnTraceDO row);

    /**
     * ★ 站 80：按用户聚合派单统计（观测面板）。
     *
     * <p>⚠️ <b>刻意不加 {@code @InterceptorIgnore}</b>：用户范围过滤要生效
     * ⇒ tenant line 会自动给这条聚合补 {@code AND user_id = ?}
     * ⇒ 统计天然只含【自己的】轮次。</p>
     *
     * <p>⚠️ 写成 {@code where 1 = 1}：保证过滤条件以 {@code AND} 追加，
     * 不依赖拦截器对「无 where 的聚合」的处理方式。</p>
     */
    @Select("select count(*) as turns, "
            + "sum(case when expert_calls > 0 then 1 else 0 end) as dispatched, "
            // ★ 站 83：分类降级轮次（routing_source = rule-fallback）
            //   —— 分类器是同步阻塞的，降级意味着【白等了一次分类的超时】
            + "sum(case when routing_source = 'rule-fallback' then 1 else 0 end) as degraded, "
            + "sum(expert_failures) as expert_failures, "
            + "avg(cost_ms) as avg_cost_ms, "
            + "avg(prompt_tokens + completion_tokens) as avg_tokens, "
            + "avg(expert_total_ms) as avg_expert_ms, "
            + "sum(tool_calls) as tool_calls, "
            // ★ 站 90：分类器自己的耗时（★ 此前完全不可见 ⇒ 分类器的成本无从判断）
            + "avg(classifier_ms) as avg_classifier_ms, "
            + "avg(classifier_tokens) as avg_classifier_tokens, "
            + "sum(classifier_calls) as classifier_calls, "
            + "sum(case when classifier_calls > 0 then 1 else 0 end) as classifier_turns "
            + "from cs_turn_trace where 1 = 1")
    java.util.List<java.util.Map<String, Object>> aggregate();

    /** 按会话号取该会话的轮次留痕（按时间正序）。 */
    @Select("select * from cs_turn_trace where session_id = #{sessionId} order by create_time asc, id asc")
    List<TurnTraceDO> findBySession(String sessionId);
}
