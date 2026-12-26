package com.example.mvp.identity.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import com.example.mvp.core.context.CurrentUserContext;
import com.example.mvp.identity.entity.UserAccountPO;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 登录态拦截器 —— <b>验签 + 把 userId 挂到请求上</b>。
 *
 * <h3>★ 它解决什么</h3>
 * <p>改造前 {@code ChatController.DEMO_USER_ID = "demo"} 是<b>硬编码</b> ——
 * 所有访客共用同一个身份槽位。接了鉴权之后，{@code userId} 必须<b>从令牌里来</b>，
 * 而不是从请求参数来（<b>否则前端传什么就是谁</b>）。</p>
 *
 * <h3>★ 为什么失败要抛 401 而不是返回 200+code</h3>
 * <p>本项目其它地方遵循「HTTP 200 + body.code 表达业务失败」，
 * <b>但鉴权失败必须是 401</b>：前端要靠 HTTP 状态码决定「是否跳登录页」，
 * 而 body.code 是业务语义。</p>
 *
 * <p><b>这条是「两套码混用」纪律的反向应用</b>：
 * 业务失败用 200+code（前端只需判断 code），
 * 鉴权失败用 401（浏览器/拦截器层就能处理，不需要解析 body）。</p>
 *
 * <h3>⚠️ 没有数据库时它什么都不做</h3>
 * <p>{@code UserAccountService} 是按 {@code mvp.datasource.enabled} 门控的；
 * 拿不到它时本拦截器<b>直接放行</b>，让「无鉴权 demo 形态」仍可启动。
 * <b>这意味着「没配数据库 = 完全没有鉴权」</b> ——
 * 生产部署必须打开数据源，否则等于没锁门。</p>
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    /** 请求属性名：当前登录用户的 userId。 */
    public static final String ATTR_USER_ID = "mvp.userId";

    /** 请求属性名：当前登录用户名。 */
    public static final String ATTR_USERNAME = "mvp.username";

    /** ★ 站 28：请求属性名：当前用户的角色（USER / ADMIN）。 */
    public static final String ATTR_ROLE = "mvp.role";

    private final JwtService jwtService;
    private final ObjectProvider<UserAccountService> userAccountServiceProvider;

    public AuthInterceptor(JwtService jwtService,
                           ObjectProvider<UserAccountService> userAccountServiceProvider) {
        this.jwtService = jwtService;
        this.userAccountServiceProvider = userAccountServiceProvider;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        UserAccountService accounts = userAccountServiceProvider.getIfAvailable();
        if (accounts == null) {
            // ⚠️ 没有数据库 ⇒ 没有鉴权。放行，让 demo 形态可用。
            //    生产必须打开 mvp.datasource.enabled，否则等于没锁门。
            request.setAttribute(ATTR_USER_ID, "demo");
            request.setAttribute(ATTR_USERNAME, "demo");
            // ★ 阶段 C4：demo 形态也写上下文（此时没有数据库，DAO 层不会真的用到它）
            CurrentUserContext.set("demo");
            return true;
        }

        String token = extractBearer(request);
        JwtService.JwtIdentity identity = jwtService.parse(token).orElse(null);
        if (identity == null) {
            reject(response, "未登录或令牌无效");
            return false;
        }

        // ★ 验签通过 ≠ 令牌有效：还要比对 epoch（踢人后旧令牌在这里被拒）
        // ★ 站 28：一次查库同时拿到【角色】⇒ 提权/降权立即生效（不从 JWT 读角色）
        UserAccountPO account = accounts.findByUserId(identity.userId()).orElse(null);
        if (account == null || account.getSessionEpoch() == null
                || account.getSessionEpoch() != identity.epoch()) {
            reject(response, "登录态已失效，请重新登录");
            return false;
        }

        request.setAttribute(ATTR_USER_ID, identity.userId());
        request.setAttribute(ATTR_USERNAME, identity.username());
        request.setAttribute(ATTR_ROLE, account.getRole());
        // ★ 站 28：知识库的写侧只给管理员（标记在方法或类上）
        if (requiresAdmin(handler) && !UserRole.isAdmin(account.getRole())) {
            rejectForbidden(response, "需要管理员权限才能管理知识库");
            return false;
        }
        // ★ 阶段 C4：把身份写进当前线程 —— DAO 层自动补 user_id 时要用
        CurrentUserContext.set(identity.userId());
        return true;
    }

    /**
     * ★ 阶段 C4：请求结束时清理身份。
     *
     * <p><b>必须清</b>：Tomcat 线程池会复用线程，不清就会把 A 的身份
     * 带进 B 的下一个请求（<b>串号</b>）—— 这是 ThreadLocal 最经典的坑。</p>
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        CurrentUserContext.clear();
    }

    /** 从 {@code Authorization: Bearer <token>} 取令牌。 */
    private String extractBearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        return header.substring(7).trim();
    }

    /**
     * 拒绝请求。
     *
     * <p>⚠️ 这里<b>手写 401 响应</b>而不是抛异常：
     * 拦截器在 {@code @RestControllerAdvice} 的管辖范围<b>之外</b> ——
     * 抛异常不会被全局异常处理器接住，会变成 Spring 默认的 500 页面。</p>
     */
    private void reject(HttpServletResponse response, String message) {
        try {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"code\":10002,\"message\":\"" + message + "\",\"data\":null}");
        } catch (Exception e) {
            // 响应已提交时写不进去 —— 客户端已断开，忽略
        }
    }

    /** 从请求里取当前 userId（Controller 用）。 */
    public static String currentUserId(HttpServletRequest request) {
        Object value = request.getAttribute(ATTR_USER_ID);
        return value == null ? "demo" : String.valueOf(value);
    }

    /** 从请求里取当前用户名。 */
    public static String currentUsername(HttpServletRequest request) {
        Object value = request.getAttribute(ATTR_USERNAME);
        return value == null ? "demo" : String.valueOf(value);
    }

    /** ★ 站 28：从请求里取当前用户角色（空 ⇒ USER）。 */
    public static String currentRole(HttpServletRequest request) {
        Object value = request.getAttribute(ATTR_ROLE);
        return value == null ? UserRole.USER : String.valueOf(value);
    }

    /** 这个处理器是否要求管理员。 */
    private static boolean requiresAdmin(Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return false;
        }
        return method.hasMethodAnnotation(RequireAdmin.class)
                || method.getBeanType().isAnnotationPresent(RequireAdmin.class);
    }

    /**
     * 拒绝请求（403）。
     *
     * <p>⚠️ 与 {@link #reject} 一样手写响应：拦截器在 {@code @RestControllerAdvice} 之外。</p>
     */
    private void rejectForbidden(HttpServletResponse response, String message) {
        try {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"code\":10005,\"message\":\"" + message + "\",\"data\":null}");
        } catch (Exception e) {
            // 响应已提交时写不进去 —— 客户端已断开，忽略
        }
    }
}
