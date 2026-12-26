package com.example.mvp.admin.ops;

import com.example.mvp.core.mapper.TraceAdminMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 107：链路追踪管理台的口径。
 */
class AdminTraceControllerTest {

    @Test
    @DisplayName("★ 站107-01：★ 列表字段要转成驼峰（前端按驼峰取）")
    void listReturnsCamelCase() {
        TraceAdminMapper mapper = Mockito.mock(TraceAdminMapper.class);
        Mockito.when(mapper.pageSessions(Mockito.anyInt(), Mockito.anyInt(), Mockito.any()))
                .thenReturn(List.of(Map.of("session_id", "s-1", "turns", 3)));
        Mockito.when(mapper.countSessions(Mockito.any())).thenReturn(1L);

        Map<String, Object> data = new AdminTraceController(mapper).list(20, 0, null).getData();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) data.get("rows");
        assertEquals("s-1", rows.get(0).get("sessionId"));
    }

    @Test
    @DisplayName("★ 站107-02：★ 口径要写明分母是「会话数」")
    void caliberStatesDenominator() {
        TraceAdminMapper mapper = Mockito.mock(TraceAdminMapper.class);
        Mockito.when(mapper.pageSessions(Mockito.anyInt(), Mockito.anyInt(), Mockito.any()))
                .thenReturn(List.of());
        Mockito.when(mapper.countSessions(Mockito.any())).thenReturn(0L);

        Map<String, Object> data = new AdminTraceController(mapper).list(20, 0, null).getData();

        assertTrue(String.valueOf(data.get("口径")).contains("会话数"));
    }

    @Test
    @DisplayName("★ 站107-03：★ 详情要同时给轮次与工具调用")
    void detailHasTurnsAndToolCalls() {
        TraceAdminMapper mapper = Mockito.mock(TraceAdminMapper.class);
        Mockito.when(mapper.turnsOf("s-1")).thenReturn(List.of(Map.of("turn_id", "t-1")));
        Mockito.when(mapper.toolCallsOf("s-1")).thenReturn(List.of(Map.of("tool_name", "check_stock")));

        Map<String, Object> data = new AdminTraceController(mapper).detail("s-1").getData();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> turns = (List<Map<String, Object>>) data.get("turns");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> calls = (List<Map<String, Object>>) data.get("toolCalls");
        assertEquals("t-1", turns.get(0).get("turnId"));
        assertEquals("check_stock", calls.get(0).get("toolName"));
    }
}
