package com.example.mvp.admin.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.identity.security.UserAccountService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ★ 站 98：<b>管理台的账号与角色</b>。
 *
 * <h3>★ 为什么必须有这一块</h3>
 * <p>管理端的三个面（看板 / 变更审计 / 知识写侧）都要求 ADMIN 角色，
 * 而注册默认给 USER ⇒ <b>没有管理员就永远进不去管理端</b>
 * ⇒ 站 98 补了两件事：</p>
 * <ol>
 *   <li><b>自举</b>：系统里还没有管理员时，<b>第一个注册的账号自动成为管理员</b>
 *       （判定放在一条 SQL 里 ⇒ 并发下只有一个能成功）；</li>
 *   <li><b>账号管理面</b>：列账号 / 建号 / 改角色 / 删号 / 改密码。</li>
 * </ol>
 *
 * <h3>★ 三条纪律</h3>
 * <ul>
 *   <li><b>返回里永远没有密码哈希</b>（管理台是全量视角的入口）；</li>
 *   <li><b>不许把最后一个管理员降级 / 删掉</b>（否则管理端再也进不去，且没法从里面救）；</li>
 *   <li><b>提权要进变更审计</b>（「谁把谁提成了管理员」必须有账可查）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/users")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminUserController {

    private final UserAccountService accounts;

    public AdminUserController(UserAccountService accounts) {
        this.accounts = accounts;
    }

    /** 列账号（★ 不含密码哈希）。 */
    @GetMapping
    public Result<Map<String, Object>> page(@RequestParam(value = "limit", defaultValue = "20") int limit,
                                           @RequestParam(value = "offset", defaultValue = "0") int offset,
                                           @RequestParam(value = "keyword", required = false) String keyword) {
        return Result.success(accounts.pageAccounts(limit, offset, keyword));
    }

    /** 建号。 */
    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody CreateRequest request,
                                             HttpServletRequest httpRequest) {
        var account = accounts.createByAdmin(request.username(), request.password(),
                request.nickname(), request.role(), AuthInterceptor.currentUserId(httpRequest));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", account.getUserId());
        out.put("username", account.getUsername());
        out.put("role", account.getRole());
        return Result.success(out);
    }

    /** 改角色 / 昵称。 */
    @PutMapping("/{userId}")
    public Result<Map<String, Object>> update(@PathVariable String userId,
                                              @RequestBody UpdateRequest request,
                                              HttpServletRequest httpRequest) {
        String operator = currentUser(httpRequest);
        if (request.role() != null && !request.role().isBlank()) {
            accounts.changeRole(userId, request.role(), operator);
        }
        if (request.nickname() != null) {
            accounts.changeNickname(userId, request.nickname(), operator);
        }
        return Result.success(Map.of("userId", userId, "ok", true));
    }

    /** 删账号。 */
    @DeleteMapping("/{userId}")
    public Result<Map<String, Object>> delete(@PathVariable String userId,
                                              HttpServletRequest httpRequest) {
        accounts.deleteAccount(userId, currentUser(httpRequest));
        return Result.success(Map.of("userId", userId, "ok", true));
    }

    /** 改密码（★ 要验原密码 ⇒ 改完旧令牌全部失效）。 */
    @PutMapping("/password")
    public Result<Map<String, Object>> changePassword(@RequestBody ChangePasswordRequest request,
                                                      HttpServletRequest httpRequest) {
        accounts.changePassword(request.userId(), request.oldPassword(), request.newPassword(),
                currentUser(httpRequest));
        return Result.success(Map.of("ok", true));
    }

    /**
     * 当前操作人（★ 走拦截器留下的属性 ⇒ 与鉴权口径一致，不自己再解析一次）。
     *
     * <p>★ 提权/删号/改密的审计里必须写清楚「谁操作的」，
     * 否则这条审计等于没写。</p>
     */
    private static String currentUser(HttpServletRequest request) {
        return AuthInterceptor.currentUserId(request);
    }

    /** 建号请求。 */
    public record CreateRequest(String username, String password, String nickname, String role) {
    }

    /** 改账号请求。 */
    public record UpdateRequest(String role, String nickname) {
    }

    /** 改密码请求。 */
    public record ChangePasswordRequest(String userId, String oldPassword, String newPassword) {
    }
}
