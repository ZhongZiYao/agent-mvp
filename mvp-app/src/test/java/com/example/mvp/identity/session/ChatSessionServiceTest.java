package com.example.mvp.identity.session;

import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.agent.config.ChatConfig;
import com.example.mvp.core.concurrency.SessionLock;
import com.example.mvp.core.concurrency.UserConcurrencyGate;
import com.example.mvp.core.exception.ClientException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 11：会话归属 —— <b>写路径也要校验</b>。
 *
 * <p>改造前两条出口各自有一份 {@code resolveSessionId}，且都不做归属校验：
 * 前端传什么会话号就往什么会话里写。配合 {@code ownsSession} 的
 * 「会话里有我的消息就算我的」判定，<b>A 往 B 的会话写一条就能读到 B 的全部历史</b>。</p>
 *
 * <p>本类钉住三件事：① 会话号由服务端生成；② 别人的会话写不进去；
 * ③ {@code ownsSession} 的判定必须精确（长会话里自己的消息在很早的位置时也要认）。</p>
 */
class ChatSessionServiceTest {

    /** 阶段 B 之前的三参构造已作废：现在还要给会话存储与标题配置。 */
    private static ChatSessionService service(ChatMessageStore store) {
        return service(store, new InMemoryChatSessionStore());
    }

    private static ChatSessionService service(ChatMessageStore store, ChatSessionStore sessionStore) {
        return new ChatSessionService(store, sessionStore,
                new SessionLock(1), new UserConcurrencyGate(5),
                new ChatConfig.ChatProperties("memory", 5, 1, 20, "truncate", 30));
    }

    @Test
    @DisplayName("★ 不传会话号：服务端生成，且带用户标识前缀")
    void blankSessionIdIsGeneratedByServer() {
        ChatSessionService svc = service(new InMemoryChatMessageStore());

        String id = svc.resolveWritableSession(null, "u-alice");

        assertTrue(id.startsWith("u-alice-"), "会话号必须由服务端生成并带用户前缀，实际: " + id);
        assertTrue(id.length() > "u-alice-".length());
    }

    @Test
    @DisplayName("空会话（还没人说话）放行 —— 新会话本来就没人拥有")
    void emptySessionIsWritable() {
        ChatSessionService svc = service(new InMemoryChatMessageStore());

        assertEquals("web-legacy01", svc.resolveWritableSession("  web-legacy01  ", "u-alice"));
    }

    @Test
    @DisplayName("★ 自己的会话可以继续写")
    void ownSessionIsWritable() {
        InMemoryChatMessageStore store = new InMemoryChatMessageStore();
        store.append(ChatMessage.user("s-1", "u-alice", "第一句"));
        ChatSessionService svc = service(store);

        assertEquals("s-1", svc.resolveWritableSession("s-1", "u-alice"));
    }

    @Test
    @DisplayName("★ 别人的会话：拒绝写入（这是原越权洞的正解）")
    void foreignSessionIsRejected() {
        InMemoryChatMessageStore store = new InMemoryChatMessageStore();
        store.append(ChatMessage.user("s-bob", "u-bob", "bob 的第一句"));
        ChatSessionService svc = service(store);

        ClientException e = assertThrows(ClientException.class,
                () -> svc.resolveWritableSession("s-bob", "u-alice"));

        assertEquals(ErrorCode.UNAUTHORIZED, e.getCode());
        assertFalse(e.getMessage().contains("s-bob"), "不泄露会话是否存在");
    }

    @Test
    @DisplayName("★ 别人的服务端格式会话号：即使还是空的也拒绝（纵深防御）")
    void foreignServerFormattedIdIsRejectedEvenWhenEmpty() {
        ChatSessionService svc = service(new InMemoryChatMessageStore());

        ClientException e = assertThrows(ClientException.class,
                () -> svc.resolveWritableSession("u-bob-abcd1234", "u-alice"));

        assertEquals(ErrorCode.UNAUTHORIZED, e.getCode());
    }

    @Test
    @DisplayName("未登录：直接拒")
    void anonymousIsRejected() {
        ChatSessionService svc = service(new InMemoryChatMessageStore());

        assertThrows(ClientException.class, () -> svc.resolveWritableSession("s-1", null));
        assertThrows(ClientException.class, () -> svc.resolveWritableSession("s-1", "  "));
    }

    @Test
    @DisplayName("★ ownsSession 必须精确：自己的消息在第 201 条之前也要认")
    void ownershipIsExactForLongSessions() {
        InMemoryChatMessageStore store = new InMemoryChatMessageStore();
        // alice 的消息在最前面，后面 205 条都是 bob 的
        store.append(ChatMessage.user("s-long", "u-alice", "alice 的第一句"));
        for (int i = 0; i < 205; i++) {
            store.append(ChatMessage.user("s-long", "u-bob", "bob 的第 " + i + " 句"));
        }
        ChatSessionService svc = service(store);

        // 旧实现只翻最近 200 条 ⇒ 这里会误判 false（自己的会话打不开）
        assertTrue(svc.ownsSession("u-alice", "s-long"),
                "自己的消息在很早的位置时，归属判定必须仍然为 true");
        assertFalse(svc.ownsSession("u-carol", "s-long"));
        assertFalse(svc.ownsSession("u-alice", "s-not-exist"));
    }

