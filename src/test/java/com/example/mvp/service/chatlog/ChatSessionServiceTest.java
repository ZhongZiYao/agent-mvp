package com.example.mvp.service.chatlog;

import com.example.mvp.common.ErrorCode;
import com.example.mvp.concurrency.SessionLock;
import com.example.mvp.concurrency.UserConcurrencyGate;
import com.example.mvp.exception.ClientException;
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

    private static ChatSessionService service(ChatMessageStore store) {
        return new ChatSessionService(store, new SessionLock(1), new UserConcurrencyGate(5));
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
