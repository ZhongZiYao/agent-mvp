package com.example.mvp.core.context;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * ★ 站 11 阶段 C4/C5：当前用户上下文（ThreadLocal）。
 *
 * <p>三条纪律各钉一条：① 入口写出口清；② 拿不到就失败（fail-closed）；
 * ③ 作用域执行后恢复原身份。</p>
 */
class CurrentUserContextTest {

    @AfterEach
    void clear() {
        CurrentUserContext.clear();
    }

    @Test
    @DisplayName("写入 / 读取 / 清理")
    void setGetClear() {
        assertNull(CurrentUserContext.get());

        CurrentUserContext.set("u-alice");
        assertEquals("u-alice", CurrentUserContext.get());

        CurrentUserContext.clear();
        assertNull(CurrentUserContext.get());
    }

    @Test
    @DisplayName("★ 写空值视为清理（不留半初始化状态）")
    void blankMeansClear() {
        CurrentUserContext.set("u-alice");
        CurrentUserContext.set("   ");
        assertNull(CurrentUserContext.get());
    }

    @Test
    @DisplayName("★ require()：没有身份就抛异常 —— 绝不返回 null（那等于不限制）")
    void requireFailsWhenAbsent() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                CurrentUserContext::require);
        assertEquals(true, e.getMessage().contains("没有用户身份上下文"));

        CurrentUserContext.set("u-alice");
        assertEquals("u-alice", CurrentUserContext.require());
    }

    @Test
    @DisplayName("★ 作用域执行：结束后恢复原身份")
    void callWithRestoresPrevious() {
        CurrentUserContext.set("u-outer");

        String result = CurrentUserContext.callWith("u-inner", () -> {
            assertEquals("u-inner", CurrentUserContext.get());
            return "done";
        });

        assertEquals("done", result);
        assertEquals("u-outer", CurrentUserContext.get(), "作用域结束后应恢复原身份");
    }

    @Test
    @DisplayName("★ 作用域执行：异常时也要恢复（finally）")
    void callWithRestoresOnException() {
        CurrentUserContext.set("u-outer");

        assertThrows(IllegalStateException.class, () -> CurrentUserContext.callWith("u-inner", () -> {
            throw new IllegalStateException("boom");
        }));

        assertEquals("u-outer", CurrentUserContext.get());
    }

    @Test
    @DisplayName("★ 响应式作用域：完成 / 异常都恢复")
    void callWithMonoRestores() {
        CurrentUserContext.set("u-outer");

        String value = CurrentUserContext.callWithMono("u-inner", () -> {
            assertEquals("u-inner", CurrentUserContext.get());
            return Mono.just("ok");
        }).block();
        assertEquals("ok", value);
        assertEquals("u-outer", CurrentUserContext.get());

        assertThrows(IllegalStateException.class, () ->
                CurrentUserContext.callWithMono("u-inner", () -> {
                    assertEquals("u-inner", CurrentUserContext.get());
                    return Mono.error(new IllegalStateException("boom"));
                }).block());

        assertEquals("u-outer", CurrentUserContext.get());
    }
}
