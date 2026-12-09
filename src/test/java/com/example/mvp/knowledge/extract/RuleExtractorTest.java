package com.example.mvp.knowledge.extract;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 28：<b>文档 → 规则行</b>的抽取用例（纯逻辑，零外部依赖）。
 *
 * <h3>为什么这层要有测试</h3>
 * <p>它决定了两件事：① 关键词路能不能查到上传的内容（规则行落 {@code cs_knowledge}）；
 * ② 答复里说不说得出「依据《XX.md》」（标题与来源）。
 * <b>抽错了 ⇒ 知识库看着有、其实查不到</b> ⇒ 这层必须有测试。</p>
 */
class RuleExtractorTest {

    @Test
    @DisplayName("站28-01：Markdown 按标题切 —— 每个标题一节一条规则")
    void markdownSplitsByHeading() {
        String text = """
                # 售后政策总则

                ## 退款到账时间
                退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。

                ## 退货时限
                商品签收后 7 天内可申请无理由退货。
                """;

        List<RuleExtractor.Rule> rules = RuleExtractor.extract(text, "其他");

        assertEquals(2, rules.size(), "前言不算规则，实际规则数：");
        assertEquals("退款到账时间", rules.get(0).title());
        assertTrue(rules.get(0).content().contains("3 个工作日"));
        assertEquals("退货时限", rules.get(1).title());
        assertEquals("其他", rules.get(0).category(), "没声明分类时用默认分类");
    }

    @Test
    @DisplayName("站28-02：纯文本按空行分段 —— 一段一条规则，标题取首行")
    void plainTextSplitsByBlankLine() {
        String text = """
                退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。

                商品签收后 7 天内可申请无理由退货。

                发票在订单完成后 24 小时内开具。
                """;

        List<RuleExtractor.Rule> rules = RuleExtractor.extract(text, "其他");

        assertEquals(3, rules.size());
        assertTrue(rules.get(0).title().startsWith("退款审核通过后"));
        assertTrue(rules.get(2).content().contains("24 小时内开具"));
    }

    @Test
    @DisplayName("站28-03：节内的 category 声明覆盖默认分类，且那一行不进正文")
    void categoryLineOverridesDefault() {
        String text = """
                ## 价保规则
                category: 价保
                价保在商品签收后 15 天内有效，且需降价幅度超过 10% 才补差。
                """;

        List<RuleExtractor.Rule> rules = RuleExtractor.extract(text, "其他");

        assertEquals(1, rules.size());
        assertEquals("价保", rules.get(0).category());
        assertTrue(!rules.get(0).content().contains("category"),
                "分类声明行不该留在正文里（它不是规则内容）：" + rules.get(0).content());
    }

    @Test
    @DisplayName("站28-04：空文档 / 只有分类声明 ⇒ 抽不出规则（调用方据此报「没抽到规则」）")
    void emptyOrCategoryOnlyYieldsNoRules() {
        assertTrue(RuleExtractor.extract("", "其他").isEmpty());
        assertTrue(RuleExtractor.extract("   \n\n  ", "其他").isEmpty());
        assertTrue(RuleExtractor.extract("category: 退款", "其他").isEmpty(),
                "只有分类声明、没有正文 ⇒ 不算一条规则");
    }

    @Test
    @DisplayName("站28-05：空文档不抛异常（上游会给空文件）")
    void nullTextIsSafe() {
        assertTrue(RuleExtractor.extract(null, "其他").isEmpty());
    }
}
