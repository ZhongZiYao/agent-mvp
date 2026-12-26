package com.example.mvp.knowledge.retrieval.rerank;

import com.example.mvp.knowledge.retrieval.RagChunk;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 23：<b>本地 LLM 精排客户端</b>的语义用例（离线，用 JDK 自带的 HttpServer 打桩）。
 *
 * <h3>为什么这些用例值钱</h3>
 * <p>【实测】同一个模型同一个提示词，输出过三种形状：
 * <pre>
 *   {"sort_result":[{"i":2,"rel":"yes"},{"i":3,"rel":"no"}]}
 *   {"i":2,"rel":"yes"}                                   ← 只回了它认为相关的那一条
 *   [{"i":1,"rel":"no"},{"i":2,"rel":"yes"}]
 * </pre>
 * ⇒ 解析器必须同时吃下这三种，<b>还要吃下「JSON 外面带一句话」</b>。
 * 而<b>解析不了就必须当精排不可用</b>（返回 null）—— 绝不猜、绝不抛给检索链。</p>
 */
class LlmRerankClientTest {

    private HttpServer server;
    private final AtomicReference<String> lastRequestBody = new AtomicReference<>();

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    /** 起一个打桩模型服务，返回指定的 content。 */
    private String startStub(String content, int status) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            byte[] request = exchange.getRequestBody().readAllBytes();
            lastRequestBody.set(new String(request, StandardCharsets.UTF_8));
            String body = "{\"message\":{\"content\":" + quote(content) + "}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    private static RagChunk chunk(String docId, String title, String text) {
        return new RagChunk(docId, "c0", title, "退款", "after-sales-policy.md", text, 0.8, "向量", null);
    }

    private static List<RagChunk> candidates() {
        return List.of(
                chunk("A", "换货运费承担", "换货商品来回运费由买家承担。"),
                chunk("B", "质量问题换货", "质量问题换货需在签收后 15 个工作日内申请。"),
                chunk("C", "换货次数上限", "一个订单最多可换货 3 次。"));
    }

    @Test
    @DisplayName("站23-01：sort_result 形状 ⇒ 解析出「相关的那条」并排到最前")
    void parsesSortResultShape() throws Exception {
        String base = startStub("{\"sort_result\":[{\"i\":2,\"rel\":\"yes\"},{\"i\":1,\"rel\":\"no\"}]}", 200);
        LlmRerankClient client = new LlmRerankClient(base, "fake", Duration.ofSeconds(5));

        List<RerankedChunk> result = client.rerank("换货有时间限制吗", candidates(), 3);

        assertNotNull(result);
        assertEquals(3, result.size());
        assertEquals("B", result.get(0).chunk().docId(), "判定为相关的那条应当排第一");
        assertTrue(result.get(0).relevant());
        assertEquals(1.0, result.get(0).score(), 1e-9);
        assertEquals("A", result.get(1).chunk().docId(), "不相关的保持召回顺序");
        assertEquals(0.0, result.get(1).score(), 1e-9);
    }

    @Test
    @DisplayName("站23-02：模型只回了一个对象（只回它认为相关的那条）⇒ 也要能吃下")
    void parsesSingleObjectShape() throws Exception {
        String base = startStub("{\"i\":2,\"rel\":\"yes\"}", 200);
        LlmRerankClient client = new LlmRerankClient(base, "fake", Duration.ofSeconds(5));

        List<RerankedChunk> result = client.rerank("换货有时间限制吗", candidates(), 3);

        assertNotNull(result);
        assertEquals("B", result.get(0).chunk().docId());
        assertTrue(result.get(0).relevant());
        assertEquals(3, result.size());
    }

    @Test
    @DisplayName("站23-03：顶层是数组 ⇒ 也要能吃下")
    void parsesArrayShape() throws Exception {
        String base = startStub("[{\"i\":3,\"rel\":\"yes\"},{\"i\":2,\"rel\":\"no\"}]", 200);
        LlmRerankClient client = new LlmRerankClient(base, "fake", Duration.ofSeconds(5));

        List<RerankedChunk> result = client.rerank("一个订单能换几次货", candidates(), 3);

        assertNotNull(result);
        assertEquals("C", result.get(0).chunk().docId());
    }

    @Test
    @DisplayName("站23-04：JSON 外面带一句话 ⇒ 也要能抠出来")
    void parsesJsonWrappedInProse() throws Exception {
        String base = startStub("好的，结果如下：{\"items\":[{\"i\":1,\"rel\":\"yes\"}]} 希望有帮助。", 200);
        LlmRerankClient client = new LlmRerankClient(base, "fake", Duration.ofSeconds(5));

        List<RerankedChunk> result = client.rerank("退货运费谁出", candidates(), 3);

        assertNotNull(result);
        assertEquals("A", result.get(0).chunk().docId());
    }

    @Test
    @DisplayName("站23-05：输出不是 JSON ⇒ 精排不可用（返回 null），不猜、不抛")
    void unparseableOutputMeansUnavailable() throws Exception {
        String base = startStub("我觉得第二条比较像", 200);
        LlmRerankClient client = new LlmRerankClient(base, "fake", Duration.ofSeconds(5));

        assertNull(client.rerank("换货有时间限制吗", candidates(), 3),
                "解析不了必须当「精排不可用」—— 宁可保持召回顺序，也不能瞎猜一个顺序");
    }

    @Test
    @DisplayName("站23-06：模型服务报错 ⇒ 精排不可用（返回 null）")
    void serverErrorMeansUnavailable() throws Exception {
        String base = startStub("boom", 500);
        LlmRerankClient client = new LlmRerankClient(base, "fake", Duration.ofSeconds(5));

        assertNull(client.rerank("换货有时间限制吗", candidates(), 3));
    }

    @Test
    @DisplayName("站23-07：提示词里必须带【用户问题】与【候选编号】，否则模型无从判断")
    void promptCarriesQueryAndCandidates() throws Exception {
        String base = startStub("{\"items\":[{\"i\":1,\"rel\":\"yes\"}]}", 200);
        LlmRerankClient client = new LlmRerankClient(base, "fake", Duration.ofSeconds(5));

        client.rerank("换货有时间限制吗", candidates(), 3);

        String body = lastRequestBody.get();
        assertNotNull(body);
        assertTrue(body.contains("换货有时间限制吗"), "提示词必须带用户问题");
        assertTrue(body.contains("质量问题换货"), "提示词必须带候选标题");
        assertTrue(body.contains("[1]"), "提示词必须给候选编号（模型靠它回填判定）");
        assertTrue(body.contains("\"think\":false"), "必须关掉思考模式（qwen3 默认会先吐一整段思考）");
    }

    @Test
    @DisplayName("站23-08：只有一条候选 ⇒ 不调模型（排序没有意义）")
    void singleCandidateSkipsModelCall() throws Exception {
        String base = startStub("{\"items\":[{\"i\":1,\"rel\":\"yes\"}]}", 200);
        LlmRerankClient client = new LlmRerankClient(base, "fake", Duration.ofSeconds(5));

        assertNull(client.rerank("到账", List.of(chunk("A", "退款到账", "3 个工作日")), 3));
        assertNull(lastRequestBody.get(), "只有一条时不该发请求（省一次模型调用）");
    }
}
