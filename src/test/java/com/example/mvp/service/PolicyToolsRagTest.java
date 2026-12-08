package com.example.mvp.service;

import com.example.mvp.agent.tool.KnowledgeTools;
import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.service.rag.PolicySearch;
import com.example.mvp.service.rag.RagChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 19：<b>政策工具的三条检索路径</b>。
 *
 * <h3>为什么这三条路径都要有用例</h3>
 * <ul>
 *   <li><b>向量命中</b> —— 主路；</li>
 *   <li><b>向量不可用</b> ⇒ 降级到关键词直查，<b>而且降级要看得见</b>
 *       （模型得知道这条政策是「退而求其次」查到的）；</li>
 *   <li><b>两路都没命中</b> ⇒ 明确说「未检索到」，
 *       让模型别凭印象答规则（规则类问题最忌讳编造）。</li>
 * </ul>
 *
 * <p><b>零外部依赖</b>：检索给假实现、知识库给假实现 ⇒
 * 不连库、不联网、不依赖本地 embedding 服务（这是本项目一贯的纪律）。</p>
 *
 * <p>⚠️ 本类放在 {@code com.example.mvp.service} 包里：
 * {@code KnowledgeService} 的查询端口是<b>包级</b>的（单测替身只能在本包构造），
 * 与 {@code Station14ToolsTest} 同一处。</p>
 */
class PolicyToolsRagTest {

    /** 假检索：可设成命中 / 空 / 抛异常。 */
    private static final class FakeSearch implements PolicySearch {

        private final List<RagChunk> chunks;
        private final RuntimeException failure;

        FakeSearch(List<RagChunk> chunks) {
            this.chunks = chunks;
            this.failure = null;
        }

        FakeSearch(RuntimeException failure) {
            this.chunks = List.of();
            this.failure = failure;
        }

        @Override
        public List<RagChunk> search(String query, int topK) {
            if (failure != null) {
                throw failure;
            }
            return chunks;
        }
    }

    private static RagChunk chunk() {
        return new RagChunk("kb-refund-arrival", "c0", "退款到账时间", "退款",
                "after-sales-policy.md", "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。", 0.82);
    }

    private static KnowledgePO policy() {
        KnowledgePO po = new KnowledgePO();
        po.setDocId("kb-refund-arrival");
        po.setTitle("退款到账时间");
        po.setContent("退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。");
        po.setSource("after-sales-policy.md");
        po.setCategory("退款");
        return po;
    }

    /** 关键词直查的假实现（命中与否由入参决定）。 */
    private static KnowledgeService keywordService(KnowledgePO hit) {
        return new KnowledgeService(new KnowledgeService.KnowledgeQuery() {
            @Override
            public List<KnowledgePO> search(String keyword, String category, int limit) {
                return hit == null ? List.of() : List.of(hit);
            }
        });
    }

    @Test
    @DisplayName("站19-01：向量命中 —— 返回带来源与相似度的政策原文")
    void vectorHitCarriesSourceAndScore() {
        KnowledgeTools tools = new KnowledgeTools(keywordService(null), new FakeSearch(List.of(chunk())));

        String out = tools.searchPolicy("到账", null, null);

        assertTrue(out.contains("退款到账时间"), "实际: " + out);
        assertTrue(out.contains("after-sales-policy.md"), "必须带来源文件，实际: " + out);
        assertTrue(out.contains("0.82"), "必须带相似度 —— 模型据此判断这条贴不贴题，实际: " + out);
    }

    @Test
    @DisplayName("站19-02：两路都没命中 —— 明确说「未检索到」，不许模型凭印象答规则")
    void bothPathsMissIsHonest() {
        KnowledgeTools tools = new KnowledgeTools(keywordService(null), new FakeSearch(List.of()));

        String out = tools.searchPolicy("七天", null, null);

        assertTrue(out.contains("未检索到"), "实际: " + out);
        assertTrue(out.contains("不要凭印象"), "规则类问题最忌讳编造，必须显式禁止，实际: " + out);
    }

    @Test
    @DisplayName("站19-03：向量不可用 ⇒ 降级到关键词直查，而且降级要看得见")
    void vectorUnavailableFallsBackToKeyword() {
        KnowledgeTools tools = new KnowledgeTools(keywordService(policy()),
                new FakeSearch(new IllegalStateException("向量库不可用：连接被拒")));

        String out = tools.searchPolicy("到账", null, null);

        assertTrue(out.contains("退款到账时间"), "降级后仍要给出政策原文，实际: " + out);
        assertTrue(out.contains("已退回关键词直查"), "降级必须可见 —— 模型要知道自己拿到的不是主路结果，实际: " + out);
    }

    @Test
    @DisplayName("站19-04：向量不可用且关键词也没有 ⇒ 说「未检索到」而不是说「服务不可用」")
    void vectorUnavailableAndKeywordMiss() {
        KnowledgeTools tools = new KnowledgeTools(keywordService(null),
                new FakeSearch(new IllegalStateException("向量库不可用：连接被拒")));

        String out = tools.searchPolicy("七天", null, null);

        assertTrue(out.contains("未检索到"), "实际: " + out);
        assertTrue(out.contains("已退回关键词直查"), "降级标记要在，实际: " + out);
    }

    @Test
    @DisplayName("站19-05：query 与 category 同时为空要拒绝（那不叫检索）")
    void requiresQueryOrCategory() {
        KnowledgeTools tools = new KnowledgeTools(keywordService(policy()), new FakeSearch(List.of()));

        String out = tools.searchPolicy(null, null, null);

        assertTrue(out.contains("至少要提供一个"), "实际: " + out);
    }

    @Test
    @DisplayName("站19-06：向量召回的入参用 query（没有 query 时才用 category）")
    void vectorSearchUsesQueryThenCategory() {
        List<String> seen = new ArrayList<>();
        PolicySearch recorder = (query, topK) -> {
            seen.add(query);
            return List.of();
        };
        KnowledgeTools tools = new KnowledgeTools(keywordService(null), recorder);

        tools.searchPolicy("到账", "退款", 3);
        tools.searchPolicy(null, "退款", 3);

        assertTrue(seen.get(0).equals("到账"), "有 query 时用 query，实际: " + seen);
        assertTrue(seen.get(1).equals("退款"), "没有 query 时才用 category，实际: " + seen);
    }

    @Test
    @DisplayName("站19-07：没装向量检索时（policySearch=null）工具照样能用 —— 关键词直查那条路没死")
    void worksWithoutVectorSearch() {
        KnowledgeTools tools = new KnowledgeTools(keywordService(policy()));

        String out = tools.searchPolicy("到账", null, null);

        assertTrue(out.contains("退款到账时间"), "实际: " + out);
        assertFalse(out.contains("向量检索"), "没装向量检索时不该出现降级标记，实际: " + out);
    }
}
