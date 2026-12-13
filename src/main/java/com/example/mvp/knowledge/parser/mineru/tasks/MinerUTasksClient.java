package com.example.mvp.knowledge.parser.mineru.tasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.example.mvp.knowledge.parser.mineru.MinerUProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 30：<b>自建 MinerU（API Server / Router）</b>的客户端。
 *
 * <h3>★ 为什么要另写一个客户端</h3>
 * <p>自建版走的是官方 4.1.0 的 <b>Tasks API</b>，与 SaaS 的两套接口
 * （{@code /api/v4/file-urls/batch}、{@code /api/v1/agent/parse/file}）<b>形状完全不同</b>：
 * <pre>
 *   POST {base}/v1/tasks            application/json 清单（files[{file_name,bytes,sha256sum?}] + tier/ocr_mode/page_range/output_formats）
 *        ⇒ 202 {task_id, status, files:[{file_id, file_name, status, upload:{url,headers,expires_at}}]}
 *   PUT  files[].upload.url         上传原始字节（用返回的 headers；本地返回 {task_id,file_id,status}）
 *   GET  {base}/v1/tasks/{task_id}  ⇒ 200 {task_id,status,progress,files:[{file_id,status,parse?,result_url?,error?}]}
 *   POST {base}/v1/tasks/{task_id}/cancel
 * </pre>
 * ★ 与 SaaS 的关键差异（都影响实现）：
 * <ul>
 *   <li><b>成功响应是直接对象</b>（没有 {@code {code,msg,data}} 外层信封）；</li>
 *   <li>状态是<b>任务级 + 每文件级</b>，且有 {@code progress:{completed,failed,total}}；</li>
 *   <li>结果是<b>每文件</b>一个 {@code result_url}（本地是 {@code /v1/files/{file_id}/content}），
 *       不是批量的 {@code full_zip_url}；</li>
 *   <li>鉴权<b>可选</b>：本地不配 {@code --api-key} 时不需要 {@code Authorization} 头。</li>
 * </ul>
 *
 * <p>★ 鉴权与「无 key 也能跑」：本地服务通常不配 key；配了才发
 * {@code Authorization: Bearer <key>}。</p>
 */
public class MinerUTasksClient {

    private static final Logger log = LoggerFactory.getLogger(MinerUTasksClient.class);

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(300);

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final MinerUProperties properties;
    /** ★ 站 34：自建服务支持的档位（懒加载 + 缓存一次；null = 还没查过）。 */
    private volatile Set<String> supportedTiers;

    public MinerUTasksClient(MinerUProperties properties) {
        this(new ObjectMapper(), properties);
    }

    public MinerUTasksClient(ObjectMapper mapper, MinerUProperties properties) {
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
        this.properties = properties;
        this.http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    }

    /** 创建任务后的回执。 */
    public record TaskReceipt(String taskId, String status, String fileId, String fileName,
                              String uploadUrl, Map<String, String> uploadHeaders) {
    }

    /** 查询任务详情后的每文件状态。 */
    public record FileState(String fileId, String status, String resultUrl, String errorCode, String errorMessage) {

        /** 文件是否已完成。 */
        public boolean completed() {
            return "completed".equalsIgnoreCase(status);
        }

        /** 文件是否失败。 */
        public boolean failed() {
            return "failed".equalsIgnoreCase(status);
        }
    }

