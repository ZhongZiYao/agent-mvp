package com.example.mvp.knowledge.gap;

import com.example.mvp.identity.entity.BadcaseDO;
import com.example.mvp.knowledge.entity.KnowledgeCandidateDO;
import com.example.mvp.knowledge.entity.KnowledgeGapDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.identity.mapper.BadcaseMapper;
import com.example.mvp.knowledge.mapper.KnowledgeCandidateMapper;
import com.example.mvp.knowledge.mapper.KnowledgeGapMapper;
import com.example.mvp.knowledge.mapper.KnowledgeMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 73：<b>数据飞轮回环指标</b>（发布前后的对照）。
 *
 * <h3>这一站补的是什么</h3>
 * <p>站 70 把「反馈 → badcase → 缺口 → 候选 → 复评 → 发布」这条链做完了，
 * 但<b>没有一个数字能说明它转起来了</b> ——
 * 只能看到「发了多少候选、发布了多少块」。</p>
 * <p>⇒ 这一站把三件事变成可核对的数字：</p>
 * <ol>
 *   <li><b>候选发布率</b>：人工复评之后，有多少真的变成了知识；</li>
 *   <li><b>缺口→候选转化率</b>：检索没命中的问题里，有多少被补上了知识；</li>
 *   <li><b>★ 发布后的同类问题复发数</b>：这是<b>飞轮转起来的判据</b> ——
 *       补了知识之后，同一个问题还会不会再冒出来。</li>
 * </ol>
 *
 * <h3>⚠️ 三条口径纪律（数字必须能被复核）</h3>
 * <ul>
 *   <li><b>每个数字都带口径说明</b>：分母是什么、窗口多长，全部写在返回值里；</li>
 *   <li><b>「同类问题」= 用户问法原文完全相同</b>（精确匹配，不是语义相近）——
 *       语义聚类需要向量，本项目没有那个口径，<b>不编</b>；</li>
 *   <li><b>样本量小的指标要提示</b>：发布条数少于 5 条时，复发数没有统计意义，
 *       返回值里直接写明。</li>
 * </ul>
 *
 * <p>⚠️ <b>为什么发布时刻取自知识块而不是候选表</b>：
 * 候选表的 {@code update_time} 会被后续任何一次改动覆盖 ⇒ 它不是「发布时刻」；
 * 而发布时会写一条知识块（{@code doc_id = kb-candidate-<id>}），
 * 那条块的 {@code create_time} <b>才是</b>发布时刻。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class KnowledgeFlywheelMetrics {

    /** 候选状态：待复评。 */
    public static final String CANDIDATE_PENDING = "PENDING";
    /** 候选状态：复评通过（未发布）。 */
    public static final String CANDIDATE_APPROVED = "APPROVED";
    /** 候选状态：复评驳回。 */
    public static final String CANDIDATE_REJECTED = "REJECTED";
    /** 候选状态：已发布。 */
    public static final String CANDIDATE_PUBLISHED = "PUBLISHED";

    /** 缺口状态：未处理。 */
    public static final String GAP_OPEN = "OPEN";
    /** 缺口状态：已派生候选。 */
    public static final String GAP_CANDIDATED = "CANDIDATED";
    /** 缺口状态：已忽略。 */
    public static final String GAP_DISMISSED = "DISMISSED";

    private final KnowledgeCandidateMapper candidateMapper;
    private final KnowledgeGapMapper gapMapper;
    private final BadcaseMapper badcaseMapper;
    private final KnowledgeMapper knowledgeMapper;

    public KnowledgeFlywheelMetrics(KnowledgeCandidateMapper candidateMapper,
                                    KnowledgeGapMapper gapMapper,
                                    BadcaseMapper badcaseMapper,
                                    KnowledgeMapper knowledgeMapper) {
        this.candidateMapper = candidateMapper;
        this.gapMapper = gapMapper;
        this.badcaseMapper = badcaseMapper;
        this.knowledgeMapper = knowledgeMapper;
    }

    /**
     * 取数并算指标。
     *
     * @param windowDays 对照窗口（天）：发布前 / 发布后各取同样长度
     */
    public Map<String, Object> compute(int windowDays) {
        int window = windowDays <= 0 ? 7 : windowDays;
        // ⚠️ 缺口与候选是【全局表】（在 UserScopeLineHandler 的忽略名单里）⇒ selectList 拿全量；
        //   坏案例有 user_id ⇒ 必须走管理端口径的自定义查询。
        List<KnowledgeCandidateDO> candidates = candidateMapper.selectList(null);
        List<KnowledgeGapDO> gaps = gapMapper.selectList(null);
        List<BadcaseDO> badcases = badcaseMapper.listAllForMetrics();
        Map<String, LocalDateTime> publishedAt = new HashMap<>();
        for (KnowledgePO k : knowledgeMapper.selectList(null)) {
            if (k.getDocId() != null) {
                publishedAt.put(k.getDocId(), k.getCreateTime());
            }
        }
        return summarize(candidates, gaps, badcases, publishedAt, window, LocalDateTime.now());
    }

    /**
     * ★ 纯计算：给定数据算出指标（<b>不碰数据库</b> ⇒ 单测直接喂数据）。
     *
     * @param candidates       全部候选
     * @param gaps             全部知识缺口
     * @param badcases         全部坏案例
     * @param publishedAtByDocId docId → 发布时刻（取自知识块的 create_time）
     * @param windowDays       对照窗口（天）
     * @param now              「现在」（决定窗口是否已经走完）
     */
    public static Map<String, Object> summarize(List<KnowledgeCandidateDO> candidates,
                                                List<KnowledgeGapDO> gaps,
                                                List<BadcaseDO> badcases,
                                                Map<String, LocalDateTime> publishedAtByDocId,
                                                int windowDays,
                                                LocalDateTime now) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("windowDays", windowDays);

        // ── ① 候选分布与发布率 ─────────────────────────────────────
        long pending = 0;
        long approved = 0;
        long rejected = 0;
        long published = 0;
        for (KnowledgeCandidateDO c : candidates) {
            String s = c.getStatus();
            if (CANDIDATE_PENDING.equals(s)) {
                pending++;
            } else if (CANDIDATE_APPROVED.equals(s)) {
                approved++;
            } else if (CANDIDATE_REJECTED.equals(s)) {
                rejected++;
            } else if (CANDIDATE_PUBLISHED.equals(s)) {
                published++;
            }
        }
        long reviewed = approved + rejected + published;
        Map<String, Object> cand = new LinkedHashMap<>();
        cand.put("total", (long) candidates.size());
        cand.put("pending", pending);
        cand.put("approved", approved);
        cand.put("rejected", rejected);
        cand.put("published", published);
        cand.put("reviewed", reviewed);
        cand.put("publishRate", reviewed == 0 ? 0.0d : round((double) published / reviewed));
        cand.put("口径", "发布率 = 已发布 / 已复评；分母只算「已有人工结论」的候选"
                + "（APPROVED + REJECTED + PUBLISHED），PENDING（还没人看）不进分母");
        out.put("candidates", cand);

        // ── ② 缺口分布与「缺口→候选→发布」转化 ─────────────────────
        Map<Long, KnowledgeCandidateDO> byId = new HashMap<>();
        for (KnowledgeCandidateDO c : candidates) {
            if (c.getId() != null) {
                byId.put(c.getId(), c);
            }
        }
        long gapOpen = 0;
        long gapCandidated = 0;
        long gapDismissed = 0;
        long candidatedPublished = 0;
        for (KnowledgeGapDO g : gaps) {
            String s = g.getStatus();
            if (GAP_OPEN.equals(s)) {
                gapOpen++;
            } else if (GAP_CANDIDATED.equals(s)) {
                gapCandidated++;
                KnowledgeCandidateDO c = g.getCandidateId() == null ? null : byId.get(g.getCandidateId());
                if (c != null && CANDIDATE_PUBLISHED.equals(c.getStatus())) {
                    candidatedPublished++;
                }
            } else if (GAP_DISMISSED.equals(s)) {
                gapDismissed++;
            }
        }
        Map<String, Object> gapMap = new LinkedHashMap<>();
        gapMap.put("total", (long) gaps.size());
        gapMap.put("open", gapOpen);
        gapMap.put("candidated", gapCandidated);
        gapMap.put("dismissed", gapDismissed);
        gapMap.put("candidatedPublished", candidatedPublished);
        gapMap.put("toCandidateRate", gapCandidated == 0 ? 0.0d : round((double) candidatedPublished / gapCandidated));
        gapMap.put("口径", "缺口→发布转化率 = 「已派生候选」的缺口中，"
                + "其候选已发布的比例；分母不含 OPEN（还没处理）与 DISMISSED（人工忽略）");
        out.put("gaps", gapMap);

        // ── ③ 每条发布的前后对照（★ 飞轮转起来的判据） ────────────────
        List<Map<String, Object>> publications = new ArrayList<>();
        long withRecurrence = 0;
        long withoutRecurrence = 0;
        long unknownPublishedAt = 0;
        for (KnowledgeCandidateDO c : candidates) {
            if (!CANDIDATE_PUBLISHED.equals(c.getStatus())) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("candidateId", c.getId());
            row.put("docId", c.getDocId());
            row.put("title", c.getTitle());
            LocalDateTime at = c.getDocId() == null ? null : publishedAtByDocId.get(c.getDocId());
            if (at == null) {
                // ⚠️ 候选标了已发布，但知识库里没有对应块 ⇒ 拿不到发布时刻 ⇒ 不编时间
                unknownPublishedAt++;
                row.put("publishedAt", null);
                row.put("口径", "候选标记为已发布，但知识库里没有对应块（doc_id=" + c.getDocId() + "）"
                        + "⇒ 取不到发布时刻，本次不做前后对照");
                publications.add(row);
                continue;
            }
            row.put("publishedAt", at.toString());
            String question = questionOf(c, byId, gaps);
            row.put("question", question);
            LocalDateTime baselineFrom = at.minusDays(windowDays);
            LocalDateTime baselineTo = at;
            LocalDateTime windowTo = at.plusDays(windowDays);
            long baselineGaps = countGaps(gaps, question, baselineFrom, baselineTo);
            long gapsInWindow = countGaps(gaps, question, baselineTo, windowTo);
            long baselineBad = countBadcases(badcases, question, baselineFrom, baselineTo);
            long badInWindow = countBadcases(badcases, question, baselineTo, windowTo);
            row.put("baselineGaps", baselineGaps);
            row.put("gapsInWindow", gapsInWindow);
            row.put("baselineBadcases", baselineBad);
            row.put("badcasesInWindow", badInWindow);
            row.put("窗口是否走完", now.isAfter(windowTo) ? "是" : "否（还在窗口内，数据会继续长）");
            row.put("口径", "基线 = 发布前 " + windowDays + " 天内同类问题的条数；"
                    + "窗口内 = 发布后 " + windowDays + " 天内；"
                    + "「同类问题」= 用户问法原文完全相同（精确匹配，非语义聚类）");
            if (gapsInWindow > 0 || badInWindow > 0) {
                withRecurrence++;
            } else {
                withoutRecurrence++;
            }
            publications.add(row);
        }
        out.put("publications", publications);

        Map<String, Object> sum = new LinkedHashMap<>();
        sum.put("publishedWithRecurrence", withRecurrence);
        sum.put("publishedNoRecurrence", withoutRecurrence);
        sum.put("publishedAtUnknown", unknownPublishedAt);
        sum.put("口径", "「发布后同类问题又出现」= 复发。飞轮转起来的判据是复发数下降，"
                + "而不是候选数上升");
        sum.put("样本量提示", publications.size() < 5
                ? "已发布条数 " + publications.size() + " 条 < 5 ⇒ 复发数没有统计意义，仅作趋势观察"
                : "已发布条数 " + publications.size() + " 条，样本量仍然偏小，看趋势不看单点");
        out.put("summary", sum);
        return out;
    }

    /** 候选关联的缺口问法（候选可能没有来源缺口 ⇒ 返回 null）。 */
    private static String questionOf(KnowledgeCandidateDO candidate,
                                     Map<Long, KnowledgeCandidateDO> byId,
                                     List<KnowledgeGapDO> gaps) {
        if (candidate.getGapId() == null) {
            return null;
        }
        for (KnowledgeGapDO g : gaps) {
            if (g.getId() != null && g.getId().equals(candidate.getGapId())) {
                return g.getQuestion();
            }
        }
        return null;
    }

    /** 窗口内同类问题的缺口条数（左闭右开）。 */
    private static long countGaps(List<KnowledgeGapDO> gaps, String question,
                                  LocalDateTime from, LocalDateTime to) {
        if (question == null || question.isBlank()) {
            return 0;
        }
        long n = 0;
        for (KnowledgeGapDO g : gaps) {
            if (!question.equals(g.getQuestion())) {
                continue;
            }
            LocalDateTime t = g.getCreateTime();
            if (t != null && !t.isBefore(from) && t.isBefore(to)) {
                n++;
            }
        }
        return n;
    }

    /** 窗口内同类问题的坏案例条数（左闭右开）。 */
    private static long countBadcases(List<BadcaseDO> badcases, String question,
                                      LocalDateTime from, LocalDateTime to) {
        if (question == null || question.isBlank()) {
            return 0;
        }
        long n = 0;
        for (BadcaseDO b : badcases) {
            if (!question.equals(b.getQuestion())) {
                continue;
            }
            LocalDateTime t = b.getCreateTime();
            if (t != null && !t.isBefore(from) && t.isBefore(to)) {
                n++;
            }
        }
        return n;
    }

    private static double round(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }
}
