package com.example.mvp.service.rag;

/**
 * ★ 站 19：<b>一条召回出来的政策片段</b>。
 *
 * <p><b>为什么带这么多字段</b>：召回结果要能<b>带来源</b> ——
 * 模型答复时说「依据平台规则（退款到账时间）」，而不是凭空断言。
 * 来源锚点是 {@code docId}（对应 {@code cs_knowledge.doc_id}），
 * 另外还带分类与来源文件，便于按需过滤与展示。</p>
 *
 * @param docId    文档 id（来源锚点）
 * @param chunkId  分块 id（同一文档内的第几块）
 * @param title    标题
 * @param category 分类（退款 / 退货 / 物流 / 换货）
 * @param source   来源文件
 * @param text     分块正文
 * @param score    相似度（越大越相关；框架给的是 cosine 相似度）
 */
public record RagChunk(String docId, String chunkId, String title, String category,
                       String source, String text, Double score) {
}
