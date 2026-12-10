package com.example.mvp.memory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段二：<b>编辑计划</b>（判重 / 防重复指向 / 容量淘汰）。
 */
class LongTermMemoryEditTest {

    private static LongTermMemoryItem item(String id, String content) {
        return new LongTermMemoryItem(id, content, LongTermMemoryItem.classify(content),
                LongTermMemoryItem.SOURCE_BACKGROUND, "m1",
                LocalDateTime.of(2026, 12, 10, 10, 0));
    }

    private static LongTermMemoryDecision decision(LongTermMemoryDecision.Action action,
                                                   String targetId, String content) {
        return new LongTermMemoryDecision(action, targetId, content,
                LongTermMemoryItem.classify(content), "m2",
                LocalDateTime.of(2026, 12, 10, 11, 0));
    }

    @Test
    @DisplayName("★ ADD ⇒ 一条新增")
    void plansAddition() {
        LongTermMemoryEdit edit = LongTermMemoryEdit.plan(List.of(),
                List.of(decision(LongTermMemoryDecision.Action.ADD, null, "只接受电子发票")),
                1500);
        assertEquals(1, edit.additions().size());
        assertEquals("只接受电子发票", edit.additions().get(0).content());
        assertTrue(edit.deleteIds().isEmpty());
        assertTrue(edit.updates().isEmpty());
    }

    @Test
    @DisplayName("★ 判重：内容已经在记忆里 ⇒ 不重复新增")
    void skipsDuplicateAddition() {
        LongTermMemoryEdit edit = LongTermMemoryEdit.plan(List.of(item("1", "只接受电子发票")),
                List.of(decision(LongTermMemoryDecision.Action.ADD, null, "只接受电子发票")),
                1500);
        assertTrue(edit.additions().isEmpty(), "重复的内容不该再写一遍");
    }

    @Test
    @DisplayName("★ UPDATE ⇒ 改写既有条目（内容不变则不算修改）")
    void plansUpdate() {
        LongTermMemoryEdit edit = LongTermMemoryEdit.plan(List.of(item("1", "收货地址在杭州")),
                List.of(decision(LongTermMemoryDecision.Action.UPDATE, "1", "收货地址在苏州")),
                1500);
        assertEquals(1, edit.updates().size());
        assertEquals("1", edit.updates().get(0).id());

        LongTermMemoryEdit noop = LongTermMemoryEdit.plan(List.of(item("1", "收货地址在杭州")),
                List.of(decision(LongTermMemoryDecision.Action.UPDATE, "1", "收货地址在杭州")),
                1500);
        assertTrue(noop.isEmpty(), "内容没变就不该产生改动");
    }

    @Test
    @DisplayName("★ DELETE ⇒ 失效既有条目")
    void plansDelete() {
        LongTermMemoryEdit edit = LongTermMemoryEdit.plan(List.of(item("1", "旧偏好")),
                List.of(decision(LongTermMemoryDecision.Action.DELETE, "1", null)),
                1500);
        assertEquals(List.of("1"), edit.deleteIds());
    }

    @Test
    @DisplayName("★ 指向不存在的条目 ⇒ 直接判非法（fail-closed，绝不猜）")
    void rejectsUnknownTarget() {
        assertThrows(IllegalStateException.class, () -> LongTermMemoryEdit.plan(
                List.of(item("1", "旧偏好")),
                List.of(decision(LongTermMemoryDecision.Action.UPDATE, "999", "新内容")),
                1500));
    }

    @Test
    @DisplayName("★ 同批重复指向同一条 ⇒ 判非法（先删后改还是先改后删，有歧义）")
    void rejectsDoubleTargeting() {
        assertThrows(IllegalStateException.class, () -> LongTermMemoryEdit.plan(
                List.of(item("1", "旧偏好")),
                List.of(decision(LongTermMemoryDecision.Action.UPDATE, "1", "A"),
                        decision(LongTermMemoryDecision.Action.DELETE, "1", null)),
                1500));
    }

    @Test
    @DisplayName("★ 容量超了 ⇒ 先淘汰最早的（写入顺序最靠前的那条）")
    void evictsOldestWhenOverCapacity() {
        // 记忆块有固定的开销（<user_memory> + 声明）⇒ 上限算得比单条正文还小
        LongTermMemoryEdit edit = LongTermMemoryEdit.plan(
                List.of(item("1", "偏好一"), item("2", "偏好二"), item("3", "偏好三")),
                List.of(decision(LongTermMemoryDecision.Action.ADD, null, "偏好四")),
                120);
        assertFalse(edit.deleteIds().isEmpty(), "装不下就该淘汰");
        assertEquals("1", edit.deleteIds().get(0), "先淘汰写入顺序最早的那条");
    }

    @Test
    @DisplayName("★ 淘汰完还装不下 ⇒ 抛容量异常（整批拒绝，不塞半截）")
    void throwsWhenCapacityStillExceeded() {
        assertThrows(LongTermMemoryEdit.CapacityException.class, () -> LongTermMemoryEdit.plan(
                List.of(item("1", "很长很长很长很长很长很长的一条记忆")),
                List.of(decision(LongTermMemoryDecision.Action.ADD, null, "另一条也很长很长很长很长的记忆")),
                60));
    }
}
