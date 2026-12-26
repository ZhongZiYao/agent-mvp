package com.example.mvp.knowledge.corpus;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.block.Provenance;
import com.example.mvp.knowledge.chunk.ChunkingConfig;
import com.example.mvp.knowledge.chunk.ChunkingService;
import com.example.mvp.knowledge.chunk.blockaware.BlockChunker;
import com.example.mvp.knowledge.chunk.model.Chunk;
import com.example.mvp.knowledge.chunk.model.ChunkBudget;
import com.example.mvp.knowledge.parser.MarkdownDocumentParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.core.support.RepoPaths;

/**
 * ★ 站 31：<b>语料文档树与迁移文件的一致性</b>（回归护栏）。
 *
 * <h3>★ 这条护栏拦的是什么（真踩过）</h3>
 * <p>语料的源头是 {@code V4/V5} 两个迁移文件，而 V5 是 V4 的 v2 扩容 ——
 * 它<b>修正过</b>同一条政策（实测 {@code kb-exchange-freight}：
 * V4 里是「……承担。同一订单在 30 天内最多换货 2 次……」，
 * V5 里才改回「……承担，平台不代付；质量问题换货的运费另按对应规则处理。」）。
 * Flyway 的执行顺序是 V4 → V5、同一 {@code doc_id} 靠唯一键 upsert ⇒
 * <b>库里最终留的是 V5 的版本</b>。</p>
 * <p>⇒ 生成器若取 V4 的，语料就与库里真实存在的语料对不上
 * （实测就是这样：生成出来的首段与库里的不一致 ⇒ 「首段逐字保留」这条硬约束被破坏）。</p>
 *
 * <h3>★ 另一条硬约束</h3>
 * <p>每份语料文档的<b>首个正文段必须与迁移里的 content 逐字一致</b> ——
 * 黄金集 108 条按 doc_id 断言，改了正文就是改了考题。
 * 站 31 的补充小节只允许出现在首段<b>之后</b>（{@code ## } 小节）。</p>
 */
class CorpusConsistencyTest {

    /** 语料文档树（与 scripts/SeedCorpus.java 的默认目录一致）。 */
    private static final Path CORPUS_DIR = RepoPaths.at("mvp-app", "src", "main", "resources", "corpus", "policies");

    /** 迁移文件（按执行顺序，后面的覆盖前面的）。 */
    private static final List<Path> MIGRATIONS = List.of(
            // ★ 站 63：迁移文件搬到了 Flyway 的标准位置 / 归档目录
            RepoPaths.at("postgres", "migrations", "_folded_into_v1", "V4__knowledge_corpus_expansion.sql"),
            RepoPaths.at("postgres", "migrations", "_folded_into_v1", "V5__knowledge_corpus_expansion_v2.sql"));

    @Test
    @DisplayName("语料文档树：51 份，文件名 = doc_id，首段与迁移逐字一致（后一个迁移覆盖前一个）")
    void corpusMatchesMigrations() throws IOException {
        Map<String, Policy> expected = policiesFromMigrations();
        assertEquals(51, expected.size(), "迁移里应解析出 51 条政策");

        Map<String, Path> files = corpusFiles();
        assertEquals(expected.size(), files.size(),
                "语料文档数与迁移条数不一致（新增或删除政策都要同步迁移与语料）");

        for (Map.Entry<String, Policy> entry : expected.entrySet()) {
            String docId = entry.getKey();
            Policy policy = entry.getValue();
            Path file = files.get(docId);
            assertTrue(file != null, "语料里缺政策：" + docId);

            String text = Files.readString(file, StandardCharsets.UTF_8);
            String title = firstHeading(text);
            assertEquals(policy.title(), title,
                    "[" + docId + "] 标题与迁移不一致：" + title);

            String firstParagraph = firstParagraph(text);
            assertEquals(policy.content(), firstParagraph,
                    "[" + docId + "] 首段与迁移不一致 —— 黄金集按 doc_id 断言，改了正文就是改了考题");
        }
    }

    @Test
    @DisplayName("语料文档：目录名 = 分类，文件名 = doc_id，全是 LF")
    void corpusLayoutIsSelfDescribing() throws IOException {
        Map<String, Path> files = corpusFiles();
        assertFalse(files.isEmpty(), "语料目录为空");
        for (Map.Entry<String, Path> entry : files.entrySet()) {
            String docId = entry.getKey();
            Path file = entry.getValue();
            assertTrue(docId.startsWith("kb-"), "doc_id 必须是 kb-* 命名空间：" + docId);

            Path parent = file.getParent();
            assertTrue(parent != null && parent.getFileName() != null,
                    "语料必须放在 <分类>/ 目录下（分类是自描述的，不另建清单）：" + file);
            String category = parent.getFileName().toString();
            assertFalse(category.isBlank(), "分类目录名不能为空：" + file);

            String raw = Files.readString(file, StandardCharsets.UTF_8);
            assertFalse(raw.contains("\r"), "语料必须是 LF 行尾：" + file);
        }
    }

