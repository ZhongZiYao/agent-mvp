package com.example.mvp.agent.intent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 82：<b>意图分类准确率指标</b>（纯计算，可离线单测）。
 *
 * <h3>四个数与各自的口径</h3>
 * <table border="1">
 *   <caption>口径</caption>
 *   <tr><th>指标</th><th>定义</th><th>分母</th></tr>
 *   <tr><td><b>分类准确率</b></td><td>分类器判的意图 == 人工标注意图</td><td>分类器<b>给出结论</b>的轮次</td></tr>
 *   <tr><td><b>规则覆盖</b></td><td>关键词规则给的组 <b>含</b>标注组（该给的都给了）</td><td>全部轮次</td></tr>
 *   <tr><td><b>分类覆盖</b></td><td>分类器给的组 <b>含</b>标注组</td><td>分类器给出结论的轮次</td></tr>
 *   <tr><td><b>★ 误伤率</b></td><td>1 − 分类覆盖 ⇒ <b>该给工具时不给</b></td><td>分类器给出结论的轮次</td></tr>
 *   <tr><td><b>★ 比规则更差</b></td><td>分类错 <b>且</b>规则对</td><td>分类器给出结论的轮次</td></tr>
 * </table>
 *
 * <h3>★ 为什么分母是「分类器给出结论的轮次」</h3>
 * <p>分类器<b>降级</b>（没跑成 / 不可用）时它压根没给结论 ⇒
 * 把它算进「分类准确率」等于用「它没干活」扣分 ⇒ 失真。
 * ⇒ 降级轮次<b>单独统计</b>（{@code degradedTurns}），不进分类口径。</p>
 *
 * <h3>为什么用「包含」而不是「相等」</h3>
 * <p>关键词规则给的组通常<b>比</b>期望组大（默认三组：base+order+refund）⇒
 * 「相等」会把规则判成全错。真正要问的是「<b>该给的工具给了没有</b>」⇒ 包含。</p>
 */
public final class IntentClassificationMetrics {

    /**
     * 一轮的原始事实。
     *
     * @param caseId             用例号
     * @param classifiedIntent   分类器判的意图（降级轮次为 null）
     * @param classifiedGroups   分类器给的组（降级轮次为 null）
     * @param ruleGroups         关键词规则给的组
     * @param expectedIntent     人工标注意图
     * @param expectedGroups     人工标注的工具组
     */
    public record IntentFact(String caseId,
                             String classifiedIntent,
                             List<String> classifiedGroups,
                             List<String> ruleGroups,
                             String expectedIntent,
                             List<String> expectedGroups,
                             /** ★ 站 89：这条用例的标注是否有争议（争议题不进准确率分母）。 */
                             boolean ambiguous) {
        public IntentFact(String caseId, String classifiedIntent,
                          List<String> classifiedGroups, List<String> ruleGroups,
                          String expectedIntent, List<String> expectedGroups) {
            this(caseId, classifiedIntent, classifiedGroups, ruleGroups,
                    expectedIntent, expectedGroups, false);
        }
    }

    /** 一组的统计结果。 */
    public static final class IntentMetrics {
        public int turns;
        /** 分类器给出结论的轮次。 */
        public int classifiedTurns;
        /** 分类器降级（没给结论）的轮次。 */
        public int degradedTurns;
        /** ★ 站 89：标注有争议的轮次（【不进准确率分母】）。 */
        public int ambiguousTurns;
        /** 分类器判的意图 == 标注意图。 */
        public int intentCorrect;
        /** 规则给的组含标注组。 */
        public int ruleCovers;
        /** 分类器给的组含标注组。 */
        public int classifiedCovers;
        /** 分类错 但 规则对。 */
        public int worseThanRule;

        /** 争议题里【恰好被分类器判对】的条数（分子分母都要剔）。 */
        public int ambiguousCorrect;

