package com.example.mvp.app.diagnostics;

import io.agentscope.core.embedding.EmbeddingModel;
import io.agentscope.core.embedding.ollama.OllamaTextEmbedding;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.knowledge.SimpleKnowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import io.agentscope.core.rag.model.RetrieveConfig;
import io.agentscope.core.rag.store.PgVectorStore;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 19 真机验证程序（<b>不是单元测试</b>）——
 * 验证【框架自带的 {@code PgVectorStore}】能不能在本站的向量表上真的写入与召回。
 *
 * <h3>为什么必须先做这一步（而不是直接往上搭层）</h3>
 * <p>框架的 {@code PgVectorStore} 的建表语句是 {@code CREATE TABLE IF NOT EXISTS} ——
 * <b>表已存在时它不会改结构</b>。而它写的列是
 * {@code id / embedding / doc_id / chunk_id / content / payload}，
 * 与站 10 建的本项目表（{@code collection_name / metadata}）<b>对不上</b>。
 * 若不先冒烟测，错误会等到「第一次入库」才炸，而那时上层已经写完了。</p>
 *
 * <h3>它验什么</h3>
 * <ol>
 *   <li>框架的 store 能连上本机 PG 并对上这张表（列名/维度/索引）；</li>
 *   <li>写入 ⇒ 幂等 upsert（ON CONFLICT DO UPDATE）；</li>
 *   <li>召回 ⇒ 「退款多久到账」应把退款政策排到第一，
 *       且<b>分数要能区分开</b>（相关的高、无关的低）——
 *       分不开就说明向量是随机/未归一化，那不叫检索。</li>
 * </ol>
 *
 * <p><b>怎么跑</b>（与 {@link RedisRealCheck} 同一套姿势）：
 * <pre>
 *   # 1) 起 PG 与 Ollama（本地嵌入模型 bge-m3 必须已经拉好，不要重下）
 *   docker start mvp-postgres
 *   ollama serve
 *
 *   # 2) 编译 + 生成运行时 classpath
 *   mvn -B clean compile
 *   mvn -B dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt -Dmdep.includeScope=runtime
 *
 *   # 3) 运行
 *   java -cp "target/classes;$(cat target/cp-run.txt)" com.example.mvp.app.diagnostics.PgVectorStoreRealCheck
 * </pre>
 * 环境变量：{@code PG_URL} / {@code PG_USER} / {@code PG_PASSWORD} /
 * {@code OLLAMA_BASE_URL} / {@code EMBED_MODEL} / {@code EMBED_DIM}。
 * 全部检查通过时退出码 0，失败时 1。
 */
public final class PgVectorStoreRealCheck {

    private PgVectorStoreRealCheck() {
    }

    /** 站 14 的四条真实政策（与 cs_knowledge 的种子一致）。 */
    private static final List<String[]> POLICIES = List.of(
            new String[]{"POL-REFUND", "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。"
                    + "银行卡到账时间可能再延迟 1-2 个工作日。"},
            new String[]{"POL-RETURN", "商品签收后 7 天内且不影响二次销售，可申请无理由退货。"
                    + "定制类商品不支持无理由退货。"},
            new String[]{"POL-LOGISTICS", "订单包含运费险时，退货运费由平台承担。"
                    + "已投保但未使用的运费险，在订单完成后 7 天内可申请退款。"},
            new String[]{"POL-EXCHANGE", "商品存在质量问题的，签收后 15 天内可申请换货。"
                    + "换出商品需为同型号同规格，非质量问题换货需用户承担运费。"});

