package com.example.mvp.knowledge.gap;

import com.example.mvp.identity.entity.BadcaseDO;
import com.example.mvp.knowledge.entity.KnowledgeCandidateDO;
import com.example.mvp.knowledge.entity.KnowledgeGapDO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 73：飞轮回环指标（<b>纯计算</b>，不连数据库）。
 */
class KnowledgeFlywheelMetricsTest {

    private static KnowledgeCandidateDO candidate(long id, String status, Long gapId, String docId) {
        KnowledgeCandidateDO c = new KnowledgeCandidateDO();
        c.setId(id);
        c.setStatus(status);
        c.setGapId(gapId);
        c.setDocId(docId);
        c.setTitle("候选 " + id);
        return c;
    }

    private static KnowledgeGapDO gap(long id, String question, String status, Long candidateId,
                                      LocalDateTime at) {
        KnowledgeGapDO g = new KnowledgeGapDO();
        g.setId(id);
        g.setQuestion(question);
        g.setStatus(status);
        g.setCandidateId(candidateId);
        g.setCreateTime(at);
        return g;
    }

    private static BadcaseDO badcase(String question, LocalDateTime at) {
        BadcaseDO b = new BadcaseDO();
        b.setQuestion(question);
        b.setCreateTime(at);
        return b;
    }

    @Test
    @DisplayName("★ 站73-01：★ 发布率的分母只算「已复评」的候选（PENDING 不算失败）")
    void publishRateExcludesPending() {
        List<KnowledgeCandidateDO> candidates = new ArrayList<>();
        candidates.add(candidate(1, KnowledgeFlywheelMetrics.CANDIDATE_PUBLISHED, 1L, "kb-candidate-1"));
        candidates.add(candidate(2, KnowledgeFlywheelMetrics.CANDIDATE_APPROVED, 2L, null));
        candidates.add(candidate(3, KnowledgeFlywheelMetrics.CANDIDATE_REJECTED, 3L, null));
        candidates.add(candidate(4, KnowledgeFlywheelMetrics.CANDIDATE_PENDING, 4L, null));

        Map<String, Object> out = KnowledgeFlywheelMetrics.summarize(
                candidates, new ArrayList<>(), new ArrayList<>(), new HashMap<>(), 7, LocalDateTime.now());

        @SuppressWarnings("unchecked")
        Map<String, Object> cand = (Map<String, Object>) out.get("candidates");
        assertEquals(4L, cand.get("total"));
        assertEquals(3L, cand.get("reviewed"), "★ 分母 = APPROVED + REJECTED + PUBLISHED");
        assertEquals(0.3333d, cand.get("publishRate"), "★ 1/3");
        assertNotNull(cand.get("口径"), "★ 每个数字都要带口径");
    }

    @Test
    @DisplayName("★ 站73-02：★ 缺口→发布转化率（已派生候选的缺口里有多少补上了知识）")
    void gapToPublishConversion() {
        LocalDateTime now = LocalDateTime.now();
        List<KnowledgeCandidateDO> candidates = new ArrayList<>();
        candidates.add(candidate(1, KnowledgeFlywheelMetrics.CANDIDATE_PUBLISHED, 1L, "kb-candidate-1"));
        candidates.add(candidate(2, KnowledgeFlywheelMetrics.CANDIDATE_APPROVED, 2L, null));
        List<KnowledgeGapDO> gaps = new ArrayList<>();
        gaps.add(gap(1, "运费险怎么算", KnowledgeFlywheelMetrics.GAP_CANDIDATED, 1L, now));
        gaps.add(gap(2, "发票什么时候开", KnowledgeFlywheelMetrics.GAP_CANDIDATED, 2L, now));
        gaps.add(gap(3, "还没问过的问题", KnowledgeFlywheelMetrics.GAP_OPEN, null, now));
        gaps.add(gap(4, "不管了", KnowledgeFlywheelMetrics.GAP_DISMISSED, null, now));

        Map<String, Object> out = KnowledgeFlywheelMetrics.summarize(
                candidates, gaps, new ArrayList<>(), new HashMap<>(), 7, now);

        @SuppressWarnings("unchecked")
        Map<String, Object> gapMap = (Map<String, Object>) out.get("gaps");
        assertEquals(2L, gapMap.get("candidated"));
        assertEquals(1L, gapMap.get("candidatedPublished"));
        assertEquals(0.5d, gapMap.get("toCandidateRate"));
        assertEquals(1L, gapMap.get("open"));
        assertEquals(1L, gapMap.get("dismissed"));
    }

