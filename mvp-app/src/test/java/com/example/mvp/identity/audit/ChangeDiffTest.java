package com.example.mvp.identity.audit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 100：<b>字段级差异</b>的计算。
 *
 * <p>★ 钉的是「路径与取值」：运营真正要问的是「<b>哪个字段</b>从什么变成了什么」
 * ⇒ 路径写错 ⇒ 差异表指向错误的字段 ⇒ 比没有差异更糟。</p>
 */
class ChangeDiffTest {

    @Test
    @DisplayName("★ 站100-01：★ 变化的字段才出现在差异里（没变的字段不占位）")
    void onlyChangedFieldsAppear() {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("title", "退款时效");
        before.put("content", "7 天内到账");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("title", "退款时效");
        after.put("content", "15 天内到账");

        List<Map<String, Object>> diff = ChangeDiff.diff(before, after);

        assertEquals(1, diff.size());
        assertEquals("/content", diff.get(0).get("field"));
        assertEquals("7 天内到账", diff.get(0).get("before"));
        assertEquals("15 天内到账", diff.get(0).get("after"));
    }

    @Test
    @DisplayName("★ 站100-02：★ 嵌套对象的路径是 JSON Pointer 风格")
    void nestedPathUsesPointer() {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("meta", Map.of("source", "政策A"));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("meta", Map.of("source", "政策B"));

        List<Map<String, Object>> diff = ChangeDiff.diff(before, after);

        assertEquals(1, diff.size());
        assertEquals("/meta/source", diff.get(0).get("field"));
    }

    @Test
    @DisplayName("★ 站100-03：数组按下标逐个比对（多出来的项也要报出来）")
    void arraysCompareByIndex() {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("tags", List.of("a", "b"));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("tags", List.of("a", "c", "d"));

        List<Map<String, Object>> diff = ChangeDiff.diff(before, after);

        assertEquals(2, diff.size());
        assertEquals("/tags/1", diff.get(0).get("field"));
        assertEquals("/tags/2", diff.get(1).get("field"));
        assertEquals(null, diff.get(1).get("before"));
    }

    @Test
    @DisplayName("★ 站100-04：★ 键名里的斜杠与波浪号要转义（否则路径有歧义）")
    void keyNamesAreEscaped() {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("a/b", 1);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("a/b", 2);

        List<Map<String, Object>> diff = ChangeDiff.diff(before, after);

        assertEquals(1, diff.size());
        assertEquals("/a~1b", diff.get(0).get("field"));
    }

    @Test
    @DisplayName("★ 站100-05：没有变化 ⇒ 空列表（审计据此判定「不记」）")
    void noChangeGivesEmptyDiff() {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("content", "一样的");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("content", "一样的");

        assertTrue(ChangeDiff.diff(before, after).isEmpty());
    }
}