    public static void main(String[] args) {
        String pgUrl = env("PG_URL", "jdbc:postgresql://127.0.0.1:5432/customer_service");
        String pgUser = env("PG_USER", "postgres");
        String pgPassword = env("PG_PASSWORD", "123456");
        String ollama = env("OLLAMA_BASE_URL", "http://127.0.0.1:11434");
        String model = env("EMBED_MODEL", "bge-m3:latest");
        int dim = Integer.parseInt(env("EMBED_DIM", "1024"));

        int failures = 0;
        try (PgVectorStore store = PgVectorStore.builder()
                .jdbcUrl(pgUrl)
                .username(pgUser)
                .password(pgPassword)
                .tableName("cs_knowledge_vector")
                .dimensions(dim)
                .distanceType(PgVectorStore.DistanceType.COSINE)
                .build()) {

            System.out.println("store 就绪：table=" + store.getTableName()
                    + " dimensions=" + store.getDimensions()
                    + " distanceType=" + store.getDistanceType());

            EmbeddingModel embedding = OllamaTextEmbedding.builder()
                    .baseUrl(ollama)
                    .modelName(model)
                    .dimensions(dim)
                    .build();
            System.out.println("embedding 就绪：model=" + embedding.getModelName()
                    + " dimensions=" + embedding.getDimensions());

            Knowledge knowledge = SimpleKnowledge.builder()
                    .embeddingModel(embedding)
                    .embeddingStore(store)
                    .build();

            // ── ① 写入（框架的 store 是 upsert，重复写不会产生重复行）──────────
            java.util.List<Document> documents = new java.util.ArrayList<>();
            for (String[] policy : POLICIES) {
                DocumentMetadata metadata = DocumentMetadata.builder()
                        .content(TextBlock.builder().text(policy[1]).build())
                        .docId(policy[0])
                        .chunkId("c0")
                        .payload(Map.of("category", policy[0].toLowerCase()))
                        .build();
                Document document = new Document(metadata);
                document.setEmbedding(embedding.embed(metadata.getContent()).block());
                documents.add(document);
            }
            knowledge.addDocuments(documents).block();
            System.out.println("写入完成：" + documents.size() + " 个分块");

            // ── ② 幂等：再写一次，行数不该翻倍 ────────────────────────────
            knowledge.addDocuments(documents).block();
            long rows = countRows(pgUrl, pgUser, pgPassword);
            System.out.println("重复写入后表内行数 = " + rows);
            if (rows != POLICIES.size()) {
                System.out.println("✗ 幂等检查失败：期望 " + POLICIES.size() + " 行，实际 " + rows);
                failures++;
            }

            // ── ③ 召回：相关问题 ────────────────────────────────────────
            List<Document> hits = knowledge.retrieve("退款的钱多久能到账",
                    RetrieveConfig.builder().limit(3).build()).block();
            if (hits == null || hits.isEmpty()) {
                System.out.println("✗ 召回为空 —— 检索链路没通");
                failures++;
            } else {
                System.out.println("「退款的钱多久能到账」召回结果：");
                for (Document hit : hits) {
                    System.out.printf("  score=%.4f  %s  %s%n",
                            hit.getScore() == null ? -1 : hit.getScore(),
                            hit.getMetadata().getDocId(),
                            snippet(hit.getMetadata().getContentText()));
                }
                String top = hits.get(0).getMetadata().getDocId();
                if (!"POL-REFUND".equals(top)) {
                    System.out.println("✗ 首位应当是退款政策，实际 " + top);
                    failures++;
                }
                double topScore = hits.get(0).getScore() == null ? -1 : hits.get(0).getScore();
                double lastScore = hits.get(hits.size() - 1).getScore() == null ? -1
                        : hits.get(hits.size() - 1).getScore();
                if (topScore - lastScore < 0.05) {
                    System.out.println("✗ 分数区分度不足（" + topScore + " vs " + lastScore
                            + "）—— 向量没起作用");
                    failures++;
                }
            }

            // ── ④ 召回：无关问题（必须被阈值挡住）────────────────────────
            // 【实测】框架的 SimpleKnowledge.retrieve 内部有一道
            //   「score < RetrieveConfig.getScoreThreshold() ⇒ 丢弃」的过滤 ⇒
            //   无关问题【一条都不该召回】。这正是「没命中」那条路，
            //   也是「模型拿不到检索结果时会不会乱编」这个问题的前提。
            RetrieveConfig defaultConfig = RetrieveConfig.builder().build();
            System.out.println("框架默认相似度阈值 = " + defaultConfig.getScoreThreshold());
            List<Document> weak = knowledge.retrieve("今天天气怎么样",
                    RetrieveConfig.builder().limit(3).build()).block();
            if (weak == null || weak.isEmpty()) {
                System.out.println("「今天天气怎么样」召回 0 条 —— 被相似度阈值挡住了 ✓");
            } else {
                double score = weak.get(0).getScore() == null ? -1 : weak.get(0).getScore();
                System.out.println("「今天天气怎么样」最高分 = " + score + "（召回 " + weak.size() + " 条）");
                if (score > 0.8) {
                    System.out.println("✗ 无关问题的相似度过高（" + score + "）—— 语义没区分开");
                    failures++;
                }
            }
        } catch (Exception e) {
            System.out.println("✗ 异常：" + e);
            e.printStackTrace();
            failures++;
        }

        System.out.println(failures == 0 ? "\n全部检查通过" : "\n失败 " + failures + " 项");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** 查表内行数（用 JDBC 直连，避免为一个计数再加依赖）。 */
    private static long countRows(String url, String user, String password) {
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection(url, user, password);
             java.sql.Statement st = conn.createStatement();
             java.sql.ResultSet rs = st.executeQuery("select count(*) from cs_knowledge_vector")) {
            return rs.next() ? rs.getLong(1) : -1;
        } catch (Exception e) {
            System.out.println("查行数失败：" + e);
            return -1;
        }
    }

    private static String snippet(String text) {
        String one = text == null ? "" : text.replace('\n', ' ');
        return one.length() <= 28 ? one : one.substring(0, 28) + "…";
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
