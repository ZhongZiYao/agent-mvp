package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 记忆与上下文相关配置 —— <b>站 11 阶段 B6</b>。
 *
 * <h3>★ 为什么压缩默认【关闭】</h3>
 * <p>上下文压缩要<b>调一次模型</b>做摘要（有成本、有延迟），而且它会改写发给模型的上下文 ——
 * 对「几十轮的短对话」来说完全没必要。
 * <b>默认关 ⇒ 不装数据库、不花钱也能跑，行为与改造前完全一致</b>；
 * 真有长对话时再显式打开 {@code MVP_MEMORY_COMPACTION_ENABLED=true}。</p>
 *
 * @param compactionEnabled        是否启用上下文压缩（默认 false）
 * @param compactionTriggerChars   上下文超过多少字符才触发压缩（默认 8000）
 * @param compactionKeepMessages   压缩时保留最近多少条消息（默认 6）
 * @param compactionSummaryMaxChars 摘要最多多少字符（默认 800）
 * @param compactionMaxMessageChars 压缩失败回退时，单条消息最多保留多少字符（默认 2000）
 */
@ConfigurationProperties(prefix = "mvp.memory")
public record MemoryProperties(
        Boolean compactionEnabled,
        Integer compactionTriggerChars,
        Integer compactionKeepMessages,
        Integer compactionSummaryMaxChars,
        Integer compactionMaxMessageChars) {

    private static final int DEFAULT_TRIGGER_CHARS = 8_000;
    private static final int DEFAULT_KEEP_MESSAGES = 6;
    private static final int DEFAULT_SUMMARY_MAX_CHARS = 800;
    private static final int DEFAULT_MAX_MESSAGE_CHARS = 2_000;

    /** 压缩是否启用（默认关）。 */
    public boolean resolvedCompactionEnabled() {
        return Boolean.TRUE.equals(compactionEnabled);
    }

    /** 触发阈值（字符数）。 */
    public int resolvedCompactionTriggerChars() {
        return compactionTriggerChars == null || compactionTriggerChars <= 0
                ? DEFAULT_TRIGGER_CHARS : compactionTriggerChars;
    }

    /** 压缩时保留最近多少条消息。 */
    public int resolvedCompactionKeepMessages() {
        return compactionKeepMessages == null || compactionKeepMessages <= 0
                ? DEFAULT_KEEP_MESSAGES : compactionKeepMessages;
    }

    /** 摘要最大字符数。 */
    public int resolvedCompactionSummaryMaxChars() {
        return compactionSummaryMaxChars == null || compactionSummaryMaxChars <= 0
                ? DEFAULT_SUMMARY_MAX_CHARS : compactionSummaryMaxChars;
    }

    /** 回退裁剪时单条消息保留的最大字符数。 */
    public int resolvedCompactionMaxMessageChars() {
        return compactionMaxMessageChars == null || compactionMaxMessageChars <= 0
                ? DEFAULT_MAX_MESSAGE_CHARS : compactionMaxMessageChars;
    }
}
