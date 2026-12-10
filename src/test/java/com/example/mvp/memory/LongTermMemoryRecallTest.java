package com.example.mvp.memory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段三：<b>相关性召回</b>。
 *
 * <p>本类钉住召回的语义：<b>按当前问题挑该注入哪几条</b>，
 * 并且钉住两条<b>实测发现的误召回</b>（它们是本阶段真正的难点）。</p>
 */
class LongTermMemoryRecallTest {

    /** 召回门槛：命中几个 gram。 */
    private static final int MIN_GRAMS = 2;
    /** 稀有词比例。 */
    private static final double RARE_RATIO = 0.2;

    private final LongTermMemoryRecall recall = new LongTermMemoryRecall();

    /**
     * ★ 测试里【显式指定分类】，不靠规则推断 ——
     *   否则「以后我的收货地址…」会被规则判成 IDENTITY，
     *   召回类的断言就全被身份类的无条件注入污染了。
     */
    private static LongTermMemoryItem item(String id, String content) {
        return item(id, content, LongTermMemoryItem.Category.PREFERENCE);
    }

    private static LongTermMemoryItem item(String id, String content,
                                            LongTermMemoryItem.Category category) {
        return new LongTermMemoryItem(id, content, category,
                LongTermMemoryItem.SOURCE_BACKGROUND, "m1", null);
    }

    /** 一组真实场景里的记忆（阶段二真机抽出来的那几条 + 两条干扰项）。 */
    private static List<LongTermMemoryItem> memories() {
        List<LongTermMemoryItem> items = new ArrayList<>();
        items.add(item("1", "我买东西一直要电子发票，发票抬头是杭州某某科技有限公司。"));
        items.add(item("2", "以后我的收货地址默认填杭州市西湖区文三路。"));
        items.add(item("3", "我不喜欢电话催收，只接受短信通知。"));
        items.add(item("4", "退货的时候请直接联系顺丰，别走邮政。"));
        items.add(item("5", "我发货一般寄中通，不要邮政，太慢了。"));
        items.add(item("6", "退款到账了不用通知我，我自己会查。"));
        return items;
    }

    private List<LongTermMemoryItem> recall(List<LongTermMemoryItem> items, String question) {
        return recall.recall(items, question, 3, MIN_GRAMS, RARE_RATIO);
    }

    @Test
    @DisplayName("★ 问发票 ⇒ 只召回发票那条（不相关的记忆一条都不注入）")
    void recallsOnlyRelevant() {
        List<LongTermMemoryItem> recalled = recall(memories(), "我要开发票，抬头用什么？");

        assertEquals(1, recalled.size(), "只该召回发票那条，实际: " + recalled);
        assertTrue(recalled.get(0).content().contains("电子发票"));
    }

    @Test
    @DisplayName("★ 问地址 ⇒ 召回地址那条")
    void recallsAddress() {
        List<LongTermMemoryItem> recalled = recall(memories(), "我的默认收货地址是哪里？");

        assertEquals(1, recalled.size());
        assertTrue(recalled.get(0).content().contains("收货地址"));
    }

    @Test
    @DisplayName("★ 与所有记忆都无关的问题 ⇒ 一条都不注入")
    void recallsNothingForUnrelatedQuestion() {
        assertTrue(recall(memories(), "今天天气怎么样？").isEmpty());
    }

    @Test
    @DisplayName("★★ 误召回回归：问「寄中通」不得召回「寄顺丰」那条（共同 gram「邮政」）")
    void doesNotRecallConflictingShippingMemory() {
        List<LongTermMemoryItem> recalled = recall(memories(), "我发货一般寄中通，不要邮政，太慢了。");

        for (LongTermMemoryItem item : recalled) {
            assertFalse(item.content().contains("顺丰"),
                    "两条互相矛盾的寄件偏好同时进上下文会误导模型，实际: " + recalled);
        }
        assertTrue(recalled.stream().anyMatch(i -> i.content().contains("中通")),
                "该召回的是中通那条，实际: " + recalled);
    }

    @Test
    @DisplayName("★★ 误召回回归：问「发票抬头」不得召回「收货地址」那条（共同 gram「杭州」）")
    void doesNotRecallAddressMemoryForInvoiceQuestion() {
        List<LongTermMemoryItem> recalled = recall(memories(), "我发票抬头是杭州某某科技有限公司。");

        for (LongTermMemoryItem item : recalled) {
            assertFalse(item.content().contains("收货地址"),
                    "只命中「杭州」一个共享词，不该召回地址那条，实际: " + recalled);
        }
    }

