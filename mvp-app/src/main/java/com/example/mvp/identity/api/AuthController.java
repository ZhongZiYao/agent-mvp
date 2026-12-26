package com.example.mvp.identity.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.entity.UserAccountPO;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.JwtService;
import com.example.mvp.identity.security.UserAccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 鉴权端点 —— 注册 / 登录 / 当前用户 / 登出。
 *
 * <h3>★ 端点划分（照生产级客服系统）</h3>
 * <ul>
 *   <li>{@code /api/auth/register}、{@code /api/auth/login} —— <b>公开</b>（拦截器不拦）</li>
 *   <li>{@code /api/auth/me}、{@code /api/auth/logout} —— 需登录态</li>
 * </ul>
 *
 * <p><b>⚠️ 整个控制器都依赖 {@code UserAccountService}</b>，而那个 Bean 是按
 * {@code mvp.datasource.enabled} 门控的。
 * 所以这里用 {@code ObjectProvider} 取它 —— <b>没有数据库时端点返回明确的「服务不可用」，
 * 而不是启动失败</b>。</p>
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final JwtService jwtService;
    private final ObjectProvider<UserAccountService> userAccountServiceProvider;

    public AuthController(JwtService jwtService,
                          ObjectProvider<UserAccountService> userAccountServiceProvider) {
        this.jwtService = jwtService;
        this.userAccountServiceProvider = userAccountServiceProvider;
    }

    /** 注册。 */
    @PostMapping("/register")
    public Result<AuthReply> register(@Valid @RequestBody RegisterRequest request) {
        UserAccountService accounts = requireAccounts();
        UserAccountPO account = accounts.register(request.username(), request.password(), request.nickname());
        String token = jwtService.issue(account.getUserId(), account.getUsername(),
                account.getSessionEpoch() == null ? 0L : account.getSessionEpoch());
        return Result.success(AuthReply.of(account, token, jwtService.expireSeconds()));
    }

    /** 登录。 */
    @PostMapping("/login")
    public Result<AuthReply> login(@Valid @RequestBody LoginRequest request) {
        UserAccountService accounts = requireAccounts();
        UserAccountPO account = accounts.authenticate(request.username(), request.password());
        String token = jwtService.issue(account.getUserId(), account.getUsername(),
                account.getSessionEpoch() == null ? 0L : account.getSessionEpoch());
        return Result.success(AuthReply.of(account, token, jwtService.expireSeconds()));
    }

    /**
     * 当前登录用户。
     *
     * <p><b>⚠️ 鉴权失败由拦截器返回 401</b>，这里只处理「已登录」的正常路径。
     * 前端启动时调这个端点判断「本地存的 token 还有效吗」。</p>
     */
    @GetMapping("/me")
    public Result<MeReply> me(HttpServletRequest request) {
        String userId = AuthInterceptor.currentUserId(request);
        String username = AuthInterceptor.currentUsername(request);
        // ★ 站 28：角色每次从库里读（与鉴权同一口径）⇒ 提权后刷新页面就能看到管理入口
        String role = AuthInterceptor.currentRole(request);
        return Result.success(new MeReply(userId, username, role));
    }

    /**
     * 登出 —— <b>让服务端令牌失效</b>。
     *
     * <p>★ 不只是「前端删掉本地 token」：这里把库里的 epoch 加一，
     * <b>该用户所有已签发的 JWT 立即失效</b>（包括别的设备上的）。
     * 这是无状态 JWT 原本做不到的事，靠 epoch claim 补上。</p>
     */
    @PostMapping("/logout")
    public Result<Void> logout(HttpServletRequest request) {
        UserAccountService accounts = userAccountServiceProvider.getIfAvailable();
        if (accounts != null) {
            accounts.revokeSessions(AuthInterceptor.currentUserId(request));
        }
        return Result.success();
    }

    /** 取账户服务；没配数据库时给出明确错误。 */
    private UserAccountService requireAccounts() {
        UserAccountService accounts = userAccountServiceProvider.getIfAvailable();
        if (accounts == null) {
            throw new com.example.mvp.core.exception.ServiceException(
                    com.example.mvp.core.common.ErrorCode.INTERNAL_ERROR,
                    "账户服务不可用（数据库未配置：设置 MVP_DATASOURCE_ENABLED=true）");
        }
        return accounts;
    }

    // ─────────────────────────── 请求 / 响应 ───────────────────────────

    /** 注册请求。 */
    public record RegisterRequest(
            @NotBlank @Size(min = 3, max = 32) String username,
            @NotBlank @Size(min = 6, max = 64) String password,
            @Size(max = 64) String nickname) {
    }

    /** 登录请求。 */
    public record LoginRequest(
            @NotBlank String username,
            @NotBlank String password) {
    }

    /** 鉴权成功后的响应。 */
    public record AuthReply(String userId, String username, String nickname,
                            String token, long expireSeconds,
                            // ★ 站 28：把角色一并返回 ⇒ 前端据此决定「显不显示知识库入口」。
                            //   ⚠️ 真正的门在服务端（@RequireAdmin）；这只是「别给普通用户看入口」。
                            String role) {

        static AuthReply of(UserAccountPO account, String token, long expireSeconds) {
            return new AuthReply(account.getUserId(), account.getUsername(),
                    account.getNickname(), token, expireSeconds, account.getRole());
        }
    }

    /** 当前登录用户。 */
    public record MeReply(String userId, String username, String role) {
    }
}
