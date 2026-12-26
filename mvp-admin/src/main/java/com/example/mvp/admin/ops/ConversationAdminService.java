package com.example.mvp.admin.ops;

import com.example.mvp.core.support.RowViews;
import com.example.mvp.identity.mapper.ChatMessageMapper;
import com.example.mvp.identity.mapper.ChatSessionMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 101：<b>管理员视角的会话与消息</b>（跨用户）。
 *
 * <h3>★ 它与用户侧端点的区别只有一处，但很关键</h3>
 * <p>用户侧 {@code /api/conversations} <b>按当前登录用户过滤</b>（「我的会话」）；
 * 管理侧要<b>跨用户</b>看 ⇒ 必须绕过用户范围过滤
 * ⇒ <b>绕过之后就必须有 {@code @RequireAdmin} 守着</b>（这两件事是一对）。</p>
 *
 * <h3>★ 正文为什么要截断</h3>
 * <p>{@code cs_message.content} 存的是<b>用户原文与答复原文</b> ⇒ 可能含手机号、地址等个人信息
 * ⇒ 管理台要看「用户到底说了什么」是合理需求，但<b>没必要整篇搬运</b>
 * ⇒ 截断到 {@link #CONTENT_MAX_CHARS} 字并标注「已截断」；
 * 页面同时提示「这里可能含敏感信息」。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ConversationAdminService {

    /** 正文最多返回多少字（★ 超出即截断并标注）。 */
    public static final int CONTENT_MAX_CHARS = 500;

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;

    public ConversationAdminService(ChatSessionMapper sessionMapper, ChatMessageMapper messageMapper) {
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
    }

    /**
     * 会话列表（跨用户）。
     *
     * @param keyword 按会话号 / 用户 / 标题模糊过滤（可空）
     */
    public Map<String, Object> pageSessions(int limit, int offset, String keyword) {
        int size = limit <= 0 ? 20 : Math.min(limit, 200);
        int from = offset <= 0 ? 0 : offset;
        String key = keyword == null || keyword.isBlank() ? null : keyword.trim();
        List<Map<String, Object>> rows = RowViews.camelizeAll(sessionMapper.adminPage(size, from, key));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("total", sessionMapper.countAdmin(key));
        out.put("limit", size);
        out.put("offset", from);
        out.put("口径", "分母 = 符合过滤条件的会话总数；turns = 该会话里【用户】消息数（一条用户消息算一轮）");
        return out;
    }

    /**
     * 某个会话的消息（跨用户，正序）。
     *
     * <p>★ 正文截断到 {@link #CONTENT_MAX_CHARS} 字。</p>
     */
    public Map<String, Object> pageMessages(String sessionId, int limit, int offset) {
        int size = limit <= 0 ? 50 : Math.min(limit, 500);
        int from = offset <= 0 ? 0 : offset;
        List<Map<String, Object>> rows = RowViews.camelizeAll(messageMapper.adminPageBySession(sessionId, size, from));
        for (Map<String, Object> row : rows) {
            Object content = row.get("content");
            String text = content == null ? "" : String.valueOf(content);
            boolean truncated = text.length() > CONTENT_MAX_CHARS;
            row.put("content", truncated ? text.substring(0, CONTENT_MAX_CHARS) : text);
            row.put("truncated", truncated);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("total", messageMapper.countBySession(sessionId));
        out.put("limit", size);
        out.put("offset", from);
        out.put("口径", "分母 = 该会话的消息总数；★ 正文超过 " + CONTENT_MAX_CHARS
                + " 字会被截断（truncated=true）");
        return out;
    }
}
