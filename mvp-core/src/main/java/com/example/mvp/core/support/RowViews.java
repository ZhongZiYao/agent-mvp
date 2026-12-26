package com.example.mvp.core.support;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ★ 站 101：<b>数据库列名 → 接口字段名</b>的转换。
 *
 * <h3>★ 为什么需要它</h3>
 * <p>MyBatis 查 {@code Map<String,Object>} 时，返回的键就是<b>数据库列名</b>
 * （{@code session_id} / {@code user_id} / {@code create_time} …），
 * 而本项目其它管理端点返回的都是 camelCase（{@code sessionId} / {@code userId} / …）
 * ⇒ 两套命名混在一起 ⇒ 前端按 camelCase 取<b>全是 undefined</b>。</p>
 *
 * <p>★ 这个坑<b>单测发现不了</b>（单测 mock 的是 Map，自己造的就是 camelCase），
 * 只有真机验证能抓到 ⇒ <b>真机验证不是形式，是唯一能发现它的手段</b>。</p>
 */
public final class RowViews {

    private RowViews() {
    }

    /** 一行数据库结果 ⇒ 一行 camelCase 视图。 */
    public static Map<String, Object> camelize(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (row != null) {
            row.forEach((key, value) -> out.put(toCamel(key), value));
        }
        return out;
    }

    /** 一批行 ⇒ 一批 camelCase 视图。 */
    public static java.util.List<Map<String, Object>> camelizeAll(
            java.util.List<Map<String, Object>> rows) {
        if (rows == null) {
            return java.util.List.of();
        }
        java.util.List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Map<String, Object> row : rows) {
            out.add(camelize(row));
        }
        return out;
    }

    /** {@code session_id} ⇒ {@code sessionId}；已是 camelCase 的原样返回。 */
    static String toCamel(String key) {
        if (key == null || !key.contains("_")) {
            return key;
        }
        StringBuilder sb = new StringBuilder(key.length());
        boolean upper = false;
        for (char ch : key.toCharArray()) {
            if (ch == '_') {
                upper = true;
                continue;
            }
            sb.append(upper ? Character.toUpperCase(ch) : ch);
            upper = false;
        }
        return sb.toString();
    }
}