    @Test
    @DisplayName("★ 单个 gram 但它是【稀有词】⇒ 仍然放行（「发票」只出现在一条记忆里）")
    void rareSingleGramStillMatches() {
        List<LongTermMemoryItem> recalled = recall(memories(), "发票");

        assertEquals(1, recalled.size(), "「发票」是稀有词，单 gram 也该召回，实际: " + recalled);
    }

    @Test
    @DisplayName("★ 单个 gram 但它很【普通】⇒ 不放行（「邮政」出现在两条记忆里）")
    void commonSingleGramDoesNotMatch() {
        List<LongTermMemoryItem> recalled = recall(memories(), "邮政");

        assertTrue(recalled.isEmpty(), "「邮政」出现在两条记忆里，不算稀有，实际: " + recalled);
    }

    @Test
    @DisplayName("★ 身份类不受相关性门槛约束（它是被无条件塞进来的，不是召回来的）")
    void identityIsNotRecalledButInjected() {
        List<LongTermMemoryItem> items = new ArrayList<>();
        items.add(item("1", "我发票抬头是杭州某某科技有限公司。", LongTermMemoryItem.Category.IDENTITY));

        // 问句与它毫无关系 ⇒ 相关性召回 0 条，但身份类照样在
        List<LongTermMemoryItem> recalled = recall(items, "今天天气怎么样？");

        assertEquals(1, recalled.size());
        assertTrue(recalled.get(0).content().contains("发票抬头"));
    }

    @Test
    @DisplayName("★ Top-K 截断：命中多条时只注入最相关的 K 条")
    void truncatesToTopK() {
        List<LongTermMemoryItem> recalled =
                recall.recall(memories(), "退货要不要联系顺丰？运费谁出？", 1, MIN_GRAMS, RARE_RATIO);

        assertEquals(1, recalled.size(), "Top-K=1 就该只注入 1 条");
    }

    @Test
    @DisplayName("★★ 身份类【无条件注入】：与问题毫无关系也照样注入")
    void identityIsAlwaysInjected() {
        List<LongTermMemoryItem> items = new ArrayList<>(memories());
        items.add(item("7", "我叫张三。", LongTermMemoryItem.Category.IDENTITY));

        // ★ 一个跟身份毫无关系的问题 ⇒ 召回类 0 条，但身份类必须在里面
        List<LongTermMemoryItem> recalled = recall(items, "今天天气怎么样？");

        assertEquals(1, recalled.size(), "只该注入身份那条，实际: " + recalled);
        assertTrue(recalled.get(0).content().contains("张三"));
    }

    @Test
    @DisplayName("★ 身份类放在【最后】（预算不够时先丢召回类、最后才丢身份类）")
    void identityComesLast() {
        List<LongTermMemoryItem> items = new ArrayList<>(memories());
        items.add(item("7", "我叫张三。", LongTermMemoryItem.Category.IDENTITY));

        List<LongTermMemoryItem> recalled = recall(items, "我要开发票，抬头用什么？");

        assertEquals(2, recalled.size(), "发票那条 + 身份那条");
        assertTrue(recalled.get(0).content().contains("电子发票"), "召回类在前");
        assertTrue(recalled.get(1).content().contains("张三"), "身份类在后");
    }

    @Test
    @DisplayName("★ 空输入不炸")
    void handlesEmptyInput() {
        assertTrue(recall.recall(List.of(), "问题", 3, MIN_GRAMS, RARE_RATIO).isEmpty());
        assertTrue(recall.recall(memories(), "", 3, MIN_GRAMS, RARE_RATIO).isEmpty());
        assertTrue(recall.recall(memories(), null, 3, MIN_GRAMS, RARE_RATIO).isEmpty());
    }

    @Test
    @DisplayName("★ Top-K = 0 ⇒ 一条都不注入（上层用 0 表示「不召回全量注入」）")
    void topKZeroReturnsNothing() {
        assertTrue(recall.recall(memories(), "我要开发票", 0, MIN_GRAMS, RARE_RATIO).isEmpty());
    }

    @Test
    @DisplayName("★ 打分可观测：命中数与总分都拿得到")
    void exposesScores() {
        List<LongTermMemoryRecall.Hit> hits = recall.rank(memories(), "我要开发票，抬头用什么？");

        assertEquals(1, hits.size());
        assertTrue(hits.get(0).matchedGrams() >= 2,
                "「发票」「票抬」「抬头」都该命中，实际: " + hits.get(0).matchedGrams());
        assertTrue(hits.get(0).score() > 0);
    }
}
