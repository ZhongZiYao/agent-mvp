package com.example.mvp.admin.ops;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.example.mvp.identity.mapper.AuditLogMapper;
import com.example.mvp.identity.mapper.ChatMessageMapper;
import com.example.mvp.identity.mapper.ChatSessionMapper;
import com.example.mvp.identity.security.RequireAdmin;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 101：<b>「跨用户可见」这件事的两条纪律必须同时成立</b>的守卫。
 *
 * <h3>★ 为什么要有这道守卫</h3>
 * <p>管理端点为了看全量，<b>绕过了用户范围过滤</b>（{@code @InterceptorIgnore}）。
 * 那么「谁能看」就<b>只能靠角色校验</b>（{@code @RequireAdmin}）。</p>
 * <p>⇒ 两者是<b>一对</b>：<b>绕过过滤但忘了角色校验 = 任意登录用户能看所有人的聊天记录</b>。</p>
 * <p>⇒ 这条约束靠人记不住 ⇒ 用测试钉住：任何一边被删掉，测试立刻红。</p>
 */
class AdminOpsAccessGuardTest {

    @Test
    @DisplayName("★ 站101-10：★ 管理端点必须挂 @RequireAdmin（跨用户可见 ⇒ 只能靠角色守住）")
    void adminControllerRequiresAdminRole() {
        assertTrue(AdminOpsController.class.isAnnotationPresent(RequireAdmin.class),
                "★ AdminOpsController 少了 @RequireAdmin ⇒ 任意登录用户都能看全量聊天记录");
    }

    @Test
    @DisplayName("★ 站101-11：★ 管理员查询必须绕过用户范围过滤（否则只看得到自己）")
    void adminQueriesBypassUserScope() throws Exception {
        assertIgnoresTenantLine(ChatSessionMapper.class.getMethod("adminPage", int.class, int.class, String.class));
        assertIgnoresTenantLine(ChatSessionMapper.class.getMethod("countAdmin", String.class));
        assertIgnoresTenantLine(ChatMessageMapper.class.getMethod("adminPageBySession", String.class, int.class, int.class));
        assertIgnoresTenantLine(ChatMessageMapper.class.getMethod("countBySession", String.class));
        assertIgnoresTenantLine(AuditLogMapper.class.getMethod("adminPage", int.class, int.class, String.class, String.class));
        assertIgnoresTenantLine(AuditLogMapper.class.getMethod("countAdmin", String.class, String.class));
    }

    private static void assertIgnoresTenantLine(Method method) {
        InterceptorIgnore annotation = method.getAnnotation(InterceptorIgnore.class);
        assertNotNull(annotation, "★ " + method.getName() + " 没有 @InterceptorIgnore ⇒ 会被用户范围过滤拦住");
        assertEquals("true", annotation.tenantLine(),
                "★ " + method.getName() + " 的 @InterceptorIgnore 必须显式关掉 tenantLine");
    }
}
