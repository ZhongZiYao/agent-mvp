package com.example.mvp.core.persistence;

import com.example.mvp.core.context.CurrentUserContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.StringValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 11 阶段 C6/C7/C8：DAO 层用户范围过滤。
 *
 * <p>三条钉住：① 过滤列是 {@code user_id}；② 白名单只放「身份表 + 全局知识库」；
 * ③ 没有身份就抛异常（fail-closed，绝不放开全表）。</p>
 */
class UserScopeLineHandlerTest {

    private final UserScopeLineHandler handler = new UserScopeLineHandler();

    @AfterEach
    void clear() {
        CurrentUserContext.clear();
    }

    @Test
    @DisplayName("过滤列 = user_id")
    void columnIsUserId() {
        assertEquals("user_id", handler.getTenantIdColumn());
    }

    @Test
    @DisplayName("★ 取当前线程的身份作为过滤值")
    void usesCurrentUser() {
        CurrentUserContext.set("u-alice");
        Expression expression = handler.getTenantId();
        assertTrue(expression instanceof StringValue);
        assertEquals("u-alice", ((StringValue) expression).getValue());
    }

    @Test
    @DisplayName("★ 没有身份就抛异常 —— 绝不能返回 null（那等于不限制 = 全表可见）")
    void failsClosedWithoutIdentity() {
        assertThrows(IllegalStateException.class, () -> handler.getTenantId());
    }

    @Test
    @DisplayName("★ 白名单：身份表与全局知识库不过滤")
    void ignoreList() {
        // 身份表：登录路径按用户名查（那时还没有身份），注册写入时更没有
        assertTrue(handler.ignoreTable("cs_user"));
        assertTrue(handler.ignoreTable("CS_USER"), "表名比较应忽略大小写");
        // 全局知识库（没有 user_id 列）
        assertTrue(handler.ignoreTable("cs_knowledge"));
        assertTrue(handler.ignoreTable("cs_knowledge_vector"));
        // 其余都要过滤
        assertFalse(handler.ignoreTable("cs_order"));
        assertFalse(handler.ignoreTable("cs_message"));
        assertFalse(handler.ignoreTable("cs_session"));
        assertFalse(handler.ignoreTable("cs_agent_context_compaction"));
    }
}
