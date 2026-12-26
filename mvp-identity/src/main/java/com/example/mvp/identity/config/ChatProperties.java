package com.example.mvp.identity.config;

/**
 * ★ 模块化重构：<b>会话与并发控制的配置参数</b>（从 ChatConfig 里提出来成独立类）。
 *
 * <p>为什么提出来：会话服务在 identity 模块，而 ChatConfig 在 agent 模块
 * ⇒ 直接引用会形成 {@code identity → agent} 的反向依赖（agent 已经依赖 identity）。
 * ⇒ 参数归【使用方】identity，agent 侧的 ChatConfig 反过来 import 它。</p>
 */
@org.springframework.boot.context.properties.ConfigurationProperties(prefix = "mvp.chat-log")
public record ChatProperties(
        String store,
        Integer maxConcurrentSessions,
        Integer sessionLockWaitSeconds,
        Integer historyPageSize,
        String titleMode,
        Integer titleMaxLength) {

    /**
     * 默认并发上限 —— ★ 站 40：用户需求改为 <b>同时只允许 1 个会话在跑</b>。
     *
     * <p>【为什么从 5 改成 1】实测里多个对话并发时它们会互相干扰（回复被截断/串台），
     * 而真实客服场景中用户只会开一个会话咨询 ⇒ 与其让它们抢同一份状态，
     * 不如<b>后来的直接被拒</b>（11003），界面给一句「已有会话在进行中」。</p>
     */
    private static final int DEFAULT_MAX_CONCURRENT = 1;
    private static final int DEFAULT_LOCK_WAIT_SECONDS = 30;
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int DEFAULT_TITLE_MAX_LENGTH = 30;

    public String resolvedStore() {
        return store == null || store.isBlank() ? "memory" : store.trim();
    }

    public int resolvedMaxConcurrentSessions() {
        return maxConcurrentSessions == null || maxConcurrentSessions <= 0
                ? DEFAULT_MAX_CONCURRENT : maxConcurrentSessions;
    }

    public long resolvedSessionLockWaitSeconds() {
        return sessionLockWaitSeconds == null ? DEFAULT_LOCK_WAIT_SECONDS : sessionLockWaitSeconds;
    }

    public int resolvedHistoryPageSize() {
        return historyPageSize == null || historyPageSize <= 0
                ? DEFAULT_PAGE_SIZE : Math.min(historyPageSize, 200);
    }

    /** ★ 阶段 B：标题模式（目前只有 truncate；model 留开关位）。 */
    public String resolvedTitleMode() {
        return titleMode == null || titleMode.isBlank() ? "truncate" : titleMode.trim();
    }

    /** ★ 阶段 B：标题最大字数（上限 128，与 cs_session.title 列宽一致）。 */
    public int resolvedTitleMaxLength() {
        return titleMaxLength == null || titleMaxLength <= 0
                ? DEFAULT_TITLE_MAX_LENGTH : Math.min(titleMaxLength, 128);
    }
}