    // ── ★ 阶段 B：会话实体（cs_session）─────────────────────────────────

    @Test
    @DisplayName("★ 不预创建空会话：会话行在首条消息时才创建，且幂等")
    void sessionRowIsCreatedOnFirstMessageIdempotently() {
        ChatSessionService svc = service(new InMemoryChatMessageStore(), new InMemoryChatSessionStore());

        ChatSession first = svc.ensureSession("s-1", "u-alice", "我的订单 SO202611250001 到哪了？");
        assertEquals("u-alice", first.userId());
        assertTrue(first.title().startsWith("我的订单"), "标题取首条用户消息，实际: " + first.title());

        // 再调一次（后续消息）：不新建、不改标题、不改归属
        ChatSession again = svc.ensureSession("s-1", "u-alice", "第二条消息不该改标题");
        assertEquals(first.sessionId(), again.sessionId());
        assertEquals(first.title(), again.title(), "标题只取首条消息");
        assertEquals("u-alice", again.userId());
    }

    @Test
    @DisplayName("★ 归属的第一真相是会话行：0 条消息的会话也不许别人认领")
    void sessionRowIsTheFirstTruthEvenWithoutMessages() {
        InMemoryChatSessionStore sessions = new InMemoryChatSessionStore();
        ChatSessionService svc = service(new InMemoryChatMessageStore(), sessions);
        svc.ensureSession("s-alice", "u-alice", "第一句");

        assertTrue(svc.ownsSession("u-alice", "s-alice"));
        assertFalse(svc.ownsSession("u-bob", "s-alice"), "有会话行 ⇒ 归属以行为准");

        // 写路径同理：bob 不能往 alice 的会话里写（哪怕它一条消息都没有）
        assertThrows(ClientException.class, () -> svc.resolveWritableSession("s-alice", "u-bob"));
    }

    @Test
    @DisplayName("★ 会话列表只列自己的，且已关闭的不出现")
    void listConversationsIsScopedToUser() {
        InMemoryChatSessionStore sessions = new InMemoryChatSessionStore();
        ChatSessionService svc = service(new InMemoryChatMessageStore(), sessions);
        svc.ensureSession("s-alice-1", "u-alice", "alice 的会话一");
        svc.ensureSession("s-alice-2", "u-alice", "alice 的会话二");
        svc.ensureSession("s-bob-1", "u-bob", "bob 的会话");

        assertEquals(2, svc.listConversations("u-alice", 20).size());
        assertEquals(1, svc.listConversations("u-bob", 20).size());
        assertTrue(svc.listConversations("u-carol", 20).isEmpty());

        svc.closeConversation("u-alice", "s-alice-1");
        assertEquals(1, svc.listConversations("u-alice", 20).size(), "关闭后的会话不再列出");
    }

    @Test
    @DisplayName("★ 关闭会话要过归属校验：别人的会话关不掉")
    void closeRequiresOwnership() {
        InMemoryChatSessionStore sessions = new InMemoryChatSessionStore();
        ChatSessionService svc = service(new InMemoryChatMessageStore(), sessions);
        svc.ensureSession("s-bob", "u-bob", "bob 的会话");

        ClientException e = assertThrows(ClientException.class,
                () -> svc.closeConversation("u-alice", "s-bob"));
        assertEquals(ErrorCode.UNAUTHORIZED, e.getCode());
        assertFalse(e.getMessage().contains("s-bob"), "不泄露会话是否存在");
        // bob 自己的会话仍然在
        assertEquals(1, svc.listConversations("u-bob", 20).size());
    }

    @Test
    @DisplayName("标题：截断首条消息、压掉换行、不切断代理对")
    void titleTruncation() {
        assertEquals("新对话", SessionTitleGenerator.truncate("   ", 30));
        assertEquals("一句话", SessionTitleGenerator.truncate("一句话", 30));

        String withNewlines = SessionTitleGenerator.truncate("第一行\n第二行\t第三行", 30);
        assertFalse(withNewlines.contains("\n"), "标题里不该有换行");
        assertTrue(withNewlines.contains("第一行 第二行"));

        // 30 字上限 + 省略号
        String long30 = "一".repeat(40);
        String cut = SessionTitleGenerator.truncate(long30, 30);
        assertEquals(31, cut.length(), "30 字 + 省略号");
        assertTrue(cut.endsWith("…"));

        // 不切断代理对：把上限落在 emoji 中间时退一格
        String emoji = "a".repeat(29) + "😀" + "b".repeat(10);
        String cutEmoji = SessionTitleGenerator.truncate(emoji, 30);
        assertFalse(cutEmoji.endsWith("\uD83D"), "不得留下半个代理对");
    }

    @Test
    @DisplayName("会话归属判定是「有我的消息」而不是「会话存在」")
    void ownershipRequiresOwnMessage() {
        InMemoryChatMessageStore store = new InMemoryChatMessageStore();
        store.append(ChatMessage.user("s-1", "u-alice", "一句"));
        ChatSessionService svc = service(store);

        assertTrue(svc.ownsSession("u-alice", "s-1"));
        assertFalse(svc.ownsSession("u-bob", "s-1"));
        assertFalse(svc.ownsSession(null, "s-1"));
        assertFalse(svc.ownsSession("u-alice", null));
    }
}
