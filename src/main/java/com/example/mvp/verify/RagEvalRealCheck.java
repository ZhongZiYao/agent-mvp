package com.example.mvp.verify;

import com.example.mvp.config.RagProperties;
import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.service.BigramMatcher;
import com.example.mvp.service.rag.PgVectorPolicySearch;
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
import java.util.Set;

/**
 * ★ 站 21 真机验证程序（<b>不是单元测试</b>）——
 * <b>RAG 检索评测</b>：拿黄金集跑一遍，报 Recall@1 / Recall@3 与「不该召回的有没有召回」。
 *
 * <h3>为什么要有它</h3>
 * <p>站 19 的两个阈值（0.6 / 相对 0.10）是<b>在 4 条政策上量出来的</b>。
 * 语料扩到 24 条之后，那些数字就失效了 ——
 * 而<b>「新阈值该是多少」不能靠感觉</b>，只能靠一份带标准答案的评测集量出来。
 * 这也是业界共识第 7 条：<b>没有评测集 ⇒ 改阈值、换模型都在盲调</b>
 * （而 ragent 那套成熟的工程链路里<b>同样没有评测集</b>）。</p>
 *
 * <h3>它量什么</h3>
 * <ul>
 *   <li><b>Recall@1</b>：排第一的正是标准答案的那条 ⇒ 命中；</li>
 *   <li><b>Recall@3</b>：标准答案在前 3 条里；</li>
 *   <li><b>不该召回的</b>（expected 为空）：召回条数必须为 0 ⇒
 *       「库里没有这条」要被识别成「没有」，而不是硬凑一条相近的。</li>
 * </ul>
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
 * {@code RAG_YML}（默认 {@code src/main/resources/application.yml}）。
 *
 * <p><b>⚠️ 阈值从 application.yml 里读</b>（{@code mvp.rag.*}）——
 * 写死在程序里就会和线上配置漂移，量出来的数字就不是「线上那个配置的数字」。</p>
 *
 * <p>通过时退出码 0，失败时 1（判据见 {@link #PASS_RECALL_AT1} 等常量）。</p>
 */
public final class RagEvalRealCheck {

    private RagEvalRealCheck() {
    }

    /**
     * 判据：Recall@1 至少这么高（36 条有答案的用例里）。
     *
     * <p>★ 钉在【基线】上而不是一个好看的整数：基线是 0.889（32/36），
     * 门槛定成 0.80 的话，下一站退到 0.85 仍然「通过」⇒ 门禁就白设了。</p>
     */
    private static final double PASS_RECALL_AT1 = 0.88;
    /** 判据：命中在返回列表内至少这么高（基线 1.000 ⇒ 允许退一条）。 */
    private static final double PASS_RECALL3 = 0.99;
    /** 判据：向量检索原始 top-3 的命中至少这么高（基线 1.000）。 */
    private static final double PASS_RAW_RECALL3 = 0.99;
    /** 判据：工具实际返回的第一条命中至少这么高（基线 = 与向量路一致）。 */
    private static final double PASS_TOOL_HIT1 = 0.88;

