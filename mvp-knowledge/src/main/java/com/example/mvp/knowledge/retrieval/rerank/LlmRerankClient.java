package com.example.mvp.knowledge.retrieval.rerank;

import com.example.mvp.knowledge.retrieval.RagChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 23：<b>本地 LLM 精排</b>（Ollama + {@code qwen3:8b}）。
 *
 * <h3>为什么是「本地 LLM 精排」而不是交叉编码器</h3>
 * <p>【实测】本机 Ollama 只有两个模型：{@code qwen3:8b}（生成）与 {@code bge-m3:latest}（嵌入），
 * <b>没有任何交叉编码器</b>；要上 {@code bge-reranker} 得下载约 1.2 GB 并另装
 * torch/ONNX 运行时（Python 环境里 torch/transformers/onnxruntime <b>一个都没有</b>）。
 * 而 LLM 精排有一个实打实的优势：它<b>读得懂整段正文</b>，
 * 正好补上向量路的短板 —— 站 21 实测的 4 条近邻干扰，
 * <b>错的那条分数比对的那条还高</b>（「退货能退多少钱」→ 「部分退款」、
 * 「换货有时间限制吗」→ 「换货运费」），这类混淆靠字面相似度分不开，
 * 靠<b>读正文</b>能分。</p>
 *
 * <h3>⚠️ 延迟</h3>
 * <p>【实测】冷启动首调 7.3 s（模型加载），<b>热态 0.6~0.8 s</b> ⇒ 可以进生产链路。
 * 但仍然是<b>每次检索多一次模型调用</b>，所以：
 * <ul>
 *   <li><b>候选池上限</b>（默认 8）—— 送进精排的条数有限 ⇒ 延迟与上下文都可控；</li>
 *   <li><b>超时即降级</b>（默认 5 s）—— 超时/解析失败 ⇒ 返回 {@code null}，
 *       调用方保持原顺序（<b>精排挂掉不能让检索链断掉</b>）。</li>
 * </ul>
 *
 * <h3>★ 输出解析必须抗造</h3>
 * <p>【实测】同一个模型同一个提示词，输出过三种形状：
 * <pre>
 *   {"sort_result":[{"i":2,"rel":"yes"},{"i":3,"rel":"no"}]}
 *   {"i":2,"rel":"yes"}                       ← 只回了它认为相关的那一条
 *   [{"i":1,"rel":"no"},{"i":2,"rel":"yes"}]
 * </pre>
 * ⇒ 解析器要同时吃下这三种，还要吃下「JSON 外面带一句话」的情况。
 * <b>解析不了就当精排不可用</b>（返回 null），绝不猜。</p>
 *
 * <h3>★ 分数语义</h3>
 * <p>本地 LLM 给的是<b>判定</b>（yes/no）而不是校准过的概率 ⇒ 映射成
 * {@code 1.0 / 0.0}。<b>它只用于「这一批里有没有真答案」（证据闸门）</b>，
 * <b>不当相似度给模型看</b>（模型看的是向量相似度）。</p>
 */
public class LlmRerankClient implements RerankClient {

    private static final Logger log = LoggerFactory.getLogger(LlmRerankClient.class);

    /** 每条候选送进模型时的正文上限（超了截断）—— 精排只需要看到「这条规则讲了什么」。 */
    private static final int TEXT_LIMIT = 220;

    /** 候选条数上限（再多就是往提示词里灌噪声）。 */
    private static final int MAX_CANDIDATES = 10;

    private final String baseUrl;
    private final String model;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    public LlmRerankClient(String baseUrl, String model, Duration timeout) {
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? "http://127.0.0.1:11434" : baseUrl.trim();
        this.model = model == null || model.isBlank() ? "qwen3:8b" : model.trim();
        this.timeout = timeout == null || timeout.isNegative() ? Duration.ofSeconds(5) : timeout;
        this.http = HttpClient.newBuilder()
                .connectTimeout(this.timeout)
                .build();
    }

    @Override
    public String provider() {
        return "llm-local";
    }

