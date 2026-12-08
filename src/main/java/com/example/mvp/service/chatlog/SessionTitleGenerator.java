package com.example.mvp.service.chatlog;

/**
 * 会话标题生成 —— <b>站 11 阶段 B</b>。
 *
 * <h3>两种模式</h3>
 * <ul>
 *   <li>{@code truncate}（默认）：取首条用户消息、压掉空白、截断到 N 字。<b>零成本、零延迟</b>，
 *       不产生额外的模型调用；</li>
 *   <li>{@code model}：用模型把首条消息概括成标题（ragent 的 {@code ConversationTitleGenerator}
 *       就是这么做的）。<b>多一次模型调用</b>，质量更好但有成本与延迟。</li>
 * </ul>
 *
 * <p><b>当前实现只有 {@code truncate}</b>；{@code model} 模式留了开关位（配置
 * {@code mvp.chat-log.title-mode}），真正接模型时在这里加分支即可 ——
 * 不要为了「以后可能用得上」先写一个调模型的实现。</p>
 */
public final class SessionTitleGenerator {

    /** 模式：截断首条消息（默认）。 */
    public static final String MODE_TRUNCATE = "truncate";

    /** 模式：模型生成（尚未实现，配置成它会退回截断并打 WARN）。 */
    public static final String MODE_MODEL = "model";

    private SessionTitleGenerator() {
    }

    /**
     * 截断首条用户消息当标题。
     *
     * @param firstUserMessage 首条用户消息（可为空）
     * @param maxLength        最大字数（<=0 时用默认 30）
     * @return 标题；空消息时返回 {@link ChatSession#DEFAULT_TITLE}
     */
    public static String truncate(String firstUserMessage, int maxLength) {
        int cap = maxLength <= 0 ? 30 : maxLength;
        if (firstUserMessage == null || firstUserMessage.isBlank()) {
            return ChatSession.DEFAULT_TITLE;
        }
        // 压掉换行与连续空白 —— 标题里出现换行会撑坏侧栏布局
        String normalized = firstUserMessage.strip().replaceAll("\\s+", " ");
        if (normalized.length() <= cap) {
            return normalized;
        }
        // ⚠️ 不要把一个代理对（emoji / 生僻字）从中间切开 —— 会出现半个字符的乱码
        int cut = cap;
        if (Character.isHighSurrogate(normalized.charAt(cut - 1))) {
            cut -= 1;
        }
        return normalized.substring(0, cut) + "…";
    }
}
