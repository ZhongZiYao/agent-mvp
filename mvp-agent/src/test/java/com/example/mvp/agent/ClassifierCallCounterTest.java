package com.example.mvp.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * ★ 站 90：<b>分类器的调用计数</b>。
 *
 * <p>★ 为什么要测它：分类器的耗时落在用户的等待时间里，
 * 而它此前<b>没有任何地方记</b> ⇒ 这个计数器是它唯一的成本证据
 * ⇒ 计数错了，「分类器值不值得开」的判断就跟着错。</p>
 */
class ClassifierCallCounterTest {

    @Test
    @DisplayName("★ 站90-01：★ 调用次数与总耗时被记下来")
    void recordsCallsAndTime() {
        ClassifierCallCounter counter = new ClassifierCallCounter();
        counter.record(true, 120);
        counter.record(true, 80);

        assertEquals(2, counter.count());
        assertEquals(0, counter.failures());
        assertEquals(200L, counter.totalMillis());
    }

    @Test
    @DisplayName("★ 站90-02：★ 失败的调用也要记（失败那次的耗时正是用户白等的时间）")
    void failuresAreRecordedToo() {
        ClassifierCallCounter counter = new ClassifierCallCounter();
        counter.record(false, 5000);

        assertEquals(1, counter.count());
        assertEquals(1, counter.failures());
        assertEquals(5000L, counter.totalMillis(),
                "★ 超时那次也要计时 —— 它是用户白等的部分");
    }

    @Test
    @DisplayName("★ 站94-01：★ 分类器烧掉的 token 被记下来（★ 它不在主链路的 token 计数里）")
    void recordsTokens() {
        ClassifierCallCounter counter = new ClassifierCallCounter();
        counter.record(true, 120, 350);

        assertEquals(350, counter.totalTokens(),
                "★ 分类器的 token 必须单独记（它是独立 Agent ⇒ 主链路的 token 里没有它）");
    }

    @Test
    @DisplayName("★ 站94-02：★ 没 token 时不许凭空算")
    void noTokensMeansZero() {
        ClassifierCallCounter counter = new ClassifierCallCounter();
        counter.record(true, 120, 0);
        assertEquals(0, counter.totalTokens());
    }

    @Test
    @DisplayName("★ 站90-03：★ 没跑过的计数器是零（分类器关着时不该有耗时）")
    void emptyCounterIsZero() {
        ClassifierCallCounter counter = new ClassifierCallCounter();
        assertEquals(0, counter.count());
        assertEquals(0, counter.failures());
        assertEquals(0L, counter.totalMillis());
    }
}
