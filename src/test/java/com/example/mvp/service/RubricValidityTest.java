package com.example.mvp.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 88：<b>评测判据的效度</b>（判据本身准不准）。
 *
 * <h3>它补的是哪个洞</h3>
 * <p>站 79 把「答对」判据升级成 rubric，测出「派单组 −16.7%」。
 * 但<b>判据本身准不准，从来没有被量化过</b> ——
 * 而站 79 的两条 rubric（refund-02 / refund-09）在实测里<b>命中 0</b>，
 * 站 84/86 又两次证明「一次测量可能是噪声」。</p>
 *
 * <p>⇒ 这一站把判据拿到<b>24 条真实答复</b>（站 79 的存档）上，
 * 与<b>人工逐条判读</b>对照 ⇒ 得到一个可核对的数：
 * <b>判据与人工判断的一致率</b>。</p>
 *
 * <h3>★ 实测结论</h3>
 * <ul>
 *   <li><b>旧判据：22/24 = 91.7%</b> ⇒ 2 个<b>假失败</b>
 *       （refund-06 / refund-09 的派单组：<b>答案完全正确</b>，只因没用「退款资格」「条件」这两个词被判错）；</li>
 *   <li><b>新判据（同义组）：24/24 = 100%</b> ⇒ 假失败清零。</li>
 * </ul>
 */
class RubricValidityTest {

