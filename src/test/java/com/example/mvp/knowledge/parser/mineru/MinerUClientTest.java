package com.example.mvp.knowledge.parser.mineru;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>MinerU 四步链路</b>的契约用例（本地假服务，不联网、不调云端）。
 *
 * <h3>为什么用 JDK 自带的 {@code com.sun.net.httpserver}</h3>
 * <p>不引新依赖（WireMock / MockWebServer 都要加 jar），而 JDK 21 自带一个够用的 HTTP 服务端，
 * 正好能把「申请链接 → PUT 上传 → 轮询 → 下载 zip」四步连同<b>请求头</b>一起验掉。</p>
 */
class MinerUClientTest {

    private HttpServer server;
    private String baseUrl;

    /** 最近一次请求的头（小写键）。 */
    private final Map<String, String> lastHeaders = new HashMap<>();
    /** 最近一次请求的体。 */
    private String lastBody = "";
    /** 最近一次请求的方法。 */
    private String lastMethod = "";

    /** 假服务返回的业务码与 msg（用来测 {@code code != 0}）。 */
    private String businessCode = "0";
    private String businessMsg = "ok";

    private final byte[] zipBytes = new byte[]{0x50, 0x4B, 0x03, 0x04, 0x00};

    @BeforeEach
    void startFakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        // ① 申请上传链接
        server.createContext("/api/v4/file-urls/batch", exchange -> {
            capture(exchange);
            respond(exchange, 200, "{\"code\":" + businessCode + ",\"msg\":\"" + businessMsg + "\","
                    + "\"data\":{\"batch_id\":\"batch-1\",\"file_urls\":[\"" + baseUrl + "/upload\"]}}");
        });
        // ② 预签名 PUT 上传
        server.createContext("/upload", exchange -> {
            capture(exchange);
            respond(exchange, 200, "");
        });
        // ③ 轮询任务状态
        server.createContext("/api/v4/extract-results/batch/batch-1", exchange -> {
            capture(exchange);
            respond(exchange, 200, "{\"code\":0,\"data\":{\"extract_result\":[{"
                    + "\"state\":\"done\",\"full_zip_url\":\"" + baseUrl + "/result.zip\",\"err_msg\":\"\"}]}}");
        });
        // ④ 下载结果 zip
        server.createContext("/result.zip", exchange -> {
            capture(exchange);
            byte[] body = zipBytes;
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });

        server.start();
    }

    @AfterEach
    void stopFakeServer() {
        server.stop(0);
    }

    private void capture(HttpExchange exchange) throws IOException {
        lastHeaders.clear();
        exchange.getRequestHeaders().forEach((key, values) -> lastHeaders.put(
                key.toLowerCase(Locale.ROOT), values.isEmpty() ? "" : values.get(0)));
        lastMethod = exchange.getRequestMethod();
        lastBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private MinerUProperties properties(String apiKey) {
        MinerUProperties properties = new MinerUProperties();
        properties.setApiUrl(baseUrl + "/api/v4");
        properties.setApiKey(apiKey);
        properties.setPollIntervalSeconds(1);
        properties.setTimeoutSeconds(10);
        return properties;
    }

    @Test
    @DisplayName("站30-22：四步链路走通（申请链接 → PUT → 轮询 → 下载 zip）")
    void fullFlow() {
        MinerUClient client = new MinerUClient(properties("test-key"));

        BatchUploadTicket ticket = client.requestUpload(
                new BatchSubmitRequest("policy.pdf", "doc-1", false, true, true, "ch"));
        assertEquals("batch-1", ticket.batchId());
        assertTrue(ticket.uploadUrl().endsWith("/upload"));
        assertEquals("POST", lastMethod);
        assertEquals("Bearer test-key", lastHeaders.get("authorization"));
        assertTrue(lastBody.contains("\"enable_formula\""), lastBody);
        assertTrue(lastBody.contains("\"enable_table\""), lastBody);
        assertTrue(lastBody.contains("\"language\":\"ch\""), lastBody);
        assertTrue(lastBody.contains("\"name\":\"policy.pdf\""), lastBody);

        client.uploadFile(ticket.uploadUrl(), "PDF-BYTES".getBytes(StandardCharsets.UTF_8));
        assertEquals("PUT", lastMethod);

        MinerUStatus status = client.queryResult(ticket.batchId());
        assertTrue(status.completed());
        assertTrue(status.zipUrl().endsWith("/result.zip"));

        byte[] downloaded = client.downloadZip(status.zipUrl());
        assertArrayEquals(zipBytes, downloaded);
    }

    @Test
    @DisplayName("站30-23：★ 预签名 PUT 不带 Content-Type、不带 Authorization")
    void uploadUsesNoContentTypeNoAuthorization() {
        MinerUClient client = new MinerUClient(properties("test-key"));
        BatchUploadTicket ticket = client.requestUpload(
                new BatchSubmitRequest("policy.pdf", "doc-1", false, true, true, "ch"));

        client.uploadFile(ticket.uploadUrl(), "PDF-BYTES".getBytes(StandardCharsets.UTF_8));

        assertFalse(lastHeaders.containsKey("content-type"),
                "预签名 PUT 不能带 Content-Type：" + lastHeaders);
        assertFalse(lastHeaders.containsKey("authorization"),
                "预签名 PUT 不能带 Authorization：" + lastHeaders);
    }

    @Test
    @DisplayName("站30-24：缺 API Key ⇒ 抛清晰异常（提示去配环境变量）")
    void missingApiKeyFailsLoudly() {
        MinerUClient client = new MinerUClient(properties(null));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> client.requestUpload(
                new BatchSubmitRequest("policy.pdf", "doc-1", false, true, true, "ch")));

        assertTrue(error.getMessage().contains("MVP_MINERU_API_KEY"), error.getMessage());
    }

    @Test
    @DisplayName("站30-25：业务码 code != 0 ⇒ 抛异常（带 msg）")
    void businessErrorCodeFails() {
        businessCode = "401";
        businessMsg = "invalid token";
        MinerUClient client = new MinerUClient(properties("test-key"));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> client.requestUpload(
                new BatchSubmitRequest("policy.pdf", "doc-1", false, true, true, "ch")));

        assertTrue(error.getMessage().contains("401"), error.getMessage());
        assertTrue(error.getMessage().contains("invalid token"), error.getMessage());
    }

    @Test
    @DisplayName("站30-26：轮询时 extract_result 为空 ⇒ 视为还在跑（不是失败）")
    void emptyExtractResultMeansStillRunning() throws IOException {
        server.removeContext("/api/v4/extract-results/batch/batch-1");
        server.createContext("/api/v4/extract-results/batch/batch-1", exchange -> {
            capture(exchange);
            respond(exchange, 200, "{\"code\":0,\"data\":{\"extract_result\":[]}}");
        });
        MinerUClient client = new MinerUClient(properties("test-key"));

        MinerUStatus status = client.queryResult("batch-1");

        assertNotNull(status);
        assertFalse(status.completed());
        assertFalse(status.failed());
    }
}
