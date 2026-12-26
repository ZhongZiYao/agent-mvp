package com.example.mvp.identity.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.entity.BadcaseDO;
import com.example.mvp.identity.entity.ChatSatisfactionDO;
import com.example.mvp.core.entity.DeadLetterDO;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.core.mq.DeadLetterService;
import com.example.mvp.identity.session.FeedbackService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 68：<b>反馈与死信</b>的接口。
 *
 * <h3>两类口径，别混</h3>
 * <ul>
 *   <li><b>用户端</b>（{@code POST /api/chat/feedback}）：给本轮会话打分；
 *       低分自动落坏案例 ⇒ 用户只管打分，分类是系统的事；</li>
 *   <li><b>管理端</b>（其余三个）：跨用户看反馈/坏案例/死信
 *       ⇒ 标了 {@link RequireAdmin}（与 {@code ApprovalController} 同一套兜底）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api")
public class FeedbackController {

    private final FeedbackService feedbackService;
    private final DeadLetterService deadLetterService;

    public FeedbackController(FeedbackService feedbackService, DeadLetterService deadLetterService) {
        this.feedbackService = feedbackService;
        this.deadLetterService = deadLetterService;
    }

    /** 用户端：给某个会话打分（1~5）。 */
    public record FeedbackRequest(String sessionId, Integer rating, String comment, String reason) {
    }

    @PostMapping("/chat/feedback")
    public Result<Map<String, Object>> submit(@RequestBody FeedbackRequest request,
                                              HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        FeedbackService.Result result = feedbackService.submit(userId, request.sessionId(),
                request.rating(), request.comment(), request.reason());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("recorded", result.recorded());
        body.put("badcase", result.badcase());
        return Result.success(body);
    }

    /** 用户端：我自己的评价。 */
    @GetMapping("/chat/feedback")
    public Result<List<ChatSatisfactionDO>> mine(@RequestParam(required = false) Integer limit,
                                                 HttpServletRequest httpRequest) {
        return Result.success(feedbackService.listMine(AuthInterceptor.currentUserId(httpRequest),
                limit == null ? 20 : limit));
    }

    /** 管理端：全部反馈 + 坏案例 + 均分。 */
    @RequireAdmin
    @GetMapping("/feedback")
    public Result<Map<String, Object>> all(@RequestParam(required = false) Integer limit) {
        int cap = limit == null ? 50 : limit;
        List<ChatSatisfactionDO> ratings = feedbackService.listAll(cap);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ratings", ratings);
        body.put("badcases", feedbackService.listBadcases("OPEN", cap));
        body.put("averageRating", feedbackService.averageRating(ratings));
        return Result.success(body);
    }

    /** 管理端：死信列表。 */
    @RequireAdmin
    @GetMapping("/dead-letters")
    public Result<List<DeadLetterDO>> deadLetters(@RequestParam(required = false) Integer limit,
                                                  @RequestParam(required = false) String status) {
        return Result.success(deadLetterService.list(status, limit == null ? 50 : limit));
    }

    /** 管理端：把一条死信标记为「已处理」。 */
    @RequireAdmin
    @PostMapping("/dead-letters/{id}/ignore")
    public Result<Map<String, Object>> ignore(@PathVariable Long id) {
        return Result.success(Map.of("ignored", deadLetterService.markIgnored(id)));
    }
}
