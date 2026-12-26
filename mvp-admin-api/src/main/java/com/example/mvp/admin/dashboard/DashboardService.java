package com.example.mvp.admin.dashboard;

import com.example.mvp.admin.mapper.DashboardMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 97：<b>管理看板</b>的组装（把调用轨迹聚合成「现在怎么样」）。
 *
 * <h3>★ 每个数都带口径</h3>
 * <p>看板最容易变成「一堆没有分母的数字」⇒ 这里每个指标都写清了
 * <b>分子 / 分母 / 口径</b>，并把 {@code resolution}（一条用例占多少比例）也带上
 * （★ 站 81 的纪律：小于一个用例的差异不可解释）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class DashboardService {

    private final DashboardMapper mapper;

    public DashboardService(DashboardMapper mapper) {
        this.mapper = mapper;
    }

    /** 核心 KPI。 */
    public Map<String, Object> overview() {
        Map<String, Object> row = mapper.overview();
        Map<String, Object> out = new LinkedHashMap<>();
        long turns = asLong(row, "turns");
        long toolCalls = sumToolCalls();
        out.put("turns", turns);
        out.put("sessions", asLong(row, "sessions"));
        out.put("avgCostMs", asLong(row, "avg_cost_ms"));
        out.put("avgTokens", asLong(row, "avg_tokens"));
        out.put("avgToolCalls", turns == 0 ? 0d : round((double) toolCalls / turns));
        out.put("toolCalls", toolCalls);
        out.put("toolFailures", asLong(row, "tool_failures"));
        out.put("toolFailureRate", toolCalls == 0 ? 0d
                : round((double) asLong(row, "tool_failures") / toolCalls));
        out.put("degradedTurns", asLong(row, "degraded"));
        out.put("degradeRate", turns == 0 ? 0d : round((double) asLong(row, "degraded") / turns));
        out.put("errorTurns", asLong(row, "error_turns"));
        out.put("avgClassifierMs", asLong(row, "avg_classifier_ms"));
        out.put("avgClassifierTokens", asLong(row, "avg_classifier_tokens"));
        out.put("classifierShare", asLong(row, "avg_cost_ms") <= 0 ? 0d
                : round((double) asLong(row, "avg_classifier_ms") / asLong(row, "avg_cost_ms")));
        out.put("resolution", turns == 0 ? 0d : round(1.0d / turns));
        out.put("口径", "分母 = 全部轮次（turns）；avgCostMs / avgTokens = 每轮平均；"
                + "toolFailureRate = 失败工具调用 ÷ 全部工具调用；"
                + "degradeRate = 分类降级轮次 ÷ 全部轮次（分类器超时 ⇒ 用户白等一次）；"
                + "classifierShare = 分类器平均耗时 ÷ 整轮平均耗时；"
                + "resolution = 一条用例占多少比例（★ 小于它的差异不可解释）");
        return out;
    }

    /** 意图分布。 */
    public List<Map<String, Object>> intents() {
        return mapper.intents();
    }

    /** 工具调用统计。 */
    public List<Map<String, Object>> tools() {
        return mapper.tools();
    }

    /** 工具错误 Top N。 */
    public List<Map<String, Object>> toolErrors() {
        return mapper.toolErrors();
    }

    /** 按天趋势（倒序取回，正序返回给图表）。 */
    public List<Map<String, Object>> timeline() {
        List<Map<String, Object>> rows = new ArrayList<>(mapper.timeline());
        java.util.Collections.reverse(rows);
        return rows;
    }

    private long sumToolCalls() {
        long total = 0;
        for (Map<String, Object> row : mapper.tools()) {
            total += asLong(row, "calls");
        }
        return total;
    }

    private static long asLong(Map<String, Object> row, String key) {
        if (row == null) {
            return 0L;
        }
        Object value = row.get(key);
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static double round(double value) {
        return Math.round(value * 10000.0d) / 10000.0d;
    }
}
