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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>MinerU Agent 轻量 API</b>（免 Token）+ <b>同 bucket 兜底下载</b>的契约用例。
 *
 * <p>★ 为什么要这条通路：MinerU 官方有两套接口 —— 精准解析 API（要 Token，ragent 用的那套）
 * 与 Agent 轻量 API（免登录、≤10MB / ≤20页 / 只出 Markdown）。
 * 没有 Token 时走轻量 API，<b>拿回来的仍是 Markdown ⇒ 照样切得出结构化的块</b>，
 * 而不是退回 Tika 那种"按视觉行碎成一片"的解析。</p>
 *
 * <p>★ 同 bucket 兜底：结果地址在 CDN 域名上、上传地址在 bucket 域名上，
 * 两者指向同一个 bucket、路径一致 ⇒ CDN 连不上时换 host 即可取到同一个对象。</p>
 */
class MinerUAgentApiTest {

    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startFakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        // ① 申请上传地址（轻量 API：单文件、免 Token）
        server.createContext("/api/v1/agent/parse/file", exchange -> {
            respond(exchange, 200, "{\"code\":0,\"msg\":\"ok\",\"data\":{"
                    + "\"task_id\":\"task-1\",\"file_url\":\"" + baseUrl + "/upload\"}}");
        });
        // ② PUT 上传
        server.createContext("/upload", exchange -> respond(exchange, 200, ""));
        // ③ 轮询
        server.createContext("/api/v1/agent/parse/task-1", exchange ->
                respond(exchange, 200, "{\"code\":0,\"data\":{\"task_id\":\"task-1\","
                        + "\"state\":\"done\",\"markdown_url\":\"" + baseUrl + "/full.md\"}}"));
        // ④ 下载 Markdown
        server.createContext("/full.md", exchange -> {
            byte[] body = "# 标题\n\n正文一段。".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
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
        properties.setApiUrl(baseUrl + "/api/v4");
        properties.setAgentApiUrl(baseUrl + "/api/v1/agent");
        properties.setApiKey("");
        properties.setPollIntervalSeconds(1);
        properties.setTimeoutSeconds(30);
        return properties;
    }

    @Test
    @DisplayName("站30-20：★ 轻量 API 四步跑通（免 Token：申请地址 → PUT → 轮询 → 下载 Markdown）")
    void agentApiFlowWorksWithoutToken() {
        MinerUProperties properties = properties();
        MinerUClient client = new MinerUClient(properties);

        AgentUploadTicket ticket = client.requestAgentUpload("a.pdf", false, true, true, "ch");
        assertEquals("task-1", ticket.taskId());
        assertTrue(ticket.uploadUrl().endsWith("/upload"));

        client.uploadFile(ticket.uploadUrl(), new byte[]{1, 2, 3});

        MinerUAgentStatus status = client.queryAgentResult(ticket.taskId());
        assertTrue(status.completed());
        assertNotNull(status.markdownUrl());

        String markdown = client.downloadMarkdown(status.markdownUrl(), null);
        assertTrue(markdown.contains("正文一段"), "拿回来的应是 Markdown 原文：" + markdown);
    }

    @Test
    @DisplayName("站30-21：★ 主地址连不上 ⇒ 换同 bucket 域名取同一个对象（路径不变）")
    void downloadFallsBackToSameBucketHost() {
        MinerUProperties properties = properties();
        MinerUClient client = new MinerUClient(properties);

        // 主地址指向一个连不上的 host；兜底 host 指向假服务
        String unreachable = "http://127.0.0.1:1/full.md";
        String markdown = client.downloadMarkdown(unreachable, "127.0.0.1:" + server.getAddress().getPort());

        assertTrue(markdown.contains("正文一段"), "兜底应当取到同一个对象：" + markdown);
    }

    @Test
    @DisplayName("站30-22：没有兜底域名时，异常原样抛出（不吞错）")
    void withoutFallbackTheErrorPropagates() {
        MinerUClient client = new MinerUClient(properties());
        try {
            client.downloadMarkdown("http://127.0.0.1:1/full.md", null);
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("MinerU"), "异常要说明是 MinerU 侧的问题：" + expected.getMessage());
            return;
        }
        throw new AssertionError("应当抛异常");
    }
}
