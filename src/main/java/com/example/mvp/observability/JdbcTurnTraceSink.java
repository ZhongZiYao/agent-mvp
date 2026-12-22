package com.example.mvp.observability;

import com.example.mvp.dao.entity.ToolCallTraceDO;
import com.example.mvp.dao.entity.TurnTraceDO;
import com.example.mvp.dao.mapper.ToolCallTraceMapper;
import com.example.mvp.dao.mapper.TurnTraceMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * ★ 站 72：轮次留痕落库（MyBatis-Plus）。
 *
 * <p>⚠️ <b>为什么用显式 INSERT 而不是 {@code BaseMapper#insert}</b>：
 * tenant line 会给 INSERT 自动补一列 {@code user_id}，
 * 与我们自己写的 {@code user_id} 重复 ⇒ PG 报「列被指定多次」
 * （★ 站 28 / 站 70 踩过同款）。mapper 里已用 {@code @InterceptorIgnore} 显式关掉。</p>
 *
 * <p>⚠️ <b>落库失败不许影响对话</b>：这里只管抛，
 * 兜底在 {@link TurnTraceMiddleware}（异常只记日志）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class JdbcTurnTraceSink implements TurnTraceSink {

    private final TurnTraceMapper turnMapper;
    private final ToolCallTraceMapper toolCallMapper;

    public JdbcTurnTraceSink(TurnTraceMapper turnMapper, ToolCallTraceMapper toolCallMapper) {
        this.turnMapper = turnMapper;
        this.toolCallMapper = toolCallMapper;
    }

    @Override
    public void save(TurnTraceCollector collector) {
        if (collector == null || collector.userId() == null) {
            // ⚠️ 没有身份就不落：留一行「不知道属于谁」的 trace，比没有更危险
            //   （查询时 tenant line 按 user_id 过滤，它根本查不出来，
            //     却会在表里占一行、看起来像有数据）。
            return;
        }
        TurnTraceDO turn = new TurnTraceDO();
        turn.setTurnId(collector.turnId());
        turn.setHttpTraceId(collector.httpTraceId());
        turn.setSessionId(collector.sessionId());
        turn.setUserId(collector.userId());
        turn.setRoutingSource(collector.routingSource());
        turn.setRoutingIntent(collector.routingIntent());
        turn.setRoutingGroups(collector.routingGroups());
        turn.setRuleGroups(collector.ruleGroups());
        turn.setModelCalls(collector.modelCalls());
        turn.setToolCalls(collector.toolCalls().size());
        turn.setToolFailures(collector.toolFailures());
        turn.setPromptTokens(collector.promptTokens());
        turn.setCompletionTokens(collector.completionTokens());
        turn.setFinishReason(collector.finishReason());
        turn.setAnswerDigest(collector.answerDigest());
        turn.setAnswerLength(collector.answerLength());
        turn.setError(collector.error());
        // ★ 站 77：专家派单三列（★ 真机抓到的坑：漏了这一步 ⇒ Integer 默认 null
        //   ⇒ 撞上 NOT NULL 约束 ⇒ 每一轮留痕都落库失败 ⇒ 整张表是空的，
        //   而对话完全正常（trace 失败只记日志）——「观测静默失效」最难查的一种）。
        turn.setExpertCalls(collector.expertCalls());
        turn.setExpertFailures(collector.expertFailures());
        turn.setExpertTotalMs(collector.expertTotalMs());
        // ★ 站 78：本轮总耗时（评测「派单的耗时成本」要用）
        turn.setCostMs(collector.costMs());
        // ★ 站 90：分类器的调用次数与耗时（★ 必须赋值：加了列忘赋值 ⇒ 落库失败 ⇒ 整表空）
        turn.setClassifierCalls(collector.classifierCalls());
        turn.setClassifierMs((int) collector.classifierTotalMs());
        // ★ 站 94：分类器自己的 token（★ 必须赋值：加了列忘赋值 ⇒ 落库失败 ⇒ 整表空）
        turn.setClassifierTokens(collector.classifierTokens());
        turnMapper.insertTrace(turn);

        List<TurnTraceCollector.ToolCall> calls = collector.toolCalls();
        for (TurnTraceCollector.ToolCall call : calls) {
            ToolCallTraceDO row = new ToolCallTraceDO();
            row.setTurnId(collector.turnId());
            row.setSessionId(collector.sessionId());
            row.setUserId(collector.userId());
            row.setToolName(call.toolName);
            row.setArgsDigest(call.argsDigest);
            row.setStatus(call.status);
            row.setCostMs(call.costMs);
            row.setError(call.error);
            toolCallMapper.insertCall(row);
        }
    }
}
