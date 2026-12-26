package com.example.mvp.identity.session;

import com.example.mvp.identity.entity.BadcaseDO;
import com.example.mvp.identity.entity.ChatSatisfactionDO;
import com.example.mvp.core.exception.ServiceException;
import com.example.mvp.identity.session.ChatMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 68：<b>反馈闭环</b>的单测。
 *
 * <p>钉四个失效模式：低分自动进坏案例 / 问题与答复由服务端取 / 会话归属校验（水平越权）/ 评分校验。</p>
 */
class FeedbackServiceTest {

    private static ChatMessage userMsg(String userId, String content) {
        return ChatMessage.user("s1", userId, content);
    }

    private static ChatMessage assistantMsg(String content) {
        return assistantMsg("u1", content);
    }

    private static ChatMessage assistantMsg(String userId, String content) {
        return ChatMessage.assistant("s1", userId, content, "completed");
    }

    /** 记下写入的假存储。 */
    private static final class FakeStore implements FeedbackService.FeedbackStore {
        private final List<ChatMessage> messages;
        ChatSatisfactionDO satisfaction;
        BadcaseDO badcase;

        FakeStore(List<ChatMessage> messages) {
            this.messages = messages;
        }

        @Override
        public void insertSatisfaction(ChatSatisfactionDO row) {
            satisfaction = row;
        }

        @Override
        public void insertBadcase(BadcaseDO row) {
            badcase = row;
        }

        @Override
        public List<ChatSatisfactionDO> listByUser(String userId, int limit) {
            return satisfaction == null ? List.of() : List.of(satisfaction);
        }

        @Override
        public List<ChatSatisfactionDO> listAll(int limit) {
            return satisfaction == null ? List.of() : List.of(satisfaction);
        }

        @Override
        public List<BadcaseDO> listBadcases(String status, int limit) {
            return badcase == null ? List.of() : List.of(badcase);
        }

        @Override
        public List<ChatMessage> messagesOf(String sessionId, int limit) {
            return messages;
        }
    }

    @Test
    @DisplayName("站68-01：正常提交 ⇒ 落一条满意度（高分不进坏案例）")
    void submitStoresSatisfaction() {
        FakeStore store = new FakeStore(List.of(userMsg("u1", "我的订单到哪了"),
                assistantMsg("已发货")));
        FeedbackService service = new FeedbackService(store);

        FeedbackService.Result result = service.submit("u1", "s1", 5, "很好", null);

        assertTrue(result.recorded());
        assertEquals(false, result.badcase(), "高分不该进坏案例");
        assertNotNull(store.satisfaction);
        assertEquals(5, store.satisfaction.getRating());
        assertEquals("u1", store.satisfaction.getUserId());
        assertNull(store.badcase, "高分不该有坏案例行");
    }

    @Test
    @DisplayName("站68-02：★ 低分（≤2）⇒ 自动落坏案例，且问题/答复由服务端取")
    void lowRatingCreatesBadcase() {
        FakeStore store = new FakeStore(List.of(userMsg("u1", "我的退款批了吗"),
                assistantMsg("已通过审核")));
        FeedbackService service = new FeedbackService(store);

        FeedbackService.Result result = service.submit("u1", "s1", 2, "答错了", "答错了");

        assertTrue(result.badcase());
        assertNotNull(store.badcase);
        assertEquals("我的退款批了吗", store.badcase.getQuestion(), "★ 问题要从会话里取，不信前端");
        assertEquals("已通过审核", store.badcase.getAnswer(), "★ 答复要从会话里取，不信前端");
        assertEquals("答错了", store.badcase.getReason());
        assertEquals("OPEN", store.badcase.getStatus());
    }

    @Test
    @DisplayName("站68-03：★ 别人的会话 ⇒ 拒绝（水平越权）")
    void foreignSessionIsRejected() {
        // ★ 助手消息也属于 u2（会话主人）⇒ 归属校验【不能】被助手消息顶包
        FakeStore store = new FakeStore(List.of(userMsg("u2", "别人的会话"),
                assistantMsg("u2", "答")));
        FeedbackService service = new FeedbackService(store);

        assertThrows(ServiceException.class, () -> service.submit("u1", "s2", 1, "不好", null),
                "★ 别人的会话不能提交反馈");
        assertNull(store.satisfaction, "被拒时不该写任何东西");
    }

    @Test
    @DisplayName("站68-04：评分非法（不在 1~5）⇒ 拒绝")
    void invalidRatingIsRejected() {
        FakeStore store = new FakeStore(List.of(userMsg("u1", "q"), assistantMsg("a")));
        FeedbackService service = new FeedbackService(store);

        assertThrows(ServiceException.class, () -> service.submit("u1", "s1", 0, null, null));
        assertThrows(ServiceException.class, () -> service.submit("u1", "s1", 6, null, null));
        assertThrows(ServiceException.class, () -> service.submit("u1", "s1", null, null, null));
        assertNull(store.satisfaction);
    }

    @Test
    @DisplayName("站68-05：均分口径 —— 只看有评分的会话，没有则 null")
    void averageRatingIgnoresMissingRatings() {
        FakeStore store = new FakeStore(List.of());
        FeedbackService service = new FeedbackService(store);
        assertNull(service.averageRating(List.of()), "没有评分 ⇒ null（不是 0）");

        ChatSatisfactionDO a = new ChatSatisfactionDO();
        a.setRating(4);
        ChatSatisfactionDO b = new ChatSatisfactionDO();
        b.setRating(5);
        ChatSatisfactionDO c = new ChatSatisfactionDO();
        assertEquals(4.5, service.averageRating(List.of(a, b, c)), "★ 只算有评分的");
    }
}
