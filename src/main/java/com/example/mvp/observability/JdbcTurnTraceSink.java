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
