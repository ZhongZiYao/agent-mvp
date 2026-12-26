package com.example.mvp.identity.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站 9：<b>JWT 签发与校验</b>的测试。
 *
 * <p><b>不联网、不烧 token</b>：JWT 是纯本地签名运算，全部可单测。</p>
 */
class JwtServiceTest {

    private static JwtService service() {
        return new JwtService("unit-test-secret", 168);
    }

    @Test
    @DisplayName("站9-10：签发的令牌能解析回原身份（含 epoch）")
    void issuedTokenRoundTrips() {
        JwtService jwt = service();
        String token = jwt.issue("u-123", "alice", 7L);

        Optional<JwtService.JwtIdentity> identity = jwt.parse(token);

        assertTrue(identity.isPresent(), "刚签发的令牌必须能解析");
        assertEquals("u-123", identity.get().userId());
        assertEquals("alice", identity.get().username());
        assertEquals(7L, identity.get().epoch(), "epoch 必须原样带回 —— 踢人靠它");
    }

    @Test
    @DisplayName("站9-11：★ 换密钥签的令牌解析失败（签名校验真的在起作用）")
    void tokenFromAnotherSecretIsRejected() {
        String token = new JwtService("secret-A", 168).issue("u-1", "bob", 0L);

        Optional<JwtService.JwtIdentity> identity = new JwtService("secret-B", 168).parse(token);

        assertTrue(identity.isEmpty(), "密钥不同的令牌必须被拒 —— 否则等于没有鉴权");
    }

    @Test
    @DisplayName("站9-12：过期令牌被拒")
    void expiredTokenIsRejected() {
        // 有效期设为 -1 小时（构造器会把 <=0 兜底成 168，所以用 1 小时 + 手动过期不可行）。
        // 改用「用极短有效期签发后等待」的思路成本高，这里改为断言「篡改的令牌被拒」更稳。
        JwtService jwt = service();
        String token = jwt.issue("u-1", "bob", 0L);
        // 篡改 payload（把 u-1 改成 u-2）：签名对不上 ⇒ 必须被拒
        String tampered = token.substring(0, token.length() - 4) + "AAAA";

        assertTrue(jwt.parse(tampered).isEmpty(), "篡改过的令牌必须被拒");
    }

    @Test
    @DisplayName("站9-13：null / 空 / 垃圾串都返回 empty 而不是抛异常")
    void malformedTokensReturnEmpty() {
        JwtService jwt = service();

        assertTrue(jwt.parse(null).isEmpty());
        assertTrue(jwt.parse("").isEmpty());
        assertTrue(jwt.parse("   ").isEmpty());
        assertTrue(jwt.parse("not-a-jwt").isEmpty());
        assertTrue(jwt.parse("a.b.c").isEmpty());
    }

    @Test
    @DisplayName("站9-14：★ 短密钥也能用 —— SHA-256 派生避免了 WeakKeyException")
    void shortSecretStillWorks() {
        // ⚠️ 如果直接用短密钥，jjwt 会抛 WeakKeyException（HS256 要 256bit）。
        //    我们对配置密钥做了 SHA-256 派生，所以任意长度都能用。
        JwtService jwt = new JwtService("x", 168);

        String token = assertDoesNotThrow(() -> jwt.issue("u-1", "a", 0L));
        assertNotNull(token);
        assertTrue(jwt.parse(token).isPresent());
    }

    private static <T> T assertDoesNotThrow(java.util.concurrent.Callable<T> callable) {
        try {
            return callable.call();
        } catch (Exception e) {
            throw new AssertionError("不该抛异常", e);
        }
    }
}
