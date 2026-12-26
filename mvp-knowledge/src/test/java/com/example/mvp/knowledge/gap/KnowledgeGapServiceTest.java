package com.example.mvp.knowledge.gap;

import com.example.mvp.knowledge.entity.KnowledgeCandidateDO;
import com.example.mvp.knowledge.entity.KnowledgeGapDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.core.exception.ServiceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 70：<b>知识缺口闭环</b>的单测。
 *
 * <p>钉五个失效模式：缺口幂等 / 派生候选 / 复评 / 发布只写块行 / 未批准不许发布。</p>
 */
class KnowledgeGapServiceTest {

    /** 假存储（按 id 维护）。 */
    private static final class FakeStore implements KnowledgeGapService.GapStore {
        final Map<Long, KnowledgeGapDO> gaps = new HashMap<>();
        final Map<Long, KnowledgeCandidateDO> candidates = new HashMap<>();
        final List<KnowledgePO> published = new ArrayList<>();
        long seq = 0;

        @Override
        public void insertGap(KnowledgeGapDO row) {
            row.setId(++seq);
            gaps.put(row.getId(), row);
        }

        @Override
        public KnowledgeGapDO findOpenByQuestion(String question) {
            for (KnowledgeGapDO row : gaps.values()) {
                if (row.getQuestion().equals(question) && "OPEN".equals(row.getStatus())) {
                    return row;
                }
            }
            return null;
        }

        @Override
        public List<KnowledgeGapDO> listGaps(String status, int limit) {
            List<KnowledgeGapDO> out = new ArrayList<>();
            for (KnowledgeGapDO row : gaps.values()) {
                if (row.getStatus().equals(status)) {
                    out.add(row);
                }
            }
            return out;
        }

        @Override
        public KnowledgeGapDO gapById(Long id) {
            return gaps.get(id);
        }

        @Override
        public void updateGap(KnowledgeGapDO row) {
            gaps.put(row.getId(), row);
        }

        @Override
        public void insertCandidate(KnowledgeCandidateDO row) {
            row.setId(++seq);
            candidates.put(row.getId(), row);
        }

        @Override
        public KnowledgeCandidateDO candidateById(Long id) {
            return candidates.get(id);
        }

        @Override
        public void updateCandidate(KnowledgeCandidateDO row) {
            candidates.put(row.getId(), row);
        }

        @Override
        public List<KnowledgeCandidateDO> listCandidates(String status, int limit) {
            List<KnowledgeCandidateDO> out = new ArrayList<>();
            for (KnowledgeCandidateDO row : candidates.values()) {
                if (row.getStatus().equals(status)) {
                    out.add(row);
                }
            }
            return out;
        }

        @Override
        public void publishBlock(String docId, KnowledgePO block) {
            published.add(block);
        }
    }

    @Test
    @DisplayName("站70-01：★ 记缺口 —— 同一个问题【只留一条 OPEN】（别把表灌爆）")
    void recordMissIsIdempotent() {
        FakeStore store = new FakeStore();
        KnowledgeGapService service = new KnowledgeGapService(store);

        Long first = service.recordMiss("运费险怎么算", "退货", "NOT_HIT", null, null);
        Long second = service.recordMiss("运费险怎么算", "退货", "NOT_HIT", null, null);

        assertNotNull(first);
        assertEquals(first, second, "★ 同一个问题的第二次没命中应复用同一条缺口");
        assertEquals(1, store.gaps.size());
    }

    @Test
    @DisplayName("站70-02：★ 缺口 ⇒ 候选规则（PENDING），缺口状态变 CANDIDATED")
    void gapBecomesCandidate() {
        FakeStore store = new FakeStore();
        KnowledgeGapService service = new KnowledgeGapService(store);
        Long gapId = service.recordMiss("退货超时怎么办", "退货", "NOT_HIT", null, null);

        Long candidateId = service.toCandidate(gapId, "退货时限", "签收后 7 天内可申请退货", "退货");

        KnowledgeCandidateDO candidate = store.candidateById(candidateId);
        assertNotNull(candidate);
        assertEquals("PENDING", candidate.getStatus(), "★ 候选刚生成时必须待复评");
        assertEquals(gapId, candidate.getGapId());
        assertEquals("CANDIDATED", store.gapById(gapId).getStatus());
    }

    @Test
    @DisplayName("站70-03：复评 —— 批准 / 驳回")
    void reviewChangesStatus() {
        FakeStore store = new FakeStore();
        KnowledgeGapService service = new KnowledgeGapService(store);
        Long candidateId = service.toCandidate(null, "标题", "正文", null);

        service.approve(candidateId, "admin-1", "同意");
        assertEquals("APPROVED", store.candidateById(candidateId).getStatus());
        assertEquals("admin-1", store.candidateById(candidateId).getReviewer());

        service.reject(candidateId, "admin-1", "与现有政策重复");
        assertEquals("REJECTED", store.candidateById(candidateId).getStatus());
    }

    @Test
    @DisplayName("站70-04：★ 发布 ⇒ 只写【块行】（向量是派生索引，启动时重建）")
    void publishWritesBlockOnly() {
        FakeStore store = new FakeStore();
        KnowledgeGapService service = new KnowledgeGapService(store);
        Long candidateId = service.toCandidate(null, "运费险口径", "运费险由卖家承担", "物流");
        service.approve(candidateId, "admin-1", null);

        String docId = service.publish(candidateId);

        assertEquals(1, store.published.size(), "★ 发布只写一条块行（不碰向量表）");
        assertEquals("运费险口径", store.published.get(0).getTitle());
        assertEquals(docId, store.published.get(0).getDocId());
        assertEquals("PUBLISHED", store.candidateById(candidateId).getStatus());
    }

    @Test
    @DisplayName("站70-05：★ 没批准不许发布（写操作只登记不执行）")
    void publishRequiresApproval() {
        FakeStore store = new FakeStore();
        KnowledgeGapService service = new KnowledgeGapService(store);
        Long candidateId = service.toCandidate(null, "标题", "正文", null);

        assertThrows(ServiceException.class, () -> service.publish(candidateId));
        assertEquals(0, store.published.size());
    }

    @Test
    @DisplayName("站70-06：候选缺标题/正文 ⇒ 拒绝")
    void candidateNeedsTitleAndContent() {
        FakeStore store = new FakeStore();
        KnowledgeGapService service = new KnowledgeGapService(store);

        assertThrows(ServiceException.class, () -> service.toCandidate(null, "", "正文", null));
        assertThrows(ServiceException.class, () -> service.toCandidate(null, "标题", "  ", null));
    }
}