    @Test
    @DisplayName("★ 站73-03：★ 发布前后对照（基线窗口 vs 发布后窗口，同类问题=原文完全相同）")
    void publicationBeforeAfterComparison() {
        LocalDateTime published = LocalDateTime.of(2026, 12, 10, 12, 0);
        LocalDateTime now = published.plusDays(20);

        List<KnowledgeCandidateDO> candidates = new ArrayList<>();
        candidates.add(candidate(1, KnowledgeFlywheelMetrics.CANDIDATE_PUBLISHED, 1L, "kb-candidate-1"));
        List<KnowledgeGapDO> gaps = new ArrayList<>();
        gaps.add(gap(1, "运费险怎么算", KnowledgeFlywheelMetrics.GAP_CANDIDATED, 1L, published.minusDays(5)));
        gaps.add(gap(2, "运费险怎么算", KnowledgeFlywheelMetrics.GAP_OPEN, null, published.minusDays(2)));
        gaps.add(gap(3, "运费险怎么算", KnowledgeFlywheelMetrics.GAP_OPEN, null, published.plusDays(1)));
        gaps.add(gap(4, "别的问题", KnowledgeFlywheelMetrics.GAP_OPEN, null, published.plusDays(1)));
        List<BadcaseDO> badcases = new ArrayList<>();
        badcases.add(badcase("运费险怎么算", published.minusDays(3)));
        badcases.add(badcase("运费险怎么算", published.plusDays(2)));
        Map<String, LocalDateTime> publishedAt = new HashMap<>();
        publishedAt.put("kb-candidate-1", published);

        Map<String, Object> out = KnowledgeFlywheelMetrics.summarize(
                candidates, gaps, badcases, publishedAt, 7, now);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pubs = (List<Map<String, Object>>) out.get("publications");
        assertEquals(1, pubs.size());
        Map<String, Object> row = pubs.get(0);
        assertEquals(2L, row.get("baselineGaps"), "★ 发布前 7 天内同类缺口 2 条");
        assertEquals(1L, row.get("gapsInWindow"), "★ 发布后 7 天内同类缺口 1 条（复发）");
        assertEquals(1L, row.get("baselineBadcases"));
        assertEquals(1L, row.get("badcasesInWindow"));
        assertEquals("运费险怎么算", row.get("question"));
        assertNotNull(row.get("口径"));
    }

