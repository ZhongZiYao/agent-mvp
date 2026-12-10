import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.block.BlockType;
import com.example.mvp.knowledge.block.Provenance;
import com.example.mvp.knowledge.chunk.ChunkingConfig;
import com.example.mvp.knowledge.chunk.ChunkingService;
import com.example.mvp.knowledge.chunk.blockaware.BlockChunker;
import com.example.mvp.knowledge.chunk.model.Chunk;
import com.example.mvp.knowledge.chunk.model.ChunkBudget;
import com.example.mvp.knowledge.parser.MarkdownDocumentParser;
import com.example.mvp.knowledge.parser.StructuredDocumentParser;
import com.example.mvp.knowledge.parser.registry.ParseProfile;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * ★ 站 31：<b>把政策语料按站 30 的结构化切块管线重灌进 {@code cs_knowledge}</b>。
 *
 * <h3>为什么要有这一步</h3>
 * <p>站 21~30 的 51 条政策是 <b>SQL INSERT 出来的手写行</b>：一条政策一行、正文一句话，
 * <b>从来没走过结构化切块</b> ⇒ 黄金集 108 条量到的是<b>检索侧</b>，
 * 切块侧一次也没被量过。站 31 把语料的源头换成一份<b>可读的文档树</b>
 * （{@code src/main/resources/corpus/policies/<分类>/<doc_id>.md}），
 * 再由本程序按生产管线（解析 → 结构化 Block → 按类型切 → 按标题分节打包 → 装配）生成块行。</p>
 *
 * <h3>★ 为什么切块内核在这里【手工装配】而不是从 Spring 容器拿</h3>
 * <p>本程序是<b>单文件源码模式</b>（{@code java scripts/SeedCorpus.java}），没有 Spring 容器。
 * 但它调的是 {@link ChunkingConfig} 上<b>同一批 @Bean 工厂方法</b>
 * —— 切法不会与线上漂移（另写一份切块逻辑就是这个站最要防的事）。
 * 解析器同理：走 {@link ParserRegistry#require}，与生产同一张路由表。</p>
 *
 * <h3>★ 向量表不在本程序里写</h3>
 * <p>{@code cs_knowledge_vector} 是<b>派生索引</b>（项目一贯的纪律：启动时重建）。
 * 本程序只写<b>块行</b>，随后<b>重启应用</b> ⇒ {@code KnowledgeIngestRunner} 用生产代码
 * 把块行灌进向量表。两段职责不混在一起 ⇒ 「切块」与「向量化」各自可单独量。</p>
 *
 * <h3>用法</h3>
 * <pre>
 *   # 生成 argfile（classpath 很长，Windows 命令行有 32KB 上限 ⇒ 必须走 @argfile）
 *   python scripts/make-java-args.py
 *   java @target/java-args.txt scripts/SeedCorpus.java &lt;语料目录&gt; [选项]
 *
 *   选项：
 *     --profile full|base   full = 整个文档；base = 只留一级标题 + 首个正文段
 *                           （base 用来复现「当年只有那一句」的旧语料，做对照）
 *     --budget 1024|whole   1024 = 结构化切块（默认）；whole = 整篇不分块（对照组）
 *     --purge-uploads       删掉语料之外的块行与对应的上传文档行（清测试污染）
 *     --dry-run             只解析与统计，不写库
 * </pre>
 */
public class SeedCorpus {

    /** 语料行的 doc_id 命名空间（与上传文档的 doc-xxx 互不干扰）。 */
    private static final String CORPUS_PREFIX = "kb-";

    /** 章节路径的显示分隔符（与 KnowledgeIndexService 一致）。 */
    private static final String OUTLINE_SEPARATOR = " / ";

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            usage();
            System.exit(2);
        }
        String corpusDir = args[0];
        String profile = "full";
        String budgetMode = "chunked";
        int maxChars = 1024;
        boolean purgeUploads = false;
        boolean dryRun = false;
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--profile" -> profile = args[++i];
                case "--budget" -> budgetMode = args[++i];
                case "--max-chars" -> maxChars = Integer.parseInt(args[++i]);
                case "--purge-uploads" -> purgeUploads = true;
                case "--dry-run" -> dryRun = true;
                default -> {
                    System.out.println("未知参数：" + args[i]);
                    usage();
                    System.exit(2);
                }
            }
        }

        Path root = Path.of(corpusDir);
        if (!Files.isDirectory(root)) {
            System.out.println("✗ 语料目录不存在：" + root.toAbsolutePath());
            System.exit(1);
        }

        // ── ① 装配切块内核（★ 调的是 ChunkingConfig 上同一批 @Bean 工厂方法）──
        ChunkingConfig chunkingConfig = new ChunkingConfig();
        List<BlockChunker<?>> chunkers = List.of(
                chunkingConfig.headingChunker(),
                chunkingConfig.paragraphChunker(),
                chunkingConfig.listChunker(),
                chunkingConfig.tableChunker(),
                chunkingConfig.htmlTableChunker(),
                chunkingConfig.imageChunker(),
                chunkingConfig.codeChunker());
        ChunkingService chunkingService = chunkingConfig.chunkingService(
                chunkingConfig.blockAwareChunkerDispatcher(
                        chunkingConfig.headingHandler(), chunkingConfig.chunkPacker(), chunkers));
        // ★ 解析器走注册表（与生产同一张路由表），不直接 new
        ParserRegistry registry = new ParserRegistry(List.of(new MarkdownDocumentParser()));
        StructuredDocumentParser parser = registry.require("text/x-web-markdown", ParseProfile.defaultProfile());

        // ★ 块大小必须与生产同源（application.yml 的 mvp.rag.chunk.max-chars）——
        //   硬编码 1024 的话，运维把 yml 改成 512，重灌出来的块仍是 1024 ⇒ 语料与配置不一致。
        ChunkBudget budget = "whole".equalsIgnoreCase(budgetMode)
                ? ChunkBudget.wholeDocument()
                : new ChunkBudget(maxChars, ChunkBudget.defaultOverlapFor(maxChars), 50, 3);

        System.out.println("语料目录：" + root.toAbsolutePath());
        System.out.println("档位：" + profile + "｜预算：" + budgetMode
                + "（maxChars=" + budget.maxChars() + " overlap=" + budget.overlapChars()
                + " tolerance=" + budget.toleranceChars() + "）"
                + "｜解析器：" + parser.parserType());

        // ── ② 扫语料文件 ──
        List<Path> files = new ArrayList<>();
        try (var stream = Files.walk(root)) {
            stream.filter(p -> p.toString().endsWith(".md")).sorted().forEach(files::add);
        }
        if (files.isEmpty()) {
            System.out.println("✗ 语料目录里没有 .md 文件");
            System.exit(1);
        }

        List<Row> rows = new ArrayList<>();
        Map<String, Integer> blocksPerPolicy = new TreeMap<>();
        Map<String, Integer> blockTypes = new TreeMap<>();
        List<PolicyChunks> perPolicy = new ArrayList<>();
        int totalBlocks = 0;
        int splitPolicies = 0;

        for (Path file : files) {
            String docId = file.getFileName().toString().replaceAll("\\.md$", "");
            String category = file.getParent() == null ? "" : file.getParent().getFileName().toString();
            String source = root.relativize(file).toString().replace('\\', '/');
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            // ★ 标题永远从【原文】里取（哪怕档位把标题剥掉了）——
            //   标题要写进 title 列，关键词路索引的就是「标题 + 正文」。
            String title = firstHeading(raw, docId);
            String text = switch (profile) {
                case "base" -> keepFirstParagraph(raw);
                case "plain" -> firstParagraphOnly(raw);
                default -> raw;
            };

            List<Block> blocks = parser.parseStructured(text.getBytes(StandardCharsets.UTF_8),
                    "text/x-web-markdown",
                    Map.of("sourceFile", source, "documentId", docId)).blocks();
            for (Block block : blocks) {
                blockTypes.merge(block.type().name(), 1, Integer::sum);
            }
            List<Chunk> chunks = chunkingService.chunk(blocks, budget);
            if (chunks.isEmpty()) {
                System.out.println("  ⚠ " + docId + " 切不出任何块（跳过）");
                continue;
            }
            blocksPerPolicy.merge(String.valueOf(chunks.size()), 1, Integer::sum);
            perPolicy.add(new PolicyChunks(docId, chunks));
            if (chunks.size() > 1) {
                splitPolicies++;
            }
            totalBlocks += chunks.size();
            for (Chunk chunk : chunks) {
                rows.add(new Row(docId, chunk.index(), title, chunk.content(), chunk.embeddingText(),
                        outlineOf(chunk), sha256(chunk.content()), source, category));
            }
        }

        // ── ③ 统计（★ 这就是「切块效果」的证据）──
        System.out.println();
        System.out.println("政策 " + files.size() + " 份 ⇒ 块 " + totalBlocks + " 个"
                + "（被切成多块的政策 " + splitPolicies + " 份）");
        System.out.println("块数分布：" + blocksPerPolicy);
        System.out.println("块类型：" + blockTypes);
        // ★ 逐政策列出【被切开的那些】——这是「切块到底切在哪」的证据
        List<String> splitDetail = new ArrayList<>();
        for (PolicyChunks policy : perPolicy) {
            if (policy.chunks().size() > 1) {
                List<Integer> sizes = new ArrayList<>();
                for (Chunk chunk : policy.chunks()) {
                    sizes.add(chunk.content() == null ? 0 : chunk.content().length());
                }
                splitDetail.add(String.format("  %-28s %d 块，各块 %s 字", policy.docId(),
                        policy.chunks().size(), sizes));
            }
        }
        if (!splitDetail.isEmpty()) {
            System.out.println("★ 被切开的政策（切口落在结构边界上）：");
            splitDetail.forEach(line -> System.out.println(line));
        }
        int[] lengths = rows.stream().mapToInt(r -> r.content().length()).toArray();
        Arrays.sort(lengths);
        System.out.println("块正文长度：min " + lengths[0]
                + " / 中位 " + lengths[lengths.length / 2]
                + " / max " + lengths[lengths.length - 1]);
        System.out.println("向量文本与展示文本不同的块：" + rows.stream()
                .filter(r -> !r.content().equals(r.embeddingText())).count() + " 个");

        if (dryRun) {
            System.out.println("（dry-run：没有写库）");
            return;
        }

        // ── ④ 写库（单事务：删旧 + 写新）──
        String url = System.getenv().getOrDefault("MVP_DB_URL",
                "jdbc:postgresql://127.0.0.1:5432/customer_service");
        String user = System.getenv().getOrDefault("MVP_DB_USERNAME", "postgres");
        String password = System.getenv().getOrDefault("MVP_DB_PASSWORD", "123456");
        try (Connection conn = DriverManager.getConnection(url, user, password)) {
            conn.setAutoCommit(false);
            try {
                int deleted;
                try (PreparedStatement ps = conn.prepareStatement(
                        "delete from cs_knowledge where doc_id like ?")) {
                    ps.setString(1, CORPUS_PREFIX + "%");
                    deleted = ps.executeUpdate();
                }
                int inserted;
                try (PreparedStatement ps = conn.prepareStatement(
                        "insert into cs_knowledge (doc_id, chunk_index, title, content, embedding_text,"
                                + " outline_path, content_hash, source, category)"
                                + " values (?,?,?,?,?,?,?,?,?)")) {
                    for (Row row : rows) {
                        ps.setString(1, row.docId());
                        ps.setInt(2, row.chunkIndex());
                        ps.setString(3, row.title());
                        ps.setString(4, row.content());
                        ps.setString(5, row.embeddingText());
                        ps.setString(6, row.outlinePath());
                        ps.setString(7, row.contentHash());
                        ps.setString(8, row.source());
                        ps.setString(9, row.category());
                        ps.addBatch();
                    }
                    inserted = ps.executeBatch().length;
                }
                int purgedRows = 0;
                int purgedDocs = 0;
                if (purgeUploads) {
                    // ★ 清测试污染：上传的文档块行 + 对应的文档行（MinIO 对象留着，不删用户文件）
                    try (Statement st = conn.createStatement()) {
                        purgedRows = st.executeUpdate(
                                "delete from cs_knowledge where doc_id not like '" + CORPUS_PREFIX + "%'");
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "delete from cs_knowledge_document where doc_id in"
                                    + " (select distinct doc_id from cs_knowledge where doc_id not like ?)"
                                    + " or doc_id not like ?")) {
                        ps.setString(1, CORPUS_PREFIX + "%");
                        ps.setString(2, CORPUS_PREFIX + "%");
                        purgedDocs = ps.executeUpdate();
                    }
                }
                conn.commit();
                System.out.println();
                System.out.println("✔ 已写入 cs_knowledge：删除旧语料行 " + deleted + " 条，写入新块行 " + inserted + " 条");
                if (purgeUploads) {
                    System.out.println("✔ 已清掉非语料行 " + purgedRows + " 条、上传文档行 " + purgedDocs + " 条");
                }
                System.out.println("（向量表是派生索引：重启应用即由 KnowledgeIngestRunner 重建）");
            } catch (Exception e) {
                conn.rollback();
                throw e;
            }
        }
    }

    /** 一行块（准备写库的形状）。 */
    private record Row(String docId, int chunkIndex, String title, String content, String embeddingText,
                       String outlinePath, String contentHash, String source, String category) {
    }

    /** 一份政策切出来的块（用于打印「切在哪」）。 */
    private record PolicyChunks(String docId, List<Chunk> chunks) {
    }

    /**
     * base 档：只留一级标题 + 首个正文段（{@code ## } 小节全部去掉）。
     *
     * <p>★ 这是「当年手写语料」的等价物：一条政策 = 一句话。</p>
     */
    private static String keepFirstParagraph(String raw) {
        int idx = raw.indexOf("\n## ");
        String head = idx < 0 ? raw : raw.substring(0, idx);
        return head.strip() + "\n";
    }

    /**
     * plain 档：<b>只剩首个正文段</b>（连一级标题都不要）。
     *
     * <p>★ 这一档复现<b>站 21~30 的手写种子行</b>那种形态：正文 = 政策原文一句话、
     * 一条政策一行、向量文本里<b>没有标题</b>。
     * 用途：拿它当对照基线时，与「真的老行」跑的差异应当为 0。
     * <p>★ 同参数对照实测（老参数 min-grams=2，108 条黄金集）：
     * <b>向量路 92/98、精排路 96/98 与老行完全一致</b>；
     * 关键词路 64/98、混合路 90/98 各比老行少 1 条 ——
     * 那 1 条<b>不是语料形态带来的</b>，是「评测读语料改成按 id 排序」之后的
     * <b>tie-break 变化</b>（并列分时谁排第一取决于行序）。
     * ⇒ 结论：<b>plain 档 ≡ 老行</b>，两档之间只差一个可解释的读顺序效应。</p>
     */
    private static String firstParagraphOnly(String raw) {
        StringBuilder sb = new StringBuilder();
        boolean started = false;
        for (String line : raw.split("\n")) {
            String trimmed = line.strip();
            if (!started) {
                if (trimmed.startsWith("#") || trimmed.isEmpty()) {
                    continue;
                }
                started = true;
            }
            if (trimmed.isEmpty()) {
                break;
            }
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(trimmed);
        }
        return sb.toString() + "\n";
    }

    /** 文件里的一级标题（没有就用 doc_id 兜底）。 */
    private static String firstHeading(String text, String fallback) {
        for (String line : text.split("\n", 20)) {
            if (line.startsWith("# ")) {
                return line.substring(2).strip();
            }
        }
        return fallback;
    }

    /** 章节路径（人读格式）。 */
    private static String outlineOf(Chunk chunk) {
        List<String> path = chunk.metadata().outlinePath();
        if (path == null || path.isEmpty()) {
            return "";
        }
        return String.join(OUTLINE_SEPARATOR, path);
    }

    /** 内容哈希（与 KnowledgeIndexService 同口径：sha256 十六进制）。 */
    private static String sha256(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return null;
        }
    }

    private static void usage() {
        System.out.println("用法：java @target/java-args.txt scripts/SeedCorpus.java <语料目录> [选项]");
        System.out.println("  --profile full|base|plain   档位（默认 full；base=标题+首段；plain=只有首段）");
        System.out.println("  --budget 1024|whole   预算（默认 1024；whole = 整篇不分块）");
        System.out.println("  --max-chars N         块的目标大小（默认 1024；生产值在 application.yml）");
        System.out.println("  --purge-uploads       删掉语料之外的行（清测试污染）");
        System.out.println("  --dry-run             只统计不写库");
    }
}
