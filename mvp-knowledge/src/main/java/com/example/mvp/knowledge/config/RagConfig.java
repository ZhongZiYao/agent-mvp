package com.example.mvp.knowledge.config;

import io.agentscope.core.embedding.EmbeddingModel;
import io.agentscope.core.embedding.ollama.OllamaTextEmbedding;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.knowledge.SimpleKnowledge;
import io.agentscope.core.rag.store.PgVectorStore;
import io.agentscope.core.rag.store.VDBStoreBase;
import com.example.mvp.core.config.RagProperties;
import com.example.mvp.core.config.RerankProperties;
import com.example.mvp.knowledge.management.KnowledgeService;
import com.example.mvp.knowledge.retrieval.BigramKeywordChannel;
import com.example.mvp.knowledge.retrieval.HybridPolicySearch;
import com.example.mvp.knowledge.retrieval.KeywordChannel;
import com.example.mvp.knowledge.retrieval.PgVectorPolicySearch;
import com.example.mvp.knowledge.retrieval.PolicySearch;
import com.example.mvp.knowledge.retrieval.RerankedPolicySearch;
import com.example.mvp.knowledge.retrieval.UnavailableVectorStore;
import com.example.mvp.knowledge.retrieval.rerank.LlmRerankClient;
import com.example.mvp.knowledge.retrieval.rerank.NoopRerankClient;
import com.example.mvp.knowledge.retrieval.rerank.RerankClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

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

    /**
     * ★ 站 22：<b>向量路</b>（框架的 {@code Knowledge} + 阈值裁剪）。
     *
     * <p>⚠️ <b>它是 {@code PolicySearch} 的一个实现</b> ⇒ 按类型注入 {@code PolicySearch}
     * 时它和下面的「混合检索」<b>同时是候选</b>。
     * <b>「声明成具体类型就不会有歧义」是错的</b> —— Spring 按类型匹配时
     * 看的是<b>实例</b>能不能赋值给 {@code PolicySearch}，不是看 Bean 方法的返回类型。
     * 【实测，2026-12-09】这个误解让应用启动直接失败：
     * <pre>
     *   A component required a single bean, but 2 were found:
     *     - policyVectorSearch: defined by ... RagConfig
     *     - policySearch: defined by ... RagConfig
     * </pre>
     * ⇒ 下面那个 Bean 标了 {@code @Primary}；本 Bean 只能靠<b>具体类型</b>注入
     * （{@code PgVectorPolicySearch} 全局唯一）。</p>
     */
    @Bean
    public PgVectorPolicySearch policyVectorSearch(Knowledge policyKnowledge,
                                                    RagProperties properties) {
        return new PgVectorPolicySearch(policyKnowledge, properties);
    }

    /**
     * ★ 站 22：<b>混合检索</b> —— 向量路 + 关键词路，RRF 融合。
     *
     * <p>⚠️ 关键词路的实现是【应用侧的 IDF 加权 2-gram】而不是 PG 原生全文：
     * 【实测】PG 原生 {@code pg_trgm} 的 top1 命中是 25/36（比 bigram 的 28/36 差），
     * 而且 4 条「库里没有」的用例<b>全部被误召回</b>（相似度 0.0000 也照样排第一，
     * 没有拒答机制）；PG 默认的 {@code to_tsvector('simple')} 对中文更是不可用
     * （整句切成词块，且本机没有 {@code zhparser}）⇒ 详见站 22 文档。</p>
     *
     * <p><b>⚠️ 必须标 {@code @Primary}</b>：本 Bean 与上面的 {@code policyVectorSearch}
     * <b>都是 {@code PolicySearch}</b> ⇒ 按类型注入会有两个候选
     * （【实测】不标时应用启动即失败：{@code A component required a single bean,
     * but 2 were found}）。标了之后，工具层拿到的就是这条混合链路，
     * 而不是裸的向量路。门禁见 {@code RagWiringGuardTest}。</p>
     */
    @Bean
    public HybridPolicySearch hybridPolicySearch(PgVectorPolicySearch policyVectorSearch,
                                                 KnowledgeService knowledgeService,
                                                 RagProperties properties) {
        KeywordChannel keywordChannel = null;
        if (properties.resolvedHybridEnabled()
                && !"off".equalsIgnoreCase(properties.resolvedKeywordChannel())) {
            keywordChannel = new BigramKeywordChannel(knowledgeService,
                    properties.resolvedKeywordMinScore(), properties.resolvedKeywordMinGrams(),
                    properties.resolvedRecallBudget());
        }
        log.info("[rag] 混合检索：keywordChannel={} 命中下限={} 最少gram={} rrfK={} 权重 向量={} 关键词={}",
                keywordChannel == null ? "off" : properties.resolvedKeywordChannel(),
                properties.resolvedKeywordMinScore(), properties.resolvedKeywordMinGrams(),
                properties.resolvedRrfK(),
                properties.resolvedVectorWeight(), properties.resolvedKeywordWeight());
        // ★ 站 27：检索漏斗的第一段（召回预算）
        log.info("[rag] 检索漏斗：召回预算={}（每通道） → 最终条数={}",
                properties.resolvedRecallBudget(), properties.resolvedTopK());
        return new HybridPolicySearch(policyVectorSearch, keywordChannel,
                properties.resolvedVectorWeight(), properties.resolvedKeywordWeight(),
                properties.resolvedRrfK(), properties.resolvedRecallBudget());
    }

    /**
     * ★ 站 23：<b>精排客户端</b>（本地 LLM 精排 / 降级桩）。
     *
     * <p>【实测】本机 Ollama 只有 {@code qwen3:8b}（生成）与 {@code bge-m3:latest}（嵌入），
     * <b>没有交叉编码器</b>；而参考实现的精排走百炼 API（本项目没有那个 Key）⇒
     * 本站用<b>本地 LLM 读正文来判相关性</b>：
     * 正好补上向量路的短板（站 21 实测：错的那条相似度反比对的那条还高）。</p>
     *
     * <p><b>provider=noop / enabled=false ⇒ 恒返回「不可用」</b>，
     * 检索链路就停在 RRF 融合那一步（行为与站 22 完全一致）。</p>
     */
    @Bean
    public RerankClient rerankClient(RerankProperties properties) {
        if (!properties.resolvedEnabled()) {
            log.info("[rerank] 精排已关闭 —— 检索链路停在 RRF 融合");
            return new NoopRerankClient();
        }
        if ("noop".equalsIgnoreCase(properties.resolvedProvider())) {
            log.info("[rerank] 精排实现 = noop（恒不可用 ⇒ 保持召回顺序）");
            return new NoopRerankClient();
        }
        LlmRerankClient client = new LlmRerankClient(
                properties.resolvedBaseUrl(), properties.resolvedModel(), properties.resolvedTimeout());
        log.info("[rerank] 精排就绪：provider={} model={} baseUrl={} 候选池={} 闸门下限={}",
                client.provider(), properties.resolvedModel(), properties.resolvedBaseUrl(),
                properties.resolvedCandidateLimit(), properties.resolvedMinScore());
        return client;
    }

    /**
     * ★ 站 22/23：<b>工具层真正拿到的那条检索链路</b>。
     *
     * <p>顺序：<b>向量路 + 关键词路 → RRF 融合 → 精排 → 证据闸门 → topK</b>
     * （漏斗形状照参考实现，换掉的是精排实现）。</p>
     */
    @Bean
    @Primary
    public PolicySearch policySearch(HybridPolicySearch hybridPolicySearch,
                                    RerankClient rerankClient,
                                    RerankProperties rerankProperties,
                                    RagProperties ragProperties) {
        // ★ 站 27：漏斗不变式的启动期校验（照参考实现）——
        //   「召回还没最终条数多」「候选池还没最终条数多」这两种配置在运行期表现为
        //   「模型要得多反而拿得少」，很难查 ⇒ 启动即失败并说明怎么改。
        ragProperties.validateFunnel(rerankProperties.resolvedCandidateLimit());
        log.info("[rag] 检索漏斗：召回预算={}（每通道） → 候选池={} → 最终条数={}",
                ragProperties.resolvedRecallBudget(), rerankProperties.resolvedCandidateLimit(),
                ragProperties.resolvedTopK());
        return new RerankedPolicySearch(hybridPolicySearch, rerankClient,
                rerankProperties.resolvedCandidateLimit(), rerankProperties.resolvedMinScore());
    }
}
