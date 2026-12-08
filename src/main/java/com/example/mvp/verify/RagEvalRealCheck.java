package com.example.mvp.verify;

import com.example.mvp.config.RagProperties;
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

    /** 判据：Recall@1 至少这么高（36 条有答案的用例里）。 */
    private static final double PASS_RECALL_AT1 = 0.80;
    /** 判据：Recall@3 至少这么高。 */
    private static final double PASS_RECALL_AT3 = 0.95;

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
            Map<String, String> corpus = loadCorpus(pgUrl, pgUser, pgPassword);
            System.out.println("语料：" + corpus.size() + " 条政策");

            List<Case> cases = readGoldenSet(Path.of(goldenPath));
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

                int answerable = 0;
                int hit1 = 0;
                int hit3 = 0;
                int rawHit3 = 0;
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
                    List<RagChunk> rawChunks = search.searchRaw(testCase.query(), 3);
                    List<RagChunk> chunks = search.search(testCase.query(), 3);
                    if (testCase.expected().isEmpty()) {
                        // ★ 关键词降级路也要查：向量路没召回还不够 ——
                        //   降级路（2-gram 近似匹配）若硬凑出一条，工具就会拿它当政策答。
                        List<String> keywordHits = keywordMatches(testCase.query(), corpus);
                        if (chunks.isEmpty() && keywordHits.isEmpty()) {
                            System.out.println("  ✓ " + testCase.id() + " 「" + testCase.query()
                                    + "」→ 向量路与降级路都没召回（正确）");
                        } else {
                            falsePositives++;
                            String detail = chunks.isEmpty()
                                    ? "降级路会硬凑 " + keywordHits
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
                }

                double recall1 = answerable == 0 ? 0 : (double) hit1 / answerable;
                double recall3 = answerable == 0 ? 0 : (double) hit3 / answerable;
                double rawRecall3 = answerable == 0 ? 0 : (double) rawHit3 / answerable;
                System.out.printf("%n【用户看到的那一份】Recall@1 = %.3f（%d/%d）%n"
                                + "【用户看到的那一份】命中在返回列表内 = %.3f（%d/%d）%n"
                                + "【向量检索原始 top-3】rawRecall@3 = %.3f（%d/%d）%n"
                                + "不该召回的误召回 = %d 条%n",
                        recall1, hit1, answerable, recall3, hit3, answerable,
                        rawRecall3, rawHit3, answerable, falsePositives);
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
                if (recall3 < PASS_RECALL_AT3) {
                    System.out.println("✗ Recall@3 低于判据 " + PASS_RECALL_AT3);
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
        return new RagProperties(
                Boolean.parseBoolean(values.getOrDefault("enabled", "true")),
                values.get("base-url"),
                values.get("model"),
                Integer.parseInt(values.getOrDefault("dimensions", "1024")),
                values.get("table"),
                Integer.parseInt(values.getOrDefault("top-k", "3")),
                Double.parseDouble(values.getOrDefault("score-threshold", "0.6")),
                Double.parseDouble(values.getOrDefault("score-margin", "0.10")),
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
     * ★ 关键词降级路的等价检查：问句的 2-gram 会不会命中某条政策。
     *
     * <p><b>为什么要有</b>：向量路没召回 ≠ 系统不会答 ——
     * 工具的降级路（{@code KnowledgeService#approximateByBigrams}）会<b>近似匹配</b>，
     * 它若硬凑出一条，工具就会拿它当政策答出去。
     * 这里复刻那段逻辑（中文整句在 {@code LIKE} 下必然匹配不上 ⇒ 降级路靠 2-gram 重合度）。</p>
     *
     * @return 命中的政策（标题）
     */
    private static List<String> keywordMatches(String query, Map<String, String> corpus) {
        String normalized = query.replaceAll("[\\s，。？！、,.?!]", "");
        Set<String> grams = new java.util.LinkedHashSet<>();
        for (int i = 0; i + 2 <= normalized.length(); i++) {
            grams.add(normalized.substring(i, i + 2));
        }
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, String> entry : corpus.entrySet()) {
            int hits2 = 0;
            for (String gram : grams) {
                if (entry.getValue().contains(gram)) {
                    hits2++;
                }
            }
            // ★ 与 KnowledgeService#approximateByBigrams 同一门槛（2 个 2-gram）
            if (hits2 >= 2) {
                hits.add(entry.getKey());
            }
        }
        return hits;
    }

    /** 语料（doc_id → 标题 + 正文）。 */
    private static Map<String, String> loadCorpus(String url, String user, String password) {
        Map<String, String> corpus = new LinkedHashMap<>();
        try (Connection conn = DriverManager.getConnection(url, user, password);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select doc_id, title || ' ' || content from cs_knowledge")) {
            while (rs.next()) {
                corpus.put(rs.getString(1), rs.getString(2));
            }
        } catch (Exception e) {
            System.out.println("读语料失败：" + e);
        }
        return corpus;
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
