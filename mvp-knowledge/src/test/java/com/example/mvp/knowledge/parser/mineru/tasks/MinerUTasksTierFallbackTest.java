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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 34：<b>档位（tier）必须问自建服务要</b> —— 配置里写死必然踩。
 *
 * <h3>【实测，2026-12-13】</h3>
 * <p>自建 MinerU（4.4.0）的 {@code GET /v1/tiers} 只返回 <b>flash / basic</b>，
 * 而当时 yml 默认 tier 是 {@code standard}
 * ⇒ 提交任务直接 400：{@code Tier 'standard' is not available}
 * ⇒ <b>所有走 MinerU 的格式（PDF/图片）全部上传失败</b>
 * （docx 走原生格式路径、不调 MinerU ⇒ 现象是「一半成功」，极易误判成「解析器坏了」）。
 *
 * <p>⇒ 客户端提交前先问一次 {@code /v1/tiers}；配置档位不在里面 ⇒ 降到 flash 并打 WARN。</p>
 *
 * <p>★ <b>站 39 的后续</b>：yml 默认 tier 已改成 {@code basic}
 * （standard 的 VLM 在本机只能 CPU 跑、慢 2.8 倍 ⇒ 性价比为负），
 * 但**这个降级逻辑仍然要留着** —— 它防的是「配置档位与服务能力不匹配」这一类问题，
 * 不只是 standard 一种；服务换成别的档位、配置被环境变量改掉，都可能再触发。</p>
 */
class MinerUTasksTierFallbackTest {

    private HttpServer server;
    private String baseUrl;
    /** 服务端收到的 tier（用来断言「降级成 flash 了」）。 */
    private final AtomicReference<String> receivedTier = new AtomicReference<>();
    /** 服务端支持的档位（默认只有 flash / basic —— 与本机自建服务一致）。 */
    private String supportedTiers = "[{\"id\":\"flash\"},{\"id\":\"basic\"}]";
    /** /v1/tiers 被查了几次（官方模式不该查）。 */
    private final AtomicInteger tiersQueries = new AtomicInteger();

