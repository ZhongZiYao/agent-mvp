package com.example.mvp.core.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 101：<b>数据库列名 → 接口字段名</b>的转换。
 *
 * <p>★ 钉的是「接口字段名必须是 camelCase」：MyBatis 查 {@code Map} 返回的是列名
 * （{@code session_id}）⇒ 不转的话前端按 camelCase 取<b>全是 undefined</b>，
 * 而<b>单测发现不了</b>（单测自己 mock 的就是 camelCase）⇒ 只有真机能抓到。</p>
 */
class RowViewsTest {

    @Test
    @DisplayName("★ 站101-20：★ 下划线列名要转成驼峰")
    void snakeCaseBecomesCamelCase() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("session_id", "s-1");
        row.put("user_id", "u-1");
        row.put("create_time", "now");
        row.put("chunk_index", 3);

        Map<String, Object> view = RowViews.camelize(row);

        assertEquals("s-1", view.get("sessionId"));
        assertEquals("u-1", view.get("userId"));
        assertEquals("now", view.get("createTime"));
        assertEquals(3, view.get("chunkIndex"));
    }

    @Test
    @DisplayName("★ 站101-21：单字列名原样保留（id / action / detail 不该被改）")
    void singleWordKeysUnchanged() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 7L);
        row.put("action", "TOOL_CALL");

        Map<String, Object> view = RowViews.camelize(row);

        assertEquals(7L, view.get("id"));
        assertEquals("TOOL_CALL", view.get("action"));
    }

    @Test
    @DisplayName("★ 站101-22：批量转换与空值都要稳")
    void batchAndNullAreSafe() {
        assertTrue(RowViews.camelizeAll(null).isEmpty());
        assertTrue(RowViews.camelize(null).isEmpty());

        List<Map<String, Object>> rows = RowViews.camelizeAll(List.of(
                Map.<String, Object>of("session_id", "s-1"),
                Map.<String, Object>of("user_id", "u-1")));
        assertEquals("s-1", rows.get(0).get("sessionId"));
        assertEquals("u-1", rows.get(1).get("userId"));
    }
}
