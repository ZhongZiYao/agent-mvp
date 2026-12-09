package com.example.mvp.knowledge.parser.mineru;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * ★ 站 30：<b>MinerU SaaS HTTP 客户端</b>（本地文件批量上传解析链路）。
 *
 * <h3>★ 参照 ragent 的
 * {@code rag/src/main/java/com/nageoffer/ai/ragent/core/parser/mineru/MinerUClient.java}</h3>
 *
 * <h3>★ 与 ragent 的差异：okhttp ⇒ JDK {@code java.net.http.HttpClient}</h3>
 * <p>ragent 用 okhttp（{@code syncHttpClient} Bean）；<b>本项目没有 okhttp 依赖</b>，
 * 而 JDK 21 自带 {@code java.net.http.HttpClient} ⇒ 直接用它，不引新依赖
 * （本项目的纪律：<b>不引入新依赖</b>）。四个接口的报文格式、鉴权方式、
 * 「预签名 PUT 不带 Content-Type/Authorization」的约束全部照搬。</p>
 *
 * <h3>四步链路</h3>
 * <ol>
 *   <li>{@link #requestUpload}：{@code POST {apiUrl}/file-urls/batch}（带 Bearer 鉴权）
 *       ⇒ 拿到 {@code data.batch_id} 与 {@code data.file_urls[0]}；</li>
 *   <li>{@link #uploadFile}：{@code PUT} 预签名链接上传原始字节
 *       （<b>不设 Content-Type、不带 Authorization</b>，这是 MinerU 官方对预签名链接的要求）；</li>
 *   <li>{@link #queryResult}：{@code GET {apiUrl}/extract-results/batch/{batchId}}
 *       ⇒ {@code data.extract_result[0].{state, full_zip_url, err_msg}}；</li>
 *   <li>{@link #downloadZip}：{@code GET full_zip_url} 下载结果 zip
 *       （一次性预签名链接，<b>拿到就立刻下</b>）。</li>
 * </ol>
 *
 * <h3>★ 业务码</h3>
 * <p>MinerU 的标准响应是 {@code {"code":0,"msg":"ok","data":{...}}}，
 * <b>{@code code != 0} 一律抛异常</b>（带 msg）—— 静默忽略等于把失败当成功。</p>
 */
public class MinerUClient {

    private static final Logger log = LoggerFactory.getLogger(MinerUClient.class);

    /** 连接超时：连不上要尽快失败，别占着消费者的线程等。 */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /** 单次请求超时（上传 ≤10 MB 的源文件 + 下载结果 zip，给足余量）。 */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(120);

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final MinerUProperties properties;

    public MinerUClient(MinerUProperties properties) {
        this(new ObjectMapper(), properties);
    }

    public MinerUClient(ObjectMapper mapper, MinerUProperties properties) {
        if (properties == null) {
            throw new IllegalArgumentException("MinerUProperties 不能为空");
        }
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
    }

    /**
     * 第一步：申请上传链接（只提交文件元信息、<b>不带 url</b>）。
     *
     * @param request 单文件解析请求
     * @return 含 batch_id + 预签名上传 URL 的凭证
     */
    public BatchUploadTicket requestUpload(BatchSubmitRequest request) {
        requireApiKey();

        ObjectNode body = mapper.createObjectNode();
        body.put("enable_formula", request.enableFormula());
        body.put("enable_table", request.enableTable());
        body.put("language", request.language() == null ? "ch" : request.language());

        ArrayNode files = body.putArray("files");
        ObjectNode file = files.addObject();
        file.put("name", request.fileName());
        file.put("is_ocr", request.isOcr());
        file.put("data_id", request.dataId());

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/file-urls/batch"))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + properties.getApiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();

        JsonNode root = executeAndParse(httpRequest, "requestUpload");
        ensureSuccess(root, "requestUpload");

        JsonNode data = root.path("data");
        String batchId = data.path("batch_id").asText(null);
        if (batchId == null || batchId.isBlank()) {
            throw new IllegalStateException("MinerU requestUpload 返回缺少 batch_id，body=" + root);
        }
        JsonNode fileUrls = data.path("file_urls");
        if (!fileUrls.isArray() || fileUrls.isEmpty()) {
            throw new IllegalStateException("MinerU requestUpload 返回缺少 file_urls，body=" + root);
        }
        String uploadUrl = fileUrls.get(0).asText(null);
        if (uploadUrl == null || uploadUrl.isBlank()) {
            throw new IllegalStateException("MinerU requestUpload 返回的 file_urls[0] 为空，body=" + root);
        }

        log.info("[knowledge] MinerU 申请上传链接成功 batchId={} fileName={}", batchId, request.fileName());
        return new BatchUploadTicket(batchId, uploadUrl);
    }

    /**
     * 第二步：把文件字节 PUT 到 MinerU 的预签名地址。
     *
     * <p>★ <b>不设 Content-Type、不带 Authorization</b>：预签名链接的签名只认
     * 方法与路径，多一个头就可能签名不匹配（这是 MinerU 官方明确要求的）。</p>
     */
    public void uploadFile(String uploadUrl, byte[] content) {
        if (uploadUrl == null || uploadUrl.isBlank()) {
            throw new IllegalStateException("uploadUrl 不能为空");
        }
        if (content == null || content.length == 0) {
            throw new IllegalStateException("上传字节不能为空");
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(uploadUrl))
                .timeout(REQUEST_TIMEOUT)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content))
                .build();

        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("MinerU uploadFile 失败 code=" + response.statusCode()
                    + " body=" + preview(response.body()));
        }
        log.info("[knowledge] MinerU 文件上传成功 size={}", content.length);
    }

    /**
     * 第三步：查询任务状态（轮询用）。
     *
     * <p>★ MinerU v4 按 batch_id 查询：{@code batch_id} 是<b>路径段</b>不是查询参数。</p>
     */
    public MinerUStatus queryResult(String batchId) {
        requireApiKey();
        if (batchId == null || batchId.isBlank()) {
            throw new IllegalStateException("batchId 不能为空");
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/extract-results/batch/" + batchId))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + properties.getApiKey())
                .GET()
                .build();

        JsonNode root = executeAndParse(request, "queryResult");
        ensureSuccess(root, "queryResult");

        JsonNode extractResult = root.path("data").path("extract_result");
        if (!extractResult.isArray() || extractResult.isEmpty()) {
            // 任务可能还在排队，暂无 extract_result ⇒ 当作还在跑
            return new MinerUStatus(MinerUTaskState.RUNNING, null, null);
        }
        JsonNode item = extractResult.get(0);
        MinerUTaskState state = MinerUTaskState.parse(item.path("state").asText(null));
        String zipUrl = item.path("full_zip_url").asText(null);
        String errMsg = item.path("err_msg").asText(null);
        return new MinerUStatus(state, zipUrl, errMsg);
    }

    /**
     * 第四步：下载结果 zip。
     *
     * <p>★ 这个 URL 通常是<b>一次性预签名链接</b>（有时效）⇒ 拿到就立刻下，
     * 也不要给它加 Authorization（预签名不需要鉴权头，多加可能被拒）。</p>
     */
    public byte[] downloadZip(String zipUrl) {
        if (zipUrl == null || zipUrl.isBlank()) {
            throw new IllegalStateException("zipUrl 不能为空");
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(zipUrl))
                .timeout(REQUEST_TIMEOUT)
                .GET()
                .build();

        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("MinerU downloadZip 失败 code=" + response.statusCode()
                    + " body=" + preview(response.body()));
        }
        byte[] body = response.body();
        if (body == null || body.length == 0) {
            throw new IllegalStateException("MinerU downloadZip 响应体为空");
        }
        return body;
    }

    // ===================== private helpers =====================

    /**
     * ★ 没有 API Key 就明确报错，<b>绝不允许退回 Tika</b>。
     *
     * <p>退回 Tika 正是被否定的做法：它会把 PDF 按视觉行碎成一片，
     * 「解析成功」但入库的是碎片 —— 比解析失败更难发现。</p>
     */
    private void requireApiKey() {
        if (!properties.isApiKeyConfigured()) {
            throw new IllegalStateException("MinerU 未配置 API Key，请设置环境变量 MVP_MINERU_API_KEY");
        }
    }

    private String baseUrl() {
        String url = properties.getApiUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("MinerU apiUrl 未配置");
        }
        String trimmed = url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private JsonNode executeAndParse(HttpRequest request, String opName) {
        HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String body = response.body() == null ? "" : response.body();
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException(String.format(
                    "MinerU %s HTTP 异常 code=%d, body=%s", opName, response.statusCode(), body));
        }
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            throw new IllegalStateException("MinerU " + opName + " 响应非 JSON：" + body, e);
        }
    }

    /** 检查 MinerU 业务码，非 0 抛错（带 msg）。 */
    private void ensureSuccess(JsonNode root, String opName) {
        int code = root.path("code").asInt(-1);
        if (code != 0) {
            String msg = root.path("msg").asText("unknown");
            throw new IllegalStateException(String.format(
                    "MinerU %s 业务异常 code=%d msg=%s", opName, code, msg));
        }
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request, handler);
        } catch (IOException e) {
            throw new IllegalStateException("MinerU 请求网络异常：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("MinerU 请求被中断", e);
        }
    }

    /** 错误响应体的短预览（别把整个二进制塞进异常消息）。 */
    private static String preview(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        int limit = Math.min(body.length, 512);
        return new String(body, 0, limit, StandardCharsets.UTF_8);
    }
}