    @BeforeEach
    void startFakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext("/v1/tiers", exchange -> {
            tiersQueries.incrementAndGet();
            respond(exchange, 200, "{\"object\":\"list\",\"data\":" + supportedTiers + "}");
        });
        server.createContext("/v1/tasks", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            // ★ 只在【提交清单】的那次请求里记 tier（轮询请求也会落到这个前缀上）
            String tier = between(body, "\"tier\":\"", "\"");
            if (tier != null) {
                receivedTier.set(tier);
            }
            if ("standard".equals(tier) || "advanced".equals(tier)) {
                // ★ 与真实自建服务一样的报错
                respond(exchange, 400, "{\"error\":{\"code\":\"invalid_request\","
                        + "\"message\":\"Tier '" + tier + "' is not available\"}}");
                return;
            }
            respond(exchange, 202, "{\"task_id\":\"job-1\",\"status\":\"waiting-file\",\"files\":[{"
                    + "\"file_id\":\"f-1\",\"file_name\":\"policy.pdf\",\"status\":\"waiting-file\","
                    + "\"upload\":{\"url\":\"" + baseUrl + "/v1/tasks/job-1/uploads/f-1\","
                    + "\"headers\":{},\"expires_at\":1800003600}}]}");
        });
        // ③ GET /v1/tasks/job-1（轮询）
        server.createContext("/v1/tasks/job-1", exchange -> {
            respond(exchange, 200, "{\"task_id\":\"job-1\",\"status\":\"completed\",\"files\":[{"
                    + "\"file_id\":\"f-1\",\"file_name\":\"policy.pdf\",\"status\":\"completed\","
                    + "\"result_url\":\"" + baseUrl + "/v1/files/f-1/content\"}]}");
        });
        // ★ PUT 上传必须有自己的 context：HttpServer 按【最长前缀】匹配，
        //   否则 PUT /v1/tasks/job-1/uploads/f-1 会落到 /v1/tasks 上 ⇒ 记录到的 tier 被覆盖成 null。
        server.createContext("/v1/tasks/job-1/uploads/f-1", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "{\"task_id\":\"job-1\",\"file_id\":\"f-1\",\"status\":\"processing\"}");
        });
        server.createContext("/v1/files/f-1/content", exchange -> {
            byte[] bytes = "# 售后政策\n\n退款到账需要 3 个工作日。".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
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

    private static String between(String text, String prefix, String suffix) {
        int start = text.indexOf(prefix);
        if (start < 0) {
            return null;
        }
        start += prefix.length();
        int end = text.indexOf(suffix, start);
        return end < 0 ? null : text.substring(start, end);
    }

    private MinerUProperties properties(String tier, boolean selfHosted) {
        MinerUProperties properties = new MinerUProperties();
        properties.setSelfHosted(selfHosted);
        properties.setSelfHostedApiUrl(baseUrl);
        properties.setPollIntervalSeconds(1);
        properties.setTimeoutSeconds(20);
        properties.setTier(tier);
        return properties;
    }

    private MinerUTasksDocumentParser parser(MinerUProperties properties) {
        return new MinerUTasksDocumentParser(new MinerUTasksClient(properties),
                new MinerUResultUnpacker(), properties);
    }

    private ParsedDocument parse(MinerUProperties properties) {
        return parser(properties).parseStructured("%PDF-1.4 fake".getBytes(StandardCharsets.UTF_8),
                "application/pdf", Map.of("sourceFile", "policy.pdf"));
    }

    @Test
    @DisplayName("站34-10 / 站37-02：★ 服务不支持配置的档位（standard）⇒ 自动降级，而不是 400 失败")
    void unsupportedTierIsDowngraded() {
        ParsedDocument parsed = parse(properties("standard", true));

        // ★ 站 37：降级【质量优先】—— basic（完整解析）优先于 flash（只抽文本）
        assertEquals("basic", receivedTier.get(), "应当降级成质量更好的 basic");
        assertTrue(!parsed.blocks().isEmpty(), "降级后应当正常切出块");
        assertEquals(1, tiersQueries.get(), "档位列表只该查一次（懒加载 + 缓存）");
    }

    @Test
    @DisplayName("站37-03：★ 只有 flash 可用时才降级到 flash")
    void fallsBackToFlashWhenBasicUnavailable() {
        supportedTiers = "[{\"id\":\"flash\"}]";     // 服务只给 flash
        parse(properties("standard", true));

        assertEquals("flash", receivedTier.get(), "basic 不可用 ⇒ 退到 flash");
    }

    @Test
    @DisplayName("站34-11：配置档位被支持时原样使用（不乱降级）")
    void supportedTierIsKept() {
        parse(properties("basic", true));

        assertEquals("basic", receivedTier.get());
    }

    @Test
    @DisplayName("站34-12：官方模式不查档位列表（那里是账号权益，不在这个接口里）")
    void officialModeSkipsTierDiscovery() {
        // ★ 官方模式下服务端不认 flash/basic 那套列表 ⇒ 这里用「按配置提交、且服务端按配置报错」来证：
        //   提交用的确实还是 standard（没被降级），且全程没查过 /v1/tiers。
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> parse(properties("standard", false)));

        assertEquals(0, tiersQueries.get(), "官方模式不该调 /v1/tiers");
        assertEquals("standard", receivedTier.get(), "官方模式按配置的档位提交");
        assertTrue(error.getMessage().contains("standard"), "报的是服务端拒绝该档位：" + error.getMessage());
    }

    @Test
    @DisplayName("站34-13：查不到档位列表时按配置的来（宁可让服务端报错，也不自作主张换档）")
    void tierDiscoveryFailureKeepsConfiguredTier() {
        supportedTiers = "not-json";   // 服务端返回了看不懂的东西
        assertThrows(IllegalStateException.class, () -> parse(properties("standard", true)));

        assertEquals("standard", receivedTier.get(), "探测失败 ⇒ 用配置值");
    }
}