    @Override
    public List<RerankedChunk> rerank(String query, List<RagChunk> candidates, int topN) {
        if (candidates == null || candidates.size() <= 1) {
            // 只有一条 ⇒ 排序没有意义（省掉一次模型调用）
            return null;
        }
        List<RagChunk> pool = candidates.size() > MAX_CANDIDATES
                ? candidates.subList(0, MAX_CANDIDATES) : candidates;
        try {
            String content = call(prompt(query, pool));
            if (content == null || content.isBlank()) {
                log.warn("[rerank] 模型没有返回内容 —— 精排不可用，保持召回顺序");
                return null;
            }
            return assemble(parse(content), pool, topN);
        } catch (Exception e) {
            // ★ 精排是增益项：它挂掉不能让检索链断掉 ⇒ 降级成「不精排」
            // ⚠️ ConnectException 的 getMessage() 常常是 null ⇒ 把类名也带上，否则日志像没写原因
            log.warn("[rerank] 精排不可用（{}）—— 保持召回顺序",
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------ 提示词

    /** 拼提示词 + 发出请求。 */
    private String call(String prompt) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("stream", false);
        // ⚠️ think=false：qwen3 默认会先吐一整段思考（慢、还可能挤掉输出预算）
        payload.put("think", false);
        payload.put("format", "json");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("temperature", 0);
        options.put("num_predict", 512);
        payload.put("options", options);
        payload.put("messages", List.of(
                Map.of("role", "system", "content", "你是电商售后政策的检索排序器。只输出 JSON，不要解释。"),
                Map.of("role", "user", "content", prompt)));

        String body = mapper.writeValueAsString(payload);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/chat"))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, java.nio.charset.StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(
                java.nio.charset.StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("模型服务返回 " + response.statusCode());
        }
        JsonNode root = mapper.readTree(response.body());
        JsonNode message = root.path("message");
        return message.path("content").asText(null);
    }

    private String prompt(String query, List<RagChunk> pool) {
        StringBuilder sb = new StringBuilder();
        sb.append("用户问的是一个售后规则问题。下面是候选政策片段。\n")
                .append("任务：判断哪些片段【真正回答了用户的问题】，并按相关性从高到低排序。\n")
                .append("判据：只是主题相近不算相关")
                .append("（例如问「时限」而片段讲「运费」、问「金额」而片段讲「次数」、")
                .append("问「到账时间」而片段讲「订单状态」）。\n")
                .append("输出格式（只输出 JSON）：{\"items\":[{\"i\":编号,\"rel\":\"yes\"或\"no\"}]}")
                .append("，i 是候选编号（从 1 开始），rel=yes 表示该片段直接回答了用户的问题。\n\n")
                .append("用户问题：").append(query).append("\n\n候选：\n");
        for (int i = 0; i < pool.size(); i++) {
            RagChunk chunk = pool.get(i);
            sb.append('[').append(i + 1).append("] 标题：").append(nullTo(chunk.title(), "（无标题）")).append('\n');
            sb.append("正文：").append(truncate(nullTo(chunk.text(), ""), TEXT_LIMIT)).append('\n');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 解析

    /** 从模型输出里取出「编号 → 是否相关」的映射；解析不了返回 null（⇒ 精排不可用）。 */
    private Map<Integer, Boolean> parse(String content) {
        String json = extractJson(content);
        if (json == null) {
            log.warn("[rerank] 模型输出里没有可解析的 JSON：{}", abbreviate(content));
            return null;
        }
        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (Exception e) {
            log.warn("[rerank] 模型输出的 JSON 解析失败：{}（内容：{}）", e.getMessage(), abbreviate(content));
            return null;
        }
        List<JsonNode> items = new ArrayList<>();
        if (root.isArray()) {
            root.forEach(items::add);
        } else if (root.isObject()) {
            JsonNode array = null;
            for (String key : List.of("items", "sort_result", "results", "candidates", "data", "ranking")) {
                JsonNode candidate = root.get(key);
                if (candidate != null && candidate.isArray()) {
                    array = candidate;
                    break;
                }
            }
            if (array != null) {
                array.forEach(items::add);
            } else if (root.has("i") || root.has("index") || root.has("idx")) {
                items.add(root);   // ★ 模型只回了它认为相关的那一条（实测见过）
            }
        }
        if (items.isEmpty()) {
            return null;
        }
        Map<Integer, Boolean> verdicts = new LinkedHashMap<>();
        for (JsonNode item : items) {
            Integer index = readIndex(item);
            if (index == null) {
                continue;
            }
            verdicts.put(index, readRelevant(item));
        }
        return verdicts.isEmpty() ? null : verdicts;
    }

    private Integer readIndex(JsonNode item) {
        for (String key : List.of("i", "index", "idx", "id", "no")) {
            JsonNode node = item.get(key);
            if (node != null && node.isNumber()) {
                return node.asInt();
            }
            if (node != null && node.isTextual()) {
                try {
                    return Integer.parseInt(node.asText().trim());
                } catch (NumberFormatException ignored) {
                    // 不是数字就换下一个键
                }
            }
        }
        return null;
    }

    private boolean readRelevant(JsonNode item) {
        for (String key : List.of("rel", "relevant", "relevance", "match", "answer")) {
            JsonNode node = item.get(key);
            if (node == null) {
                continue;
            }
            if (node.isBoolean()) {
                return node.asBoolean();
            }
            if (node.isNumber()) {
                return node.asDouble() >= 0.5;
            }
            if (node.isTextual()) {
                String text = node.asText().trim().toLowerCase(java.util.Locale.ROOT);
                return "yes".equals(text) || "true".equals(text) || "是".equals(text) || "1".equals(text);
            }
        }
        return false;
    }

    /** 从可能夹着废话的文本里抠出第一段完整的 JSON 对象/数组。 */
    static String extractJson(String content) {
        int start = -1;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '{' || c == '[') {
                start = i;
                break;
            }
        }
        if (start < 0) {
            return null;
        }
        char open = content.charAt(start);
        char close = open == '{' ? '}' : ']';
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        for (int i = start; i < content.length(); i++) {
            char c = content.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return content.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 组装

    /**
     * 把模型的判定组装成结果：
     * <b>判定为相关的按模型给的顺序在前，其余保持召回顺序在后</b>。
     */
    private List<RerankedChunk> assemble(Map<Integer, Boolean> verdicts,
                                         List<RagChunk> pool, int topN) {
        List<RerankedChunk> result = new ArrayList<>(pool.size());
        for (int i = 0; i < pool.size(); i++) {
            Boolean relevant = verdicts.get(i + 1);
            if (Boolean.TRUE.equals(relevant)) {
                result.add(RerankedChunk.relevant(pool.get(i)));
            }
        }
        for (int i = 0; i < pool.size(); i++) {
            if (!Boolean.TRUE.equals(verdicts.get(i + 1))) {
                result.add(RerankedChunk.irrelevant(pool.get(i)));
            }
        }
        if (topN > 0 && result.size() > topN) {
            return result.subList(0, topN);
        }
        return result;
    }

    private static String truncate(String text, int limit) {
        if (text == null) {
            return "";
        }
        return text.length() <= limit ? text : text.substring(0, limit) + "…";
    }

    private static String nullTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 200 ? text : text.substring(0, 200) + "…";
    }
}
