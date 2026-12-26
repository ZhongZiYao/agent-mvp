package com.example.mvp.knowledge.retrieval.rerank;

import com.example.mvp.knowledge.retrieval.RagChunk;

import java.util.List;

/**
 * ★ 站 23：<b>精排（rerank）端口</b> —— 把「最像的 N 条」重排成「真正回答了这个问题的」。
 *
 * <h3>为什么召回之后还要精排</h3>
 * <p>【实测，站 21/22】向量召回的 4 条近邻干扰里，<b>错的那条分数比对的那条还高</b>
 * （0.70~0.74）⇒ 这是<b>排序</b>问题，阈值救不了、换召回方式也救不了
 * （站 22 的混合检索实测：修好 1 条、退化 1 条、净 0）。
 * ⇒ 唯一能解决排序问题的位置是<b>召回之后、交给模型之前</b>。</p>
 *
 * <h3>为什么是端口</h3>
 * <p>参考实现那边用的是<b>百炼的 rerank API</b>（{@code BaiLianRerankClient}），
 * 本项目<b>没有那个 Key</b>；而本地也没有现成的交叉编码器
 * （【实测】本机 Ollama 只有 {@code qwen3:8b} 与 {@code bge-m3:latest}）。
 * ⇒ 这里做成端口，好处是：
 * <ul>
 *   <li>生产可以换实现（本地 LLM 精排 / 以后接百炼 / 交叉编码器），<b>检索层不用改</b>；</li>
 *   <li>评测程序可以喂不同的实现，量到的是<b>同一套检索链路</b>。</li>
 * </ul>
 *
 * <h3>★ 契约里最重要的一条</h3>
 * <p><b>返回 {@code null} = 「精排不可用」</b>（模型挂了、超时、输出解析不了），
 * 调用方必须<b>保持原顺序</b>继续用 —— 精排是增益项，<b>它挂掉不能让检索链断掉</b>
 * （这与参考实现的 {@code NoopRerankClient} 同一条纪律）。</p>
 */
public interface RerankClient {

    /**
     * 对候选片段重排。
     *
     * @param query      用户问题
     * @param candidates 候选片段（已按召回顺序排好）
     * @param topN       最多返回几条
     * @return 重排后的结果（按相关度降序）；<b>返回 null 表示精排不可用</b>，调用方保持原顺序
     */
    List<RerankedChunk> rerank(String query, List<RagChunk> candidates, int topN);

    /**
     * 提供商标识（llm-local / noop），用于日志与装配快照。
     *
     * <p><b>默认实现</b>（返回 {@code custom}）—— 它只是信息性的，
     * 不该让接口变成「不能当函数式接口用」：
     * 测试里写 {@code (query, candidates, topN) -> ...} 一行就能造一个假精排器。</p>
     */
    default String provider() {
        return "custom";
    }
}
