package com.example.mvp.agent.memory;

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
        return new LongTermMemoryItem(id, content,
                LongTermMemoryItem.SOURCE_BACKGROUND, "m1",
                LocalDateTime.of(2026, 12, 10, 10, 0));
    }

    private static LongTermMemoryDecision decision(LongTermMemoryDecision.Action action,
                                                   String targetId, String content) {
        return new LongTermMemoryDecision(action, targetId, content, "m2",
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
    @DisplayName("★ 判重：归一化后同一件事 ⇒ 不重复新增（换措辞的几种常见形态）")
    void skipsNormalizedDuplicates() {
        // 「我不接受电话催收」vs「不接受电话催收」⇒ 剥掉主语后相同
        assertTrue(planOne("不接受电话催收", "我不接受电话催收").isEmpty(),
                "主语差异不该算两件事");
        // 「记住，我只要电子发票」vs「我只要电子发票」⇒ 剥掉「记住+我」后相同
        assertTrue(planOne("我只要电子发票", "记住，我只要电子发票").isEmpty(),
                "「记住」类前缀不该算两件事");
        // ★ 「请帮我记一下我住杭州」vs「我住杭州」⇒ 单次剥不干净 ⇒ 必须反复剥
        assertTrue(planOne("我住杭州", "请帮我记一下我住杭州").isEmpty(),
                "「请+帮我+记一下」这种叠加前缀也要剥干净（实测踩到过）");
        // 标点差异
        assertTrue(planOne("只接受电子发票", "只接受电子发票。").isEmpty(),
                "标点差异不该算两件事");
    }

    @Test
    @DisplayName("★ 判重：否定词差异 ⇒ 【必须】算两件事（去掉「不」会把相反的事判成同一条）")
    void keepsNegatedFactsApart() {
        LongTermMemoryEdit edit = planOne("接受电话催收", "不接受电话催收");
        assertEquals(1, edit.additions().size(),
                "「接受」与「不接受」是相反的两件事，不能被归一化成同一条");
    }

    /** 造一个编辑计划：已有 first、准备新增 second。 */
    private static LongTermMemoryEdit planOne(String first, String second) {
        return LongTermMemoryEdit.plan(List.of(item("1", first)),
                List.of(decision(LongTermMemoryDecision.Action.ADD, null, second)),
                1500);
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
