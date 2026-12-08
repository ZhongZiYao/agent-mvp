package com.example.mvp.service.rag;

import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.service.BigramMatcher;
import com.example.mvp.service.KnowledgeService;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 22：<b>关键词路的生产实现</b> —— 应用侧的 IDF 加权 2-gram 匹配。
 *
 * <p>复用 {@link BigramMatcher}（站 21 抽出来的那份「单一真相」：
 * 生产降级路与评测程序调的是同一段代码），
 * 这里只是把它<b>从「降级兜底」升格成「混合检索的一路」</b>。</p>
 *
 * <p><b>⚠️ 语义变化（重要）</b>：站 19~21 里关键词路是<b>降级兜底</b>
 * （只有向量服务不可用时才走）；站 22 起它是<b>常驻的一路</b> ——
 * 所以工具输出里不再说「已退回关键词直查」，
 * 而是标明这条是「关键词命中」（关键词路<b>没有</b>向量相似度）。
 * 降级语义只保留在「整条检索链都不可用」时。</p>
 */
public class BigramKeywordChannel implements KeywordChannel {

    private final KnowledgeService knowledgeService;
    /** 直接给语料（评测程序用：它从 JDBC 读语料，不必连 Mapper）。 */
    private final List<KnowledgePO> corpus;

    public BigramKeywordChannel(KnowledgeService knowledgeService) {
        this.knowledgeService = knowledgeService;
        this.corpus = null;
    }

    public BigramKeywordChannel(List<KnowledgePO> corpus) {
        this.knowledgeService = null;
        this.corpus = corpus;
    }

    @Override
    public List<RagChunk> search(String query, int topK) {
        List<KnowledgePO> all = corpus != null ? corpus
                : (knowledgeService == null ? null : knowledgeService.listAll());
        if (all == null) {
            throw new IllegalStateException("知识库未配置");
        }
        if (all.isEmpty()) {
            return List.of();
        }
        List<KnowledgePO> hits = BigramMatcher.match(query, all, null, topK);
        List<RagChunk> chunks = new ArrayList<>(hits.size());
        for (KnowledgePO hit : hits) {
            chunks.add(new RagChunk(hit.getDocId(), "c0", hit.getTitle(), hit.getCategory(),
                    hit.getSource(), hit.getContent(),
                    // ★ 关键词路没有向量相似度 ⇒ score 必须是 null（不能拿 IDF 分冒充相似度）
                    null, "关键词", null));
        }
        return chunks;
    }
}
