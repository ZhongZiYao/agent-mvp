package com.example.mvp.knowledge.parser.mineru.tasks;

import com.example.mvp.knowledge.parser.ParsedDocument;
import com.example.mvp.knowledge.parser.mineru.MinerUProperties;
import com.example.mvp.knowledge.parser.mineru.MinerUResultUnpacker;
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
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>自建 MinerU（Tasks API）</b>的契约用例（本地假服务，不联网）。
 *
 * <p>★ 钉住官方 4.1.0 的形状（与 SaaS 的关键差异）：
 * 清单式 JSON 提交 → PUT → 任务/文件两级状态 → <b>每文件</b>一个 {@code result_url}
 * ⇒ <b>成功响应没有 code/msg 外层信封</b>。</p>
 */
class MinerUTasksDocumentParserTest {

    private HttpServer server;
    private String baseUrl;
    private final AtomicInteger polls = new AtomicInteger();
    /** 轮询时文件的状态序列（模拟「先 running 后 completed」）。 */
    private String[] pollStates = {"pending", "running", "completed"};
    /** 结果内容（zip 或 markdown）。 */
    private byte[] resultBytes = "# 售后政策\n\n退款到账需要 3 个工作日。".getBytes(StandardCharsets.UTF_8);
    /** ★ 回执里是否带 upload 对象（false = 哈希缓存命中，服务端已有这份字节）。 */
    private boolean receiptHasUpload = true;
    /** 记录 PUT 是否真的发生过。 */
    private final java.util.concurrent.atomic.AtomicBoolean uploaded =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** ★ 站 39：在第几次轮询之后打断客户端线程（-1 = 不打断）。 */
    private int interruptAfterPoll = -1;
    /** ★ 站 39：连续打断几次（每次轮询之后各一次）。 */
    private int interruptTimes = 1;
    /** ★ 站 39：被打断的客户端线程。 */
    private volatile Thread clientThread;

