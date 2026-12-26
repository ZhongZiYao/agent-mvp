package com.example.mvp.app.guard;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.agent.intent.IntentClassificationMetrics;
import com.example.mvp.agent.intent.IntentEvalCases;

/**
 * ★ 站 89：<b>意图评测集的标注效度 + 分类器的稳定性</b>。
 *
 * <h3>★ 它把「分类准确率」这个数拆开</h3>
 * <p>「准确率 0.9」里混着三种东西：</p>
 * <ol>
 *   <li><b>标注的锅</b> —— 争议题（intent-28：问「退款要多久审核」算 consult 还是 refund？）；</li>
 *   <li><b>模型的抖动</b> —— 同一道题有时对有时错；</li>
 *   <li><b>真不会</b> —— 稳定地判错。</li>
 * </ol>
 * <p>★ <b>单次运行看不出 ② 和 ③ 的区别</b>（两者都是「这一条错了」）
 * ⇒ 必须拿<b>多次运行</b>的逐题判定来分。</p>
 *
 * <p>★ 实测（6 次运行，30 条）：<b>没有任何一条是「稳定且标注无争议的错误」</b>。</p>
 */
class IntentLabelValidityTest {

    /**
     * 逐题判定语料（8 次运行）。
     *
     * <p>★ 走 classpath：研究文档私有、不随仓库分发，但这份语料是<b>门禁的输入</b>，
     * 必须跟着测试走。</p>
     */
    private static final String CORPUS = "evals/judgements-8runs.json";

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> corpus() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream in = IntentLabelValidityTest.class.getClassLoader().getResourceAsStream(CORPUS)) {
            if (in == null) {
                throw new IllegalStateException("★ 测试资源缺失：" + CORPUS
                        + "（应在 mvp-app/src/test/resources/evals/ 下）");
            }
            Map<String, Object> root = mapper.readValue(in, Map.class);
            return (List<Map<String, Object>>) root.get("rows");
        }
    }

    /** 一道题在多次运行里的判定分类。 */
    private static String kindOf(Map<String, Object> row) {
        List<String> judgements = (List<String>) row.get("judgements");
        Set<String> distinct = new LinkedHashSet<>();
        for (String j : judgements) {
            if (j != null && !j.isBlank()) {
                distinct.add(j);
            }
        }
        if (distinct.isEmpty()) {
            return "全部降级";
        }
        if (distinct.size() > 1) {
            return "不稳定";
        }
        String expected = (String) row.get("expectedIntent");
        return distinct.contains(expected) ? "稳定判对" : "稳定判错";
    }

    @Test
    @DisplayName("★ 站89-01：★ 意图评测集里【没有】稳定且标注无争议的错误")
    void noStableRealMistakes() throws Exception {
        List<String> offenders = new ArrayList<>();
        for (Map<String, Object> row : corpus()) {
            if ("稳定判错".equals(kindOf(row)) && !Boolean.TRUE.equals(row.get("ambiguous"))) {
                offenders.add(row.get("caseId") + "/" + row.get("expectedIntent"));
            }
        }
        assertTrue(offenders.isEmpty(),
                "★ 这些题【稳定地】判错、且标注没有争议 ⇒ 分类器真的不会了：\n  "
                        + String.join("\n  ", offenders)
                        + "\n⇒ 此时才该讨论「分类器要不要上线」；"
                        + "在它变红之前，「准确率不够高」这件事都该先问【是不是标注或抖动】。");
    }

    @Test
    @DisplayName("★ 站89-02：★ 稳定判错的那一条是【标注争议】题（⇒ 它的错不归分类器）")
    void stableMistakeIsAmbiguous() throws Exception {
        List<String> stableWrong = new ArrayList<>();
        for (Map<String, Object> row : corpus()) {
            if ("稳定判错".equals(kindOf(row))) {
                stableWrong.add((String) row.get("caseId"));
                assertTrue(Boolean.TRUE.equals(row.get("ambiguous")),
                        "★ 稳定判错的用例必须被标成【标注争议】：" + row.get("caseId"));
            }
        }
        assertEquals(List.of("intent-28"), stableWrong,
                "★ 8 次运行里唯一稳定判错的是 intent-28（标注争议题）");
    }

    @Test
    @DisplayName("★ 站89-03：★ 不稳定的题都被点名了（抖动 = 模型的不确定性，不是能力上限）")
    void unstableCasesAreIdentified() throws Exception {
        List<String> unstable = new ArrayList<>();
        for (Map<String, Object> row : corpus()) {
            if ("不稳定".equals(kindOf(row))) {
                unstable.add((String) row.get("caseId"));
            }
        }
        assertEquals(List.of("intent-02", "intent-08", "intent-14"), unstable,
                "★ 8 次运行里抖动的三道题（intent-02/08/14）—— 它们的错是【不确定性】");
    }

    @Test
    @DisplayName("★ 站89-04：★ 争议题必须被显式标记（不标记 ⇒ 它会继续混进准确率的分母）")
    void ambiguousCasesAreMarked() {
        assertTrue(IntentEvalCases.isAmbiguous("intent-28"),
                "★ intent-28（退款要多久审核）必须标成标注争议");
        assertFalse(IntentEvalCases.isAmbiguous("intent-01"),
                "★ 普通用例不许被误标成争议");
        for (String id : IntentEvalCases.AMBIGUOUS_CASES) {
            assertTrue(IntentEvalCases.byId(id) != null,
                    "★ 争议集合里的用例号必须真实存在：" + id);
        }
    }

    @Test
    @DisplayName("★ 站89-05：★ 可判定准确率的分母剔除争议题（旧口径保留可追溯）")
    void decidableAccuracyExcludesAmbiguous() {
        List<IntentClassificationMetrics.IntentFact> facts = new ArrayList<>();
        // 一条普通题（判对）
        facts.add(new IntentClassificationMetrics.IntentFact("intent-01", "refund",
                List.of("base", "refund"), List.of("base", "refund"), "refund",
                List.of("base", "refund"), false));
        // 一条争议题（分类器判成了 refund，而标注是 consult ⇒ 算「错」）
        facts.add(new IntentClassificationMetrics.IntentFact("intent-28", "refund",
                List.of("base", "refund"), List.of("base", "refund"), "consult",
                List.of("base"), true));

        IntentClassificationMetrics.IntentMetrics metrics =
                IntentClassificationMetrics.groupOf(facts);

        assertEquals(1, metrics.ambiguousTurns, "★ 争议题要单独计数");
        assertEquals(0.5d, metrics.classificationAccuracy(), 1e-9,
                "★ 全口径准确率（旧的，保留可追溯）= 1/2");
        assertEquals(1.0d, metrics.decidableAccuracy(), 1e-9,
                "★ 可判定准确率 = 1/1（争议题剔出分母）");
    }

    @Test
    @DisplayName("★ 站89-06：★ 每条用例都必须带标注理由（note 非空）")
    void everyCaseHasAnnotationReason() {
        for (IntentEvalCases.IntentCase c : IntentEvalCases.all()) {
            assertTrue(c.note() != null && !c.note().isBlank(),
                    "★ " + c.id() + " 没有写「为什么这样标注」⇒ 标注要能被质疑");
        }
    }
}
