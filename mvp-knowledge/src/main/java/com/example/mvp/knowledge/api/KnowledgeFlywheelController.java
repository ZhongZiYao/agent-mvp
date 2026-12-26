package com.example.mvp.knowledge.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.knowledge.gap.KnowledgeFlywheelMetrics;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * ★ 站 73：<b>数据飞轮回环指标</b>（管理端）。
 *
 * <p><b>为什么限管理员</b>：这些是<b>运营指标</b>（候选发布率、复发数），
 * 反映的是知识运营状况，不是某个用户的数据。</p>
 *
 * <p>⚠️ <b>返回值里的每个数字都带口径</b>（见 {@link KnowledgeFlywheelMetrics#summarize}）：
 * 分母是什么、窗口多长、「同类问题」怎么算，全部写在响应里 ——
 * <b>数字能被复核才算数</b>。</p>
 */
@RestController
@RequestMapping("/api/knowledge")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class KnowledgeFlywheelController {

    private final KnowledgeFlywheelMetrics metrics;

    public KnowledgeFlywheelController(KnowledgeFlywheelMetrics metrics) {
        this.metrics = metrics;
    }

    /**
     * 飞轮指标。
     *
     * @param windowDays 对照窗口（天），默认 7；发布前 / 发布后各取同样长度
     */
    @GetMapping("/flywheel/metrics")
    public Result<Map<String, Object>> metrics(@RequestParam(required = false) Integer windowDays) {
        int window = windowDays == null || windowDays <= 0 ? 7 : windowDays;
        return Result.success(metrics.compute(window));
    }
}
