package com.example.mvp.core.trace;

import com.example.mvp.core.entity.TurnTraceDO;
import com.example.mvp.core.mapper.ToolCallTraceMapper;
import com.example.mvp.core.mapper.TurnTraceMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * ★ 站 77：<b>留痕落库的字段映射</b>。
 * （trace 失败只记日志）⇒ 最难查的那种「观测静默失效」。</p>
 *
 * <p>⇒ 这个测试的作用是：<b>凡是要落库的列，都必须在这里被断言到</b>，
 * 漏一个就红。</p>
 */
class JdbcTurnTraceSinkTest {

    @Test
    @DisplayName("★ 站77-10：★ 留痕的每一列都必须被赋值（漏一列 ⇒ 真机整表落库失败）")
    void everyColumnIsPopulated() {
        TurnTraceMapper turnMapper = Mockito.mock(TurnTraceMapper.class);
        ToolCallTraceMapper toolCallMapper = Mockito.mock(ToolCallTraceMapper.class);
        JdbcTurnTraceSink sink = new JdbcTurnTraceSink(turnMapper, toolCallMapper);

        TurnTraceCollector collector = new TurnTraceCollector("turn-1", "s1", "u1", "trace-1");
        collector.onModelCall(100, 20);
        collector.routing("classifier", "refund", java.util.List.of("base", "refund"),
                java.util.List.of("base", "order"));
        collector.onAnswer("好的。", "MODEL_STOP");
        collector.classifier(1, 0, 250L);
        collector.classifierTokens(420);

        sink.save(collector);

        ArgumentCaptor<TurnTraceDO> captor = ArgumentCaptor.forClass(TurnTraceDO.class);
        Mockito.verify(turnMapper).insertTrace(captor.capture());
        TurnTraceDO row = captor.getValue();

        assertEquals("turn-1", row.getTurnId());
        assertEquals("s1", row.getSessionId());
        assertEquals("u1", row.getUserId());
        assertEquals("classifier", row.getRoutingSource());
        assertEquals("refund", row.getRoutingIntent());
        assertEquals("base,refund", row.getRoutingGroups());
        assertEquals("base,order", row.getRuleGroups());
        assertEquals(1, row.getModelCalls());
        assertEquals(100, row.getPromptTokens());
        assertEquals(20, row.getCompletionTokens());
        assertEquals("MODEL_STOP", row.getFinishReason());
        assertNotNull(row.getAnswerDigest());
        // ★ 站 90：分类器这两列漏了就是真机踩的那个坑（整表落库失败、观测静默失效）
        assertEquals(1, row.getClassifierCalls());
        assertEquals(250, row.getClassifierMs());
        // ★ 站 94：分类器的 token 这一列同样不能忘（忘了 ⇒ 落库失败 ⇒ 整表空）
        assertEquals(420, row.getClassifierTokens());
}
}
