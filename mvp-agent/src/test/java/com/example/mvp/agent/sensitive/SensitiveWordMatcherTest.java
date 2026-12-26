package com.example.mvp.agent.sensitive;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 55：敏感词匹配器的<b>纯函数</b>测试。
 *
 * <p>把它单独拆出来测，是因为这三件事（档位聚合、等长掩码、安全前缀）
 * 全部是<b>可以脱离中间件链验证</b>的算法 ——
 * 而它们恰恰是流式路径正确与否的<b>全部依据</b>：
 * 掩码一旦不等长，切分点就错位；安全前缀一旦算短，跨片的词就漏。</p>
 */
class SensitiveWordMatcherTest {

    @Test
    @DisplayName("站55-01：扫描出命中词与档位；没有命中时决策为空")
    void scanReportsHits() {
        SensitiveWordMatcher matcher = new SensitiveWordMatcher(List.of("代开发票"), List.of("加微信"));

        SensitiveWordMatcher.Result result = matcher.scan("请加微信，稍后为您代开发票");
        assertTrue(result.blocked(), "含 BLOCK 词 ⇒ 整条按 BLOCK 处置");
        assertEquals(2, result.hits().size(), "两个词都应被看到");

        assertNull(matcher.scan("您的订单已发货").decision(), "正常文本不命中");
    }

    @Test
    @DisplayName("站55-02：档位取【最强命中】—— 一条 BLOCK 不会被一条 MASK 顶掉")
    void strongestHitWins() {
        SensitiveWordMatcher matcher = new SensitiveWordMatcher(List.of("代开发票"), List.of("加微信"));

        assertTrue(matcher.scan("加微信，然后代开发票").blocked(),
                "同一段文本里同时有 MASK 与 BLOCK 时，必须按 BLOCK 处置");
        assertTrue(matcher.scan("只是加微信而已").masked(), "只有 MASK 命中时按 MASK 处置");
    }

    @Test
    @DisplayName("站55-03：掩码【等长】—— 流式切分点依赖「原文第 N 字 = 掩码后第 N 字」")
    void maskKeepsLength() {
        SensitiveWordMatcher matcher = new SensitiveWordMatcher(List.of(), List.of("加微信"));
        String text = "请加微信联系我";

        String masked = matcher.mask(text, matcher.scan(text).hits());

        assertEquals(text.length(), masked.length(), "掩码改变了长度 ⇒ 切分点会错位");
        assertEquals("请***联系我", masked);
        assertFalse(masked.contains("加微信"), "命中词不得以明文残留");
    }

    @Test
    @DisplayName("站55-04：安全前缀 = 最长的「既是后缀、又是某个词的前缀」")
    void retainLengthIsPrecise() {
        SensitiveWordMatcher matcher = new SensitiveWordMatcher(List.of(), List.of("加微信"));

        assertEquals(0, matcher.retainLength("正常文本"), "正常文本一个字都不用留");
        assertEquals(2, matcher.retainLength("请加微"), "「加微」还可能拼成「加微信」⇒ 留住");
        assertEquals(0, matcher.retainLength("加微信"), "整词已拼完、又没有更长的词 ⇒ 立即放行（已打码）");
    }

    @Test
    @DisplayName("站55-05：整词只有在【还是更长词的前缀】时才留 —— 否则立即放行")
    void completeWordIsReleasedUnlessItPrefixesLongerWord() {
        SensitiveWordMatcher single = new SensitiveWordMatcher(List.of(), List.of("加微信"));
        assertEquals(0, single.retainLength("加微信"),
                "没有更长的词时，整词已经拼完 ⇒ 立即打码放行（留着只是白白延迟）");

        SensitiveWordMatcher pair = new SensitiveWordMatcher(List.of(), List.of("加微信", "加微信代收"));
        assertEquals(3, pair.retainLength("加微信"), "还是更长词的前缀 ⇒ 留住等下一片");
    }

    @Test
    @DisplayName("站55-06：重叠命中取更长的那个（「加微信代收」优先于「加微信」）")
    void overlappingHitsPreferTheLongerWord() {
        SensitiveWordMatcher matcher = new SensitiveWordMatcher(List.of(), List.of("加微信", "加微信代收"));
        String text = "请加微信代收";

        String masked = matcher.mask(text, matcher.scan(text).hits());

        assertEquals(text.length(), masked.length());
        assertEquals("请*****", masked, "长词整体被盖住，而不是只盖前三个字");
    }

    @Test
    @DisplayName("站55-07：空词表恒放行（配置成 [] 的语义）")
    void emptyWordListNeverHits() {
        SensitiveWordMatcher matcher = new SensitiveWordMatcher(List.of(), List.of());

        assertTrue(matcher.isEmpty());
        assertNull(matcher.scan("代开发票 加微信").decision());
        assertEquals(0, matcher.retainLength("加微信"));
    }
}