    @Test
    @DisplayName("★ 站73-04：★ 复发判定（「发布后同类问题又出现」= 飞轮没转起来的信号）")
    void recurrenceIsCounted() {
        LocalDateTime published = LocalDateTime.of(2026, 12, 10, 12, 0);
        LocalDateTime now = published.plusDays(20);

        List<KnowledgeCandidateDO> candidates = new ArrayList<>();
        // 候选 1 来自缺口 1（问题A，发布后又冒出一条同类缺口 ⇒ 复发）
        // 候选 2 来自缺口 3（问题B，发布后没有同类缺口 ⇒ 没复发）
        candidates.add(candidate(1, KnowledgeFlywheelMetrics.CANDIDATE_PUBLISHED, 1L, "kb-1"));
        candidates.add(candidate(2, KnowledgeFlywheelMetrics.CANDIDATE_PUBLISHED, 3L, "kb-2"));
        List<KnowledgeGapDO> gaps = new ArrayList<>();
        gaps.add(gap(1, "问题A", KnowledgeFlywheelMetrics.GAP_CANDIDATED, 1L, published.minusDays(1)));
        gaps.add(gap(2, "问题A", KnowledgeFlywheelMetrics.GAP_OPEN, null, published.plusDays(1)));
        gaps.add(gap(3, "问题B", KnowledgeFlywheelMetrics.GAP_CANDIDATED, 2L, published.minusDays(1)));
        Map<String, LocalDateTime> publishedAt = new HashMap<>();
        publishedAt.put("kb-1", published);
        publishedAt.put("kb-2", published);

        Map<String, Object> out = KnowledgeFlywheelMetrics.summarize(
                candidates, gaps, new ArrayList<>(), publishedAt, 7, now);

        @SuppressWarnings("unchecked")
        Map<String, Object> sum = (Map<String, Object>) out.get("summary");
        assertEquals(1L, sum.get("publishedWithRecurrence"), "★ 问题A 复发了");
        assertEquals(1L, sum.get("publishedNoRecurrence"), "★ 问题B 没复发");
        assertNotNull(sum.get("样本量提示"), "★ 样本量小要提示");
    }

    @Test
    @DisplayName("★ 站73-05：取不到发布时刻 ⇒ 不编时间（候选标了已发布但知识块不在）")
    void unknownPublishedAtIsNotFaked() {
        List<KnowledgeCandidateDO> candidates = new ArrayList<>();
        KnowledgeCandidateDO c = candidate(1, KnowledgeFlywheelMetrics.CANDIDATE_PUBLISHED, 1L, "kb-missing");
        // ⚠️ 刻意给一个【非空】的 updateTime：如果实现改成「取不到发布时刻就用 updateTime 顶上」，
        //   这个用例必须红（不然就是「编了一个时刻还测不出来」）。
        c.setUpdateTime(LocalDateTime.of(2026, 12, 18, 9, 0));
        candidates.add(c);

        Map<String, Object> out = KnowledgeFlywheelMetrics.summarize(
                candidates, new ArrayList<>(), new ArrayList<>(), new HashMap<>(), 7, LocalDateTime.now());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pubs = (List<Map<String, Object>>) out.get("publications");
        assertEquals(1, pubs.size());
        assertNull(pubs.get(0).get("publishedAt"), "★ 没有发布时刻就不能编一个");
        @SuppressWarnings("unchecked")
        Map<String, Object> sum = (Map<String, Object>) out.get("summary");
        assertEquals(1L, sum.get("publishedAtUnknown"));
    }

    @Test
    @DisplayName("站73-06：窗口还没走完时要说明（数据会继续长，不能当结论）")
    void windowNotFinishedIsMarked() {
        LocalDateTime published = LocalDateTime.of(2026, 12, 20, 12, 0);
        LocalDateTime now = published.plusDays(2);
        List<KnowledgeCandidateDO> candidates = new ArrayList<>();
        candidates.add(candidate(1, KnowledgeFlywheelMetrics.CANDIDATE_PUBLISHED, 1L, "kb-1"));
        List<KnowledgeGapDO> gaps = new ArrayList<>();
        gaps.add(gap(1, "问题A", KnowledgeFlywheelMetrics.GAP_CANDIDATED, 1L, published.minusDays(1)));
        Map<String, LocalDateTime> publishedAt = new HashMap<>();
        publishedAt.put("kb-1", published);

        Map<String, Object> out = KnowledgeFlywheelMetrics.summarize(
                candidates, gaps, new ArrayList<>(), publishedAt, 7, now);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pubs = (List<Map<String, Object>>) out.get("publications");
        assertEquals("否（还在窗口内，数据会继续长）", pubs.get(0).get("窗口是否走完"));
        assertTrue(String.valueOf(pubs.get(0).get("口径")).contains("精确匹配"));
    }
}
