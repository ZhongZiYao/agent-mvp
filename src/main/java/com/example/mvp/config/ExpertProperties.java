package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * ★ 站 78/80：<b>专家派单参数</b>。
 *
 * <p>★ <b>为什么默认关</b>（站 80 的决定，依据站 79 的实测）：
 * 12 条真实退款问法的 A/B 对照里，派单组
 * <b>答案增益 0、rubric 通过率增益 −16.7%、耗时 +45%</b>，
 * 且 12 条里 11 条完全打平 ⇒ <b>当前派单没有价值</b>。
 * ⇒ 保留实现与开关（可一键开、可做对照实验），但<b>不默认启用</b> ——
 * 与站 71 的意图分类器同一套纪律：<b>没有实测收益的能力，只能是默认关的增强</b>。</p>
 *
 * @param dispatchEnabled          是否允许派单（默认关）
 * @param dispatchMaxCallsPerTurn  单轮最多派单几次（成本护栏）
 * @param dispatchAllowIntents     允许派单的意图白名单（空 = 不限制）
 */
@ConfigurationProperties(prefix = "mvp.expert")
public record ExpertProperties(
        Boolean dispatchEnabled,
        Integer dispatchMaxCallsPerTurn,
        List<String> dispatchAllowIntents) {

    /** 默认单轮派单上限：1 次。 */
    private static final int DEFAULT_MAX_CALLS = 1;

    /**
     * 派单是否启用（★ 默认<b>关</b> —— 见类注释里站 79 的实测结论）。
     */
    public boolean resolvedDispatchEnabled() {
        return Boolean.TRUE.equals(dispatchEnabled);
    }

    /** 单轮派单上限（至少 1）。 */
    public int resolvedDispatchMaxCallsPerTurn() {
        return dispatchMaxCallsPerTurn == null || dispatchMaxCallsPerTurn <= 0
                ? DEFAULT_MAX_CALLS : dispatchMaxCallsPerTurn;
    }

    /**
     * 意图是否在派单白名单里。
     *
     * <p>★ 白名单为空 ⇒ <b>不限制</b>（只受次数护栏约束）；
     * 非空 ⇒ 只有列出的意图能派单。</p>
     */
    public boolean allowsIntent(String intent) {
        if (dispatchAllowIntents == null || dispatchAllowIntents.isEmpty()) {
            return true;
        }
        if (intent == null) {
            return false;
        }
        String key = intent.trim().toLowerCase();
        for (String allowed : dispatchAllowIntents) {
            if (allowed != null && allowed.trim().toLowerCase().equals(key)) {
                return true;
            }
        }
        return false;
    }
}
