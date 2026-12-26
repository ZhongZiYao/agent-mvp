package com.example.mvp.knowledge.retrieval;

import java.util.List;

/**
 * ★ 站 22：<b>关键词召回通道</b>（窄端口）。
 *
 * <h3>为什么把它单独立一个端口</h3>
 * <p>混合检索（hybrid）是<b>两路</b>：向量路（语义）+ 关键词路（字面精确名词）。
 * 两路必须<b>可替换</b> —— 因为实测下来，中文场景下关键词路有好几种实现，
 * 效果差别很大（见 {@code KeywordChannel} 的实现说明与站 22 的实测表）。</p>
 *
 * <h3>⚠️ 中文场景下的实测结论（2026-12-09）</h3>
 * <table border="1">
 *   <caption>关键词路实现对比（同一批 36 条有答案 + 4 条无答案用例）</caption>
 *   <tr><th>实现</th><th>top1 命中</th><th>无答案误召回</th><th>结论</th></tr>
 *   <tr><td>Java 侧 IDF 加权 2-gram（{@link com.example.mvp.knowledge.retrieval.BigramMatcher}）</td>
 *       <td><b>28/36</b></td><td><b>0/4</b></td><td>★ 采用（零新依赖）</td></tr>
 *   <tr><td>PG 原生 {@code pg_trgm} 三元组相似度</td>
 *       <td>25/36</td><td>4/4</td><td>否决（见下）</td></tr>
 *   <tr><td>PG 原生 {@code to_tsvector('simple')} 全文</td>
 *       <td>—</td><td>—</td><td>不可用（无中文分词器）</td></tr>
 * </table>
 *
 * <p><b>为什么 pg_trgm 被否决</b>（两条，都实测过）：</p>
 * <ol>
 *   <li><b>短问句 vs 长文档几乎零重叠</b> ⇒ 相似度普遍在 0.00~0.09，
 *       排序几乎没有信息量（比 Java 侧的 IDF 加权还差 3 条）；</li>
 *   <li><b>没有拒答机制</b>：相似度 0.0000 的无关问句照样排第一
 *       ⇒ 4 条「库里没有」的用例<b>全部被误召回</b>
 *       （而 Java 侧有 {@code MIN_SCORE} 门槛 ⇒ 0 误召回）。</li>
 * </ol>
 *
 * <p><b>为什么 PG 默认全文检索对中文不可用</b>：
 * 【实测】{@code to_tsvector('simple', '退款审核通过后，款项将在 3 个工作日内原路返回…')}
 * 得到的是<b>整句级</b>词块（'退款审核通过后':1 / '款项将在':2 / …），
 * 查「退款」匹配不上 ⇒ 需要中文分词器（{@code zhparser}），本机 PG <b>没有</b>。</p>
 *
 * <p>⇒ **结论：中文客服场景的关键词路，用应用侧的 IDF 加权 2-gram**，
 * 零新增依赖、可解释、能拒答。PG 原生那条路**实测更差**，故不落代码
 * （可复现的 SQL 与数字见站 22 文档）。</p>
 */
public interface KeywordChannel {

    /**
     * 关键词召回。
     *
     * @param query 用户问句
     * @param topK  最多召回几条
     * @return 命中的片段（按相关度从高到低）；<b>没命中就是空列表</b>
     *         （空列表 = 库里没有相关政策；抛异常 = 检索不可用）
     */
    List<RagChunk> search(String query, int topK);
}
