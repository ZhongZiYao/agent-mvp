package com.example.mvp.agent.tool;

import com.example.mvp.knowledge.retrieval.PolicySearch;
import com.example.mvp.knowledge.retrieval.RagChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32：<b>注入预算</b> —— 检索命中的整块正文不能原样灌进上下文。
 *
 * <h3>★ 这条护栏拦的是什么（真撞过）</h3>
 * <p>症状：用户问「运费谁承担、换货能不能受理」，答复<b>断在半句话</b>上。</p>
 * <p>根因链：检索命中的是<b>整块正文</b>（一条块 800~1500 字）⇒ topK=3 就是 4000+ 字进上下文
 * ⇒ 模型要写「政策综述式长答复」⇒ 撞上输出上限（当时 {@code max-completion-tokens: 1024}
 * ≈ 700~1000 汉字）⇒ <b>被硬生生截断</b>。</p>
 * <p>⇒ 两处一起收口：① 输出预算提到 4096；② <b>注入侧给单条块封顶</b>（本类要钉的就是这条）。</p>
 */
class KnowledgeToolsInjectionBudgetTest {

    /** 一条很长的命中块（模拟富文档被切出来的大块）。 */
    private static RagChunk longHit() {
        String body = "运费由平台承担。" + "补充说明。".repeat(400);
        return new RagChunk("kb-logistics-insurance", "c0", "运费险规则", "物流",
                "物流/kb-logistics-insurance.md", body, 0.82, "向量", 0.0161);
    }

    private static RagChunk shortHit() {
        return new RagChunk("kb-refund-arrival", "c0", "退款到账时间", "退款",
                "退款/kb-refund-arrival.md", "退款审核通过后，款项将在 3 个工作日内原路返回。",
                0.82, "向量", 0.0161);
    }

    @Test
    @DisplayName("站32-01：超预算的块要【保头截尾】并显式标注「已截断」")
    void longChunkIsClippedAndMarked() {
        KnowledgeTools tools = new KnowledgeTools((query, topK) -> List.of(longHit()), 3, 200);

        String out = tools.searchPolicy("运费谁承担", null, null);

        assertTrue(out.contains("运费由平台承担"), "应保留块的开头（标题 + 政策首句），实际: " + out);
        assertTrue(out.contains("本条已截断"), "截断必须对模型可见，否则它会以为只有这些，实际: " + out);
        assertTrue(out.length() < 400, "注入应被预算收住，实际长度: " + out.length());
    }

    @Test
    @DisplayName("站32-02：没超预算的块原样输出（不误伤）")
    void shortChunkIsUntouched() {
        KnowledgeTools tools = new KnowledgeTools((query, topK) -> List.of(shortHit()), 3, 200);

        String out = tools.searchPolicy("到账", null, null);

        assertTrue(out.contains("3 个工作日"), "实际: " + out);
        assertFalse(out.contains("本条已截断"), "没超预算就不该出现截断标记，实际: " + out);
    }

    @Test
    @DisplayName("站32-03：预算 ≤ 0 ⇒ 不限制（保留旧行为）")
    void zeroBudgetMeansUnlimited() {
        KnowledgeTools tools = new KnowledgeTools((query, topK) -> List.of(longHit()), 3, 0);

        String out = tools.searchPolicy("运费谁承担", null, null);

        assertFalse(out.contains("本条已截断"), "预算为 0 时不该截断，实际: " + out);
        assertTrue(out.contains("运费由平台承担"), "实际: " + out);
    }
}