        /**
         * ★ 站 89：<b>可判定准确率</b>（分母剔除标注争议题）。
         *
         * <p>★ 为什么要有这个口径：原来的 {@code classificationAccuracy}
         * 把三种东西混在一起数 ——
         * <b>① 标注的锅</b>（争议题）、<b>② 模型的抖动</b>（同一题时对时错）、<b>③ 真不会</b>。
         * ⇒ 争议题无论分类器判哪个都不该算错 ⇒ 剔出分母。</p>
         */
        public double decidableAccuracy() {
            int decidable = classifiedTurns - ambiguousTurns;
            return decidable == 0 ? 0d : (double) (intentCorrect - ambiguousCorrect) / decidable;
        }

        /** 全口径准确率（★ 保留旧口径，口径演进可追溯）。 */
        public double classificationAccuracy() {
            return classifiedTurns == 0 ? 0d : (double) intentCorrect / classifiedTurns;
        }

        public double ruleCoverage() {
            return turns == 0 ? 0d : (double) ruleCovers / turns;
        }

        public double classifiedCoverage() {
            return classifiedTurns == 0 ? 0d : (double) classifiedCovers / classifiedTurns;
        }

        /** ★ 误伤率 = 该给工具时不给的比例。 */
        public double misfireRate() {
            return classifiedTurns == 0 ? 0d : 1d - classifiedCoverage();
        }

        public double worseThanRuleRate() {
            return classifiedTurns == 0 ? 0d : (double) worseThanRule / classifiedTurns;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("turns", turns);
            m.put("classifiedTurns", classifiedTurns);
            m.put("degradedTurns", degradedTurns);
            m.put("intentCorrect", intentCorrect);
            m.put("classificationAccuracy", round(classificationAccuracy()));
            // ★ 站 89：新增两个口径（旧的保留，便于追溯）
            m.put("decidableAccuracy", round(decidableAccuracy()));
            m.put("ambiguousTurns", ambiguousTurns);
            m.put("ruleCoverage", round(ruleCoverage()));
            m.put("classifiedCoverage", round(classifiedCoverage()));
            m.put("misfireRate", round(misfireRate()));
            m.put("worseThanRule", worseThanRule);
            m.put("worseThanRuleRate", round(worseThanRuleRate()));
            return m;
        }
    }

    private IntentClassificationMetrics() {
    }

    /**
     * 统计（纯函数）。
     *
     * @param facts 每轮的原始事实
     */
    public static IntentMetrics groupOf(List<IntentFact> facts) {
        IntentMetrics m = new IntentMetrics();
        if (facts == null) {
            return m;
        }
        for (IntentFact f : facts) {
            m.turns++;
            boolean ruleCovers = covers(f.ruleGroups(), f.expectedGroups());
            if (ruleCovers) {
                m.ruleCovers++;
            }
            if (f.classifiedIntent() == null || f.classifiedIntent().isBlank()) {
                // ★ 分类器没给结论（降级）⇒ 不进分类口径，单独计数
                m.degradedTurns++;
                continue;
            }
            m.classifiedTurns++;
            boolean intentOk = f.expectedIntent() != null
                    && f.expectedIntent().equalsIgnoreCase(f.classifiedIntent().trim());
            if (intentOk) {
                m.intentCorrect++;
            }
            if (f.ambiguous()) {
                m.ambiguousTurns++;
                if (intentOk) {
                    m.ambiguousCorrect++;
                }
            }
            boolean classifiedCovers = covers(f.classifiedGroups(), f.expectedGroups());
            if (classifiedCovers) {
                m.classifiedCovers++;
            }
            if (!intentOk && ruleCovers) {
                // ★ 分类器判错、而关键词规则本来判对 ⇒ 分类器让事情变糟
                m.worseThanRule++;
            }
        }
        return m;
    }

    /** 给的组是否【含】期望组（空期望组 ⇒ 视为满足）。 */
    static boolean covers(List<String> given, List<String> expected) {
        if (expected == null || expected.isEmpty()) {
            return true;
        }
        if (given == null) {
            return false;
        }
        Set<String> set = new LinkedHashSet<>(given);
        for (String want : expected) {
            if (!set.contains(want)) {
                return false;
            }
        }
        return true;
    }

    /** 解析 "base,order,refund" 这样的逗号串。 */
    public static List<String> parseGroups(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null || csv.isBlank()) {
            return out;
        }
        for (String part : csv.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static double round(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }
}
