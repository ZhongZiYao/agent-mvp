package com.example.mvp.agent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ★ 站 71：<b>意图识别参数</b>。
 *
 * <p>为什么单独一个类而不是塞进 {@link AgentProperties}：
 * {@code AgentProperties} 是「Agent 执行参数」（迭代上限 / 重试 / 权限模式），
 * 意图识别是<b>一个可选能力</b>，参数口径不同、开关独立，
 * 混在一起会让「改一个能力的开关要动执行参数类」这种耦合越来越难拆。</p>
 *
 * @param classifierEnabled  是否启用模型意图分类（默认关 —— 见下面的说明）
 * @param classifierTimeoutMs  单次分类的超时（毫秒）
 * @param classifierMaxIters  分类 Agent 的迭代上限（分类只需一轮出结构化结果）
 */
@ConfigurationProperties(prefix = "mvp.intent")
public record IntentProperties(
        Boolean classifierEnabled,
        Integer classifierTimeoutMs,
        Integer classifierMaxIters) {

    /** 缺省超时：5 秒。 */
    private static final int DEFAULT_TIMEOUT_MS = 5000;

    /**
     * 缺省迭代上限：2。
     *
     * <p>分类器只需要「调一次结构化输出工具」这一轮，
     * 给多了就是给模型机会绕圈烧 token。</p>
     */
    private static final int DEFAULT_MAX_ITERS = 2;

    /**
     * 分类器是否启用。
     *
     * <p><b>默认关</b>：分类器给<b>每一轮</b>加一次模型调用（延迟 + 成本），
     * 而它的收益（分组更准）必须靠实测说话 —— 站 71 的验收就是拿真实问法
     * 对比「规则组 vs 分类组」的差异与误伤。
     * 在没有实测结论之前，它只能是<b>默认关的增强</b>，不是默认开的主链路。</p>
     */
    public boolean resolvedClassifierEnabled() {
        return Boolean.TRUE.equals(classifierEnabled);
    }

    public int resolvedClassifierTimeoutMs() {
        return classifierTimeoutMs == null || classifierTimeoutMs <= 0 ? DEFAULT_TIMEOUT_MS : classifierTimeoutMs;
    }

    public int resolvedClassifierMaxIters() {
        return classifierMaxIters == null || classifierMaxIters <= 0 ? DEFAULT_MAX_ITERS : classifierMaxIters;
    }
}
