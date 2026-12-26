package com.example.mvp.knowledge.retrieval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.core.support.RepoPaths;

/**
 * ★ 站 21：<b>RAG 评测集（黄金集）的一致性门禁</b>（离线）。
 *
 * <h3>为什么评测集也要有门禁</h3>
 * <p>评测集是本项目<b>唯一的 RAG 度量来源</b>（站 19 的阈值、站 20 的差距表都以它为准）。
 * 它会烂：语料改了、规则改了、有人随手删了一条用例 ⇒
 * <b>度量还在跑，但已经量不到真实的东西了</b>，而且<b>不会报任何错</b>。</p>
 *
 * <p>⇒ 这条门禁盯四件事：</p>
 * <ol>
 *   <li><b>标准答案指向的 doc_id 必须存在于语料</b>（语料删了规则、评测集没跟上 ⇒ 红）；</li>
 *   <li><b>语料里的每条政策都要被评测集覆盖</b>（多了一条没人问的政策 ⇒ 红，
 *       否则「召回率好」只是因为没考它）；</li>
 *   <li><b>用例 id 与问句不许重复</b>（重复的用例会把指标灌水）；</li>
 *   <li><b>必须留有「不该召回」的用例</b>（没有它，就测不出「库里没料」这条路径）。</li>
 * </ol>
 */
class RagGoldenSetTest {

