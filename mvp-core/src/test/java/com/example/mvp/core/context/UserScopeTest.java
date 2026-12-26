package com.example.mvp.core.context;

import com.example.mvp.core.persistence.UserScopeLineHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 数据隔离改造①②：<b>显式跨范围作用域</b>的行为约定。
 */
class UserScopeTest {

    @AfterEach
    void clear() {
        CurrentUserContext.clear();
    }

    @Test
    @DisplayName("默认是普通用户域（按当前用户过滤）")
    void defaultScopeIsUser() {
        assertEquals(UserScope.Scope.USER, UserScope.current());
        assertFalse(UserScope.isCrossScope());
    }

    @Test
    @DisplayName("runAsAdmin：作用域内跨范围，退出后恢复")
    void adminScopeIsScoped() {
        String inside = UserScope.runAsAdmin(() -> {
            assertTrue(UserScope.isCrossScope());
            assertEquals(UserScope.Scope.ADMIN, UserScope.current());
            return "in";
        });
        assertEquals("in", inside);
        assertEquals(UserScope.Scope.USER, UserScope.current());
    }

    @Test
    @DisplayName("runAsSystem：系统身份也是作用域，退出后恢复")
    void systemScopeIsScoped() {
        UserScope.runAsSystem(() -> assertEquals(UserScope.Scope.SYSTEM, UserScope.current()));
        assertEquals(UserScope.Scope.USER, UserScope.current());
    }

    @Test
    @DisplayName("嵌套作用域：内层退出后回到外层")
    void nestedScopesRestore() {
        UserScope.runAsAdmin(() -> {
            UserScope.runAsSystem(() -> assertEquals(UserScope.Scope.SYSTEM, UserScope.current()));
            assertEquals(UserScope.Scope.ADMIN, UserScope.current());
        });
        assertEquals(UserScope.Scope.USER, UserScope.current());
    }

    @Test
    @DisplayName("异常路径也恢复作用域（finally 语义）")
    void scopeRestoredOnException() {
        try {
            UserScope.runAsAdmin(() -> {
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expected) {
            // 预期
        }
        assertEquals(UserScope.Scope.USER, UserScope.current());
    }

    @Test
    @DisplayName("★ 跨范围 ⇒ 行级拦截器跳过过滤；普通用户域 ⇒ 照常过滤")
    void handlerHonoursScope() {
        UserScopeLineHandler handler = new UserScopeLineHandler();
        CurrentUserContext.set("u-alice");

        assertFalse(handler.ignoreTable("cs_order"), "普通用户域不该跳过过滤");

        UserScope.runAsAdmin(() -> assertTrue(handler.ignoreTable("cs_order"), "管理视图应跳过过滤"));
        UserScope.runAsSystem(() -> assertTrue(handler.ignoreTable("cs_order"), "系统身份应跳过过滤"));

        assertFalse(handler.ignoreTable("cs_order"), "作用域退出后要恢复过滤");
    }

    @Test
    @DisplayName("★ 跨范围不放松「缺身份必须失败」")
    void missingIdentityStillFails() {
        CurrentUserContext.clear();
        UserScope.runAsAdmin(() -> {
            try {
                CurrentUserContext.require();
                org.junit.jupiter.api.Assertions.fail("缺身份时必须抛异常，绝不能静默放行");
            } catch (IllegalStateException expected) {
                // 预期
            }
        });
    }
}
