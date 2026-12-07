package com.example.mvp.controller;

import com.example.mvp.common.Result;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.service.chatlog.ChatMessage;
import com.example.mvp.service.chatlog.ChatSessionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 会话历史端点 —— <b>游标翻页</b>。
 *
 * <h3>★ 为什么是「翻页」而不是「一次全给」</h3>
 * <p>长会话可能有几百条消息。一次全给会让响应体膨胀到 MB 级，
 * 而且前端要一次性渲染几百个 DOM 节点 —— 首屏会卡。</p>
 *
 * <p>游标用<b>自增主键</b>（{@code beforeId}）而不是 {@code OFFSET}：
 * 后者在表变大后越来越慢，且<b>翻页期间有新消息插入会导致重复/漏读</b>。</p>
 *
 * <h3>★ 归属校验</h3>
 * <p>⚠️ <b>必须校验「这个会话是不是当前用户的」</b> ——
 * 否则改一下 URL 里的 sessionId 就能读到别人的对话记录。
 * 这是「水平越权」，是这类端点最容易漏的洞。</p>
 */
@RestController
public class SessionController {

    private final ChatSessionService chatSessionService;

    public SessionController(ChatSessionService chatSessionService) {
        this.chatSessionService = chatSessionService;
    }

    /**
     * 查某个会话的历史消息。
     *
     * @param sessionId 会话号
     * @param beforeId  游标：只取比它更早的；不传取最新一页
     * @param limit     本页条数（不传用配置的默认值）
     */
    @GetMapping("/api/sessions/{sessionId}/messages")
    public Result<HistoryReply> messages(
            @PathVariable String sessionId,
            @RequestParam(required = false) Long beforeId,
            @RequestParam(required = false) Integer limit,
            HttpServletRequest httpRequest) {

        String userId = AuthInterceptor.currentUserId(httpRequest);

        // ★ 归属校验：不是自己的会话 ⇒ 拒绝（不泄露「存在」这件事）
        if (!chatSessionService.ownsSession(userId, sessionId)) {
            throw new com.example.mvp.exception.ClientException(
                    com.example.mvp.common.ErrorCode.UNAUTHORIZED, "无权访问该会话");
        }

        int pageSize = limit == null || limit <= 0 ? 20 : Math.min(limit, 200);
        List<ChatMessage> messages = chatSessionService.history(sessionId, beforeId, pageSize);
        long total = chatSessionService.messageCount(sessionId);

        // 还有更早的？—— 看本页最小 id 之前是否还有消息
        Long nextCursor = messages.isEmpty() ? null : messages.get(0).id();
        boolean hasMore = nextCursor != null && total > messages.size()
                && chatSessionService.hasOlderThan(sessionId, nextCursor);

        return Result.success(new HistoryReply(sessionId, messages, hasMore, nextCursor));
    }

    /** 历史响应。 */
    public record HistoryReply(String sessionId, List<ChatMessage> messages,
                               boolean hasMore, Long nextCursor) {
    }
}
