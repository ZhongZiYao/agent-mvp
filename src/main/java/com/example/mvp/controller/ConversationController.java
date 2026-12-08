package com.example.mvp.controller;

import com.example.mvp.common.Result;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.service.chatlog.ChatSession;
import com.example.mvp.service.chatlog.ChatSessionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 会话端点 —— <b>站 11 阶段 B</b>。
 *
 * <h3>★ 没有「创建会话」接口（这是刻意的）</h3>
 * <p>参考 ragent：会话在<b>第一条消息到达时</b>由 {@code ChatSessionService#ensureSession}
 * 创建，前端把「新的空对话窗口」表示成 {@code currentSessionId = null}。
 * 这样侧栏永远不会出现一堆空会话，前端重复点「新建对话」也不会产生垃圾数据。</p>
 *
 * <h3>★ 三个端点都要过归属校验</h3>
 * <p>读历史、关会话都先校验「这个会话是不是你的」——
 * 否则改一下 URL 里的 sessionId 就能读到别人的对话（水平越权）。
 * 不属于你的会话与「会话不存在」返回<b>同一句</b>，不泄露「存在」这件事。</p>
 */
@RestController
public class ConversationController {

    private final ChatSessionService chatSessionService;

    public ConversationController(ChatSessionService chatSessionService) {
        this.chatSessionService = chatSessionService;
    }

    /**
     * 当前用户的会话列表（最近活跃倒序）。
     *
     * @param limit 本页条数（默认 20，上限 200）
     */
    @GetMapping("/api/conversations")
    public Result<List<ConversationVO>> list(@RequestParam(required = false) Integer limit,
                                             HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        int cap = limit == null || limit <= 0 ? 20 : Math.min(limit, 200);
        List<ConversationVO> out = chatSessionService.listConversations(userId, cap).stream()
                .map(ConversationVO::from)
                .toList();
        return Result.success(out);
    }

    /**
     * 某个会话的历史消息（游标翻页）。
     *
     * @param sessionId 会话号
     * @param beforeId  游标：只取比它更早的；不传取最新一页
     * @param limit     本页条数（不传用配置的默认值）
     */
    @GetMapping("/api/conversations/{sessionId}/messages")
    public Result<ChatSessionService.HistoryPage> messages(
            @PathVariable String sessionId,
            @RequestParam(required = false) Long beforeId,
            @RequestParam(required = false) Integer limit,
            HttpServletRequest httpRequest) {

        String userId = AuthInterceptor.currentUserId(httpRequest);

        // ★ 归属校验：不是自己的会话 ⇒ 拒绝（与「不存在」同一句）
        if (!chatSessionService.ownsSession(userId, sessionId)) {
            throw new com.example.mvp.exception.ClientException(
                    com.example.mvp.common.ErrorCode.UNAUTHORIZED, "无权访问该会话");
        }
        return Result.success(chatSessionService.historyPage(sessionId, beforeId, limit));
    }

    /** 关闭会话（软删：status = CLOSED）。 */
    @DeleteMapping("/api/conversations/{sessionId}")
    public Result<Void> delete(@PathVariable String sessionId, HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        chatSessionService.closeConversation(userId, sessionId);
        return Result.success(null);
    }

    /** 会话列表项（前端侧栏用）。 */
    public record ConversationVO(String sessionId, String title, String status,
                                 Long createdAtMs, Long lastTimeMs) {

        static ConversationVO from(ChatSession session) {
            return new ConversationVO(session.sessionId(),
                    session.title() == null || session.title().isBlank()
                            ? ChatSession.DEFAULT_TITLE : session.title(),
                    session.status(), session.createdAtMs(), session.updatedAtMs());
        }
    }
}
