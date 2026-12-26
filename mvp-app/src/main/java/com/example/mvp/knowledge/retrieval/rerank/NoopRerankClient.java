package com.example.mvp.knowledge.retrieval.rerank;

import com.example.mvp.knowledge.retrieval.RagChunk;

import java.util.List;

/**
 * ★ 站 23：<b>精排的降级实现</b> —— 「精排不可用」。
 *
 * <p>与参考实现的 {@code NoopRerankClient} 同一纪律：
 * <b>精排是增益项，它挂掉不能让检索链断掉</b>。
 * 这里返回 {@code null}（= 不可用）⇒ 调用方保持召回顺序继续走。</p>
 *
 * <p>⚠️ 另一个关键点：<b>没有分可读时，证据闸门必须放行</b>，
 * 不能因为「读不到分」就把整批证据丢掉 ——
 * 那等于在精排最不稳的时候把整条知识库链路关掉，
 * 而且表现与「库里没资料」完全一样（这正是参考实现明确避免的）。</p>
 */
public class NoopRerankClient implements RerankClient {

    @Override
    public List<RerankedChunk> rerank(String query, List<RagChunk> candidates, int topN) {
        return null;
    }

    @Override
    public String provider() {
        return "noop";
    }
}
