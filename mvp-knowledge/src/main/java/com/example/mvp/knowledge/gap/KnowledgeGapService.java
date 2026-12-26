package com.example.mvp.knowledge.gap;

import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.knowledge.entity.KnowledgeCandidateDO;
import com.example.mvp.knowledge.entity.KnowledgeGapDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.mapper.KnowledgeCandidateMapper;
import com.example.mvp.knowledge.mapper.KnowledgeGapMapper;
import com.example.mvp.core.exception.ServiceException;
import com.example.mvp.knowledge.management.KnowledgeChunkWriter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

/**
 * ★ 站 70：<b>知识缺口闭环</b>（差距表 B8）。
 *
 * <h3>闭环的四个动作</h3>
 * <pre>
 *   检索没命中 ──► 记【缺口】──► 派生【候选规则】──► 人工复评（批准/驳回）
 *                                                        └─► 批准后【发布】到知识库
 * </pre>
 *
 * <h3>★ 三条设计取舍</h3>
 * <ol>
 *   <li><b>缺口是【全局】的</b>：政策对所有用户一致 ⇒ 同一个问题没命中，对所有用户都是缺口
 *       ⇒ 不按用户分桶（检索工具本身也刻意不注入身份）。</li>
 *   <li><b>「发布」只写【块行】</b>：{@code cs_knowledge} 是业务真相，
 *       {@code cs_knowledge_vector} 是<b>派生索引</b>（启动时重建，站 19 的纪律）
 *       ⇒ 发布不需要碰向量表，也就不需要在这里跑 embedding。</li>
 *   <li><b>写操作只登记不执行</b>（本项目铁律）：复评与发布都是<b>人工</b>动作
 *       ⇒ 管理员批准才发布，模型不自动往知识库写东西。</li>
 * </ol>
 *
 * <h3>幂等口径</h3>
 * <p>同一个问题反复没命中 ⇒ <b>只留一条 OPEN 缺口</b>（否则一次故障能把表灌爆）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class KnowledgeGapService {

    /** 窄接口：单测注入假实现，生产走 MyBatis。 */
    interface GapStore {
        void insertGap(KnowledgeGapDO row);

        KnowledgeGapDO findOpenByQuestion(String question);

        List<KnowledgeGapDO> listGaps(String status, int limit);

        KnowledgeGapDO gapById(Long id);

        void updateGap(KnowledgeGapDO row);

        void insertCandidate(KnowledgeCandidateDO row);

        KnowledgeCandidateDO candidateById(Long id);

        void updateCandidate(KnowledgeCandidateDO row);

        List<KnowledgeCandidateDO> listCandidates(String status, int limit);

        void publishBlock(String docId, KnowledgePO block);
    }

    private final GapStore store;

    @Autowired
    public KnowledgeGapService(KnowledgeGapMapper gapMapper, KnowledgeCandidateMapper candidateMapper,
                               KnowledgeChunkWriter chunkWriter) {
        this(new GapStore() {
            @Override
            public void insertGap(KnowledgeGapDO row) {
                require(gapMapper);
                gapMapper.insert(row);
            }

            @Override
            public KnowledgeGapDO findOpenByQuestion(String question) {
                require(gapMapper);
                return gapMapper.findOpenByQuestion(question);
            }

            @Override
            public List<KnowledgeGapDO> listGaps(String status, int limit) {
                require(gapMapper);
                return gapMapper.listByStatus(status, limit);
            }

            @Override
            public KnowledgeGapDO gapById(Long id) {
                require(gapMapper);
                // ★ 必须用【自定义的按 id 查】（绕过用户范围过滤）——
                //   BaseMapper#selectById 会被自动补 user_id ⇒ 管理端查不到别人的行。
                return gapMapper.gapById(id);
            }

            @Override
            public void updateGap(KnowledgeGapDO row) {
                require(gapMapper);
                gapMapper.updateById(row);
            }

            @Override
            public void insertCandidate(KnowledgeCandidateDO row) {
                require(candidateMapper);
                candidateMapper.insert(row);
            }

            @Override
            public KnowledgeCandidateDO candidateById(Long id) {
                require(candidateMapper);
                // ★ 同上：自定义按 id 查（绕过用户范围过滤）
                return candidateMapper.candidateById(id);
            }

            @Override
            public void updateCandidate(KnowledgeCandidateDO row) {
                require(candidateMapper);
                candidateMapper.updateById(row);
            }

            @Override
            public List<KnowledgeCandidateDO> listCandidates(String status, int limit) {
                require(candidateMapper);
                return candidateMapper.listByStatus(status, limit);
            }

            @Override
            public void publishBlock(String docId, KnowledgePO block) {
                if (chunkWriter == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "知识块写入不可用（未配置）");
                }
                chunkWriter.replace(docId, List.of(block));
            }

            private void require(Object mapper) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "知识缺口服务不可用（数据库未配置）");
                }
            }
        });
    }

    public KnowledgeGapService(GapStore store) {
        this.store = store;
    }

    /**
     * 记一条知识缺口（<b>幂等</b>：同一个问题只留一条 OPEN）。
     *
     * @param question 用户问的原话
     * @param category 检索时带的分类（可空）
     * @param source   NOT_HIT / BADCASE
     * @return 记下的缺口 id；已有同问题缺口时返回既有那条的 id
     */
    public Long recordMiss(String question, String category, String source, String sessionId, String userId) {
        String safeQuestion = question == null ? "" : question.trim();
        if (safeQuestion.isEmpty()) {
            return null;
        }
        KnowledgeGapDO existing = store.findOpenByQuestion(safeQuestion);
        if (existing != null) {
            return existing.getId();
        }
        LocalDateTime now = LocalDateTime.now();
        KnowledgeGapDO row = new KnowledgeGapDO();
        row.setQuestion(safeQuestion);
        row.setCategory(category);
        row.setSource(source == null ? "NOT_HIT" : source);
        row.setSessionId(sessionId);
        row.setUserId(userId);
        row.setStatus("OPEN");
        row.setCreateTime(now);
        row.setUpdateTime(now);
        store.insertGap(row);
        return row.getId();
    }

    /** 管理端：缺口列表。 */
    public List<KnowledgeGapDO> listGaps(String status, int limit) {
        return store.listGaps(status == null || status.isBlank() ? "OPEN" : status, cap(limit));
    }

    /**
     * 从缺口派生一条候选规则（<b>待复评</b>）。
     *
     * @param gapId   缺口 id
     * @param title   规则标题
     * @param content 规则正文
     */
    public Long toCandidate(Long gapId, String title, String content, String category) {
        KnowledgeGapDO gap = gapId == null ? null : store.gapById(gapId);
        if (gapId != null && gap == null) {
            throw new ServiceException(ErrorCode.INVALID_PARAM, "找不到该知识缺口");
        }
        if (title == null || title.isBlank() || content == null || content.isBlank()) {
            throw new ServiceException(ErrorCode.INVALID_PARAM, "候选规则需要标题与正文");
        }
        LocalDateTime now = LocalDateTime.now();
        KnowledgeCandidateDO row = new KnowledgeCandidateDO();
        row.setGapId(gapId);
        row.setTitle(title.trim());
        row.setContent(content.trim());
        row.setCategory(category == null || category.isBlank() ? (gap == null ? null : gap.getCategory()) : category.trim());
        row.setSource(gap == null ? "MANUAL" : gap.getSource());
        row.setStatus("PENDING");
        row.setCreateTime(now);
        row.setUpdateTime(now);
        store.insertCandidate(row);
        if (gap != null) {
            gap.setCandidateId(row.getId());
            gap.setStatus("CANDIDATED");
            gap.setUpdateTime(now);
            store.updateGap(gap);
        }
        return row.getId();
    }

    /** 管理端：候选规则列表。 */
    public List<KnowledgeCandidateDO> listCandidates(String status, int limit) {
        return store.listCandidates(status == null || status.isBlank() ? "PENDING" : status, cap(limit));
    }

    /** 复评：批准（还没发布）。 */
    public void approve(Long candidateId, String reviewer, String note) {
        KnowledgeCandidateDO row = requireCandidate(candidateId);
        row.setStatus("APPROVED");
        row.setReviewer(reviewer);
        row.setReviewNote(note);
        row.setUpdateTime(LocalDateTime.now());
        store.updateCandidate(row);
    }

    /** 复评：驳回。 */
    public void reject(Long candidateId, String reviewer, String note) {
        KnowledgeCandidateDO row = requireCandidate(candidateId);
        row.setStatus("REJECTED");
        row.setReviewer(reviewer);
        row.setReviewNote(note);
        row.setUpdateTime(LocalDateTime.now());
        store.updateCandidate(row);
    }

    /**
     * 发布：把候选规则写进知识库（<b>只写块行</b>；向量是派生索引，启动时重建）。
     *
     * <p>★ 口径：<b>只有 APPROVED 的候选能发布</b>；重复发布是幂等的（同一 doc_id 覆盖写）。</p>
     */
    public String publish(Long candidateId) {
        KnowledgeCandidateDO row = requireCandidate(candidateId);
        if (!"APPROVED".equals(row.getStatus())) {
            throw new ServiceException(ErrorCode.INVALID_PARAM, "只有已批准的候选规则才能发布（当前状态：" + row.getStatus() + "）");
        }
        String docId = row.getDocId() == null || row.getDocId().isBlank()
                ? "kb-candidate-" + row.getId() : row.getDocId();
        KnowledgePO block = new KnowledgePO();
        block.setDocId(docId);
        block.setChunkIndex(0);
        block.setTitle(row.getTitle());
        block.setContent(row.getContent());
        block.setEmbeddingText(row.getTitle() + " " + row.getContent());
        block.setOutlinePath(row.getTitle());
        block.setContentHash(sha256(row.getContent()));
        block.setSource("候选规则发布（缺口闭环）");
        block.setCategory(row.getCategory());
        block.setCreateTime(LocalDateTime.now());
        block.setUpdateTime(LocalDateTime.now());
        store.publishBlock(docId, block);
        row.setDocId(docId);
        row.setStatus("PUBLISHED");
        row.setUpdateTime(LocalDateTime.now());
        store.updateCandidate(row);
        if (row.getGapId() != null) {
            KnowledgeGapDO gap = store.gapById(row.getGapId());
            if (gap != null) {
                gap.setStatus("CANDIDATED");
                gap.setUpdateTime(LocalDateTime.now());
                store.updateGap(gap);
            }
        }
        return docId;
    }

    private KnowledgeCandidateDO requireCandidate(Long candidateId) {
        if (candidateId == null) {
            throw new ServiceException(ErrorCode.INVALID_PARAM, "缺少候选规则 id");
        }
        KnowledgeCandidateDO row = store.candidateById(candidateId);
        if (row == null) {
            throw new ServiceException(ErrorCode.INVALID_PARAM, "找不到该候选规则");
        }
        return row;
    }

    static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    private static int cap(int limit) {
        return limit <= 0 ? 50 : Math.min(limit, 200);
    }
}