    @BeforeEach
    void startFakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        // ① POST /v1/tasks（清单）
        server.createContext("/v1/tasks", exchange -> {
            if (!"POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 405, "{\"error\":{\"code\":\"method_not_allowed\",\"message\":\"POST only\"}}");
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(body.contains("\"file_name\""), "清单要带 file_name：" + body);
            assertTrue(body.contains("\"bytes\""), "清单要带 bytes（服务端靠它开上传链接）：" + body);
            assertTrue(body.contains("\"tier\""), "清单要带 tier：" + body);
            String upload = receiptHasUpload
                    ? ",\"upload\":{\"url\":\"" + baseUrl + "/v1/tasks/job-1/uploads/f-1\","
                      + "\"headers\":{\"X-Storage-Checksum\":\"ignore-me\"},\"expires_at\":1800003600}"
                    : "";
            respond(exchange, 202, "{\"task_id\":\"job-1\",\"status\":\"waiting-file\",\"files\":[{"
                    + "\"file_id\":\"f-1\",\"file_name\":\"policy.pdf\",\"status\":\"waiting-file\""
                    + upload + "}]}");
        });
        // ② PUT 上传
        server.createContext("/v1/tasks/job-1/uploads/f-1", exchange -> {
            byte[] received = exchange.getRequestBody().readAllBytes();
            assertTrue(received.length > 0, "上传体不能为空");
            uploaded.set(true);
            respond(exchange, 200, "{\"task_id\":\"job-1\",\"file_id\":\"f-1\",\"status\":\"pending\"}");
        });
        // ③ GET /v1/tasks/{task_id}（轮询）
        server.createContext("/v1/tasks/job-1", exchange -> {
            if (!"GET".equals(exchange.getRequestMethod())) {
                // POST .../cancel 也落在这个 context
                respond(exchange, 200, "{\"task_id\":\"job-1\",\"status\":\"canceled\"}");
                return;
            }
            int index = Math.min(polls.getAndIncrement(), pollStates.length - 1);
            String state = pollStates[index];
            String resultUrl = "completed".equals(state)
                    ? ",\"result_url\":\"" + baseUrl + "/v1/files/f-1/content\""
                    : "";
            String error = "failed".equals(state)
                    ? ",\"error\":{\"code\":\"parse_failed\",\"message\":\"解析失败\"}"
                    : "";
            respond(exchange, 200, "{\"task_id\":\"job-1\",\"status\":\"" + state + "\","
                    + "\"progress\":{\"completed\":" + ("completed".equals(state) ? 1 : 0) + ",\"failed\":0,\"total\":1},"
                    + "\"files\":[{\"file_id\":\"f-1\",\"file_name\":\"policy.pdf\",\"status\":\"" + state + "\""
                    + resultUrl + error + "}]}");
            // ★ 站 39：轮询之后打断客户端线程（模拟「消费线程被 RocketMQ 取消」）
            if (index >= interruptAfterPoll && index < interruptAfterPoll + interruptTimes) {
                Thread target = clientThread;
                new Thread(() -> {
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    if (target != null) {
                        target.interrupt();
                    }
                }, "interruptor").start();
            }
        });
        // ④ 下载结果
        server.createContext("/v1/files/f-1/content", exchange -> {
            exchange.sendResponseHeaders(200, resultBytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(resultBytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void respond(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private MinerUProperties properties() {
        MinerUProperties properties = new MinerUProperties();
        properties.setSelfHosted(true);
        properties.setSelfHostedApiUrl(baseUrl);
        properties.setPollIntervalSeconds(1);
        properties.setTimeoutSeconds(20);
        properties.setTier("standard");
        return properties;
    }

    private MinerUTasksDocumentParser parser(MinerUProperties properties) {
        return new MinerUTasksDocumentParser(new MinerUTasksClient(properties),
                new MinerUResultUnpacker(), properties);
    }

    @Test
    @DisplayName("站30-40：★ 自建 Tasks API 四步跑通（清单 → PUT → 轮询 → 下载 → 块）")
    void tasksApiFlowProducesBlocks() {
        ParsedDocument parsed = parser(properties()).parseStructured(
                "%PDF-1.4 fake".getBytes(StandardCharsets.UTF_8), "application/pdf",
                Map.of("sourceFile", "policy.pdf"));

        assertFalse(parsed.blocks().isEmpty(), "应当切出块");
        String text = parsed.blocks().stream().map(b -> b.text()).reduce("", (a, b) -> a + b);
        assertTrue(text.contains("退款到账需要 3 个工作日"), "块内容应当来自解析结果：" + text);
        assertTrue(text.contains("售后政策"), "标题也要成块（章节路径的来源）：" + text);
        assertEquals("job-1", parsed.metadata().get(MinerUTasksDocumentParser.META_TASK_ID));
        assertEquals("mineru-self-hosted", parsed.metadata().get("parser"));
        assertTrue(polls.get() >= 2, "应当轮询了不止一次（pending → running → completed）");
    }

    @Test
    @DisplayName("站30-41：★ 文件状态 failed ⇒ 抛带错误码与原因的异常（不静默返回空块）")
    void failedFileSurfacesError() {
        pollStates = new String[]{"failed"};
        MinerUProperties properties = properties();
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> parser(properties).parseStructured("x".getBytes(StandardCharsets.UTF_8),
                        "application/pdf", Map.of("sourceFile", "a.pdf")));
        assertTrue(error.getMessage().contains("parse_failed"), "要带上错误码：" + error.getMessage());
        assertTrue(error.getMessage().contains("解析失败"), "要带上原因：" + error.getMessage());
    }

    @Test
    @DisplayName("站30-42：★ file_name 只传 basename（带目录会被官方拒 ⇒ 本地先截）")
    void fileNameIsReducedToBasename() {
        MinerUProperties properties = properties();
        ParsedDocument parsed = parser(properties).parseStructured(
                "x".getBytes(StandardCharsets.UTF_8), "application/pdf",
                Map.of("sourceFile", "C:\\tmp\\deep\\policy.pdf"));
        assertNotNull(parsed);
        assertEquals("policy.pdf", parsed.metadata().get("sourceFile"),
                "提交给 MinerU 的名字必须是 basename");
    }

    @Test
    @DisplayName("站30-44：★ 哈希缓存命中（回执没有 upload）⇒ 跳过 PUT 直接轮询，不能当成错误")
    void cacheHitSkipsUpload() {
        receiptHasUpload = false;
        ParsedDocument parsed = parser(properties()).parseStructured(
                "same-bytes".getBytes(StandardCharsets.UTF_8), "application/pdf",
                Map.of("sourceFile", "policy.pdf"));

        assertFalse(parsed.blocks().isEmpty(), "缓存命中也要切出块");
        assertFalse(uploaded.get(), "★ 回执没有 upload 地址时【不该】再 PUT（服务端已有这份字节）");
    }

    @Test
    @DisplayName("站30-43：★ 自建与 SaaS 是两条实现 —— 认领同一批 MIME（只能启用一条）")
    void claimsTheSameLayoutMimeTypes() {        assertEquals(
                new com.example.mvp.knowledge.parser.mineru.MinerUDocumentParser(
                        new com.example.mvp.knowledge.parser.mineru.MinerUClient(new MinerUProperties()),
                        new com.example.mvp.knowledge.parser.mineru.MinerUPollingExecutor(
                                new com.example.mvp.knowledge.parser.mineru.MinerUClient(new MinerUProperties()),
                                new MinerUProperties()),
                        new MinerUResultUnpacker(), new MinerUProperties())
                        .supportedMimeTypes().get(com.example.mvp.knowledge.parser.registry.ParseProfile.FAST),
                parser(properties()).supportedMimeTypes()
                        .get(com.example.mvp.knowledge.parser.registry.ParseProfile.FAST),
                "两条实现认领的 MIME 必须一致（否则注册表自检会红）");
    }

    /**
     * ★ 站 39：<b>轮询被中断不再判死</b>。
     *
     * <p>【实测】20 份批量上传里有 3 份报「轮询被中断」⇒ 文档被标 FAILED ⇒
     * 界面先闪一下「失败」，还白白多一次 MQ 重投（同一份文件再解析一遍）。
     * 根因：中断来自<b>消费线程被取消</b>（rebalance / 消费者重启），
     * 与远端那个 MinerU 任务无关 —— 远端还在跑、还在出结果。</p>
     */
    @Test
    @DisplayName("站39-07：★ 轮询期间被中断 ⇒ 继续等远端出结果（不把文档判成 FAILED）")
    void interruptDuringPollingDoesNotFailTheDocument() throws Exception {
        interruptAfterPoll = 0;
        java.util.concurrent.atomic.AtomicReference<ParsedDocument> parsedRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Throwable> errorRef =
                new java.util.concurrent.atomic.AtomicReference<>();

        Thread worker = new Thread(() -> {
            try {
                parsedRef.set(parser(properties()).parseStructured(
                        "x".getBytes(StandardCharsets.UTF_8), "application/pdf",
                        Map.of("sourceFile", "a.pdf")));
            } catch (Throwable t) {
                errorRef.set(t);
            }
        }, "client");
        clientThread = worker;
        worker.start();
        worker.join(30_000);

        assertNull(errorRef.get(), "★ 中断不该让解析失败：" + errorRef.get());
        assertNotNull(parsedRef.get(), "应当照常解析出块");
        assertTrue(polls.get() >= 2, "中断后应当继续轮询：" + polls.get());
    }

    @Test
    @DisplayName("站39-08：★ 连续两次中断 ⇒ 才认定线程真被取消了（不无限等）")
    void twoConsecutiveInterruptsGiveUp() throws Exception {
        interruptAfterPoll = 0;
        interruptTimes = 2;
        java.util.concurrent.atomic.AtomicReference<Throwable> errorRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                parser(properties()).parseStructured(
                        "x".getBytes(StandardCharsets.UTF_8), "application/pdf",
                        Map.of("sourceFile", "a.pdf"));
            } catch (Throwable t) {
                errorRef.set(t);
            }
        }, "client");
        clientThread = worker;
        worker.start();
        worker.join(30_000);

        Throwable error = errorRef.get();
        assertNotNull(error, "★ 连续两次中断 ⇒ 应当放弃（不能无限等远端）");
        assertTrue(error.getMessage().contains("轮询被中断"), "错误信息要说清是中断：" + error.getMessage());
    }
}
