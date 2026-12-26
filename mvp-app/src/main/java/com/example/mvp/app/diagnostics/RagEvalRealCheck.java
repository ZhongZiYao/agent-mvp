package com.example.mvp.app.diagnostics;

import com.example.mvp.core.config.RagProperties;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.retrieval.BigramMatcher;
import com.example.mvp.knowledge.retrieval.BigramKeywordChannel;
import com.example.mvp.core.config.RerankProperties;
import com.example.mvp.knowledge.retrieval.HybridPolicySearch;
import com.example.mvp.knowledge.retrieval.RerankedPolicySearch;
import com.example.mvp.knowledge.retrieval.rerank.LlmRerankClient;
import com.example.mvp.knowledge.retrieval.rerank.NoopRerankClient;
import com.example.mvp.knowledge.retrieval.rerank.RerankClient;
import com.example.mvp.knowledge.retrieval.KeywordChannel;
import com.example.mvp.knowledge.retrieval.PgVectorPolicySearch;
import com.example.mvp.knowledge.retrieval.PolicySearch;
import com.example.mvp.knowledge.retrieval.RagChunk;
import io.agentscope.core.embedding.EmbeddingModel;
import io.agentscope.core.embedding.ollama.OllamaTextEmbedding;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.knowledge.SimpleKnowledge;
import io.agentscope.core.rag.store.PgVectorStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 21/22 真机验证程序（<b>不是单元测试</b>）——
 * <b>RAG 检索评测</b>：拿黄金集跑一遍，报各条路的召回与「不该召回的有没有召回」。
 *
 * <h3>它量哪几条路</h3>
 * <ul>
 *   <li><b>向量路</b>（裁剪后 / 未裁剪）—— 语义召回；</li>
 *   <li><b>关键词路</b>（应用侧 IDF 加权 2-gram）—— 字面精确名词；</li>
 *   <li><b>混合路</b>（向量 + 关键词，RRF 融合）—— ★ 站 22 的主角；</li>
 * </ul>
 *
 * <h3>★ 站 33：Recall@1 / @3 / @5 三档</h3>
 * <p>站 21~31 只量了 <b>Recall@1</b>，而生产上模型看到的是 <b>top-k = 3 条</b> ⇒
 * 「top1 错、但正确答案在第 2/3 条」这种情形从来没被统计过。
 * ⇒ 本站扩到三档：{@code Recall@k = 期望的 docId 出现在前 k 条里}。
 * <br>★ <b>每条路都按 {@code RAG_EVAL_TOPK}（默认 5）条去要</b>，
 * 而各路的 top1 <b>不受影响</b>（召回预算、相对阈值裁剪、RRF 融合分都在 topK 之前算完）
 * ⇒ <b>Recall@1 与站 31 的数字可直接对比</b>。</p>
 *
 * <h3>★ 站 33：原始向量路（未裁剪）</h3>
 * <p>多一条口径：{@code PgVectorPolicySearch#searchRaw} —— 只过绝对阈值、<b>不做相对阈值裁剪</b>
 * ⇒ 用来区分「<b>根本召不到</b>」与「<b>召回到了但被 margin 裁掉了</b>」。
 * 这正是 {@code PgVectorPolicySearch#searchRaw} 的 javadoc 里说的「评测分两个口径」。</p>
 *
 * <h3>⚠️ 三条纪律</h3>
 * <ol>
 *   <li><b>阈值从 application.yml 读</b>（可 env 覆盖）—— 写死就会与线上配置漂移，
 *       量出来的数字就不是「线上那个配置的数字」；</li>
 *   <li><b>生产与评测共用同一份代码</b>（关键词路走 {@link BigramMatcher}）——
 *       复刻一遍就会出现「评测里门槛是 2、生产里是 3，两边还各自以为一致」；</li>
 *   <li><b>判据预先写死</b>（见下面的常量）—— 事后再定门槛就是自我合理化。</li>
 * </ol>
 *
 * <h3>怎么跑</h3>
 * <pre>
 *   # 1) 起 PG 与 Ollama（本地嵌入模型 bge-m3 必须已经拉好，不要重下）
 *   docker start mvp-postgres
 *   ollama serve
 *
 *   # 2) 编译 + 生成运行时 classpath
 *   mvn -B clean compile
 *   mvn -B dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt -Dmdep.includeScope=runtime
 *
 *   # 3) 运行（黄金集默认在 src/test/resources/rag/golden-set.json）
 *   java -cp "target/classes;$(cat target/cp-run.txt)" com.example.mvp.app.diagnostics.RagEvalRealCheck
 * </pre>
 * 环境变量：{@code PG_URL} / {@code PG_USER} / {@code PG_PASSWORD} / {@code GOLDEN_SET} /
 * {@code RAG_YML} / {@code RAG_SCORE_THRESHOLD} / {@code RAG_SCORE_MARGIN} / {@code RAG_TOP_K} /
 * {@code RAG_RRF_K} / {@code RAG_HYBRID_ENABLED} / {@code RAG_VECTOR_WEIGHT} /
 * {@code RAG_KEYWORD_WEIGHT} / {@code RAG_EVAL_PER_CASE}（=true 时逐条打印各路的 top1）/
 * {@code RAG_EVAL_TUNING_ONLY}（=true 时只量调过集，holdout 用例整个不跑 —— 扫描阈值时必须开）。
 * <p>★ 站 33 新增：{@code RAG_EVAL_TOPK}（向每条路要几条，默认 5 ⇒ 能量 @1/@3/@5）/
 * {@code RAG_EVAL_POLICY_ONLY}（=true 时语料只留政策 kb-*，排除用户上传文档的块）/
 * {@code RAG_TABLE}（向量表名覆盖 —— 配合上一条做「干净 v5 语料」的对照跑，不动用户数据）。
 */
public final class RagEvalRealCheck {

    private RagEvalRealCheck() {
    }

    /**
     * ★ 判据（<b>预先写死</b>，事后再改门槛就是自我合理化）。
     *
     * <h3>★ 站 25：门槛重新登记了一次（因为语料从 24 条扩到 51 条）</h3>
     * <p>站 21~23 的门槛是量在【24 条语料 / 36 条有答案用例】上的：
     * 混合路 32/36、关键词路 28/36、精排路 ≥ 34/36。
     * 语料扩到 51 条、用例扩到 96 条之后，<b>那些数字全部失效</b>，
     * 本站按新语料重新登记（<b>登记的依据是这一站的实测，且门槛的「形状」没变</b>：</p>
     * <ul>
     *   <li>混合路 ≥ <b>91</b>（= 语料 v4 + 三段漏斗上混合路的实测值；这一路是<b>确定性</b>的，门槛稳定）；</li>
     *   <li>关键词路 ≥ <b>65</b>（= 「≥2 个 gram」治误召回之后的新实测值）；</li>
     *   <li>精排路 ≥ <b>92</b>（= <b>纯向量路</b>的基线）——
     *       精排本身有 ±1 的运行间波动（站 23 实测），所以门槛钉在
     *       「<b>整条链路不许比纯向量路更差</b>」这条<b>不会抖</b>的线上，
     *       而不是钉在「精排必须赢过混合路」（那样门槛会随机红）；</li>
     *   <li>误召回 = <b>0</b>（十个无答案用例一条都不许硬凑）。</li>
     * </ul>
     *
     * <p>★ 为什么这些数字比站 23 的<b>小</b>：语料翻倍 ⇒ 近邻干扰翻倍 ⇒
     * 链路的真实精度是 <b>87~89%</b>，不是站 23 那个 100%。
     * <b>把语料扩大会让自己变难看，但那是实情</b>。</p>
     *
     * <p>★ 站 26（语料 v3，102 条用例）登记为：混合 ≥ 83、关键词 ≥ 60、精排 ≥ 85
     * （精排路 88/92、holdout 36/37 —— <b>修掉歧义比扩语料更能提升指标</b>）。
     * ★ 站 27（语料 v4，108 条用例 + 三段漏斗）登记为：混合 ≥ 91、关键词 ≥ 65、精排 ≥ 92
     * （精排路 <b>96/98（98%）</b>、调过集 <b>55/55</b>、holdout <b>41/43</b>）。
     * ⇒ 两次「把一题两答拆开 + 漏斗理顺」加起来，指标从站 25 的 78/86（91%）
     * 走到 96/98（98%）—— <b>提升主要来自「评测集变干净」与「漏斗解耦」，不是来自加模型。</b></p>
     *
     * <h3>★ 站 31：语料 v5（文档树 + 结构化切块）—— 又登记一次</h3>
     * <p>语料从「51 条<b>手写行</b>」换成「51 份<b>走切块管线的文档</b>」
     * （{@code src/main/resources/corpus/policies/<分类>/<doc_id>.md}）⇒
     * ① 向量文本里多了文档标题 ⇒ 相似度整体下沉（实测 -0.002~-0.031）；
     * ② 12 份富文档被切成多块 ⇒ 关键词路长文不再被稀释，但误召回多了一条。
     * 检索参数重量过（<b>调过集上量</b>）：绝对阈值 <b>0.65 不动</b>
     * （0.50~0.65 召回一模一样，只有误召回变多）、
     * 关键词 min-grams <b>2 → 3</b>（误召回 1 → 0，最终链路一条没少）。
     * ⇒ 登记为：<b>混合 ≥ 89、关键词 ≥ 49、精排 ≥ 88（= 不许比纯向量路 88 更差）、误召回 = 0</b>
     * （实测：向量 88/98、关键词 49/98、混合 89/98、池 89/98、<b>精排 93/98</b>、误召回 0/10）。</p>
     *
     * <p>★ <b>这三次登记都是「语料变了 ⇒ 门槛必须重量」</b>（站 25 的老规矩），
     * 不是「把门槛改小让门禁变绿」：检索参数与验收门禁是<b>两处</b>，
     * 参数在调过集上量、门禁等于新语料上的实测值，且 holdout 一半单独报。</p>
     */
    private static final int PASS_RECALL_AT1_COUNT = 89;

    /**
     * ★ 站 31：语料目录（用于取每条政策的「答案原文」，量答案完整率）。
     *
     * <p>★ 为什么答案原文要从<b>语料文件</b>取、而不是从库里取：
     * 库里存的是<b>切出来的块</b>（重灌后），从库里取「原文」就成了
     * 「用切块结果解释切块结果」。语料文件是<b>源头</b>，答案原文在那里。</p>
     */
    private static final String DEFAULT_CORPUS_DIR = "src/main/resources/corpus/policies";
    /**
     * ★ 预注册判据：<b>精排路 Recall@1 ≥ 88/98</b>（★ 站 31 重新登记）。
     *
     * <p>★ 为什么不是 93（实测值）：精排是 LLM 排序，<b>有 ±1 的运行间波动</b>（站 23 实测），
     * 门槛钉在「必须赢过混合路」会随机红 ⇒ 仍按站 23 的做法，
     * 钉在「<b>整条链路不许比纯向量路（88/98）更差</b>」这条不会抖的线上。</p>
     *
     * <p>⚠️ 只在【精排真的开着】时才适用（关掉时这一路等于「只放大候选池」）。</p>
     */
    private static final int PASS_RERANK_RECALL_AT1_COUNT = 88;
    /**
     * ★ 站 31 重新登记：关键词路 ≥ 49/98。
     *
     * <p>语料从「51 条手写行」换成「51 份走切块管线的文档」后，
     * 关键词路的命中数从 65 掉到 60，再因为 min-grams 由 2 抬到 3（治误召回）掉到 49。
     * ⇒ 它的角色没变（向量服务挂掉时的兜底 + 候选池的一个来源），
     * <b>最终链路（混合/池/精排）一条没少</b>。</p>
     */
    private static final int PASS_KEYWORD_COUNT = 49;
    private static final int PASS_FALSE_POSITIVE = 0;

    /**
     * ★ 站 33：<b>Recall@3 / Recall@5 的预注册判据</b>（挂在【完整链路 = 精排路】上）。
     *
     * <h3>为什么要有 @3/@5</h3>
     * <p>站 21~31 只量了 <b>Recall@1</b>（top1 是不是那条政策），
     * 而生产上模型看到的是 <b>top-k = 3 条</b> ⇒
     * 「top1 错、但正确答案在第 2/3 条」这种情形<b>从来没有被统计过</b>，
     * 而它恰恰是「多给两条上下文能不能救回来」的答案。
     * ⇒ 站 33 把评测从 @1 扩到 <b>@1 / @3 / @5</b> 三档。</p>
     *
     * <h3>为什么挂在精排路（而不是向量路）</h3>
     * <p>因为它才是<b>用户真正看到的那条链路</b>（融合 → 精排 → 闸门 → top-k）。
     * 向量路只是链路的第一段。</p>
     *
     * <h3>★ 登记纪律（与站 25/26/27/31 同一条）</h3>
     * <p><b>0 = 尚未登记 ⇒ 本次跳过该判据</b>（首次测量时用）。
     * 登记之后：<b>语料一换就必须重量</b>，否则门禁卡的是「旧语料的数字」。</p>
     *
     * <h3>★ 门槛的形状：锚在【纯向量路】的基线上（同站 23 的做法）</h3>
     * <p>实测（2026-12-13，干净 v5 语料 68 块 / 98 条有答案用例）：
     * <b>精排路 R@3 = 95/98、R@5 = 95/98；向量路 R@3 = 94/98、R@5 = 94/98</b>。
     * <br>⇒ 门槛取 <b>94</b>（= 向量路基线），而不是 95（= 实测值）：
     * <b>精排是 LLM 排序、实测有 ±1 的运行间波动</b>（站 23），
     * 把门槛钉在实测值上 ⇒ 迟早随机红一次，红了之后大家会去调参数而不是去查波动。
     * <br>⇒ 这条判据的形状是「<b>整条链路不许比纯向量路更差</b>」——
     * 它<b>不会抖</b>，而且一旦精排真的坏了（而不是抖了），它会红。</p>
     */
    private static final int PASS_RECALL_AT3_COUNT = 94;
    private static final int PASS_RECALL_AT5_COUNT = 94;

    public static void main(String[] args) {
        String pgUrl = env("PG_URL", "jdbc:postgresql://127.0.0.1:5432/customer_service");
        String pgUser = env("PG_USER", "postgres");
        String pgPassword = env("PG_PASSWORD", "123456");
        String goldenPath = env("GOLDEN_SET", "src/test/resources/rag/golden-set.json");
        String ymlPath = env("RAG_YML", "src/main/resources/application.yml");

        int failures = 0;
        try {
            Map<String, String> section = readRagSection(ymlPath);
            RagProperties properties = withOverrides(ragPropertiesFrom(section));
            RerankProperties rerankProperties = withRerankOverrides(rerankPropertiesFrom(section));
            System.out.println("配置（来自 " + ymlPath + "）：model=" + properties.resolvedModel()
                    + " dimensions=" + properties.resolvedDimensions()
                    + " table=" + properties.resolvedTable()
                    + " scoreThreshold=" + properties.resolvedScoreThreshold()
                    + " scoreMargin=" + properties.resolvedScoreMargin()
                    + " topK=" + properties.resolvedTopK()
                    + " recallBudget=" + properties.resolvedRecallBudget()
                    + " keywordChannel=" + properties.resolvedKeywordChannel()
                    + " rrfK=" + properties.resolvedRrfK()
                    + "｜精排=" + (rerankProperties.resolvedEnabled()
                    ? rerankProperties.resolvedProvider() + "(" + rerankProperties.resolvedModel() + ")"
                    : "off")
                    + " 候选池=" + rerankProperties.resolvedCandidateLimit()
                    + " 闸门下限=" + rerankProperties.resolvedMinScore());

            // ★ 站 33：向每条路要几条（默认 5 ⇒ 能量 Recall@1/@3/@5 三档）
            int evalTopK = Integer.parseInt(env("RAG_EVAL_TOPK", "5"));
            // ★ 站 33：只留政策（kb-*），把上传文档的块排除在语料之外 ——
            //   用于「干净 v5 语料」与「当前库现状」的对照跑，且【不动用户数据】：
            //   向量侧用 RAG_TABLE 指向一份临时表，关键词侧用本开关过滤读出来的语料。
            boolean policyOnly = Boolean.parseBoolean(env("RAG_EVAL_POLICY_ONLY", "false"));

            List<KnowledgePO> corpus = loadCorpus(pgUrl, pgUser, pgPassword, policyOnly);
            System.out.println("语料：" + corpus.size() + " 条政策"
                    + (policyOnly ? "（★ RAG_EVAL_POLICY_ONLY=true：已只保留政策 kb-*）" : ""));
            // ★ 站 31：语料构成必须打印出来 —— 混进了上传文档（doc-xxx）就是污染，
            //   而污染会让「本该无答案的用例」硬凑出答案
            //   （站 31 实测：误召回 2/10 全部来自用户上传的文档，与政策一条都不相干）。
            printCorpusComposition(corpus);
            // ★ 站 31：每条政策的「答案原文」= 语料文件里的首个正文段。
            //   有了它才能量「答案完整率」——召回到正确的政策 ≠ 召回到包含答案的那一块。
            Map<String, String> answerTexts = loadAnswerTexts(
                    Path.of(env("CORPUS_DIR", DEFAULT_CORPUS_DIR)));

            List<Case> cases = readGoldenSet(Path.of(goldenPath));
            System.out.println("黄金集版本 = " + goldenSetVersion(Path.of(goldenPath))
                    + "（★ 阈值是量在这个语料版本上的，扩语料必须重新量）"
                    + "｜用例 " + cases.size() + " 条（其中 holdout "
                    + cases.stream().filter(Case::holdout).count() + " 条）");

            try (PgVectorStore store = PgVectorStore.builder()
                    .jdbcUrl(pgUrl)
                    .username(pgUser)
                    .password(pgPassword)
                    .tableName(properties.resolvedTable())
                    .dimensions(properties.resolvedDimensions())
                    .distanceType(PgVectorStore.DistanceType.COSINE)
                    .build()) {

                EmbeddingModel embedding = OllamaTextEmbedding.builder()
                        .baseUrl(properties.resolvedBaseUrl())
                        .modelName(properties.resolvedModel())
                        .dimensions(properties.resolvedDimensions())
                        .build();
                Knowledge knowledge = SimpleKnowledge.builder()
                        .embeddingModel(embedding)
                        .embeddingStore(store)
                        .build();

                PgVectorPolicySearch vectorSearch = new PgVectorPolicySearch(knowledge, properties);
                // ★ 与生产装配保持一致：生产里 hybrid.enabled=false 或 keyword-channel=off
                //   时【根本没有关键词通道】（RagConfig#policySearch 传 null）⇒
                //   评测也必须传 null，否则量的是一个线上不存在的组合。
                //   （★ 之前这里无视了这两个开关 ⇒ RAG_HYBRID_ENABLED 是空转的，已修）
                KeywordChannel keywordChannel = null;
                if (properties.resolvedHybridEnabled()
                        && !"off".equalsIgnoreCase(properties.resolvedKeywordChannel())) {
                    keywordChannel = new BigramKeywordChannel(corpus,
                            properties.resolvedKeywordMinScore(), properties.resolvedKeywordMinGrams(),
                            properties.resolvedRecallBudget());
                }
                HybridPolicySearch hybrid = new HybridPolicySearch(vectorSearch, keywordChannel,
                        properties.resolvedVectorWeight(), properties.resolvedKeywordWeight(),
                        properties.resolvedRrfK(), properties.resolvedRecallBudget());

                // ★ 站 23：精排客户端（与生产装配同形状：enabled=false / provider=noop ⇒ 恒不可用）
                RerankClient rerankClient;
                if (!rerankProperties.resolvedEnabled()
                        || "noop".equalsIgnoreCase(rerankProperties.resolvedProvider())) {
                    rerankClient = new NoopRerankClient();
                } else {
                    rerankClient = new LlmRerankClient(rerankProperties.resolvedBaseUrl(),
                            rerankProperties.resolvedModel(), rerankProperties.resolvedTimeout());
                }
                // ★ 消融①：只放大候选池（精排恒不可用 ⇒ 保持融合顺序）
                PolicySearch poolOnly = new RerankedPolicySearch(hybrid, new NoopRerankClient(),
                        rerankProperties.resolvedCandidateLimit(), 0.0);
                // ★ 消融②：完整链路
                PolicySearch reranked = new RerankedPolicySearch(hybrid, rerankClient,
                        rerankProperties.resolvedCandidateLimit(), 0.0);
                // ★ 站 34：<b>消融口径固定</b> —— 「精排路」恒为【闸门关】（min-score=0），
                //   「闸门路」恒为【闸门开】（min-score=1），
                //   【不跟着 application.yml 的生产值走】⇒ 否则生产值一改，消融就没了。
                //   （生产值仍会打印在上面的配置行里，线上那套是哪个值一眼可见。）

                // ★ 站 34：<b>闸门路</b>（完整链路 + 证据闸门【打开】）。
                //   ⚠️ 当前精排实现（本地 LLM 判 yes/no）只给 <b>1.0 / 0.0</b> 两种分
                //   ⇒ 闸门阈值实际<b>只有一档</b>：minScore=1 的语义 =
                //   「整批里一条都没被判相关 ⇒ 整批丢弃」。
                //   ⇒ 这里量的是「闸门开 vs 关」的差：
                //      · 误拦（有答案用例被整批丢掉 ⇒ 用户拿不到本来能答对的政策）
                //      · 正确拦截（库里没这条规则、但召回了近似政策 ⇒ 闸门把它挡掉，
                //        工具于是说「未检索到」而不是让模型硬凑）
                PolicySearch gated = new RerankedPolicySearch(hybrid, rerankClient,
                        rerankProperties.resolvedCandidateLimit(), 1.0);

                // ★ 站 33：三档命中统计（@1 / @3 / @5）×（全量 / 调过集 / holdout）
                //   —— 收在一个 Stats 里：@1/@3/@5 各一套 map 再乘以三套口径，
                //   散开写必然会出现「@3 忘了记 holdout」这种半边实现。
                List<String> routes = List.of("vector", "rawVector", "keyword", "hybrid", "pool",
                        "rerank", "gate");
                Stats stats = new Stats();
                for (String route : routes) {
                    stats.init(route);
                }
                // ★ 扫描阈值时必须【只看调过集】：RAG_EVAL_TUNING_ONLY=true ⇒ holdout 用例整个不跑
                boolean tuningOnly = Boolean.parseBoolean(env("RAG_EVAL_TUNING_ONLY", "false"));
                int answerable = 0;
                // ★ 站 25：「不该召回」的用例数要【按实际跑过的算】——
                //   扫描模式会跳过 holdout（含其中的无答案用例），
                //   拿「总用例数 - 有答案数」会把没跑的也算进去 ⇒ 分母虚高（1/41 这种）
                int noAnswerEvaluated = 0;
                // ★ holdout 与非 holdout 分开统计：站 23 的精排提示词是【对着评测集调的】，
                //   ⇒ 全量 36 条的数字是有偏的，holdout 那几条才是没被调过的（诚实口径）
                int answerableHoldout = 0;
                List<String> nearMiss = new ArrayList<>();
                // ★ 混合路相对向量路的【净变化】：修好几条、退化几条（两个都要报，只报一边是自我美化）
                int hybridFixed = 0;
                int hybridBroken = 0;
                // ★ 站 33：@3/@5 两档的净变化（key 形如 "hybrid@3" / "rerank@5"，值 = {修好, 退化}）
                Map<String, int[]> netChange = new LinkedHashMap<>();
                // ★ 精排相对混合路的净变化（站 23）
                int rerankFixed = 0;
                int rerankBroken = 0;
                List<String> perCase = new ArrayList<>();
                boolean perCaseDump = Boolean.parseBoolean(env("RAG_EVAL_PER_CASE", "false"));
                // ★ 站 34：精排是不是真的开着（闸门的分数来自精排 ⇒ 精排关了就没闸门可量）
                boolean rerankOn = rerankProperties.resolvedEnabled()
                        && !"noop".equalsIgnoreCase(rerankProperties.resolvedProvider());

                for (Case testCase : cases) {
                    // ★ 扫描模式下 holdout 用例【整个不跑】⇒ 扫描过程根本看不到它们
                    if (tuningOnly && testCase.holdout()) {
                        continue;
                    }
                    // ★ 站 33：向每条路要 evalTopK 条（默认 5）⇒ 才能量 Recall@3/@5。
                    //   ⚠️ 这【不改变各路 top1 的结果】，所以 Recall@1 与站 31 的数字可直接对比：
                    //     · 向量路：召回预算固定是 recallBudget(10)，相对阈值裁剪也在 topK 之前；
                    //     · 关键词路：匹配用的召回条数同样是 max(topK, recallBudget)=10；
                    //     · RRF：融合分与名次都【与 topK 无关】，topK 只决定截断到几条；
                    //     · 精排：模型判定与 topK 无关（提示词里没有 topK），只有截断受影响。
                    List<RagChunk> vector = vectorSearch.search(testCase.query(), evalTopK);
                    // ★ 站 33：原始向量路（只过绝对阈值，不做相对阈值 margin 裁剪）
                    //   ⇒ 用来区分「根本召不到」与「召回到了但被 margin 裁掉了」。
                    //   （PgVectorPolicySearch#searchRaw 的 javadoc 就是为评测留的这两个口径）
                    List<RagChunk> rawVector = vectorSearch.searchRaw(testCase.query(),
                            properties.resolvedRecallBudget());
                    List<RagChunk> keyword = keywordChannel == null ? List.of()
                            : keywordChannel.search(testCase.query(), evalTopK);
                    List<RagChunk> hybridHits = hybrid.search(testCase.query(), evalTopK);
                    // ★ 消融①：只把候选池放大（不精排）—— 用来把「池子变大」和「精排起作用」分开
                    List<RagChunk> poolHits = poolOnly.search(testCase.query(), evalTopK);
                    // ★ 消融②：完整链路（融合 → 精排 → 闸门 → topK）
                    List<RagChunk> rerankHits = reranked.search(testCase.query(), evalTopK);
                    // ★ 站 34：闸门路（同上，但闸门打开 ⇒ minScore=1）
                    List<RagChunk> gateHits = gated.search(testCase.query(), evalTopK);

                    if (testCase.expected().isEmpty()) {
                        noAnswerEvaluated++;
                        stats.recordFalsePositive(testCase, "vector", vector);
                        stats.recordFalsePositive(testCase, "rawVector", rawVector);
                        stats.recordFalsePositive(testCase, "keyword", keyword);
                        stats.recordFalsePositive(testCase, "hybrid", hybridHits);
                        stats.recordFalsePositive(testCase, "pool", poolHits);
                        stats.recordFalsePositive(testCase, "rerank", rerankHits);
                        stats.recordFalsePositive(testCase, "gate", gateHits);
                        continue;
                    }
                    answerable++;
                    String expected = testCase.expected().get(0);
                    stats.record("vector", vector, expected, testCase, answerTexts);
                    stats.record("rawVector", rawVector, expected, testCase, answerTexts);
                    stats.record("keyword", keyword, expected, testCase, answerTexts);
                    stats.record("hybrid", hybridHits, expected, testCase, answerTexts);
                    stats.record("pool", poolHits, expected, testCase, answerTexts);
                    stats.record("rerank", rerankHits, expected, testCase, answerTexts);
                    stats.record("gate", gateHits, expected, testCase, answerTexts);
                    if (testCase.holdout()) {
                        answerableHoldout++;
                    }
                    // ★ 混合路 vs 向量路：逐条比对（修好 / 退化都要记账）
                    boolean vectorRight = topOf(vector).equals(expected);
                    boolean hybridRight = topOf(hybridHits).equals(expected);
                    if (!vectorRight && hybridRight) {
                        hybridFixed++;
                    } else if (vectorRight && !hybridRight) {
                        hybridBroken++;
                    }
                    // ★ 精排路 vs 混合路：逐条比对
                    boolean rerankRight = topOf(rerankHits).equals(expected);
                    if (!hybridRight && rerankRight) {
                        rerankFixed++;
                    } else if (hybridRight && !rerankRight) {
                        rerankBroken++;
                    }
                    // ★ 站 33：@3/@5 两档也要记净变化（修好 / 退化各报）
                    //   —— @1 的净变化只有 ±1 条时，@3/@5 才能看出「多给几条到底救回了多少」。
                    countNet(netChange, "hybrid@3", hitAt(vector, expected, 3), hitAt(hybridHits, expected, 3));
                    countNet(netChange, "hybrid@5", hitAt(vector, expected, 5), hitAt(hybridHits, expected, 5));
                    countNet(netChange, "rerank@3", hitAt(hybridHits, expected, 3), hitAt(rerankHits, expected, 3));
                    countNet(netChange, "rerank@5", hitAt(hybridHits, expected, 5), hitAt(rerankHits, expected, 5));
                    if (perCaseDump) {
                        perCase.add(String.format("  %-5s 「%s」 期望=%s 向量=%s 关键词=%s 混合=%s 池=%s 精排=%s%s",
                                testCase.id(), testCase.query(), expected, topOf(vector), topOf(keyword),
                                topOf(hybridHits), topOf(poolHits), topOf(rerankHits),
                                (!hybridRight && rerankRight) ? "  ←精排修好"
                                        : (hybridRight && !rerankRight) ? "  ←精排退化" : ""));
                    }
                    // ★ 近邻干扰逐条跟踪（站 21 的 4 条：错的那条分数更高）
                    if (!vectorRight) {
                        nearMiss.add(testCase.id() + " 「" + testCase.query() + "」期望 " + expected
                                + "：向量路第一=" + topOf(vector)
                                + " → 混合路第一=" + topOf(hybridHits)
                                + " → 精排路第一=" + topOf(rerankHits)
                                + (rerankRight ? " ✔修好" : (hybridRight ? " ✘未修好" : " ✘仍未修好")));
                    }
                }

                // ★ 站 34：相邻主题用例（【主题相邻、库里没有这条规则】）。
                //   这是证据闸门唯一能显出价值的地方：黄金集里那 10 条无答案用例是
                //   「库里完全没有」⇒ 检索层的绝对阈值 0.65 就挡了 ⇒ 闸门根本没机会上场。
                List<Case> adjacentCases = readGoldenSet(Path.of(env("RAG_EVAL_ADJACENT_SET",
                        "src/test/resources/rag/adjacent-set.json")));
                List<String> adjacentDetails = new ArrayList<>();
                Map<String, int[]> adjacent = evaluateAdjacent(adjacentCases, evalTopK,
                        vectorSearch, keywordChannel, hybrid, poolOnly, reranked, gated, adjacentDetails);

                // ★ 站 34：证据闸门的效果（开 vs 关）
                if (rerankOn) {
                    int gateLoss = stats.at1.get("rerank") - stats.at1.get("gate");
                    int noAnswerFixed = stats.falsePositive.get("rerank")
                            - stats.falsePositive.get("gate");
                    int adjacentFixed = adjacent.get("rerank")[0] - adjacent.get("gate")[0];
                    System.out.printf("%n★ 证据闸门（min-score=1；当前精排只给 1.0/0.0 ⇒ 阈值只有这一档）%n");
                    System.out.printf("  有答案用例：闸门关 R@1 = %d/%d ⇒ 闸门开 = %d/%d ⇒ 【误拦 %d 条】%n",
                            stats.at1.get("rerank"), answerable, stats.at1.get("gate"), answerable, gateLoss);
                    System.out.printf("  无答案用例（黄金集 %d 条）：闸门关误召 %d ⇒ 闸门开误召 %d"
                                    + " ⇒ 【正确拦截 %d 条】%n",
                            noAnswerEvaluated, stats.falsePositive.get("rerank"),
                            stats.falsePositive.get("gate"), noAnswerFixed);
                    System.out.printf("  相邻主题用例（%d 条）：闸门关误召 %d ⇒ 闸门开误召 %d"
                                    + " ⇒ 【正确拦截 %d 条】%n",
                            adjacentCases.size(), adjacent.get("rerank")[0],
                            adjacent.get("gate")[0], adjacentFixed);
                    if (!adjacentDetails.isEmpty()) {
                        System.out.println("  相邻用例逐条（闸门关时召回了什么）：");
                        adjacentDetails.forEach(line -> System.out.println("    " + line));
                    }
                } else {
                    System.out.println("★⚠️ 精排【已关闭】⇒ 闸门没有分数可读（provider=noop ⇒ 恒不触发）"
                            + " ⇒ 本次量不到闸门效果。");
                }

                if (perCaseDump) {
                    System.out.println("★ 逐条（向量 / 关键词 / 混合 / 池 / 精排 五路的 top1）：");
                    perCase.forEach(line -> System.out.println(line));
                }

                // ★ 站 25：分母不许写死 —— 语料扩到 51 条后「不该召回」的用例数变了，
                //   写死的 "/4" 会让报告里的误召回比例【撒谎】（它一直在报 1/4，实际是 1/7）
                int noAnswerCases = noAnswerEvaluated;
                // ★ 站 33：三档 Recall（@1 = 站 21 起的旧口径，@3/@5 = 站 33 新增）
                System.out.printf("%n★ Recall@k（向每条路要 %d 条；@1 是旧口径，@3/@5 是站 33 新增）%n", evalTopK);
                System.out.printf("%-26s %-11s %-11s %-11s %-12s%n",
                        "路", "Recall@1", "Recall@3", "Recall@5", "不该召回误召");
                printRoute(stats, "vector", "向量路（裁剪后）", answerable, noAnswerCases, true);
                printRoute(stats, "rawVector", "原始向量路（未裁剪）", answerable, noAnswerCases, true);
                printRoute(stats, "keyword", "关键词路（IDF 2-gram）", answerable, noAnswerCases,
                        keywordChannel != null);
                printRoute(stats, "hybrid", "混合路（RRF 融合）", answerable, noAnswerCases, true);
                printRoute(stats, "pool", "池路（只放大候选池）", answerable, noAnswerCases, true);
                printRoute(stats, "rerank", "★ 精排路（+LLM 精排）", answerable, noAnswerCases, true);
                System.out.printf("★ 召回天花板（原始向量路 top-%d 里有没有答案）：%d/%d%n",
                        properties.resolvedRecallBudget(), stats.at10.get("rawVector"), answerable);
                System.out.printf("★ 混合路相对向量路：修好 %d 条，退化 %d 条（净 %+d）%n",
                        hybridFixed, hybridBroken, hybridFixed - hybridBroken);
                System.out.printf("★ 精排路相对混合路：修好 %d 条，退化 %d 条（净 %+d）%n",
                        rerankFixed, rerankBroken, rerankFixed - rerankBroken);
                // ★ 站 33：@3/@5 两档的净变化（修好 / 退化都报）
                for (String key : List.of("hybrid@3", "hybrid@5", "rerank@3", "rerank@5")) {
                    int[] net = netChange.get(key);
                    if (net == null) {
                        continue;
                    }
                    System.out.printf("★ %s 净变化：修好 %d 条，退化 %d 条（净 %+d）%n",
                            key, net[0], net[1], net[0] - net[1]);
                }
                if (!tuningOnly && answerableHoldout > 0) {
                    // ★ 诚实口径：提示词是对着评测集调的 ⇒ 只有 holdout 那一半没被调过
                    int tuningTotal = answerable - answerableHoldout;
                    System.out.printf("★ 拆分（调过集 %d 条 ｜ 没调过的 holdout %d 条）：%n",
                            tuningTotal, answerableHoldout);
                    for (String route : routes) {
                        System.out.printf("  %-12s 调过集 R@1 %2d/%2d　R@3 %2d/%2d　R@5 %2d/%2d"
                                        + "　｜ holdout R@1 %2d/%2d　R@3 %2d/%2d　R@5 %2d/%2d%n",
                                route,
                                stats.at1Tuning.get(route), tuningTotal,
                                stats.at3Tuning.get(route), tuningTotal,
                                stats.at5Tuning.get(route), tuningTotal,
                                stats.at1Holdout.get(route), answerableHoldout,
                                stats.at3Holdout.get(route), answerableHoldout,
                                stats.at5Holdout.get(route), answerableHoldout);
                    }
                } else if (tuningOnly) {
                    System.out.println("★ 本次是【扫描模式】：只量调过集，holdout 用例根本没跑"
                            + "（避免扫描过程偷看没调过的那一半）");
                }
                if (keywordChannel == null) {
                    // ★ 关键词路被关掉时，数字只代表【纯向量路】—— 必须喊出来，
                    //   否则「评测通过」会被误读成「线上那套配置也测过了」
                    System.out.println("★⚠️ 关键词路【已关闭】（hybrid.enabled=false 或 keyword-channel=off）"
                            + " ⇒ 本次量到的是【纯向量路】的数字，不代表默认配置；关键词路判据已跳过。");
                }

                // ★ 站 31：答案完整率（命中 top1 的那一块里，含不含该政策的原文首段）
                if (!answerTexts.isEmpty()) {
                    System.out.println("★ 答案完整率（命中 top1 的那块里，含不含该政策的原文首段）：");
                    for (String route : routes) {
                        int hits = stats.at1.get(route);
                        int full = stats.complete.get(route);
                        System.out.printf("  %-20s 完整 %2d/%2d（命中里的完整率 %s）%n", route, full, hits,
                                hits == 0 ? "-" : String.format("%.1f%%", 100.0 * full / hits));
                    }
                    // ★ 不完整的用例逐条列出来 —— 这是「切块代价」的具体落点
                    for (String route : routes) {
                        List<String> lines = stats.incomplete.get(route);
                        if (lines.isEmpty()) {
                            continue;
                        }
                        System.out.println("  ★[" + route + "] 命中但不含原文首段 " + lines.size() + " 条：");
                        lines.forEach(line -> System.out.println("    - " + line));
                    }
                } else {
                    System.out.println("★ 答案完整率：跳过（没读到语料目录 " + DEFAULT_CORPUS_DIR
                            + "，无法取政策原文）");
                }

                if (!nearMiss.isEmpty()) {
                    System.out.println("★ 逐条看近邻干扰（站 21 的 4 条：错的那条分数更高）：");
                    nearMiss.forEach(m -> System.out.println("  - " + m));
                }

                failures += check("混合路 Recall@1 低于基线（不许退化）",
                        stats.at1.get("hybrid"), PASS_RECALL_AT1_COUNT);
                // ⚠️ 关键词路【被显式关掉】时不适用这条判据 ——
                //   那条判据守的是「关键词路不许退步」，而关掉它之后就没有这条路可退。
                if (keywordChannel != null) {
                    failures += check("关键词路命中低于预注册判据（不许退步）",
                            stats.at1.get("keyword"), PASS_KEYWORD_COUNT);
                }
                failures += checkAtMost("向量路误召回不为 0", stats.falsePositive.get("vector"), PASS_FALSE_POSITIVE);
                failures += checkAtMost("关键词路误召回不为 0", stats.falsePositive.get("keyword"), PASS_FALSE_POSITIVE);
                failures += checkAtMost("混合路误召回不为 0", stats.falsePositive.get("hybrid"), PASS_FALSE_POSITIVE);
                failures += checkAtMost("池路误召回不为 0", stats.falsePositive.get("pool"), PASS_FALSE_POSITIVE);
                failures += checkAtMost("精排路误召回不为 0", stats.falsePositive.get("rerank"), PASS_FALSE_POSITIVE);
                // ★ 站 23 的预注册判据：精排路 Recall@1 ≥ 34/36（站 22 定下的下一站目标）
                //   ⚠️ 只在【精排真的开着】时才适用 —— 关掉时这一路等于池路，
                //   拿「站 23 的目标」去卡「关掉精排的组合」是自欺。
                if (rerankOn) {
                    failures += check("精排路 Recall@1 低于站 23 预注册目标",
                            stats.at1.get("rerank"), PASS_RERANK_RECALL_AT1_COUNT);
                    // ★ 站 33：@3/@5 的预注册判据（常量 = 0 ⇒ 尚未登记，本次跳过）
                    if (PASS_RECALL_AT3_COUNT > 0) {
                        failures += check("精排路 Recall@3 低于站 33 预注册判据",
                                stats.at3.get("rerank"), PASS_RECALL_AT3_COUNT);
                    }
                    if (PASS_RECALL_AT5_COUNT > 0) {
                        failures += check("精排路 Recall@5 低于站 33 预注册判据",
                                stats.at5.get("rerank"), PASS_RECALL_AT5_COUNT);
                    }
                } else {
                    System.out.println("★⚠️ 精排【已关闭】（rerank.enabled=false 或 provider=noop）"
                            + " ⇒ 精排路判据已跳过；本次量到的是「只放大候选池」的数字。");
                }
                // ★ 站 33：单调性断言（实现正确性门禁 ⇒ 不依赖实测值 ⇒ 不会抖）
                //   Recall@1 ≤ Recall@3 ≤ Recall@5 是【数学上必然】的：多给几条只会多命中，
                //   不会少命中 ⇒ 一旦不成立，是统计代码写错了，不是模型的问题。
                for (String route : routes) {
                    int at1 = stats.at1.get(route);
                    int at3 = stats.at3.get(route);
                    int at5 = stats.at5.get(route);
                    if (!(at1 <= at3 && at3 <= at5)) {
                        System.out.println("✗ 单调性被破坏：" + route + " R@1=" + at1
                                + " R@3=" + at3 + " R@5=" + at5 + "（应当 R@1 ≤ R@3 ≤ R@5）");
                        failures++;
                    }
                }
            }
        } catch (Exception e) {
            System.out.println("✗ 异常：" + e);
            e.printStackTrace();
            failures++;
        }
        System.out.println(failures == 0 ? "\n评测通过" : "\n评测失败 " + failures + " 项");
        System.exit(failures == 0 ? 0 : 1);
    }

    /**
     * ★ 站 33：<b>Recall@k 的判定</b> —— 期望的 docId 有没有出现在<b>前 k 条</b>里。
     *
     * <h3>为什么按 docId 而不是按块</h3>
     * <p>黄金集的 {@code expected} 指向<b>政策文档</b>（如 {@code kb-refund-arrival}），
     * 而一份政策可能被切成多块 ⇒ 「top3 里有一条是这份政策的第 2 块」也算命中。
     * 这与旧的 Recall@1 口径一致（top1 的 docId == expected）。</p>
     *
     * <h3>★ 与 Recall@1 的关系</h3>
     * <p>单调：{@code R@1 ≤ R@3 ≤ R@5} —— 多给几条只会多命中，不会少命中。
     * 这个不变式被当成<b>实现正确性门禁</b>（见 main 里的单调性断言）。</p>
     */
    static boolean hitAt(List<RagChunk> chunks, String expected, int k) {
        if (expected == null || expected.isBlank() || chunks == null) {
            return false;
        }
        int limit = Math.min(k, chunks.size());
        for (int i = 0; i < limit; i++) {
            if (expected.equals(chunks.get(i).docId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * ★ 站 33：记一次净变化（修好 / 退化都要记，只报一边是自我美化）。
     *
     * @param net   key → {修好数, 退化数}
     * @param key   形如 {@code "hybrid@3"}
     * @param before 变化前是否命中
     * @param after  变化后是否命中
     */
    private static void countNet(Map<String, int[]> net, String key, boolean before, boolean after) {
        int[] counter = net.computeIfAbsent(key, k -> new int[2]);
        if (!before && after) {
            counter[0]++;
        } else if (before && !after) {
            counter[1]++;
        }
    }

    /** ★ 站 33：打印一条路的三档 Recall + 误召回。 */
    private static void printRoute(Stats stats, String route, String label,
                                   int answerable, int noAnswerCases, boolean enabled) {
        if (!enabled) {
            System.out.printf("%-26s %-11s %-11s %-11s %-12s%n", label,
                    "（已关闭）", "-", "-", "-");
            return;
        }
        System.out.printf("%-26s %-11s %-11s %-11s %-12s%n", label,
                stats.at1.get(route) + "/" + answerable,
                stats.at3.get(route) + "/" + answerable,
                stats.at5.get(route) + "/" + answerable,
                stats.falsePositive.get(route) + "/" + noAnswerCases);
    }

    /** 判据检查：实际值不得低于门槛。 */
    private static int check(String label, int actual, int threshold) {
        if (actual < threshold) {
            System.out.println("✗ " + label + "：" + actual + " < " + threshold);
            return 1;
        }
        return 0;
    }

    /**
     * ★ 站 25：<b>上限判据</b>（误召回必须为 0）。
     *
     * <p>⚠️ 之前的 bug：误召回用的是 {@link #check}（下界判据）⇒
     * 「误召回 = 0」这条判据<b>从来没被真正执行过</b> ——
     * 实际值 1 不小于 0 ⇒ 门禁一直是绿的。
     * ⇒ 这类「必须等于/不超过」的条件要单独一个判据函数，
     * <b>不然门禁就是装饰品</b>。</p>
     */
    private static int checkAtMost(String label, int actual, int max) {
        if (actual > max) {
            System.out.println("✗ " + label + "：" + actual + " > " + max);
            return 1;
        }
        return 0;
    }

    private static String topOf(List<RagChunk> chunks) {
        return chunks.isEmpty() ? "" : chunks.get(0).docId();
    }

    /**
     * ★ 站 31：记一次「答案完整」。
     *
     * <p>条件：top1 命中的那条块，其正文<b>包含该政策原文首段</b>。
     * 只在<b>已经命中</b>的用例上统计 —— 没命中的用例不参与「完整率」，
     * 否则分母会被召回失败稀释（召回失败是另一条指标，不该在这里重复扣一次）。</p>
     */
    private static void countComplete(String route, List<RagChunk> chunks, String expected,
                                      Map<String, String> answerTexts, Map<String, Integer> complete,
                                      Map<String, List<String>> incomplete, Case testCase, String label) {
        if (answerTexts.isEmpty() || chunks.isEmpty()) {
            return;
        }
        String answer = answerTexts.get(expected);
        if (answer == null || answer.isBlank()) {
            return;
        }
        String text = chunks.get(0).text() == null ? "" : chunks.get(0).text();
        if (text.contains(answer)) {
            complete.merge(route, 1, Integer::sum);
            return;
        }
        String snippet = text.length() > 60 ? text.substring(0, 60).replace("\n", " ") : text.replace("\n", " ");
        incomplete.get(route).add(String.format("%s 「%s」期望=%s ⇒ 召回块开头：「%s」",
                testCase.id(), testCase.query(), expected, snippet));
    }

    /**
     * ★ 站 31：打印语料构成。
     *
     * <p>★ 为什么要看构成：语料里混进<b>上传文档</b>（doc-xxx，如用户上传的文档）
     * 会让「本该无答案」的用例硬凑出答案 ⇒ 误召回从 0 涨到 2/10，
     * 而报告里若只写「语料 72 条」，谁也看不出那 21 条是脏的。</p>
     */
    private static void printCorpusComposition(List<KnowledgePO> corpus) {
        int policies = 0;
        int others = 0;
        List<String> otherIds = new ArrayList<>();
        for (KnowledgePO po : corpus) {
            if (po.getDocId() != null && po.getDocId().startsWith("kb-")) {
                policies++;
            } else {
                others++;
                if (otherIds.size() < 10) {
                    otherIds.add(po.getDocId());
                }
            }
        }
        System.out.println("语料构成：政策行 " + policies + " 条（kb-*）"
                + "｜非政策行 " + others + " 条" + (others == 0 ? "" : "：" + otherIds));
        if (others > 0) {
            System.out.println("★⚠️ 语料里混进了非政策行（上传文档的块）—— 检索会被它们污染"
                    + "（误召回会变多），评测前应先清掉。");
        }
    }

    /**
     * ★ 站 31：读语料文件，取每条政策的「答案原文」（首个正文段）。
     *
     * <p>★ 文件结构：一级标题（标题）+ 空行 + 首个正文段（原文）+ 可选的 {@code ## } 小节。
     * 首个正文段就是这条政策的原文首段。</p>
     */
    private static Map<String, String> loadAnswerTexts(Path corpusDir) {
        Map<String, String> result = new LinkedHashMap<>();
        if (!Files.isDirectory(corpusDir)) {
            return result;
        }
        try (var stream = Files.walk(corpusDir)) {
            List<Path> files = stream.filter(p -> p.toString().endsWith(".md")).sorted().toList();
            for (Path file : files) {
                String docId = file.getFileName().toString().replaceAll("\\.md$", "");
                String text = Files.readString(file, StandardCharsets.UTF_8);
                String first = firstParagraph(text);
                if (first != null && !first.isBlank()) {
                    result.put(docId, first);
                }
            }
        } catch (Exception e) {
            System.out.println("★ 读语料目录失败（答案完整率将跳过）：" + e.getMessage());
        }
        return result;
    }

    /** markdown 文件里的首个正文段（跳过一级标题与空行）。 */
    private static String firstParagraph(String text) {
        String[] lines = text.split("\n");
        StringBuilder sb = new StringBuilder();
        boolean started = false;
        for (String line : lines) {
            String trimmed = line.strip();
            if (!started) {
                if (trimmed.startsWith("#")) {
                    continue;
                }
                if (trimmed.isEmpty()) {
                    continue;
                }
                started = true;
            }
            if (trimmed.isEmpty()) {
                break;
            }
            sb.append(trimmed);
        }
        return sb.toString().strip();
    }

    // ---------------------------------------------------------------- 读取

    /**
     * ★ 站 34：跑【相邻主题用例】（主题相邻、但库里没有这条规则）。
     *
     * <h3>量什么</h3>
     * <ul>
     *   <li>每条路「召回了东西」的用例数 ⇒ 闸门关时有多少条会被硬凑答案；</li>
     *   <li>闸门路比精排路少召回了多少条 ⇒ 闸门挡住了多少条（= 正确拦截数）。</li>
     * </ul>
     *
     * @return route → {召回了东西的用例数, 被闸门挡下的用例数}
     */
    private static Map<String, int[]> evaluateAdjacent(List<Case> cases, int evalTopK,
            PgVectorPolicySearch vectorSearch, KeywordChannel keywordChannel,
            PolicySearch hybrid, PolicySearch poolOnly, PolicySearch reranked, PolicySearch gated,
            List<String> details) {
        Map<String, int[]> result = new LinkedHashMap<>();
        for (String route : List.of("vector", "keyword", "hybrid", "pool", "rerank", "gate")) {
            result.put(route, new int[2]);
        }
        for (Case testCase : cases) {
            Map<String, List<RagChunk>> hits = new LinkedHashMap<>();
            hits.put("vector", vectorSearch.search(testCase.query(), evalTopK));
            hits.put("keyword", keywordChannel == null ? List.of()
                    : keywordChannel.search(testCase.query(), evalTopK));
            hits.put("hybrid", hybrid.search(testCase.query(), evalTopK));
            hits.put("pool", poolOnly.search(testCase.query(), evalTopK));
            hits.put("rerank", reranked.search(testCase.query(), evalTopK));
            hits.put("gate", gated.search(testCase.query(), evalTopK));
            for (Map.Entry<String, List<RagChunk>> entry : hits.entrySet()) {
                if (!entry.getValue().isEmpty()) {
                    result.get(entry.getKey())[0]++;
                }
            }
            List<RagChunk> before = hits.get("rerank");
            List<RagChunk> after = hits.get("gate");
            if (before.isEmpty()) {
                details.add(String.format("%-5s 「%s」检索层就没召回（绝对阈值 0.65 挡了）⇒ 闸门没机会上场",
                        testCase.id(), testCase.query()));
            } else if (after.isEmpty()) {
                result.get("gate")[1]++;
                details.add(String.format("%-5s 「%s」闸门关：召回 %d 条（top1=%s）⇒ 闸门开：整批丢弃 ✔",
                        testCase.id(), testCase.query(), before.size(), before.get(0).docId()));
            } else {
                details.add(String.format("%-5s 「%s」闸门关：召回 %d 条（top1=%s）⇒ 闸门开：仍放行（top1=%s）",
                        testCase.id(), testCase.query(), before.size(), before.get(0).docId(),
                        after.get(0).docId()));
            }
        }
        return result;
    }

    /**
     * ★ 站 33：<b>一条检索路的命中统计</b>（三档 Recall × 三种口径）。
     *
     * <h3>为什么收成一个类</h3>
     * <p>@1/@3/@5 各一套 map，再乘以「全量 / 调过集 / holdout」三种口径 ⇒ 9 个 map。
     * 散开写必然出现「@3 忘了记 holdout」这种<b>半边实现</b> ——
     * 而它不会报错，只会让报告少一半数字。
     * ⇒ 收成一个类，{@link #init(String)} 一次性建齐，{@link #record} 一次性记齐。</p>
     */
    private static final class Stats {
        /** Recall@1（站 21 起的旧口径）。 */
        final Map<String, Integer> at1 = new LinkedHashMap<>();
        final Map<String, Integer> at3 = new LinkedHashMap<>();
        final Map<String, Integer> at5 = new LinkedHashMap<>();
        /** 调过集与 holdout 各自的拆分（站 25 起的诚实口径）。 */
        final Map<String, Integer> at1Tuning = new LinkedHashMap<>();
        final Map<String, Integer> at3Tuning = new LinkedHashMap<>();
        final Map<String, Integer> at5Tuning = new LinkedHashMap<>();
        final Map<String, Integer> at1Holdout = new LinkedHashMap<>();
        final Map<String, Integer> at3Holdout = new LinkedHashMap<>();
        final Map<String, Integer> at5Holdout = new LinkedHashMap<>();
        /** 误召回（无答案用例却召回了东西）—— 门禁要求恒为 0。 */
        final Map<String, Integer> falsePositive = new LinkedHashMap<>();
        /**
         * ★ 站 33：<b>召回天花板</b> —— 答案在不在【召回预算(10)条】里。
         *
         * <p>只有原始向量路会用到（它按 {@code recallBudget=10} 取，与 topK 无关）：
         * R@5 = 95/98 而 R@10 = 98/98 ⇒ 说明「缺的不是条数，是召回本身」；
         * 反之若 R@10 也只有 95 ⇒ 召回预算调大也没用，得回去改切块/嵌入。</p>
         */
        final Map<String, Integer> at10 = new LinkedHashMap<>();
        /** 答案完整率（站 31：命中那块里含不含原文首段）。 */
        final Map<String, Integer> complete = new LinkedHashMap<>();
        final Map<String, List<String>> incomplete = new LinkedHashMap<>();

        void init(String route) {
            at1.put(route, 0);
            at3.put(route, 0);
            at5.put(route, 0);
            at1Tuning.put(route, 0);
            at3Tuning.put(route, 0);
            at5Tuning.put(route, 0);
            at1Holdout.put(route, 0);
            at3Holdout.put(route, 0);
            at5Holdout.put(route, 0);
            falsePositive.put(route, 0);
            at10.put(route, 0);
            complete.put(route, 0);
            incomplete.put(route, new ArrayList<>());
        }

        /** 记一次命中（@1/@3/@5 三档都记；完整率只在 @1 上量，因为它看的是 top1 那块）。 */
        void record(String route, List<RagChunk> chunks, String expected, Case testCase,
                    Map<String, String> answerTexts) {
            if (hitAt(chunks, expected, 1)) {
                at1.merge(route, 1, Integer::sum);
                if (testCase.holdout()) {
                    at1Holdout.merge(route, 1, Integer::sum);
                } else {
                    at1Tuning.merge(route, 1, Integer::sum);
                }
                countComplete(route, chunks, expected, answerTexts, complete, incomplete, testCase, route);
            }
            if (hitAt(chunks, expected, 3)) {
                at3.merge(route, 1, Integer::sum);
                if (testCase.holdout()) {
                    at3Holdout.merge(route, 1, Integer::sum);
                } else {
                    at3Tuning.merge(route, 1, Integer::sum);
                }
            }
            if (hitAt(chunks, expected, 5)) {
                at5.merge(route, 1, Integer::sum);
                if (testCase.holdout()) {
                    at5Holdout.merge(route, 1, Integer::sum);
                } else {
                    at5Tuning.merge(route, 1, Integer::sum);
                }
            }
            // ★ 站 33：天花板（答案在不在【召回预算 10 条】里）。
            //   只有原始向量路的列表能超过 5 条（它按 recallBudget 取，与 topK 无关），
            //   其余各路的 @10 恒等于 @5 —— 所以只打印原始向量路那一行。
            if (hitAt(chunks, expected, 10)) {
                at10.merge(route, 1, Integer::sum);
            }
        }

        /** 无答案用例：召回了东西就是误召回。 */
        void recordFalsePositive(Case testCase, String route, List<RagChunk> chunks) {
            if (chunks != null && !chunks.isEmpty()) {
                falsePositive.merge(route, 1, Integer::sum);
                System.out.println("  ✗ [" + route + "] " + testCase.id() + " 「" + testCase.query()
                        + "」→ 误召回 " + chunks.get(0).docId());
            }
        }
    }

    /** 黄金集里的一条用例。 */
    private record Case(String id, String query, List<String> expected, String note, boolean holdout) {
    }

    @SuppressWarnings("unchecked")
    private static List<Case> readGoldenSet(Path path) throws Exception {
        String text = Files.readString(path, StandardCharsets.UTF_8);
        Map<String, Object> root = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(text, Map.class);
        List<Map<String, Object>> raw = (List<Map<String, Object>>) root.get("cases");
        List<Case> cases = new ArrayList<>(raw.size());
        for (Map<String, Object> one : raw) {
            cases.add(new Case(
                    String.valueOf(one.get("id")),
                    String.valueOf(one.get("query")),
                    (List<String>) one.get("expected"),
                    one.get("note") == null ? "" : String.valueOf(one.get("note")),
                    Boolean.TRUE.equals(one.get("holdout"))));
        }
        return cases;
    }

    /**
     * 从 {@code application.yml} 读 {@code mvp.rag.*}（含 {@code mvp.rag.hybrid.*}）。
     *
     * <p>★ 为什么要读文件而不是写死：阈值写死在程序里就会和线上配置漂移，
     * 量出来的数字就不是「线上那个配置的数字」。</p>
     */
    private static Map<String, String> readRagSection(String ymlPath) throws Exception {
        Map<String, String> values = new LinkedHashMap<>();
        boolean inRag = false;
        int ragIndent = -1;
        String section = null;
        int sectionIndent = -1;
        for (String line : Files.readAllLines(Path.of(ymlPath), StandardCharsets.UTF_8)) {
            if (line.trim().isEmpty() || line.trim().startsWith("#")) {
                continue;
            }
            int indent = line.length() - line.stripLeading().length();
            String trimmed = line.trim();
            if (!inRag) {
                if (trimmed.startsWith("rag:")) {
                    inRag = true;
                    ragIndent = indent;
                }
                continue;
            }
            if (indent <= ragIndent) {
                break;   // 出了 rag: 块
            }
            int colon = trimmed.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = trimmed.substring(0, colon).trim();
            String value = resolvePlaceholder(trimmed.substring(colon + 1).trim());
            if (value.isEmpty()) {
                // ★ 空值 ⇒ 这是一个「块头」（子块，如 hybrid:）⇒ 它的子键按 "块名.键名" 记
                section = key;
                sectionIndent = indent;
                continue;
            }
            if (section != null && indent > sectionIndent) {
                values.put(section + "." + key, value);
            } else {
                section = null;
                values.put(key, value);
            }
        }
        // ★ 缺 key 直接失败：静默用默认值 ⇒ 可能量了一个【不是线上配置】的组合。
        for (String required : List.of("base-url", "model", "dimensions", "table",
                "score-threshold", "score-margin", "hybrid.keyword-channel", "hybrid.rrf-k",
                "hybrid.vector-weight", "hybrid.keyword-weight",
                // 站 23：精排参数也必须是线上那份
                "rerank.enabled", "rerank.provider", "rerank.base-url", "rerank.model",
                "rerank.candidate-limit", "rerank.min-score",
                "hybrid.keyword-min-score", "hybrid.keyword-min-grams")) {
            if (!values.containsKey(required) || values.get(required).isBlank()) {
                throw new IllegalStateException("application.yml 的 mvp.rag." + required
                        + " 缺失 —— 评测必须量【线上那套配置】，不能静默用默认值");
            }
        }
        return values;
    }

    /** 从解析出来的 {@code mvp.rag.*} 键值里取出 {@link RagProperties}。 */
    private static RagProperties ragPropertiesFrom(Map<String, String> values) {
        return new RagProperties(
                Boolean.parseBoolean(values.getOrDefault("enabled", "true")),
                values.get("base-url"),
                values.get("model"),
                Integer.parseInt(values.get("dimensions")),
                values.get("table"),
                Integer.parseInt(values.getOrDefault("top-k", "3")),
                Integer.parseInt(values.getOrDefault("recall-budget", "10")),
                Double.parseDouble(values.get("score-threshold")),
                Double.parseDouble(values.get("score-margin")),
                Integer.parseInt(values.getOrDefault("chunk-size", "300")),
                Integer.parseInt(values.getOrDefault("chunk-overlap", "50")),
                Boolean.parseBoolean(values.getOrDefault("hybrid.enabled", "true")),
                values.get("hybrid.keyword-channel"),
                Integer.parseInt(values.get("hybrid.rrf-k")),
                Double.parseDouble(values.get("hybrid.vector-weight")),
                Double.parseDouble(values.get("hybrid.keyword-weight")),
                Double.parseDouble(values.get("hybrid.keyword-min-score")),
                Integer.parseInt(values.get("hybrid.keyword-min-grams")),
                // ★ 站 32：注入预算（评测直接查向量表、不经过工具注入 ⇒ 取默认值即可）
                Integer.parseInt(values.getOrDefault("injection-max-chars", "800")));
    }

    /** 从解析出来的 {@code mvp.rag.*} 键值里取出 {@link RerankProperties}（站 23）。 */
    private static RerankProperties rerankPropertiesFrom(Map<String, String> values) {
        return new RerankProperties(
                Boolean.parseBoolean(values.getOrDefault("rerank.enabled", "true")),
                values.get("rerank.provider"),
                values.get("rerank.base-url"),
                values.get("rerank.model"),
                Integer.parseInt(values.getOrDefault("rerank.timeout-seconds", "5")),
                Integer.parseInt(values.get("rerank.candidate-limit")),
                Double.parseDouble(values.get("rerank.min-score")));
    }

    /**
     * 用环境变量覆盖阈值/参数（扫描实验用）。
     *
     * <p>变量名：{@code RAG_SCORE_THRESHOLD} / {@code RAG_SCORE_MARGIN} / {@code RAG_TOP_K} /
     * {@code RAG_RRF_K} / {@code RAG_HYBRID_ENABLED} / {@code RAG_VECTOR_WEIGHT} /
     * {@code RAG_KEYWORD_WEIGHT} / {@code RAG_KEYWORD_CHANNEL} / {@code RAG_KEYWORD_MIN_SCORE} /
 * {@code RAG_KEYWORD_MIN_GRAMS}。</p>
     */
    private static RagProperties withOverrides(RagProperties properties) {
        String threshold = System.getenv("RAG_SCORE_THRESHOLD");
        String margin = System.getenv("RAG_SCORE_MARGIN");
        String topK = System.getenv("RAG_TOP_K");
        String rrfK = System.getenv("RAG_RRF_K");
        String hybrid = System.getenv("RAG_HYBRID_ENABLED");
        String vectorWeight = System.getenv("RAG_VECTOR_WEIGHT");
        String keywordWeight = System.getenv("RAG_KEYWORD_WEIGHT");
        String keywordChannel = System.getenv("RAG_KEYWORD_CHANNEL");
        String keywordMinScore = System.getenv("RAG_KEYWORD_MIN_SCORE");
        String keywordMinGrams = System.getenv("RAG_KEYWORD_MIN_GRAMS");
        String recallBudget = System.getenv("RAG_RECALL_BUDGET");
        // ★ 站 33：向量表名可覆盖 —— 用来在【只含政策块】的临时表上跑「干净 v5 语料」，
        //   而不删用户库里的任何一行（上传文档的块照旧留在 cs_knowledge_vector 里）。
        String table = System.getenv("RAG_TABLE");
        return new RagProperties(
                properties.enabled(),
                properties.baseUrl(),
                properties.model(),
                properties.dimensions(),
                table == null ? properties.table() : table,
                topK == null ? properties.topK() : Integer.parseInt(topK),
                // ★ 站 27：召回预算也可 env 覆盖（扫描用）
                recallBudget == null ? properties.recallBudget() : Integer.parseInt(recallBudget),
                threshold == null ? properties.scoreThreshold() : Double.parseDouble(threshold),
                margin == null ? properties.scoreMargin() : Double.parseDouble(margin),
                properties.chunkSize(),
                properties.chunkOverlap(),
                hybrid == null ? properties.hybridEnabled() : Boolean.parseBoolean(hybrid),
                keywordChannel == null ? properties.keywordChannel() : keywordChannel,
                rrfK == null ? properties.rrfK() : Integer.parseInt(rrfK),
                vectorWeight == null ? properties.vectorWeight() : Double.parseDouble(vectorWeight),
                keywordWeight == null ? properties.keywordWeight() : Double.parseDouble(keywordWeight),
                keywordMinScore == null ? properties.keywordMinScore() : Double.parseDouble(keywordMinScore),
                keywordMinGrams == null ? properties.keywordMinGrams() : Integer.parseInt(keywordMinGrams),
                properties.injectionMaxChars());
    }

    /**
     * 用环境变量覆盖精排参数（站 23 的扫描实验用）。
     *
     * <p>变量名：{@code RAG_RERANK_ENABLED} / {@code RAG_RERANK_PROVIDER} /
     * {@code RAG_RERANK_MIN_SCORE} / {@code RAG_RERANK_CANDIDATE_LIMIT} /
     * {@code RAG_RERANK_MODEL} / {@code RAG_RERANK_BASE_URL} / {@code RAG_RECALL_BUDGET}。</p>
     */
    private static RerankProperties withRerankOverrides(RerankProperties properties) {
        String enabled = System.getenv("RAG_RERANK_ENABLED");
        String provider = System.getenv("RAG_RERANK_PROVIDER");
        String minScore = System.getenv("RAG_RERANK_MIN_SCORE");
        String candidateLimit = System.getenv("RAG_RERANK_CANDIDATE_LIMIT");
        // ★ 站 26：精排模型与地址也可覆盖 —— 用它做【不同精排模型的对照实验】
        String model = System.getenv("RAG_RERANK_MODEL");
        String baseUrl = System.getenv("RAG_RERANK_BASE_URL");
        return new RerankProperties(
                enabled == null ? properties.enabled() : Boolean.parseBoolean(enabled),
                provider == null ? properties.provider() : provider,
                baseUrl == null ? properties.baseUrl() : baseUrl,
                model == null ? properties.model() : model,
                properties.timeoutSeconds(),
                candidateLimit == null ? properties.candidateLimit() : Integer.parseInt(candidateLimit),
                minScore == null ? properties.minScore() : Double.parseDouble(minScore));
    }

    /**
     * 解析 yml 里的占位符：{@code ${VAR:默认值}} 取默认值，{@code ${VAR}} 取空。
     *
     * <p>★ 默认值本身可能带冒号（如 {@code ${VAR:bge-m3:latest}}）⇒ 分隔符是【第一个】冒号。</p>
     */
    private static String resolvePlaceholder(String raw) {
        String value = raw.trim();
        if (!value.startsWith("${") || !value.endsWith("}")) {
            return value;
        }
        String inner = value.substring(2, value.length() - 1);
        int separator = inner.indexOf(':');
        return separator < 0 ? "" : inner.substring(separator + 1).trim();
    }

    /** 黄金集的版本号（语料版本 —— 阈值是量在它上面的）。 */
    @SuppressWarnings("unchecked")
    private static String goldenSetVersion(Path path) throws Exception {
        Map<String, Object> root = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(Files.readString(path, StandardCharsets.UTF_8), Map.class);
        return String.valueOf(root.getOrDefault("version", "?"));
    }

    /**
     * 语料（供关键词路用；与生产的 {@code cs_knowledge} 同结构）。
     *
     * @param policyOnly 只留政策（{@code doc_id like 'kb-%'}）⇒ 把用户上传文档的块排除掉。
     *                   ★ 站 33：向量侧用 {@code RAG_TABLE} 指向一份只含政策块的临时表，
     *                   关键词侧用本开关 ⇒ 两边口径一致，且【不动用户数据】。
     */
    private static List<KnowledgePO> loadCorpus(String url, String user, String password,
                                                 boolean policyOnly) {
        List<KnowledgePO> corpus = new ArrayList<>();
        // ★ 站 31：必须【按 id 升序】读 —— 与生产的 KnowledgeService#listAll 同一口径。
        //   【实测，2026-12-09】不排序时，同一份语料两次跑出 49 与 50（差 1 条）：
        //   关键词路有并列分时，top1 取决于**行的物理顺序**，
        //   而重灌语料会重排行 ⇒ 评测数字会自己抖 ⇒ 门禁会被随机顶红。
        //   生产的 listAll 本来就 orderByAsc(id)（它自己的 javadoc 也这么写），
        //   只有评测这条路径漏了 ⇒ 这里补上，两边口径一致。
        String sql = "select doc_id, title, content from cs_knowledge"
                + (policyOnly ? " where doc_id like 'kb-%'" : "") + " order by id";
        try (Connection conn = DriverManager.getConnection(url, user, password);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                KnowledgePO po = new KnowledgePO();
                po.setDocId(rs.getString(1));
                po.setTitle(rs.getString(2));
                po.setContent(rs.getString(3));
                corpus.add(po);
            }
        } catch (Exception e) {
            System.out.println("读语料失败：" + e);
        }
        return corpus;
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
