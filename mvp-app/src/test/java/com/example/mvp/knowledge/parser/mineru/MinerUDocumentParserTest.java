package com.example.mvp.knowledge.parser.mineru;

import com.example.mvp.knowledge.block.BlockType;
import com.example.mvp.knowledge.parser.ParsedDocument;
import com.example.mvp.knowledge.parser.registry.ParseProfile;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>MinerU 文档解析器</b>的语义用例（本地假服务，不调云端）。
 *
 * <h3>最要紧的一条</h3>
 * <p>没有 API Key 时必须<b>明确失败</b>，<b>绝不允许退回 Tika</b> ——
 * 退回 Tika 会把 PDF 按视觉行碎成一片，「解析成功」但入库的是碎片，
 * 这比解析失败更难发现（失败会有人看见，碎片会一路走到知识库里）。</p>
 */
class MinerUDocumentParserTest {

    private static final String MARKDOWN = """
            # 政策标题

            正文一段。

            | 项目 | 期限 |
            | --- | --- |
            | 退款 | 3 天 |
            """;

    private HttpServer server;
    private String baseUrl;
    private byte[] zipBytes;

    @BeforeEach
    void startFakeServer() throws IOException {
        zipBytes = buildZip(MARKDOWN);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext("/api/v4/file-urls/batch", exchange -> respond(exchange, 200,
                "{\"code\":0,\"msg\":\"ok\",\"data\":{\"batch_id\":\"batch-1\",\"file_urls\":[\""
                        + baseUrl + "/upload\"]}}"));
        server.createContext("/upload", exchange -> respond(exchange, 200, ""));
        server.createContext("/api/v4/extract-results/batch/batch-1", exchange -> respond(exchange, 200,
                "{\"code\":0,\"data\":{\"extract_result\":[{\"state\":\"done\",\"full_zip_url\":\""
                        + baseUrl + "/result.zip\",\"err_msg\":\"\"}]}}"));
        server.createContext("/result.zip", exchange -> {
            exchange.sendResponseHeaders(200, zipBytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(zipBytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopFakeServer() {
        server.stop(0);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static byte[] buildZip(String markdown) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("policy.md"));
            zip.write(markdown.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    private MinerUProperties properties(String apiKey) {
        MinerUProperties properties = new MinerUProperties();
        properties.setApiUrl(baseUrl + "/api/v4");
        properties.setApiKey(apiKey);
        properties.setPollIntervalSeconds(1);
        properties.setTimeoutSeconds(10);
        return properties;
    }

    private MinerUDocumentParser parser(MinerUProperties properties, MinerUPollingExecutor polling) {
        MinerUClient client = new MinerUClient(properties);
        return new MinerUDocumentParser(client, polling, new MinerUResultUnpacker(), properties);
    }

    @Test
    @DisplayName("站30-30：★ 没有 API Key 且【关掉轻量模式】⇒ 明确报错（提示环境变量），不退回 Tika")
    void missingApiKeyFailsInsteadOfFallingBackToTika() {
        MinerUProperties properties = properties(null);
        // ★ 站 30：默认会改走 MinerU 官方的 Agent 轻量 API（免 Token、≤10MB/≤20页）——
        //   那仍然是 Markdown（不是 Tika 那种碎行解析）；关掉它才是"明确失败"。
        properties.setAgentApiEnabled(false);
        MinerUPollingExecutor polling = new MinerUPollingExecutor(new MinerUClient(properties), properties);
        try {
            MinerUDocumentParser parser = parser(properties, polling);

            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> parser.parseStructured("%PDF-1.4 fake".getBytes(StandardCharsets.UTF_8),
                            "application/pdf", Map.of("sourceFile", "policy.pdf")));

            assertTrue(error.getMessage().contains("MVP_MINERU_API_KEY"), error.getMessage());
            assertFalse(error.getMessage().contains("Tika"), "不该提 Tika 回退：" + error.getMessage());
        } finally {
            polling.shutdown();
        }
    }

    @Test
    @DisplayName("站30-31：认领 PDF / Word / PPT；★ 不认领 text/plain（那是 Markdown / Tika 的活）")
    void claimsLayoutMimeTypesOnly() {
        MinerUProperties properties = properties("test-key");
        MinerUPollingExecutor polling = new MinerUPollingExecutor(new MinerUClient(properties), properties);
        try {
            Set<String> claims = parser(properties, polling).supportedMimeTypes().get(ParseProfile.FAST);

            assertTrue(claims.contains("application/pdf"));
            assertTrue(claims.contains("application/msword"));
            assertTrue(claims.contains("application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
            assertTrue(claims.contains("application/vnd.ms-powerpoint"));
            assertTrue(claims.contains("application/vnd.openxmlformats-officedocument.presentationml.presentation"));

            assertFalse(claims.contains("text/plain"));
            assertFalse(claims.contains("text/html"));
        } finally {
            polling.shutdown();
        }
    }

    @Test
    @DisplayName("站30-32：端到端（假服务）⇒ 产出块，并在元信息里记 batchId / zipUrl")
    void endToEndProducesBlocks() {
        MinerUProperties properties = properties("test-key");
        MinerUPollingExecutor polling = new MinerUPollingExecutor(new MinerUClient(properties), properties);
        try {
            ParsedDocument parsed = parser(properties, polling).parseStructured(
                    "%PDF-1.4 fake".getBytes(StandardCharsets.UTF_8),
                    "application/pdf", Map.of("sourceFile", "policy.pdf"));

            assertEquals(3, parsed.blocks().size());
            assertEquals(BlockType.HEADING, parsed.blocks().get(0).type());
            assertEquals(BlockType.PARAGRAPH, parsed.blocks().get(1).type());
            assertEquals(BlockType.TABLE, parsed.blocks().get(2).type());

            assertEquals("batch-1", parsed.metadata().get(MinerUDocumentParser.META_BATCH_ID));
            assertTrue(String.valueOf(parsed.metadata().get(MinerUDocumentParser.META_ZIP_URL))
                    .endsWith("/result.zip"));
            assertEquals("mineru", parsed.metadata().get("parser"));
        } finally {
            polling.shutdown();
        }
    }
}
