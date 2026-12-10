package com.example.mvp.verify;

import com.example.mvp.config.RagProperties;
import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.service.BigramMatcher;
import com.example.mvp.service.rag.BigramKeywordChannel;
import com.example.mvp.config.RerankProperties;
import com.example.mvp.service.rag.HybridPolicySearch;
import com.example.mvp.service.rag.RerankedPolicySearch;
import com.example.mvp.service.rag.rerank.LlmRerankClient;
import com.example.mvp.service.rag.rerank.NoopRerankClient;
import com.example.mvp.service.rag.rerank.RerankClient;
import com.example.mvp.service.rag.KeywordChannel;
import com.example.mvp.service.rag.PgVectorPolicySearch;
import com.example.mvp.service.rag.PolicySearch;
import com.example.mvp.service.rag.RagChunk;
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
 *   java -cp "target/classes;$(cat target/cp-run.txt)" com.example.mvp.verify.RagEvalRealCheck
 * </pre>
 * 环境变量：{@code PG_URL} / {@code PG_USER} / {@code PG_PASSWORD} / {@code GOLDEN_SET} /
 * {@code RAG_YML} / {@code RAG_SCORE_THRESHOLD} / {@code RAG_SCORE_MARGIN} / {@code RAG_TOP_K} /
 * {@code RAG_RRF_K} / {@code RAG_HYBRID_ENABLED} / {@code RAG_VECTOR_WEIGHT} /
 * {@code RAG_KEYWORD_WEIGHT} / {@code RAG_EVAL_PER_CASE}（=true 时逐条打印各路的 top1）/
 * {@code RAG_EVAL_TUNING_ONLY}（=true 时只量调过集，holdout 用例整个不跑 —— 扫描阈值时必须开）。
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

            List<KnowledgePO> corpus = loadCorpus(pgUrl, pgUser, pgPassword);
            System.out.println("语料：" + corpus.size() + " 条政策");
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
                        rerankProperties.resolvedCandidateLimit(), rerankProperties.resolvedMinScore());

                Map<String, Integer> hit = new LinkedHashMap<>();
                Map<String, Integer> falsePositive = new LinkedHashMap<>();
                // ★ 站 31：「答案完整率」—— 命中的那一块里到底含不含该政策的原文首段。
                //   召回到正确的政策 ≠ 召回到包含答案的那一块（切块越碎越容易发生）。
                Map<String, Integer> complete = new LinkedHashMap<>();
                // ★ 站 31：命中的块里**不含**原文首段的用例（切块代价的证据）
                Map<String, List<String>> incomplete = new LinkedHashMap<>();
                // ★ 站 25：holdout 与调过集【分开记】—— 提示词是对着评测集调的，
                //   只有 holdout 那一半是没被调过的（诚实口径）
                Map<String, Integer> hitHoldout = new LinkedHashMap<>();
                Map<String, Integer> hitTuning = new LinkedHashMap<>();
                for (String route : List.of("vector", "keyword", "hybrid", "pool", "rerank")) {
                    hit.put(route, 0);
                    falsePositive.put(route, 0);
                    hitHoldout.put(route, 0);
                    hitTuning.put(route, 0);
                    complete.put(route, 0);
                    incomplete.put(route, new ArrayList<>());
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
                // ★ 精排相对混合路的净变化（站 23）
                int rerankFixed = 0;
                int rerankBroken = 0;
                List<String> perCase = new ArrayList<>();
                boolean perCaseDump = Boolean.parseBoolean(env("RAG_EVAL_PER_CASE", "false"));

                for (Case testCase : cases) {
                    // ★ 扫描模式下 holdout 用例【整个不跑】⇒ 扫描过程根本看不到它们
                    if (tuningOnly && testCase.holdout()) {
                        continue;
                    }
                    List<RagChunk> vector = vectorSearch.search(testCase.query(), properties.resolvedTopK());
                    List<RagChunk> keyword = keywordChannel == null ? List.of()
                            : keywordChannel.search(testCase.query(), properties.resolvedTopK());
                    List<RagChunk> hybridHits = hybrid.search(testCase.query(), properties.resolvedTopK());
                    // ★ 消融①：只把候选池放大（不精排）—— 用来把「池子变大」和「精排起作用」分开
                    List<RagChunk> poolHits = poolOnly.search(testCase.query(), properties.resolvedTopK());
                    // ★ 消融②：完整链路（融合 → 精排 → 闸门 → topK）
                    List<RagChunk> rerankHits = reranked.search(testCase.query(), properties.resolvedTopK());

                    if (testCase.expected().isEmpty()) {
                        noAnswerEvaluated++;
                        record(testCase, "vector", vector, falsePositive);
                        record(testCase, "keyword", keyword, falsePositive);
                        record(testCase, "hybrid", hybridHits, falsePositive);
                        record(testCase, "pool", poolHits, falsePositive);
                        record(testCase, "rerank", rerankHits, falsePositive);
                        continue;
                    }
                    answerable++;
                    String expected = testCase.expected().get(0);
                    Map<String, Integer> bucket = testCase.holdout() ? hitHoldout : hitTuning;
                    if (topOf(vector).equals(expected)) {
                        hit.merge("vector", 1, Integer::sum);
                        bucket.merge("vector", 1, Integer::sum);
                        countComplete("vector", vector, expected, answerTexts, complete, incomplete,
                                testCase, "vector");
                    }
                    if (topOf(keyword).equals(expected)) {
                        hit.merge("keyword", 1, Integer::sum);
                        bucket.merge("keyword", 1, Integer::sum);
                        countComplete("keyword", keyword, expected, answerTexts, complete, incomplete,
                                testCase, "keyword");
                    }
                    if (topOf(hybridHits).equals(expected)) {
                        hit.merge("hybrid", 1, Integer::sum);
                        bucket.merge("hybrid", 1, Integer::sum);
                        countComplete("hybrid", hybridHits, expected, answerTexts, complete, incomplete,
                                testCase, "hybrid");
                    }
                    if (topOf(poolHits).equals(expected)) {
                        hit.merge("pool", 1, Integer::sum);
                        bucket.merge("pool", 1, Integer::sum);
                        countComplete("pool", poolHits, expected, answerTexts, complete, incomplete,
                                testCase, "pool");
                    }
                    if (topOf(rerankHits).equals(expected)) {
                        hit.merge("rerank", 1, Integer::sum);
                        bucket.merge("rerank", 1, Integer::sum);
                        countComplete("rerank", rerankHits, expected, answerTexts, complete, incomplete,
                                testCase, "rerank");
                    }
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

                if (perCaseDump) {
                    System.out.println("★ 逐条（向量 / 关键词 / 混合 / 池 / 精排 五路的 top1）：");
                    perCase.forEach(line -> System.out.println(line));
                }

                // ★ 站 25：分母不许写死 —— 语料扩到 51 条后「不该召回」的用例数变了，
                //   写死的 "/4" 会让报告里的误召回比例【撒谎】（它一直在报 1/4，实际是 1/7）
                int noAnswerCases = noAnswerEvaluated;
                System.out.printf("%n%-24s %-12s %-12s%n", "路", "top1 命中", "不该召回误召");
                System.out.printf("%-24s %-12s %-12s%n", "向量路（裁剪后）",
                        hit.get("vector") + "/" + answerable,
                        falsePositive.get("vector") + "/" + noAnswerCases);
                System.out.printf("%-24s %-12s %-12s%n", "关键词路（IDF 2-gram）",
                        keywordChannel == null ? "（本组合已关闭）"
                                : hit.get("keyword") + "/" + answerable,
                        keywordChannel == null ? "-" : falsePositive.get("keyword") + "/" + noAnswerCases);
                System.out.printf("%-24s %-12s %-12s%n", "混合路（RRF 融合）",
                        hit.get("hybrid") + "/" + answerable,
                        falsePositive.get("hybrid") + "/" + noAnswerCases);
                System.out.printf("%-24s %-12s %-12s%n", "池路（只放大候选池）",
                        hit.get("pool") + "/" + answerable,
                        falsePositive.get("pool") + "/" + noAnswerCases);
                System.out.printf("%-24s %-12s %-12s%n", "★ 精排路（+LLM 精排）",
                        hit.get("rerank") + "/" + answerable,
                        falsePositive.get("rerank") + "/" + noAnswerCases);
                System.out.printf("★ 混合路相对向量路：修好 %d 条，退化 %d 条（净 %+d）%n",
                        hybridFixed, hybridBroken, hybridFixed - hybridBroken);
                System.out.printf("★ 精排路相对混合路：修好 %d 条，退化 %d 条（净 %+d）%n",
                        rerankFixed, rerankBroken, rerankFixed - rerankBroken);
                if (!tuningOnly && answerableHoldout > 0) {
                    // ★ 诚实口径：提示词是对着评测集调的 ⇒ 只有 holdout 那一半没被调过
                    System.out.printf("★ 拆分（调过集 %d 条 ｜ 没调过的 holdout %d 条）：%n",
                            answerable - answerableHoldout, answerableHoldout);
                    for (String route : List.of("vector", "keyword", "hybrid", "pool", "rerank")) {
                        System.out.printf("  %-20s 调过集 %2d/%2d　holdout %2d/%2d%n", route,
                                hitTuning.get(route), answerable - answerableHoldout,
                                hitHoldout.get(route), answerableHoldout);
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
                    for (String route : List.of("vector", "keyword", "hybrid", "pool", "rerank")) {
                        int hits = hit.get(route);
                        int full = complete.get(route);
                        System.out.printf("  %-20s 完整 %2d/%2d（命中里的完整率 %s）%n", route, full, hits,
                                hits == 0 ? "-" : String.format("%.1f%%", 100.0 * full / hits));
                    }
                    // ★ 不完整的用例逐条列出来 —— 这是「切块代价」的具体落点
                    for (String route : List.of("vector", "keyword", "hybrid", "pool", "rerank")) {
                        List<String> lines = incomplete.get(route);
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

                failures += check("混合路 Recall@1 低于基线（不许退化）", hit.get("hybrid"), PASS_RECALL_AT1_COUNT);
                // ⚠️ 关键词路【被显式关掉】时不适用这条判据 ——
                //   那条判据守的是「关键词路不许退步」，而关掉它之后就没有这条路可退。
                if (keywordChannel != null) {
                    failures += check("关键词路命中低于预注册判据（不许退步）",
                            hit.get("keyword"), PASS_KEYWORD_COUNT);
                }
                failures += checkAtMost("向量路误召回不为 0", falsePositive.get("vector"), PASS_FALSE_POSITIVE);
                failures += checkAtMost("关键词路误召回不为 0", falsePositive.get("keyword"), PASS_FALSE_POSITIVE);
                failures += checkAtMost("混合路误召回不为 0", falsePositive.get("hybrid"), PASS_FALSE_POSITIVE);
                failures += checkAtMost("池路误召回不为 0", falsePositive.get("pool"), PASS_FALSE_POSITIVE);
                failures += checkAtMost("精排路误召回不为 0", falsePositive.get("rerank"), PASS_FALSE_POSITIVE);
                // ★ 站 23 的预注册判据：精排路 Recall@1 ≥ 34/36（站 22 定下的下一站目标）
                //   ⚠️ 只在【精排真的开着】时才适用 —— 关掉时这一路等于池路，
                //   拿「站 23 的目标」去卡「关掉精排的组合」是自欺。
                if (rerankProperties.resolvedEnabled()
                        && !"noop".equalsIgnoreCase(rerankProperties.resolvedProvider())) {
                    failures += check("精排路 Recall@1 低于站 23 预注册目标",
                            hit.get("rerank"), PASS_RERANK_RECALL_AT1_COUNT);
                } else {
                    System.out.println("★⚠️ 精排【已关闭】（rerank.enabled=false 或 provider=noop）"
                            + " ⇒ 精排路判据已跳过；本次量到的是「只放大候选池」的数字。");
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

    /** 无答案用例：三路都不该召回。 */
    private static void record(Case testCase, String route, List<RagChunk> chunks,
                               Map<String, Integer> falsePositive) {
        if (!chunks.isEmpty()) {
            falsePositive.merge(route, 1, Integer::sum);
            System.out.println("  ✗ [" + route + "] " + testCase.id() + " 「" + testCase.query()
                    + "」→ 误召回 " + chunks.get(0).docId());
        }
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
        return new RagProperties(
                properties.enabled(),
                properties.baseUrl(),
                properties.model(),
                properties.dimensions(),
                properties.table(),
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

    /** 语料（供关键词路用；与生产的 {@code cs_knowledge} 同结构）。 */
    private static List<KnowledgePO> loadCorpus(String url, String user, String password) {
        List<KnowledgePO> corpus = new ArrayList<>();
        // ★ 站 31：必须【按 id 升序】读 —— 与生产的 KnowledgeService#listAll 同一口径。
        //   【实测，2026-12-09】不排序时，同一份语料两次跑出 49 与 50（差 1 条）：
        //   关键词路有并列分时，top1 取决于**行的物理顺序**，
        //   而重灌语料会重排行 ⇒ 评测数字会自己抖 ⇒ 门禁会被随机顶红。
        //   生产的 listAll 本来就 orderByAsc(id)（它自己的 javadoc 也这么写），
        //   只有评测这条路径漏了 ⇒ 这里补上，两边口径一致。
        try (Connection conn = DriverManager.getConnection(url, user, password);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "select doc_id, title, content from cs_knowledge order by id")) {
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
