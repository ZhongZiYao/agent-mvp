package com.example.mvp.identity.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;

/**
 * 登录态 JWT 的签发与校验 —— HS256 自签自验。
 *
 * <h3>★ 密钥为什么要做 SHA-256 派生（照生产级客服系统的做法）</h3>
 * <p>jjwt 的 HS256 要求密钥至少 256 bit，配置里写短了会抛
 * {@code WeakKeyException} —— <b>而运维配的密钥长度是他们的自由</b>。
 * 统一做一次 SHA-256 摘要 ⇒ 任何长度的配置密钥都派生出 256 bit 定长签名密钥。
 * <b>既满足算法强度，又不对配置长度做硬约束。</b></p>
 *
 * <h3>★ claims 里带 epoch（踢人能力）</h3>
 * <p>JWT 无状态 ⇒ 做不到「让某用户的旧令牌失效」。
 * 在 claim 里带 {@code epoch}，验签时与库里比对；
 * 「踢人」= 库里的 epoch 加一 ⇒ 所有旧令牌瞬间失效。
 * 代价是每次验签多一次查库 —— 客服系统安全优先，值得。</p>
 */
@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    /** claim 名。 */
    public static final String CLAIM_USERNAME = "username";
    public static final String CLAIM_EPOCH = "epoch";

    /** 开发用默认密钥 —— 生产必须用环境变量 MVP_JWT_SECRET 覆盖。 */
    static final String DEV_DEFAULT_SECRET = "mvp-dev-only-jwt-secret-change-me-in-production";

    private final SecretKey signingKey;
    private final Duration expire;

    public JwtService(
            @Value("${mvp.auth.jwt-secret:}") String secret,
            @Value("${mvp.auth.jwt-expire-hours:168}") int expireHours) {
        String effective = (secret == null || secret.isBlank()) ? DEV_DEFAULT_SECRET : secret;
        if (DEV_DEFAULT_SECRET.equals(effective)) {
            log.warn("[jwt] 使用开发默认密钥 —— 生产必须设置环境变量 MVP_JWT_SECRET");
        }
        this.signingKey = Keys.hmacShaKeyFor(sha256(effective));
        this.expire = Duration.ofHours(expireHours > 0 ? expireHours : 168);
    }

    /**
     * 签发令牌。
     *
     * @param userId   用户标识（subject）
     * @param username 登录名
     * @param epoch    当前令牌纪元（踢人后旧令牌失效靠它）
     */
    public String issue(String userId, String username, long epoch) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(userId)
                .claim(CLAIM_USERNAME, username)
                .claim(CLAIM_EPOCH, epoch)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(expire)))
                .signWith(signingKey)
                .compact();
    }

    /**
     * 解析并验签。
     *
     * @return 解析出的身份；签名无效 / 过期 / 格式错时返回 {@link Optional#empty()}
     * （<b>不抛异常</b> —— 鉴权失败是常态，不该污染日志栈）
     */
    public Optional<JwtIdentity> parse(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            Long epoch = claims.get(CLAIM_EPOCH, Long.class);
            return Optional.of(new JwtIdentity(
                    claims.getSubject(),
                    claims.get(CLAIM_USERNAME, String.class),
                    epoch == null ? 0L : epoch));
        } catch (Exception e) {
            // 过期 / 签名不符 / 格式错 —— 都是「未登录」，不是系统故障
            log.debug("[jwt] token rejected: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 有效期（秒），给前端做「即将过期」提示用。 */
    public long expireSeconds() {
        return expire.toSeconds();
    }

    /** 对配置密钥做 SHA-256 摘要，得到定长 256bit 密钥。 */
    private static byte[] sha256(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法，走到这里说明 JVM 坏了
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 令牌里带出来的身份。
     *
     * @param userId   用户标识
     * @param username 登录名
     * @param epoch    令牌纪元
     */
    public record JwtIdentity(String userId, String username, long epoch) {
    }
}
