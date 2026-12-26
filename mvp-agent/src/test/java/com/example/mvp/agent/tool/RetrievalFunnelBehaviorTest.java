package com.example.mvp.agent.tool;

import com.example.mvp.knowledge.retrieval.PolicySearch;
import com.example.mvp.knowledge.retrieval.RagChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 27：<b>检索漏斗的「要得多反而拿得少」被修掉了</b>（离线）。
 *
 * <h3>原来的毛病</h3>
 * <p>工具的 {@code topK} 被夹在 {@code [1, 5]}，而漏斗的最终段只有 3 条
 * ⇒ 模型要 5 条时，<b>最终段只给得出 3 条</b> ⇒ 「要得多反而拿得少」。</p>
 */
class RetrievalFunnelBehaviorTest {

    /** 假检索层：返回多少条由调用方的 topK 决定（模拟漏斗第三段的裁剪）。 */
    private static PolicySearch fakeSearch() {
        return (query, topK) -> {
            List<RagChunk> all = List.of(
                    new RagChunk("a", "c0", "A", "退款", "s.md", "正文 A", 0.9, "向量", null),
                    new RagChunk("b", "c0", "B", "退款", "s.md", "正文 B", 0.8, "向量", null),
                    new RagChunk("c", "c0", "C", "退款", "s.md", "正文 C", 0.7, "向量", null),
                    new RagChunk("d", "c0", "D", "退款", "s.md", "正文 D", 0.6, "向量", null),
                    new RagChunk("e", "c0", "E", "退款", "s.md", "正文 E", 0.5, "向量", null));
            return all.size() > topK ? all.subList(0, topK) : all;
        };
    }

    @Test
    @DisplayName("站27-06：模型要 5 条而最终段只有 3 条 ⇒ 夹到 3（不再「要得多拿得少」）")
    void requestedTopKIsClampedToContextTopK() {
        KnowledgeTools tools = new KnowledgeTools(fakeSearch(), 3);

        String out = tools.doSearch("退款", null, 5);

        assertTrue(out.contains("检索到 3 条"), "最终条数应被夹到漏斗第三段（3），实际：" + out);
        assertTrue(!out.contains("检索到 5 条"), "不该给 5 条（漏斗给不出那么多）：" + out);
    }

    @Test
    @DisplayName("站27-07：模型不填 topK ⇒ 用最终条数本身")
    void defaultTopKIsContextTopK() {
        KnowledgeTools tools = new KnowledgeTools(fakeSearch(), 3);

        String out = tools.doSearch("退款", null, null);

        assertTrue(out.contains("检索到 3 条"), "默认就是最终条数，实际：" + out);
    }

    @Test
    @DisplayName("站27-08：最终段调大时，模型要多少就给多少（漏斗跟着配置走）")
    void contextTopKCapsTheRequestedCount() {
        KnowledgeTools tools = new KnowledgeTools(fakeSearch(), 5);

        String out = tools.doSearch("退款", null, 5);

        assertTrue(out.contains("检索到 5 条"), "最终段是 5 时就该给 5 条，实际：" + out);
    }
}
