package com.example.mvp.admin.dashboard;

import com.example.mvp.admin.mapper.DashboardMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 97：<b>管理看板</b>的指标口径。
 *
 * <p>★ 钉的是「分子 / 分母」：看板上的每个数都能被追溯到定义
 * ⇒ 否则「降级率 5%」到底是 5% 的什么，谁也说不清。</p>
 */
class DashboardServiceTest {

    private static Map<String, Object> overviewRow() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("turns", 300L);
        row.put("sessions", 30L);
        row.put("avg_cost_ms", 8000L);
        row.put("avg_tokens", 9000L);
        row.put("tool_failures", 9L);
        row.put("degraded", 10L);
        row.put("avg_classifier_ms", 1200L);
        row.put("avg_classifier_tokens", 400L);
        row.put("error_turns", 0L);
        return row;
    }

    @Test
    @DisplayName("★ 站97-06：★ 降级率 = 降级轮次 ÷ 全部轮次（分母写进口径）")
    void degradeRateUsesTurnsAsDenominator() {
        DashboardMapper mapper = Mockito.mock(DashboardMapper.class);
        Mockito.when(mapper.overview()).thenReturn(overviewRow());
        Mockito.when(mapper.tools()).thenReturn(List.of(
                Map.of("tool_name", "check_stock", "calls", 100L, "errors", 5L, "avg_cost_ms", 10L),
                Map.of("tool_name", "query_order", "calls", 440L, "errors", 4L, "avg_cost_ms", 8L)));

        Map<String, Object> out = new DashboardService(mapper).overview();

        assertEquals(10L / 300.0d, (Double) out.get("degradeRate"), 1e-4);
        assertEquals(300L, out.get("turns"));
        assertTrue(String.valueOf(out.get("口径")).contains("分母"));
    }

    @Test
    @DisplayName("★ 站97-07：★ 工具失败率 = 失败调用 ÷ 全部调用（不是 ÷ 轮次）")
    void toolFailureRateUsesToolCallsAsDenominator() {
        DashboardMapper mapper = Mockito.mock(DashboardMapper.class);
        Mockito.when(mapper.overview()).thenReturn(overviewRow());
        Mockito.when(mapper.tools()).thenReturn(List.of(
                Map.of("tool_name", "check_stock", "calls", 100L, "errors", 5L, "avg_cost_ms", 10L),
                Map.of("tool_name", "query_order", "calls", 440L, "errors", 4L, "avg_cost_ms", 8L)));

        Map<String, Object> out = new DashboardService(mapper).overview();

        assertEquals(9L / 540.0d, (Double) out.get("toolFailureRate"), 1e-4);
        assertEquals(540L, out.get("toolCalls"));
        assertEquals(1.8d, (Double) out.get("avgToolCalls"), 1e-4);
    }

    @Test
    @DisplayName("★ 站97-08：★ 分类器耗时占比 = 分类器耗时 ÷ 整轮耗时")
    void classifierShareUsesTurnCostAsDenominator() {
        DashboardMapper mapper = Mockito.mock(DashboardMapper.class);
        Mockito.when(mapper.overview()).thenReturn(overviewRow());
        Mockito.when(mapper.tools()).thenReturn(List.of());

        Map<String, Object> out = new DashboardService(mapper).overview();

        assertEquals(1200.0d / 8000.0d, (Double) out.get("classifierShare"), 1e-4);
    }

    @Test
    @DisplayName("★ 站97-09：★ 分辨率 = 一条轮次占多少比例（★ 小于它的差异不可解释）")
    void resolutionIsOneOverTurns() {
        DashboardMapper mapper = Mockito.mock(DashboardMapper.class);
        Mockito.when(mapper.overview()).thenReturn(overviewRow());
        Mockito.when(mapper.tools()).thenReturn(List.of());

        Map<String, Object> out = new DashboardService(mapper).overview();

        // ★ 容差 1e-4：服务里的比率统一取整到 4 位小数（展示用）⇒ 1/300 = 0.00333… → 0.0033
        assertEquals(1.0d / 300.0d, (Double) out.get("resolution"), 1e-4);
    }

    @Test
    @DisplayName("★ 站97-10：★ 趋势按【正序】返回（后端倒序取回 ⇒ 前端直接画图）")
    void timelineIsReturnedInAscendingOrder() {
        DashboardMapper mapper = Mockito.mock(DashboardMapper.class);
        Mockito.when(mapper.timeline()).thenReturn(List.of(
                Map.of("day", "2026-12-22", "turns", 10L),
                Map.of("day", "2026-12-21", "turns", 20L),
                Map.of("day", "2026-12-20", "turns", 30L)));

        List<Map<String, Object>> rows = new DashboardService(mapper).timeline();

        assertEquals("2026-12-20", rows.get(0).get("day"));
        assertEquals("2026-12-22", rows.get(2).get("day"));
    }

    @Test
    @DisplayName("★ 站97-11：★ 没有数据时不能除零（看板空着而不是报 NaN）")
    void emptyDataDoesNotDivideByZero() {
        DashboardMapper mapper = Mockito.mock(DashboardMapper.class);
        Mockito.when(mapper.overview()).thenReturn(new LinkedHashMap<>());
        Mockito.when(mapper.tools()).thenReturn(List.of());

        Map<String, Object> out = new DashboardService(mapper).overview();

        assertEquals(0d, (Double) out.get("degradeRate"), 1e-9);
        assertEquals(0d, (Double) out.get("toolFailureRate"), 1e-9);
        assertEquals(0d, (Double) out.get("classifierShare"), 1e-9);
        assertEquals(0d, (Double) out.get("resolution"), 1e-9);
    }
}
