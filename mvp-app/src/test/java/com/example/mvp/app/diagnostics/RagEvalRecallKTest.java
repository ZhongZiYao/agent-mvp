package com.example.mvp.app.diagnostics;

import com.example.mvp.knowledge.retrieval.RagChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 33：<b>Recall@k 判定逻辑的门禁</b>（离线、不需要数据库）。
 *
 * <h3>为什么这个也要有门禁</h3>
 * <p>Recall@1 的判定逻辑有 20 多行历史代码撑着，而 {@code hitAt} 是站 33 新写的
 * —— 它一旦写错（比如把「前 k 条」写成「整表」或者按块 id 而不是 docId 判），
 * <b>评测照样跑得动、照样出报告</b>，只是数字全错 ⇒
 * <b>门禁是绿的，度量是假的</b>。
 * ⇒ 这里把它的语义钉死：k 的边界、docId 的比较对象、空列表。</p>
 *
 * <h3>★ 为什么要特别盯「前 k 条」这个边界</h3>
 * <p>因为它决定了一个结论的方向：<b>R@3 到底是「前 3 条里有」还是「整批里有」</b>。
 * 如果写成整批，R@3 会等于 R@10 ⇒ 报告会说「多给几条上下文没用」，
 * 而真相是「答案排在第 4 条」⇒ <b>结论直接反了</b>。</p>
 */
class RagEvalRecallKTest {

    /** 造一条块（只需要 docId 参与判定）。 */
    private static RagChunk chunk(String docId) {
        return new RagChunk(docId, "c0", "标题", "分类", "来源", "正文", 0.9, "向量", 0.5);
    }

    @Test
    @DisplayName("站33-01：答案在第 k 条以内 ⇒ 命中；在第 k+1 条 ⇒ 不命中（边界不能含糊）")
    void boundaryIsExact() {
        List<RagChunk> chunks = List.of(chunk("kb-a"), chunk("kb-b"), chunk("kb-c"),
                chunk("kb-d"), chunk("kb-e"));

        assertTrue(RagEvalRealCheck.hitAt(chunks, "kb-a", 1), "第 1 条命中");
        assertTrue(RagEvalRealCheck.hitAt(chunks, "kb-c", 3), "第 3 条在 @3 内");
        assertFalse(RagEvalRealCheck.hitAt(chunks, "kb-c", 2), "第 3 条不在 @2 内");
        assertTrue(RagEvalRealCheck.hitAt(chunks, "kb-e", 5), "第 5 条在 @5 内");
        assertFalse(RagEvalRealCheck.hitAt(chunks, "kb-e", 4), "第 5 条不在 @4 内");
        assertFalse(RagEvalRealCheck.hitAt(chunks, "kb-z", 5), "不存在的政策不算命中");
    }

    @Test
    @DisplayName("站33-02：列表比 k 短时按实际长度算（不能越界，也不能算成命中）")
    void shorterListIsHandled() {
        List<RagChunk> chunks = List.of(chunk("kb-a"), chunk("kb-b"));

        assertTrue(RagEvalRealCheck.hitAt(chunks, "kb-b", 5), "第 2 条在 @5 内");
        assertFalse(RagEvalRealCheck.hitAt(chunks, "kb-c", 5), "不在列表里的不算命中");
        assertFalse(RagEvalRealCheck.hitAt(List.of(), "kb-a", 5), "空列表一律不命中");
    }

    @Test
    @DisplayName("站33-03：期望为空（无答案用例）一律不命中")
    void blankExpectedNeverHits() {
        List<RagChunk> chunks = List.of(chunk("kb-a"));
        assertFalse(RagEvalRealCheck.hitAt(chunks, "", 5));
        assertFalse(RagEvalRealCheck.hitAt(chunks, null, 5));
    }

    @Test
    @DisplayName("站33-04：单调性 —— R@1 ≤ R@3 ≤ R@5 恒成立（多给几条只会多命中）")
    void monotonicityHolds() {
        // 同一份列表上逐档判定 ⇒ 必然单调。这是主程序里那条断言的语义依据。
        List<RagChunk> chunks = List.of(chunk("kb-x"), chunk("kb-y"), chunk("kb-z"));
        int at1 = RagEvalRealCheck.hitAt(chunks, "kb-z", 1) ? 1 : 0;
        int at3 = RagEvalRealCheck.hitAt(chunks, "kb-z", 3) ? 1 : 0;
        int at5 = RagEvalRealCheck.hitAt(chunks, "kb-z", 5) ? 1 : 0;
        assertTrue(at1 <= at3 && at3 <= at5,
                "R@1=" + at1 + " R@3=" + at3 + " R@5=" + at5 + " 必须单调不减");
        assertTrue(at3 == 1, "第 3 条在 @3 内 ⇒ 应命中");
    }
}