    public static void main(String[] args) {
        String pgUrl = env("PG_URL", "jdbc:postgresql://127.0.0.1:5432/customer_service");
        String pgUser = env("PG_USER", "postgres");
        String pgPassword = env("PG_PASSWORD", "123456");
        String goldenPath = env("GOLDEN_SET", "src/test/resources/rag/golden-set.json");
        String ymlPath = env("RAG_YML", "src/main/resources/application.yml");

        int failures = 0;
        try {
            RagProperties properties = readRagProperties(ymlPath);
            // ★ 允许用环境变量覆盖阈值 —— 「阈值扫描」实验要用它
            //   （改了 yml 还得重启应用才生效，做实验太慢）
            properties = withOverrides(properties);
            System.out.println("配置（来自 " + ymlPath + "）：model=" + properties.resolvedModel()
                    + " dimensions=" + properties.resolvedDimensions()
                    + " table=" + properties.resolvedTable()
                    + " scoreThreshold=" + properties.resolvedScoreThreshold()
                    + " scoreMargin=" + properties.resolvedScoreMargin());
            List<KnowledgePO> corpus = loadCorpus(pgUrl, pgUser, pgPassword);
            System.out.println("语料：" + corpus.size() + " 条政策");

            List<Case> cases = readGoldenSet(Path.of(goldenPath));
            System.out.println("黄金集版本 = " + goldenSetVersion(Path.of(goldenPath))
                    + "（★ 阈值是量在这个语料版本上的，扩语料必须重新量）");
            System.out.println("黄金集：" + cases.size() + " 条用例（"
                    + cases.stream().filter(c -> c.expected().isEmpty()).count() + " 条不该召回）");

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
                PgVectorPolicySearch search = new PgVectorPolicySearch(knowledge, properties);

                int topK = properties.resolvedTopK();
                int answerable = 0;
                int hit1 = 0;
                int hit3 = 0;
                int rawHit3 = 0;
                int keywordHit1 = 0;
                int toolHit1 = 0;
                int falsePositives = 0;
                List<String> misses = new ArrayList<>();
                List<String> nearMisses = new ArrayList<>();
                List<String> falseHits = new ArrayList<>();

                for (Case testCase : cases) {
                    // ★ 两个口径必须分开量：
                    //   rawChunks = 向量检索自己的 top-k（未经相对阈值裁剪）
                    //   chunks    = 裁剪后【用户真正看到】的那一份
                    //   混在一起量 ⇒ 指标会随 margin 变义（margin=0 时退化成 Recall@1），
                    //   调 margin 时读数就不可比了。
                    List<RagChunk> rawChunks = search.searchRaw(testCase.query(), topK);
                    List<RagChunk> chunks = search.search(testCase.query(), topK);
                    if (testCase.expected().isEmpty()) {
                        // ★ 关键词降级路也要查：向量路没召回还不够 ——
                        //   降级路（2-gram 近似匹配）若硬凑出一条，工具就会拿它当政策答。
                        List<BigramMatcher.Hit> keywordHits = keywordMatches(testCase.query(), corpus);
                        if (chunks.isEmpty() && keywordHits.isEmpty()) {
                            System.out.println("  ✓ " + testCase.id() + " 「" + testCase.query()
                                    + "」→ 向量路与降级路都没召回（正确）");
                        } else {
                            falsePositives++;
                            String detail = chunks.isEmpty()
                                    ? "降级路会硬凑 " + keywordHits.stream()
                                            .map(BigramMatcher.Hit::docId).toList()
                                    : "误召回 " + chunks.get(0).docId();
                            falseHits.add(testCase.id() + " 「" + testCase.query() + "」→ " + detail);
                            System.out.println("  ✗ " + testCase.id() + " 「" + testCase.query()
                                    + "」→ " + detail);
                        }
                        continue;
                    }
                    answerable++;
                    List<String> docIds = chunks.stream().map(RagChunk::docId).toList();
                    List<String> rawDocIds = rawChunks.stream().map(RagChunk::docId).toList();
                    String expected = testCase.expected().get(0);
                    boolean top1 = !docIds.isEmpty() && docIds.get(0).equals(expected);
                    if (top1) {
                        hit1++;
                    } else {
                        // ★ 近邻干扰：标准答案在列表里，但排在第一的不是它
                        //   （这正是「同域小语料 + 多个规则共用同一时间窗」造出来的）
                        String actual = docIds.isEmpty() ? "（空）" : docIds.get(0);
                        nearMisses.add(testCase.id() + " 「" + testCase.query() + "」→ 期望 " + expected
                                + "，实际第一 " + actual
                                + (chunks.isEmpty() ? "" : "（相似度 " + chunks.get(0).score() + "）")
                                + (testCase.note().isEmpty() ? "" : "｜" + testCase.note()));
                        System.out.println("  △ " + testCase.id() + " 「" + testCase.query()
                                + "」→ 期望 " + expected + "，实际第一 " + actual);
                    }
                    if (docIds.contains(expected)) {
                        hit3++;
                    } else {
                        misses.add(testCase.id() + " 「" + testCase.query() + "」→ 期望 "
                                + expected + "，实际 " + docIds);
                        System.out.println("  ✗ " + testCase.id() + " 「" + testCase.query()
                                + "」→ 期望 " + expected + "，实际 " + docIds);
                    }
                    if (rawDocIds.contains(expected)) {
                        rawHit3++;
                    }
                    // ★ 降级路（关键词近似匹配）的命中 —— 【实测】它从来没被量过：
                    //   而它恰恰是「向量服务挂掉时唯一还在的那条路」。
                    List<BigramMatcher.Hit> keywordHits = keywordMatches(testCase.query(), corpus);
                    boolean keywordTop1 = !keywordHits.isEmpty()
                            && keywordHits.get(0).docId().equals(expected);
                    if (keywordTop1) {
                        keywordHit1++;
                    }
                    // ★【工具实际返回】= 向量路非空就用它，空了才走关键词路 —— 这才是用户真正看到的
                    String toolTop1 = !docIds.isEmpty() ? docIds.get(0)
                            : (keywordHits.isEmpty() ? null : keywordHits.get(0).docId());
                    if (expected.equals(toolTop1)) {
                        toolHit1++;
                    }
                }

                double recall1 = answerable == 0 ? 0 : (double) hit1 / answerable;
                double recall3 = answerable == 0 ? 0 : (double) hit3 / answerable;
                double rawRecall3 = answerable == 0 ? 0 : (double) rawHit3 / answerable;
                System.out.printf("%n【向量路（裁剪后）】Recall@1 = %.3f（%d/%d）%n"
                                + "【向量路（裁剪后）】命中在返回列表内 = %.3f（%d/%d）%n"
                                + "【向量路（未裁剪）】rawRecall@top-k = %.3f（%d/%d）%n"
                                + "【降级路（关键词近似）】降级命中 = %.3f（%d/%d）%n"
                                + "★【工具实际返回（向量优先、空了才降级）】命中 = %.3f（%d/%d）%n"
                                + "不该召回的误召回 = %d 条%n",
                        recall1, hit1, answerable, recall3, hit3, answerable,
                        rawRecall3, rawHit3, answerable,
                        (double) keywordHit1 / answerable, keywordHit1, answerable,
                        (double) toolHit1 / answerable, toolHit1, answerable, falsePositives);
                if (!misses.isEmpty()) {
                    System.out.println("★ 完全没召回的用例（标准答案不在返回列表里）：");
                    misses.forEach(m -> System.out.println("  - " + m));
                }
                if (!nearMisses.isEmpty()) {
                    System.out.println("★ 近邻干扰（标准答案在列表里，但排在第一的不是它）：");
                    nearMisses.forEach(m -> System.out.println("  - " + m));
                }
                if (!falseHits.isEmpty()) {
                    System.out.println("误召回的用例：");
                    falseHits.forEach(m -> System.out.println("  - " + m));
                }
                if (recall1 < PASS_RECALL_AT1) {
                    System.out.println("✗ Recall@1 低于判据 " + PASS_RECALL_AT1);
                    failures++;
                }
                if (recall3 < PASS_RECALL3) {
                    System.out.println("✗ 命中在返回列表内 低于判据 " + PASS_RECALL3);
                    failures++;
                }
                if (rawRecall3 < PASS_RAW_RECALL3) {
                    System.out.println("✗ rawRecall@top-k 低于判据 " + PASS_RAW_RECALL3);
                    failures++;
                }
                double toolRecall = answerable == 0 ? 0 : (double) toolHit1 / answerable;
                if (toolRecall < PASS_TOOL_HIT1) {
                    System.out.println("✗ 工具实际返回的命中低于判据 " + PASS_TOOL_HIT1);
                    failures++;
                }
                if (falsePositives > 0) {
                    System.out.println("✗ 有 " + falsePositives + " 条不该召回的用例召回了内容");
                    failures++;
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

    // ---------------------------------------------------------------- 读取

    /** 黄金集里的一条用例。 */
    private record Case(String id, String query, List<String> expected, String note) {
    }

    /**
     * 用环境变量覆盖阈值（阈值扫描实验用）。
     *
     * <p>变量名：{@code RAG_SCORE_THRESHOLD} / {@code RAG_SCORE_MARGIN} / {@code RAG_TOP_K}。</p>
     */
    private static RagProperties withOverrides(RagProperties properties) {
        String threshold = System.getenv("RAG_SCORE_THRESHOLD");
        String margin = System.getenv("RAG_SCORE_MARGIN");
        String topK = System.getenv("RAG_TOP_K");
        return new RagProperties(
                properties.enabled(),
                properties.baseUrl(),
                properties.model(),
                properties.dimensions(),
                properties.table(),
                topK == null ? properties.topK() : Integer.parseInt(topK),
                threshold == null ? properties.scoreThreshold() : Double.parseDouble(threshold),
                margin == null ? properties.scoreMargin() : Double.parseDouble(margin),
                properties.chunkSize(),
                properties.chunkOverlap());
    }

    /** 读黄金集（极简 JSON 解析：只用 Jackson，项目里已有）。 */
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
                    one.get("note") == null ? "" : String.valueOf(one.get("note"))));
        }
        return cases;
    }

    /**
     * 从 {@code application.yml} 里读 {@code mvp.rag.*}。
     *
     * <p>★ 为什么要读文件而不是写死：阈值写死在程序里就会和线上配置漂移，
     * 量出来的数字就不是「线上那个配置的数字」。</p>
     */
    private static RagProperties readRagProperties(String ymlPath) throws Exception {
        Map<String, String> values = new LinkedHashMap<>();
        boolean inRag = false;
        int ragIndent = -1;
        for (String line : Files.readAllLines(Path.of(ymlPath), StandardCharsets.UTF_8)) {
            if (line.trim().isEmpty() || line.trim().startsWith("#")) {
                continue;
            }
            int indent = line.length() - line.stripLeading().length();
            String trimmed = line.trim();
            if (trimmed.startsWith("rag:")) {
                inRag = true;
                ragIndent = indent;
                continue;
            }
            if (!inRag) {
                continue;
            }
            if (indent <= ragIndent) {
                break;   // 出了 rag: 块
            }
            int colon = trimmed.indexOf(':');
            if (colon > 0) {
                values.put(trimmed.substring(0, colon).trim(),
                        resolvePlaceholder(trimmed.substring(colon + 1).trim()));
            }
        }
        // ★ 缺 key 直接失败：静默用默认值 ⇒ 可能量了一个【不是线上配置】的组合，
        //   而报告里的数字却看起来像线上的数字。
        for (String required : List.of("base-url", "model", "dimensions", "table",
                "score-threshold", "score-margin")) {
            if (!values.containsKey(required) || values.get(required).isBlank()) {
                throw new IllegalStateException("application.yml 的 mvp.rag." + required
                        + " 缺失 —— 评测必须量【线上那套配置】，不能静默用默认值");
            }
        }
        return new RagProperties(
                Boolean.parseBoolean(values.getOrDefault("enabled", "true")),
                values.get("base-url"),
                values.get("model"),
                Integer.parseInt(values.get("dimensions")),
                values.get("table"),
                Integer.parseInt(values.getOrDefault("top-k", "3")),
                Double.parseDouble(values.get("score-threshold")),
                Double.parseDouble(values.get("score-margin")),
                Integer.parseInt(values.getOrDefault("chunk-size", "300")),
                Integer.parseInt(values.getOrDefault("chunk-overlap", "50")));
    }

    /**
     * 解析 yml 里的占位符：{@code ${VAR:默认值}} 取默认值，{@code ${VAR}} 取空。
     *
     * <p>★ 为什么不能直接拿字面量：yml 里写的是 {@code ${MVP_RAG_DIMENSIONS:1024}}，
     * 不解析就会 {@code NumberFormatException}。</p>
     */
    private static String resolvePlaceholder(String raw) {
        String value = raw.trim();
        if (!value.startsWith("${") || !value.endsWith("}")) {
            return value;
        }
        String inner = value.substring(2, value.length() - 1);
        // ★ 分隔符是【第一个】冒号：默认值本身可能带冒号（如 ${VAR:bge-m3:latest}）
        int separator = inner.indexOf(':');
        return separator < 0 ? "" : inner.substring(separator + 1).trim();
    }

    /**
     * ★ 关键词降级路的等价检查 —— <b>直接调生产的那份代码</b>
     * （{@link com.example.mvp.service.BigramMatcher}）。
     *
     * <p><b>为什么必须调生产代码而不是在这里复刻一遍</b>：
     * 复刻 ⇒ 评测里的门槛与生产里的门槛可能悄悄分叉，
     * 而「误召回 = 0」这个结论就不可信了（生产跑的是另一份逻辑）。</p>
     *
     * @return 命中的政策（doc_id + 得分）
     */
    private static List<BigramMatcher.Hit> keywordMatches(String query, List<KnowledgePO> corpus) {
        return BigramMatcher.matchWithScores(query, corpus, null, 5);
    }

    /** 语料（doc_id → 标题 + 正文）—— 供降级路匹配器使用。 */
    private static List<KnowledgePO> loadCorpus(String url, String user, String password) {
        List<KnowledgePO> corpus = new ArrayList<>();
        try (Connection conn = DriverManager.getConnection(url, user, password);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select doc_id, title, content from cs_knowledge")) {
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

    /** 黄金集的版本号（语料版本 —— 阈值是量在它上面的）。 */
    @SuppressWarnings("unchecked")
    private static String goldenSetVersion(Path path) throws Exception {
        Map<String, Object> root = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(Files.readString(path, StandardCharsets.UTF_8), Map.class);
        return String.valueOf(root.getOrDefault("version", "?"));
    }

    /** 语料条数。 */
    private static int countCorpus(String url, String user, String password) {
        try (Connection conn = DriverManager.getConnection(url, user, password);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select count(*) from cs_knowledge")) {
            return rs.next() ? rs.getInt(1) : -1;
        } catch (Exception e) {
            System.out.println("查语料条数失败：" + e);
            return -1;
        }
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
