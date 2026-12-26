package com.example.mvp.knowledge.retrieval;

import java.util.List;

/**
 * ★ 站 19：<b>向量召回的窄端口</b>。
 *
 * <h3>为什么是端口而不是直接用框架的 {@code Knowledge}</h3>
 * <p>框架的 {@code io.agentscope.core.rag.Knowledge} 是<b>整个知识库</b>的抽象
 * （入库 + 召回都在里面），而工具只需要<b>召回</b>这一件事。
 * 这里给一个窄端口：</p>
 * <ul>
 *   <li><b>工具只依赖召回</b> ⇒ 入库那条路（启动时跑一次）与工具解耦；</li>
 *   <li><b>测试能塞假实现</b> ⇒ 单测不联网、不连库、不依赖本地 embedding 服务
 *       （这是本项目一贯的纪律：零外部依赖、零烧 token）。</li>
 * </ul>
 *
 * <h3>⚠️ 契约：<b>空列表 = 没命中；抛异常 = 检索不可用</b></h3>
 * <p>这两件事必须分开，调用方才能分别处理：</p>
 * <ul>
 *   <li><b>没命中</b> ⇒ 老实说「未检索到」，让模型别编（这是「不许凭印象答规则」的落点）；</li>
 *   <li><b>检索不可用</b>（embedding 服务挂了、库连不上）⇒ 降级到关键词直查，
 *       而不是把「服务故障」说成「没有这条政策」。</li>
 * </ul>
 */
public interface PolicySearch {

    /**
     * 向量召回。
     *
     * @param query 用户问题（会被 embedding）
     * @param topK  最多召回几条
     * @return 召回结果（按相似度从高到低）；<b>没命中时是空列表</b>
     * @throws RuntimeException 检索不可用（向量库/embedding 服务故障）—— 调用方据此降级
     */
    List<RagChunk> search(String query, int topK);
}
