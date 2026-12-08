package com.example.mvp.config;

import io.agentscope.core.embedding.EmbeddingModel;
import io.agentscope.core.embedding.ollama.OllamaTextEmbedding;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.knowledge.SimpleKnowledge;
import io.agentscope.core.rag.store.PgVectorStore;
import io.agentscope.core.rag.store.VDBStoreBase;
import com.example.mvp.service.rag.UnavailableVectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ★ 站 19：<b>RAG 的装配</b> —— 向量库、嵌入模型、知识库三件套。
 *
 * <h3>⚠️ 这一层【几乎全是框架的】</h3>
 * <p>【实测，javap 核实】{@code agentscope-extensions-rag-simple} 里已经有：</p>
 * <ul>
 *   <li>{@code PgVectorStore} —— pgvector 向量库（HNSW + 距离排序 + upsert），
 *       <b>建表语句是 CREATE TABLE IF NOT EXISTS</b>；</li>
 *   <li>{@code OllamaTextEmbedding} —— 嵌入模型实现；</li>
 *   <li>{@code SimpleKnowledge} —— {@code Knowledge} 的默认实现（store + embedding 组合）；</li>
 *   <li>{@code TextChunker} —— 切块器。</li>
 * </ul>
 * <p>⇒ <b>本站不自己写向量库，也不自己写 embedding</b>；
 * 这一层只做三件事：<b>读配置、拼装、把生命周期管好</b>。</p>
 *
 * <h3>⚠️ 为什么 store 用自己的 JDBC 连接而不是 Spring 的 DataSource</h3>
 * <p>【实测】{@code PgVectorStore} 走 {@code DriverManager}，
 * <b>每次操作开一条连接</b>（不是连接池，也不是共享一条）⇒ 并发上是安全的，
 * 代价是每次召回多一次连接建立（本地库可忽略）。</p>
 *
 * <h3>为什么整层按 {@code mvp.rag.enabled} + {@code mvp.datasource.enabled} 门控</h3>
 * <p>向量检索<b>离不开数据库</b>（向量表在那儿）⇒ 两个开关都得开。</p>
 * <p>⚠️ <b>刻意不用 {@code matchIfMissing=true}</b>：
 * 那会让「属性缺失」被当成「开关打开」——
 * 而 {@code mvp.datasource.enabled} 缺失时 {@code KnowledgeService}（另一个门控，
 * 默认不匹配）是<b>不存在</b>的 ⇒ 入库 Runner 会因为注入不到 Bean 而让应用启动失败。
 * 两个属性在 {@code application.yml} 里都有默认值 ⇒ 属性永远存在 ⇒ 条件按值判定即可。</p>
 *
 * <p>没有数据库 / 关掉 RAG 时，应用要能<b>照常起来</b>
 * —— 「不装数据库也能跑」这条便利同样适用于「不装向量检索也能跑」。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"mvp.rag.enabled", "mvp.datasource.enabled"}, havingValue = "true")
public class RagConfig {

    private static final Logger log = LoggerFactory.getLogger(RagConfig.class);

    /**
     * 向量库 —— 框架的 pgvector 实现。
     *
     * <p><b>⚠️ 建库失败不许让应用起不来</b>：框架的 {@code PgVectorStore#build()}
     * 是<b>急连</b>的（建表、建索引都在构造里做）且抛受检异常 ⇒ 直接抛出去会让整个应用启动失败。
     * 而本项目的纪律是「少一个外部依赖也能跑」⇒ 这里降级成
     * {@link UnavailableVectorStore}（检索一律抛异常 ⇒ 工具层据此降级到关键词直查）。</p>
     *
     * <p><b>⚠️ destroyMethod = "close"</b>：{@code PgVectorStore} 实现了
     * {@code AutoCloseable}，不关会在应用停机时留下连接
     * （降级桩也实现了同签名的 {@code close()}，保证这条声明总是成立）。</p>
     */
    @Bean(destroyMethod = "close")
    public VDBStoreBase policyVectorStore(RagProperties properties,
                                          @Value("${spring.datasource.url}") String jdbcUrl,
                                          @Value("${spring.datasource.username}") String username,
                                          @Value("${spring.datasource.password}") String password) {
        try {
            PgVectorStore store = PgVectorStore.builder()
                    .jdbcUrl(jdbcUrl)
                    .username(username)
                    .password(password)
                    .tableName(properties.resolvedTable())
                    .dimensions(properties.resolvedDimensions())
                    .distanceType(PgVectorStore.DistanceType.COSINE)
                    .build();
            log.info("[rag] 向量库就绪：table={} dimensions={} distanceType=COSINE",
                    store.getTableName(), store.getDimensions());
            return store;
        } catch (Exception e) {
            log.warn("[rag] 向量库不可用（{}）—— 政策检索将降级为关键词直查", e.getMessage());
            return new UnavailableVectorStore(e.getMessage());
        }
    }

    /**
     * 嵌入模型 —— 框架自带的 Ollama 实现（本地模型，零额度、可离线）。
     *
     * <p><b>为什么不用 OpenAI 兼容的那套</b>：MiniMax 的 embedding API
     * <b>不是 OpenAI 格式</b>（【实测】请求体是 {@code texts}+{@code type}，
     * 响应是 {@code vectors}），而且该账号当前 <b>余额不足</b>
     * （实测返回 {@code insufficient balance} 1008）⇒ 走不了。
     * 本地 bge-m3 是【实测】可用且维度已对上向量表。</p>
     */
    @Bean
    public EmbeddingModel embeddingModel(RagProperties properties) {
        EmbeddingModel model = OllamaTextEmbedding.builder()
                .baseUrl(properties.resolvedBaseUrl())
                .modelName(properties.resolvedModel())
                .dimensions(properties.resolvedDimensions())
                .build();
        log.info("[rag] 嵌入模型就绪：model={} dimensions={} baseUrl={}",
                model.getModelName(), model.getDimensions(), properties.resolvedBaseUrl());
        return model;
    }

    /**
     * 知识库 —— 框架的 {@code SimpleKnowledge}（store + embedding 的组合）。
     */
    @Bean
    public Knowledge policyKnowledge(EmbeddingModel embeddingModel, VDBStoreBase policyVectorStore) {
        return SimpleKnowledge.builder()
                .embeddingModel(embeddingModel)
                .embeddingStore(policyVectorStore)
                .build();
    }
}
