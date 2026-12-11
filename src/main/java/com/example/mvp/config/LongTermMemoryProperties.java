package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ★ 站 32 阶段二：<b>长期记忆配置</b>（{@code mvp.long-term-memory} 段）。
 *
 * <p>★ <b>刻意独立于 {@code mvp.memory}</b>：上下文预算（{@link MemoryProperties}）
 * 管的是「一轮对话有多长」，长期记忆管的是「跨会话记多少」——
 * <b>两件事的量纲、生命周期、开关都不同</b>，混在一段里迟早互相干扰。</p>
 *
 * <p>★ 站 32 阶段八：<b>注入口径退回「全量注入」</b>（对齐 ragent）——
 * 长期记忆的量本来就不大，全量带进去<b>不会漏</b>；
 * 相关召回是<b>规模问题</b>的解（Mem0 的「召回省 51~72% token」是在 500 条量级上测的）。
 * 记忆攒到几十上百条、噪声开始挤占上下文时，再引入召回。</p>
 *
 * @param enabled         总开关（<b>默认开</b>：这个 demo 要的就是「说过的话能被记住」看得见）
 * @param extractMinTurns 抽取门槛：该用户待整理的发言够这么多条才值得叫一次模型（默认 3）
 * @param maxChars        记忆块字符上限（<b>按渲染后算</b>，默认 1500）
 * @param maxItems        记忆条数上限（默认 50）
 * @param backgroundLimit 裁决时带多少条背景消息（默认 20）
 * @param retentionDays   保留期（天，默认 90）—— 记忆是个人信息，不能无限期留存
 * @param cleanupEnabled  是否开启定时清理
 */
@ConfigurationProperties(prefix = "mvp.long-term-memory")
public record LongTermMemoryProperties(
        Boolean enabled,
        Integer extractMinTurns,
        Integer maxChars,
        Integer maxItems,
        Integer backgroundLimit,
        Integer retentionDays,
        Boolean cleanupEnabled) {

    private static final int DEFAULT_EXTRACT_MIN_TURNS = 3;
    private static final int DEFAULT_MAX_CHARS = 1500;
    private static final int DEFAULT_MAX_ITEMS = 50;
    private static final int DEFAULT_BACKGROUND_LIMIT = 20;
    /** ★ 站 32 阶段四：保留期（天）。默认 90 天 —— 记忆是个人信息，不能无限期留存。 */
    private static final int DEFAULT_RETENTION_DAYS = 90;

    /** 总开关（默认开）。 */
    public boolean resolvedEnabled() {
        return enabled == null || enabled;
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

    /**
     * ★ 站 32 阶段四：<b>保留期（天）</b>。
     *
     * <p>记忆是从用户自己的话里抽出来的个人信息 ⇒ 不能无限期留存。
     * customer_work 用 180 天；本项目取 90 天（demo 数据量小，留更短）。</p>
     */
    public int resolvedRetentionDays() {
        return retentionDays == null ? DEFAULT_RETENTION_DAYS : retentionDays;
    }

    /** 是否开启定时清理。 */
    public boolean resolvedCleanupEnabled() {
        return cleanupEnabled == null || cleanupEnabled;
    }
}
