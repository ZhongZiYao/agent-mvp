package com.example.mvp.knowledge.retrieval.rerank;

import com.example.mvp.knowledge.retrieval.RagChunk;

/**
 * ★ 站 23：<b>精排后的一条片段</b>。
 *
 * <h3>★ 为什么分数是两套（RagChunk 里已有两套，这里是第三套）</h3>
 * <ul>
 *   <li>{@link RagChunk#score()} —— <b>向量相似度</b>（cosine，0~1）；</li>
 *   <li>{@link RagChunk#fusionScore()} —— <b>RRF 融合分</b>（名次型，跨问句不可比）；</li>
 *   <li>{@code rerankScore} —— <b>精排分</b>（本条）：<b>能不能回答这个问题</b>。</li>
 * </ul>
 *
 * <p><b>精排分的语义是「相关性判定」，不是概率</b>：本地 LLM 精排给出的
 * 是 yes/no 判定，映射成 {@code 1.0 / 0.0}（见 {@link LlmRerankClient}）。
 * 它能回答「这一批里有没有真答案」（<b>证据闸门</b>用），
 * 但<b>不能</b>当相似度给模型看 —— 模型看的是向量相似度。</p>
 *
 * @param chunk    原始片段（精排不改内容，只改顺序与判定）
 * @param score    精排分（1.0 = 判定为直接回答了问题；0.0 = 只是主题相近）
 * @param relevant 是否判定为「直接回答了这个问题」
 */
public record RerankedChunk(RagChunk chunk, Double score, boolean relevant) {

    /** 判定为相关（能被证据闸门采信）。 */
    public static RerankedChunk relevant(RagChunk chunk) {
        return new RerankedChunk(chunk, 1.0, true);
    }

    /** 判定为不相关（主题相近但没回答这个问题）。 */
    public static RerankedChunk irrelevant(RagChunk chunk) {
        return new RerankedChunk(chunk, 0.0, false);
    }
}