    /** 判据效度语料（24 条真实答复 + 人工判读）。 */
    private static final Path CORPUS = Path.of("docs", "notes", "station88-evals", "answers-labeled.json");

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> corpus() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Map<String, Object> root = mapper.readValue(
                Files.readString(CORPUS, StandardCharsets.UTF_8), Map.class);
        return (List<Map<String, Object>>) root.get("rows");
    }

    /**
     * ★ 判分<b>直接用生产代码</b>（{@link ExpertDispatchMetrics#rubricPassed}）——
     * ★ 刻意不在这儿另写一份：否则「改了生产打分、测试里的副本没改」就会漏过去。
     */
    private static boolean passed(String answer, List<List<String>> rubric) {
        return ExpertDispatchMetrics.rubricPassed(answer, rubric);
    }

    private static List<Map<String, Object>> mismatches(List<Map<String, Object>> rows,
                                                         String rubricKey) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String answer = (String) row.get("answer");
            boolean human = Boolean.TRUE.equals(row.get("humanQualified"));
            List<List<String>> rubric = (List<List<String>>) row.get(rubricKey);
            boolean judged = passed(answer, rubric);
            if (human != judged) {
                Map<String, Object> bad = new LinkedHashMap<>();
                bad.put("caseId", row.get("caseId"));
                bad.put("group", row.get("group"));
                bad.put("human", human);
                bad.put("judged", judged);
                out.add(bad);
            }
        }
        return out;
    }

    @Test
    @DisplayName("★ 站88-01：★ 新判据与人工判读【完全一致】（24/24）")
    void newRubricMatchesHumanJudgment() throws Exception {
        List<Map<String, Object>> rows = corpus();
        assertEquals(24, rows.size(), "★ 语料应是 24 条（两组 × 12 条）");

        List<Map<String, Object>> bad = mismatches(rows, "rubricNew");
        assertTrue(bad.isEmpty(),
                "★ 新判据与人工判读必须完全一致（不该有假失败也不该有假命中）：" + bad);
    }

    @Test
    @DisplayName("★ 站88-02：★ 旧判据有 6 个假失败（★ 钉住这个数，别让人以为它一样好）")
    void oldRubricHasFalseFailures() throws Exception {
        List<Map<String, Object>> bad = mismatches(corpus(), "rubricOld");

        assertEquals(6, bad.size(),
                "★ 旧判据在 24 条上应当恰好有 6 条与人工不一致（实测 18/24 = 75%）：" + bad);
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> b : bad) {
            ids.add(b.get("caseId") + "/" + b.get("group"));
            assertFalse(Boolean.TRUE.equals(b.get("judged")),
                    "★ 这几条应是【假失败】（判为不合格、人工判合格）：" + b);
        }
        assertTrue(ids.contains("refund-06/treated"), "★ refund-06 派单组：答案完全正确却被判错：" + ids);
        assertTrue(ids.contains("refund-09/treated"), "★ refund-09 派单组：材料清单答得很好却被判错：" + ids);
        assertTrue(ids.contains("refund-02/treated"), "★ refund-02 派单组：判据要求「逐条列条件」，"
                + "而正确答案恰恰是「查不到政策」⇒ 被判错：" + ids);
    }

    @Test
    @DisplayName("★ 站88-06：★ 用新判据重算站 79 的两组（旧判据说「派单更差」）")
    void newRubricRecomputesStation79Groups() throws Exception {
        Map<String, Integer> passed = new LinkedHashMap<>();
        for (Map<String, Object> row : corpus()) {
            String group = (String) row.get("group");
            boolean ok = passed((String) row.get("answer"), (List<List<String>>) row.get("rubricNew"));
            passed.merge(group + (ok ? "-pass" : "-fail"), 1, Integer::sum);
        }
        int treatedPass = passed.getOrDefault("treated-pass", 0);
        int treatedFail = passed.getOrDefault("treated-fail", 0);
        int controlPass = passed.getOrDefault("control-pass", 0);
        int controlFail = passed.getOrDefault("control-fail", 0);

        assertEquals(12, treatedPass + treatedFail);
        assertEquals(12, controlPass + controlFail);
        // ★ 离线用站 79 的存档答复重算（n=12、单次测量 ⇒ 【不作为派单有无增益的结论】）
        assertEquals(12, treatedPass, "★ 新判据下派单组 12 条全过");
        assertEquals(11, controlPass, "★ 新判据下对照组 11 条过（refund-09 的答复是空的）");
        // ★ 旧判据在同一份语料上：派单组 9/12、对照组 9/12（站 79 报的 −16.7% 就是这么来的）
        int oldTreated = 0;
        int oldControl = 0;
        for (Map<String, Object> row : corpus()) {
            boolean ok = passed((String) row.get("answer"), (List<List<String>>) row.get("rubricOld"));
            if (ok) {
                if ("treated".equals(row.get("group"))) {
                    oldTreated++;
                } else {
                    oldControl++;
                }
            }
        }
        assertEquals(9, oldTreated, "★ 旧判据下派单组 9/12 = 0.75");
        assertEquals(8, oldControl, "★ 旧判据下对照组 8/12 = 0.667");
        // ★★ 站 79 报的是【−16.7%】（它那次跑的是 run1/run2），
        //   而同一套判据在这份 run4 语料上是 +8.3% ⇒ 【符号都反了】
        //   ⇒ 「派单让答案更差」这个结论既经不起判据的检验，也经不起测量的重复。
        assertEquals(8.33d, (oldTreated - oldControl) * 100.0d / 12.0d, 0.01d,
                "★ 旧判据在 run4 语料上的增益是 +8.3%（与站 79 报的 -16.7% 符号相反）");
    }

    @Test
    @DisplayName("★ 站88-03：★ 语料里的判据必须与生产判据一致（不许两边漂移）")
    void corpusMatchesProductionRubric() throws Exception {
        for (Map<String, Object> row : corpus()) {
            String caseId = (String) row.get("caseId");
            ExpertDispatchEvalCases.EvalCase evalCase = ExpertDispatchEvalCases.byId(caseId);
            assertTrue(evalCase != null, "★ 语料里的用例号必须在生产用例集里：" + caseId);
            assertEquals(evalCase.rubric(), row.get("rubricNew"),
                    "★ 语料与生产判据漂移了（改了判据就要重量语料）：" + caseId);
        }
    }

    @Test
    @DisplayName("★ 站88-04：★ 每条用例的 rubric 要点都非空（不许有空组）")
    void everyRubricHasNonEmptyGroups() {
        for (ExpertDispatchEvalCases.EvalCase c : ExpertDispatchEvalCases.all()) {
            assertFalse(c.rubric().isEmpty(), "★ " + c.id() + " 的 rubric 不能为空");
            for (List<String> group : c.rubric()) {
                assertFalse(group == null || group.isEmpty(),
                        "★ " + c.id() + " 的 rubric 有空要点组");
                for (String word : group) {
                    assertTrue(word != null && !word.isBlank(),
                            "★ " + c.id() + " 的 rubric 要点里有空词");
                }
            }
        }
    }

    @Test
    @DisplayName("★ 站88-05：★ 每个要点在语料里都【可达】（没有永不可能命中的要点）")
    void everyRubricPointIsReachable() throws Exception {
        List<Map<String, Object>> rows = corpus();
        for (ExpertDispatchEvalCases.EvalCase c : ExpertDispatchEvalCases.all()) {
            for (int i = 0; i < c.rubric().size(); i++) {
                final int index = i;
                boolean reachable = rows.stream().anyMatch(row -> {
                    String answer = (String) row.get("answer");
                    List<List<String>> rubric = (List<List<String>>) row.get("rubricNew");
                    if (index >= rubric.size()) {
                        return false;
                    }
                    for (String word : rubric.get(index)) {
                        if (word != null && !word.isBlank() && answer.contains(word)) {
                            return true;
                        }
                    }
                    return false;
                });
                assertTrue(reachable,
                        "★ " + c.id() + " 的第 " + (index + 1) + " 个要点在 24 条真实答复里"
                                + "【一个都没命中过】⇒ 它要么太严，要么是死条件");
            }
        }
    }

    @Test
    @DisplayName("★ 站88-07：★ 同一要点里的多个同义词只能算【一个】要点（分组语义）")
    void synonymsCountAsOnePoint() {
        List<List<String>> rubric = List.of(
                List.of("退款资格", "资格", "能不能退", "不能退"),
                List.of("退款进度", "退款申请", "申请单", "状态"));
        String answer = "这单不能退，资格校验没通过，订单状态是待付款，也没有退款申请";

        // ★ 答案里同义词命中了 4 个（不能退/资格/状态/退款申请）⇒ 但它们只分属【2 个要点】
        assertEquals(2, ExpertDispatchMetrics.countHits(answer, rubric),
                "★ 同义组内命中几个都只算【一个】要点（否则判据就退化成「数词」了）");

        // ★ 对照：同样这些词摊平成一串 ⇒ 就会数成 4 个 ⇒ 这正是旧判据的毛病
        List<List<String>> flat = List.of(
                List.of("退款资格"), List.of("资格"), List.of("能不能退"), List.of("不能退"),
                List.of("退款进度"), List.of("退款申请"), List.of("申请单"), List.of("状态"));
        assertEquals(4, ExpertDispatchMetrics.countHits(answer, flat),
                "★ 摊平后同一个答案会数成 4 个要点（对照组）");
    }

    @Test
    @DisplayName("★ 站88-08：★ 判据的环境前提必须被报出来（★ 换环境要重新校准）")
    void environmentNoteIsDeclared() {
        String note = ExpertDispatchEvalCases.environmentNote();
        assertTrue(note.contains("校准"), "★ 环境前提必须写清「按什么环境校准」：" + note);
        assertTrue(note.contains("政策"), "★ 前提要指明是政策语料这一项：" + note);
    }
}