    /**
     * 第一步：提交清单（{@code POST /v1/tasks}）。
     *
     * <p>★ {@code bytes} 必填（服务端要用它开上传链接）；
     * {@code file_name} 只能是<b>不带目录的 basename</b>（含 {@code /}、{@code \}、{@code :} 会被拒）。</p>
     */
    public TaskReceipt createTask(String fileName, long bytes, String sha256sum) {
        ObjectNode body = mapper.createObjectNode();
        ArrayNode files = body.putArray("files");
        ObjectNode file = files.addObject();
        file.put("file_name", fileName);
        file.put("bytes", bytes);
        if (sha256sum != null && !sha256sum.isBlank()) {
            file.put("sha256sum", sha256sum);
        }
        body.put("tier", effectiveTier());
        body.put("ocr_mode", properties.isOcr() ? "ocr" : "auto");
        if (properties.getPageRange() != null && !properties.getPageRange().isBlank()) {
            body.put("page_range", properties.getPageRange());
        }
        ArrayNode formats = body.putArray("output_formats");
        for (String format : properties.resolvedOutputFormats()) {
            formats.add(format);
        }

        JsonNode root = executeAndParse(jsonPost(baseUrl() + "/v1/tasks", body.toString()), "createTask");
        String taskId = root.path("task_id").asText(null);
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalStateException("MinerU Tasks createTask 返回缺少 task_id，body=" + root);
        }
        JsonNode fileNode = root.path("files").isArray() && !root.path("files").isEmpty()
                ? root.path("files").get(0) : null;
        if (fileNode == null) {
            throw new IllegalStateException("MinerU Tasks createTask 返回缺少 files，body=" + root);
        }
        // ★ upload 可能整个不存在 —— 官方文档：「有效哈希缓存命中会跳过上传」，
        //   同一个文件第二次提交时回执里【没有 upload 对象】⇒ 这不是错误，是「不用传了，直接轮询」。
        //   （实测踩到：同一个 PDF 第二次走应用侧上传 ⇒ uploadUrl 为空 ⇒ 当成错误抛了。）
        String uploadUrl = fileNode.path("upload").path("url").asText(null);
        Map<String, String> headers = new java.util.LinkedHashMap<>();
        JsonNode headerNode = fileNode.path("upload").path("headers");
        if (headerNode.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = headerNode.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                headers.put(entry.getKey(), entry.getValue().asText());
            }
        }
        log.info("[knowledge] MinerU Tasks 创建任务成功 taskId={} fileId={} fileName={} 需上传={}",
                taskId, fileNode.path("file_id").asText(), fileName, uploadUrl != null && !uploadUrl.isBlank());
        return new TaskReceipt(taskId, root.path("status").asText(), fileNode.path("file_id").asText(),
                fileNode.path("file_name").asText(), uploadUrl, headers);
    }

    /** 第二步：把字节 PUT 到上传地址（★ 用回执里给的 headers，不要自己加 Content-Type）。 */
    public void upload(String uploadUrl, Map<String, String> headers, byte[] content) {
        if (uploadUrl == null || uploadUrl.isBlank()) {
            throw new IllegalStateException("uploadUrl 不能为空");
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(uploadUrl))
                .timeout(REQUEST_TIMEOUT)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        if (headers != null) {
            headers.forEach(builder::header);
        }
        HttpResponse<String> response = send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("MinerU Tasks 上传失败 code=" + response.statusCode()
                    + " body=" + preview(response.body()));
        }
        log.info("[knowledge] MinerU Tasks 文件上传成功 size={}", content.length);
    }

    /** 第三步：查询任务详情（轮询用）。 */
    public FileState queryTask(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalStateException("taskId 不能为空");
        }
        JsonNode root = executeAndParse(get(baseUrl() + "/v1/tasks/" + urlEncode(taskId)), "queryTask");
        JsonNode files = root.path("files");
        JsonNode fileNode = files.isArray() && !files.isEmpty() ? files.get(0) : null;
        if (fileNode == null) {
            throw new IllegalStateException("MinerU Tasks queryTask 返回缺少 files，body=" + root);
        }
        JsonNode error = fileNode.path("error");
        return new FileState(fileNode.path("file_id").asText(),
                fileNode.path("status").asText(),
                fileNode.path("result_url").asText(null),
                error.path("code").asText(null),
                error.path("message").asText(null));
    }

    /** 第四步：下载某文件的结果（字节；可能是 zip 也可能是纯 Markdown，解析器两种都认）。 */
    public byte[] downloadResult(String resultUrl) {
        if (resultUrl == null || resultUrl.isBlank()) {
            throw new IllegalStateException("result_url 不能为空");
        }
        HttpResponse<byte[]> response = send(get(resultUrl), HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("MinerU Tasks 下载结果失败 code=" + response.statusCode()
                    + " url=" + resultUrl);
        }
        byte[] body = response.body();
        if (body == null || body.length == 0) {
            throw new IllegalStateException("MinerU Tasks 结果为空");
        }
        return body;
    }

    // ===================== private helpers =====================

    /**
     * ★ 站 34：<b>自建服务支持哪些档位，是运行时才知道的</b> ⇒ 问它自己。
     *
     * <h3>【实测，2026-12-13】踩到的坑</h3>
     * <p>自建 MinerU（4.4.0）的 {@code GET /v1/tiers} 只返回 <b>flash / basic</b> 两档，
     * 而配置里的默认 tier 是 {@code standard}
     * ⇒ 提交任务直接 400：{@code Tier 'standard' is not available}
     * ⇒ <b>凡是走 MinerU 的格式（PDF/图片）全部上传失败</b>
     * （而 docx 走原生格式路径、不调 MinerU，所以现象是「一半成功」，很容易误判成解析器坏了）。
     *
     * <p>★ <b>为什么不能写死在配置里</b>：自建部署装了什么模型、开了哪几档，
     * 是<b>每个部署自己的事</b>（本机是 CPU 推理的 4.4.0，只给了 flash/basic），
     * 配置里写死一个值必然在别的部署上再踩一次 ⇒ <b>正确用法是「问服务它支持什么」</b>
     * （服务端本身就提供了 {@code /v1/tiers} 这个能力发现接口）。</p>
     *
     * <p>★ 降级策略：配置档位不在服务端列表里 ⇒ 降到 {@code flash}
     * （最便宜、最快的那档）并打 WARN；<b>查不到列表就按配置的来</b>
     * （宁可让服务端报错，也不要自作主张换档位）。</p>
     */
    private String effectiveTier() {
        String configured = properties.getTier();
        if (!properties.isSelfHosted()) {
            // 官方 SaaS：档位是【账号权益】，不在 /v1/tiers 里 ⇒ 不查、按配置来
            return configured;
        }
        Set<String> supported = supportedTiers();
        if (supported.isEmpty() || supported.contains(configured)) {
            return configured;
        }
        // ★ 降级要【质量优先】：自建服务给的两档里
        //   flash = "Fast local text extraction"（只抽文本，不做版面/公式识别），
        //   basic = "Basic parsing with local lightweight models"（完整解析）
        //   ⇒ 降级到 basic，宁可慢一点也要保住表格/公式 ⇒ flash 只在 basic 也不可用时兜底。
        String fallback = supported.contains("basic") ? "basic"
                : (supported.contains("flash") ? "flash"
                : supported.stream().sorted().findFirst().orElse(configured));
        log.warn("[mineru] 自建服务不支持档位 {}（它支持的：{}）⇒ 降级为 {}"
                + "（可在 mvp.mineru.tier 显式指定）", configured, supported, fallback);
        return fallback;
    }

    /**
     * 自建服务支持的档位集合（懒加载 + 缓存一次）。
     *
     * <p>★ 查不到就返回空集合 ⇒ 调用方按「不知道」处理（用配置值），
     * 不因为一次探测失败就挡住正常解析。</p>
     */
    private Set<String> supportedTiers() {
        Set<String> cached = supportedTiers;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (supportedTiers != null) {
                return supportedTiers;
            }
            Set<String> found = new LinkedHashSet<>();
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl() + "/v1/tiers"))
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
                HttpResponse<String> response = http.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() / 100 == 2) {
                    JsonNode data = mapper.readTree(response.body()).path("data");
                    if (data.isArray()) {
                        for (JsonNode node : data) {
                            String id = node.path("id").asText(null);
                            if (id != null && !id.isBlank()) {
                                found.add(id);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("[mineru] 读自建服务的档位列表失败（{}）⇒ 按配置的档位 {} 提交",
                        e.getMessage(), properties.getTier());
            }
            supportedTiers = found;
            return found;
        }
    }

    private String baseUrl() {
        String url = properties.getSelfHostedApiUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("MinerU 自建地址未配置（mvp.mineru.self-hosted-api-url）");
        }
        String trimmed = url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private HttpRequest jsonPost(String url, String json) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        applyAuth(builder);
        return builder.build();
    }

    private HttpRequest get(String url) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .GET();
        applyAuth(builder);
        return builder.build();
    }

    /** ★ 自建服务通常不配 key ⇒ 有 key 才发 Authorization。 */
    private void applyAuth(HttpRequest.Builder builder) {
        String key = properties.getSelfHostedApiKey();
        if (key != null && !key.isBlank()) {
            builder.header("Authorization", "Bearer " + key);
        }
    }

    /**
     * 发起并解析 JSON。
     *
     * <p>★ 自建的 Tasks API <b>没有 code/msg 外层信封</b>：成功就是直接对象；
     * 失败是 HTTP 4xx/5xx + {@code error:{code,message,param?}}。</p>
     */
    private JsonNode executeAndParse(HttpRequest request, String opName) {
        HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String body = response.body() == null ? "" : response.body();
        if (response.statusCode() / 100 != 2) {
            JsonNode error = safeRead(body).path("error");
            throw new IllegalStateException(String.format(
                    "MinerU Tasks %s HTTP 异常 code=%d error=%s msg=%s", opName, response.statusCode(),
                    error.path("code").asText("-"), error.path("message").asText(preview(body))));
        }
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            throw new IllegalStateException("MinerU Tasks " + opName + " 响应非 JSON：" + preview(body), e);
        }
    }

    private JsonNode safeRead(String body) {
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            return mapper.createObjectNode();
        }
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request, handler);
        } catch (IOException e) {
            throw new IllegalStateException("MinerU Tasks 请求网络异常：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("MinerU Tasks 请求被中断", e);
        }
    }

    private static String urlEncode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String preview(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 512 ? body : body.substring(0, 512);
    }
}
