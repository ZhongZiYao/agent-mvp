package com.example.mvp.identity.session;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站 9：<b>消息存储（内存实现）</b>的测试。
 *
 * <p>重点验两条：<b>游标翻页不重复不漏</b>、<b>主键单调递增</b>
 * （后者是游标能成立的前提）。</p>
 */
class InMemoryChatMessageStoreTest {

    @Test
    @DisplayName("站9-15：追加返回回填了主键的副本，主键单调递增")
    void appendReturnsMonotonicIds() {
        ChatMessageStore store = new InMemoryChatMessageStore();

        ChatMessage a = store.append(ChatMessage.user("s1", "u1", "第一条"));
        ChatMessage b = store.append(ChatMessage.assistant("s1", "u1", "答复", "MODEL_STOP"));

        assertNotNull(a.id(), "落库后必须回填主键 —— 它是后续翻页的游标");
        assertNotNull(b.id());
        assertTrue(b.id() > a.id(), "主键必须单调递增");
        assertEquals("USER", a.role());
        assertEquals("ASSISTANT", b.role());
    }

    @Test
    @DisplayName("站9-16：按业务消息号精确查")
    void findByMessageId() {
        ChatMessageStore store = new InMemoryChatMessageStore();
        ChatMessage m = store.append(ChatMessage.user("s1", "u1", "内容"));

        assertTrue(store.findByMessageId(m.messageId()).isPresent());
        assertTrue(store.findByMessageId("不存在").isEmpty());
        assertTrue(store.findByMessageId(null).isEmpty());
    }

    @Test
    @DisplayName("站9-17：★ 游标翻页 —— 不重复、不漏、升序返回")
    void cursorPaginationIsCorrect() {
        ChatMessageStore store = new InMemoryChatMessageStore();
        for (int i = 1; i <= 10; i++) {
            store.append(ChatMessage.user("s1", "u1", "消息" + i));
        }

        // 第一页：最新 4 条（返回升序）
        List<ChatMessage> page1 = store.findBySession("s1", null, 4);
        assertEquals(4, page1.size());
        assertEquals("消息7", page1.get(0).content(), "第一页应是 7~10，按升序");
        assertEquals("消息10", page1.get(3).content());

        // 第二页：以第一页最小 id 为游标
        Long cursor = page1.get(0).id();
        List<ChatMessage> page2 = store.findBySession("s1", cursor, 4);
        assertEquals(4, page2.size());
        assertEquals("消息3", page2.get(0).content(), "第二页应是 3~6");
        assertEquals("消息6", page2.get(3).content());

        // ★ 不重复：第一页的 id 与第二页无交集
        for (ChatMessage m1 : page1) {
            for (ChatMessage m2 : page2) {
                assertTrue(!m1.id().equals(m2.id()), "两页之间不应重复");
            }
        }

        // 第三页：剩 2 条
        List<ChatMessage> page3 = store.findBySession("s1", page2.get(0).id(), 4);
        assertEquals(2, page3.size());
        assertEquals("消息1", page3.get(0).content());
    }

    @Test
    @DisplayName("站9-18：翻页期间新增消息不影响已取到的页（游标只依赖 id 单调性）")
    void newMessagesDoNotBreakPagination() {
        ChatMessageStore store = new InMemoryChatMessageStore();
        for (int i = 1; i <= 5; i++) {
            store.append(ChatMessage.user("s1", "u1", "旧" + i));
        }

        List<ChatMessage> page1 = store.findBySession("s1", null, 3);
        Long cursor = page1.get(0).id();

        // 翻页期间有新消息进来
        store.append(ChatMessage.user("s1", "u1", "新1"));
        store.append(ChatMessage.user("s1", "u1", "新2"));

        List<ChatMessage> page2 = store.findBySession("s1", cursor, 3);

        // 第二页不应包含新消息（它们 id 更大，在游标之后）
        for (ChatMessage m : page2) {
            assertTrue(m.content().startsWith("旧"),
                    "第二页不应出现翻页期间新增的消息，实际: " + m.content());
        }
    }

    @Test
    @DisplayName("站9-19：不同会话互不干扰")
    void sessionsAreIsolated() {
        ChatMessageStore store = new InMemoryChatMessageStore();
        store.append(ChatMessage.user("s1", "u1", "会话1"));
        store.append(ChatMessage.user("s2", "u1", "会话2"));

        assertEquals(1, store.findBySession("s1", null, 10).size());
        assertEquals(1, store.findBySession("s2", null, 10).size());
        assertEquals(0, store.findBySession("s3", null, 10).size());
        assertEquals(1, store.countBySession("s1"));
    }

    @Test
    @DisplayName("站9-20：limit 被 clamp 到 200 以内（防止一次拉爆内存）")
    void limitIsClamped() {
        ChatMessageStore store = new InMemoryChatMessageStore();
        for (int i = 0; i < 250; i++) {
            store.append(ChatMessage.user("s1", "u1", "m" + i));
        }

        assertEquals(200, store.findBySession("s1", null, 9999).size(),
                "单页不得超过 200 条");
        assertEquals(50, store.findBySession("s1", null, 0).size(),
                "limit<=0 时用默认 50");
    }
}