    @Test
    @DisplayName("切块管线：语料确实会被切开（不是每条政策都原样成一块）")
    void corpusActuallyGetsSplit() throws IOException {
        ChunkingService chunkingService = buildChunkingService();
        Map<String, Path> files = corpusFiles();

        int policies = 0;
        int split = 0;
        int chunks = 0;
        for (Map.Entry<String, Path> entry : files.entrySet()) {
            String docId = entry.getKey();
            String text = Files.readString(entry.getValue(), StandardCharsets.UTF_8);
            List<Block> blocks = new MarkdownDocumentParser().parseStructured(
                    text.getBytes(StandardCharsets.UTF_8), "text/x-web-markdown",
                    Map.of("sourceFile", docId, "documentId", docId)).blocks();
            List<Chunk> chunkList = chunkingService.chunk(blocks, ChunkBudget.defaults());
            assertFalse(chunkList.isEmpty(), "[" + docId + "] 切不出任何块");
            policies++;
            chunks += chunkList.size();
            if (chunkList.size() > 1) {
                split++;
            }
        }

        assertEquals(51, policies, "政策数应为 51");
        assertTrue(split >= 10,
                "只有 " + split + " 条政策被切成多块 —— 富文档的补充小节没了（站 31 的切块实验就无从谈起）");
        assertTrue(chunks > policies, "块数应多于政策数（否则根本没切）");
    }

    // ---------------------------------------------------------------- 工具

    /** 切块内核（与 scripts/SeedCorpus.java 用同一批工厂方法，避免两套切法）。 */
    private static ChunkingService buildChunkingService() {
        ChunkingConfig config = new ChunkingConfig();
        List<BlockChunker<?>> chunkers = List.of(
                config.headingChunker(), config.paragraphChunker(), config.listChunker(),
                config.tableChunker(), config.htmlTableChunker(), config.imageChunker(),
                config.codeChunker());
        return config.chunkingService(config.blockAwareChunkerDispatcher(
                config.headingHandler(), config.chunkPacker(), chunkers));
    }

    /** 语料目录 ⇒ doc_id ⇒ 文件路径。 */
    private static Map<String, Path> corpusFiles() throws IOException {
        Map<String, Path> files = new LinkedHashMap<>();
        if (!Files.isDirectory(CORPUS_DIR)) {
            return files;
        }
        try (Stream<Path> stream = Files.walk(CORPUS_DIR)) {
            for (Path path : stream.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                String docId = path.getFileName().toString().replaceAll("\\.md$", "");
                files.put(docId, path);
            }
        }
        return files;
    }

    /** 迁移文件 ⇒ doc_id ⇒ 政策（★ 后一个迁移覆盖前一个，与 Flyway 的 upsert 顺序一致）。 */
    private static Map<String, Policy> policiesFromMigrations() throws IOException {
        Map<String, Policy> policies = new LinkedHashMap<>();
        for (Path migration : MIGRATIONS) {
            for (Policy policy : parseTuples(Files.readString(migration, StandardCharsets.UTF_8))) {
                policies.put(policy.docId(), policy);
            }
        }
        return policies;
    }

    /** 扫出 SQL 里所有 ('kb-...', '标题', '正文', '来源', '分类') 五元组。 */
    private static List<Policy> parseTuples(String sql) {
        List<Policy> policies = new ArrayList<>();
        int index = 0;
        while (true) {
            int start = sql.indexOf("('kb-", index);
            if (start < 0) {
                break;
            }
            index = start + 1;
            List<String> values = new ArrayList<>();
            int pos = start + 1;
            while (values.size() < 5 && pos < sql.length()) {
                if (sql.charAt(pos) != '\'') {
                    pos++;
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                pos++;
                while (pos < sql.length()) {
                    char c = sql.charAt(pos);
                    if (c == '\'') {
                        if (pos + 1 < sql.length() && sql.charAt(pos + 1) == '\'') {
                            sb.append('\'');
                            pos += 2;
                            continue;
                        }
                        pos++;
                        break;
                    }
                    sb.append(c);
                    pos++;
                }
                values.add(sb.toString());
            }
            // ★ 必须恰好五个值后面紧跟右括号：迁移里还有 DELETE ... IN ('a', 'b') 这种两元组
            int probe = pos;
            while (probe < sql.length() && Character.isWhitespace(sql.charAt(probe))) {
                probe++;
            }
            if (values.size() == 5 && probe < sql.length() && sql.charAt(probe) == ')') {
                policies.add(new Policy(values.get(0), values.get(1), values.get(2)));
                index = probe;
            }
        }
        return policies;
    }

    /** 一级标题。 */
    private static String firstHeading(String text) {
        for (String line : text.split("\n", 20)) {
            if (line.startsWith("# ")) {
                return line.substring(2).strip();
            }
        }
        return "";
    }

    /** 首个正文段（跳过标题与空行）。 */
    private static String firstParagraph(String text) {
        StringBuilder sb = new StringBuilder();
        boolean started = false;
        for (String line : text.split("\n")) {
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
            sb.append(trimmed);
        }
        return sb.toString().strip();
    }

    /** 一条政策（只需要 doc_id / 标题 / 正文）。 */
    private record Policy(String docId, String title, String content) {
    }
}