    /** 语料表在 V1 基线（Flyway 的 schema 起点）里的 doc_id 形态。 ★ 站 63：原为 init SQL。 */
    private static final Pattern DOC_ID = Pattern.compile("'(kb-[a-z0-9-]+)'");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @SuppressWarnings("unchecked")
    private static Map<String, Object> goldenSet() throws Exception {
        try (InputStream in = RagGoldenSetTest.class
                .getResourceAsStream("/rag/golden-set.json")) {
            assertTrue(in != null, "评测集文件缺失：src/test/resources/rag/golden-set.json");
            return MAPPER.readValue(in, new TypeReference<Map<String, Object>>() {
            });
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> cases(Map<String, Object> root) {
        return (List<Map<String, Object>>) root.get("cases");
    }

    /** 语料里的 doc_id（从 V1 基线里解析 —— 那是语料的真相来源）。 ★ 站 63：原为 init SQL。 */
    private static Set<String> corpusDocIds() throws Exception {
        Path sql = RepoPaths.at("mvp-app", "src", "main", "resources", "db", "migration", "V1__baseline.sql");
        assertTrue(Files.exists(sql), "找不到 V1 基线（Flyway 的 schema 起点）：" + sql.toAbsolutePath());
        String text = Files.readString(sql, StandardCharsets.UTF_8);
        Set<String> ids = new LinkedHashSet<>();
        Matcher matcher = DOC_ID.matcher(text);
        while (matcher.find()) {
            ids.add(matcher.group(1));
        }
        return ids;
    }

    @Test
    @DisplayName("站21-01：标准答案指向的 doc_id 必须存在于语料 —— 语料改了评测集要跟上")
    void everyExpectedDocExistsInCorpus() throws Exception {
        Set<String> corpus = corpusDocIds();
        List<String> missing = new ArrayList<>();
        for (Map<String, Object> one : cases(goldenSet())) {
            @SuppressWarnings("unchecked")
            List<String> expected = (List<String>) one.get("expected");
            for (String docId : expected) {
                if (!corpus.contains(docId)) {
                    missing.add(one.get("id") + " → " + docId);
                }
            }
        }
        assertTrue(missing.isEmpty(),
                "评测集指向了语料里不存在的 doc_id（语料改了、评测集没跟上）：\n  "
                        + String.join("\n  ", missing));
    }

    @Test
    @DisplayName("站21-02：语料里的每条政策都要被评测集覆盖 —— 否则召回率好只是因为没考它")
    void everyCorpusDocIsCovered() throws Exception {
        Set<String> corpus = corpusDocIds();
        Set<String> covered = new LinkedHashSet<>();
        for (Map<String, Object> one : cases(goldenSet())) {
            @SuppressWarnings("unchecked")
            List<String> expected = (List<String>) one.get("expected");
            covered.addAll(expected);
        }
        Set<String> uncovered = new LinkedHashSet<>(corpus);
        uncovered.removeAll(covered);
        assertTrue(uncovered.isEmpty(),
                "语料里有政策没人问（它不进任何评测用例 ⇒ 指标测不到它）：\n  "
                        + String.join("\n  ", uncovered));
    }

    @Test
    @DisplayName("站21-03：用例 id 与问句不许重复 —— 重复会把指标灌水")
    void idsAndQueriesAreUnique() throws Exception {
        List<Map<String, Object>> all = cases(goldenSet());
        Set<String> ids = new LinkedHashSet<>();
        Set<String> queries = new LinkedHashSet<>();
        for (Map<String, Object> one : all) {
            assertTrue(ids.add(String.valueOf(one.get("id"))), "用例 id 重复：" + one.get("id"));
            assertTrue(queries.add(String.valueOf(one.get("query"))),
                    "问句重复：" + one.get("query"));
            assertFalse(String.valueOf(one.get("query")).isBlank(), "问句不能为空");
        }
        assertTrue(all.size() >= 60, "评测集至少 60 条用例，实际 " + all.size());
    }

    @Test
    @DisplayName("站21-04：必须留有「不该召回」的用例 —— 否则测不出「库里没料」那条路")
    void thereAreNoAnswerCases() throws Exception {
        long noAnswer = cases(goldenSet()).stream()
                .filter(one -> ((List<?>) one.get("expected")).isEmpty())
                .count();
        assertTrue(noAnswer >= 8,
                "「不该召回」的用例至少 8 条（库里没料 ⇒ 应当说未检索到），实际 " + noAnswer);
    }

    @Test
    @DisplayName("站21-05：语料规模不许悄悄缩水 —— 少于 20 条就退化成「单文档问答」了")
    void corpusIsBigEnough() throws Exception {
        int corpus = corpusDocIds().size();
        assertTrue(corpus >= 50,
                "语料只有 " + corpus + " 条 —— 站 25 的门槛是 50 条"
                        + "（少于 50 条时「在多条里找对那一条」这件事仍然太容易，"
                        + "指标会虚高）");
    }

    @Test
    @DisplayName("站21-07 / 站25-01：两份语料副本（V1 基线与 V5 迁移）必须逐字一致")
    void theTwoCorpusCopiesAgree() throws Exception {
        // ★ 为什么要有这条：语料存在【两个文件】里（V1 基线给新库、V4/V5 迁移给存量库）。
        //   改了一份忘了另一份 ⇒ 静默通过，而真机跑的是 V4 落库的那份
        //   ⇒ 评测集量的是「A 版语料」，线上跑的是「B 版语料」，两边都不报错。
        Map<String, String> init = corpusFrom(RepoPaths.at("mvp-app", "src", "main", "resources", "db", "migration", "V1__baseline.sql"));
        // ★ 站 25：真相来源换成 V5（它带全量语料；V4 只带站 21 那 24 条，是历史存档）
        Map<String, String> migration = corpusFrom(RepoPaths.at("postgres", "migrations", "_folded_into_v1",
                "V5__knowledge_corpus_expansion_v2.sql"));
        assertEquals(init.keySet(), migration.keySet(),
                "两份语料的 doc_id 集合不一致（改了一份忘了另一份）");
        for (String docId : init.keySet()) {
            assertEquals(init.get(docId), migration.get(docId),
                    "语料内容不一致：" + docId + "（V1 基线与 V5 迁移必须是同一份）");
        }
    }

    /** 解析一个 SQL 文件里 cs_knowledge 的 INSERT 块 ⇒ doc_id → 内容。 */
    private static Map<String, String> corpusFrom(Path sql) throws Exception {
        String text = Files.readString(sql, StandardCharsets.UTF_8);
        int insert = text.indexOf("INSERT INTO cs_knowledge");
        assertTrue(insert >= 0, "文件里找不到 cs_knowledge 的 INSERT：" + sql);
        String block = text.substring(insert);
        // 只取 VALUES 段（到 ON CONFLICT / 分号为止），免得把 DELETE 里的 id 也算进来
        int end = block.indexOf("ON CONFLICT");
        if (end < 0) {
            end = block.indexOf(';');
        }
        if (end > 0) {
            block = block.substring(0, end);
        }
        Pattern tuple = Pattern.compile(
                "\\('(kb-[a-z0-9-]+)',\\s*'((?:[^']|'')*)',\\s*'((?:[^']|'')*)',"
                        + "\\s*'((?:[^']|'')*)',\\s*'((?:[^']|'')*)'");
        Matcher matcher = tuple.matcher(block);
        Map<String, String> corpus = new LinkedHashMap<>();
        while (matcher.find()) {
            corpus.put(matcher.group(1), matcher.group(2) + "|" + matcher.group(3)
                    + "|" + matcher.group(4) + "|" + matcher.group(5));
        }
        assertFalse(corpus.isEmpty(), "没解析出语料：" + sql);
        return corpus;
    }

    @Test
    @DisplayName("站21-06：评测集与 V1 基线的 doc_id 集合必须一致（两边同源，别各写各的）")
    void goldenSetAndInitSqlAgree() throws Exception {
        Set<String> corpus = corpusDocIds();
        assertEquals(51, corpus.size(),
                "语料条数变了（V1 基线是真相来源）—— 评测集也要跟着复核");
    }

    // ─────────────────── 站 34：答复口径的判据（mustInclude / mustMatchAny）──────────

    /**
     * ★ 站 34-01：<b>每条有答案用例都必须有「答复口径」判据</b>。
     *
     * <h3>为什么这是门禁而不只是注释</h3>
     * <p>黄金集原来只有「检索口径」（{@code expected} 指向政策 id）⇒ 只能量
     * 「检索有没有找到那条政策」。而用户看到的是<b>模型写出来的答复</b> ——
     * 检索对 ≠ 答得对。
     * <br>⇒ 站 34 给每条用例补了 {@code mustInclude} / {@code mustMatchAny}
     * （回答里必须出现的事实）。<b>漏写一条 ⇒ 那条用例就永远不进端到端统计</b>，
     * 而指标会安静地少算一条 ⇒ 门禁把「漏写」变成红的。</p>
     */
    @Test
    @DisplayName("站34-01：每条有答案用例都必须登记答复判据（漏写 ⇒ 端到端指标少算一条）")
    void everyAnswerableCaseHasAnswerCriteria() throws Exception {
        List<String> missing = new ArrayList<>();
        for (Map<String, Object> one : cases(goldenSet())) {
            @SuppressWarnings("unchecked")
            List<String> expected = (List<String>) one.get("expected");
            if (expected.isEmpty()) {
                continue;
            }
            List<?> mustInclude = (List<?>) one.get("mustInclude");
            List<?> mustMatchAny = (List<?>) one.get("mustMatchAny");
            boolean empty = (mustInclude == null || mustInclude.isEmpty())
                    && (mustMatchAny == null || mustMatchAny.isEmpty());
            if (empty) {
                missing.add(String.valueOf(one.get("id")));
            }
        }
        assertTrue(missing.isEmpty(),
                "这些有答案用例没有答复判据（端到端统计会漏掉它们）：\n  "
                        + String.join("\n  ", missing));
    }

    /**
     * ★ 站 34-02：<b>判据必须与语料同源</b>。
     *
     * <p>「答复里必须出现『3 个工作日』」这句话，只有当语料里真的写了 3 个工作日时才成立。
     * 判据一旦脱离语料（改政策忘了改判据 / 手写判据写错），它就会变成
     * <b>「拿自己编的事实判自己」</b> —— 永远匹配不上，指标一路下滑却没人知道为什么。</p>
     *
     * <p>⇒ 每条 mustInclude 都必须能在<b>对应政策原文</b>里找到；
     * mustMatchAny 至少有一条要在。这条门禁是站 34 的判据能站住的前提。</p>
     */
    @Test
    @DisplayName("站34-02：答复判据必须与语料同源（改政策忘了改判据 ⇒ 门禁红）")
    void answerCriteriaComeFromTheCorpus() throws Exception {
        Map<String, String> corpus = corpusFrom(RepoPaths.at("mvp-app", "src", "main", "resources", "db", "migration", "V1__baseline.sql"));
        List<String> problems = new ArrayList<>();
        for (Map<String, Object> one : cases(goldenSet())) {
            @SuppressWarnings("unchecked")
            List<String> expected = (List<String>) one.get("expected");
            if (expected.isEmpty()) {
                continue;
            }
            String docId = expected.get(0);
            String row = corpus.get(docId);
            if (row == null) {
                problems.add(one.get("id") + " → 语料里没有 " + docId);
                continue;
            }
            // corpusFrom 的 value 形如「title|content|source|category」⇒ 正文是第 2 段
            String content = normalize(row.split("\\|", -1)[1]);
            List<?> mustInclude = (List<?>) one.get("mustInclude");
            if (mustInclude != null) {
                for (Object phrase : mustInclude) {
                    if (!content.contains(normalize(String.valueOf(phrase)))) {
                        problems.add(one.get("id") + " → mustInclude「" + phrase + "」不在 "
                                + docId + " 的原文里");
                    }
                }
            }
            List<?> mustMatchAny = (List<?>) one.get("mustMatchAny");
            if (mustMatchAny != null && !mustMatchAny.isEmpty()) {
                boolean any = false;
                for (Object phrase : mustMatchAny) {
                    if (content.contains(normalize(String.valueOf(phrase)))) {
                        any = true;
                        break;
                    }
                }
                if (!any) {
                    problems.add(one.get("id") + " → mustMatchAny 一条都不在 " + docId + " 的原文里");
                }
            }
        }
        assertTrue(problems.isEmpty(),
                "答复判据与语料不同源（判据是「拿自己编的事实判自己」）：\n  "
                        + String.join("\n  ", problems));
    }

    /** 站 34：相邻主题用例集（证据闸门专用）—— 必须是「无答案」用例，且 id 不与黄金集重复。 */
    @Test
    @DisplayName("站34-03：相邻主题用例集必须存在、全部无答案、id 不与黄金集重复")
    void adjacentSetIsWellFormed() throws Exception {
        Path path = RepoPaths.at("mvp-knowledge", "src", "test", "resources", "rag", "adjacent-set.json");
        assertTrue(Files.exists(path), "找不到相邻主题用例集：" + path.toAbsolutePath());
        Map<String, Object> root = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(Files.readString(path, StandardCharsets.UTF_8), Map.class);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> adjacent = (List<Map<String, Object>>) root.get("cases");
        assertFalse(adjacent.isEmpty(), "相邻主题用例集不能为空");
        Set<String> goldenIds = new LinkedHashSet<>();
        for (Map<String, Object> one : cases(goldenSet())) {
            goldenIds.add(String.valueOf(one.get("id")));
        }
        for (Map<String, Object> one : adjacent) {
            @SuppressWarnings("unchecked")
            List<String> expected = (List<String>) one.get("expected");
            assertTrue(expected.isEmpty(),
                    "相邻主题用例 " + one.get("id") + " 必须是无答案用例（它的用途就是量闸门）");
            assertFalse(goldenIds.contains(String.valueOf(one.get("id"))),
                    "相邻用例 id 与黄金集重复：" + one.get("id"));
        }
    }

    /** 归一化：去掉所有空白（中文语料里的空格不该影响判定）。 */
    private static String normalize(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "");
    }
}
