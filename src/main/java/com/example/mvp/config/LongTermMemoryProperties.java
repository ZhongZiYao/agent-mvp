package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ★ 站 32 阶段二：<b>长期记忆配置</b>（{@code mvp.long-term-memory} 段）。
 *
 * <p>★ <b>刻意独立于 {@code mvp.memory}</b>：上下文预算（{@link MemoryProperties}）
 * 管的是「一轮对话有多长」，长期记忆管的是「跨会话记多少」——
 * <b>两件事的量纲、生命周期、开关都不同</b>，混在一段里迟早互相干扰。</p>
 *
 * @param enabled         总开关（<b>默认关</b>：抽取要调一次模型，有成本）
 * @param extractMinTurns 抽取门槛：该用户待整理的发言够这么多条才值得叫一次模型（默认 3）
 * @param maxChars        记忆块字符上限（<b>按渲染后算</b>，默认 1500）
 * @param maxItems        记忆条数上限（默认 50）
 * @param backgroundLimit 裁决时带多少条背景消息（默认 20）
 */
@ConfigurationProperties(prefix = "mvp.long-term-memory")
public record LongTermMemoryProperties(
        Boolean enabled,
        Integer extractMinTurns,
        Integer maxChars,
        Integer maxItems,
        Integer backgroundLimit) {

    private static final int DEFAULT_EXTRACT_MIN_TURNS = 3;
    private static final int DEFAULT_MAX_CHARS = 1500;
    private static final int DEFAULT_MAX_ITEMS = 50;
    private static final int DEFAULT_BACKGROUND_LIMIT = 20;

    /** 总开关（默认关）。 */
    public boolean resolvedEnabled() {
        return Boolean.TRUE.equals(enabled);
    }

    /** 抽取门槛（条）。 */
    public int resolvedExtractMinTurns() {
        return extractMinTurns == null || extractMinTurns <= 0
                ? DEFAULT_EXTRACT_MIN_TURNS : extractMinTurns;
    }

    /** 记忆块字符上限（按渲染后算）。 */
    public int resolvedMaxChars() {
        return maxChars == null || maxChars <= 0 ? DEFAULT_MAX_CHARS : maxChars;
    }

    /** 记忆条数上限。 */
    public int resolvedMaxItems() {
        return maxItems == null || maxItems <= 0 ? DEFAULT_MAX_ITEMS : maxItems;
    }

    /** 背景消息条数。 */
    public int resolvedBackgroundLimit() {
        return backgroundLimit == null || backgroundLimit <= 0
                ? DEFAULT_BACKGROUND_LIMIT : backgroundLimit;
    }
}
