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
        return downloadZip(zipUrl, null);
    }

    /**
     * 第四步：下载结果 zip（带【同 bucket 兜底】）。
     *
     * @param zipUrl       结果 zip 的预签名地址
     * @param fallbackHost 兜底域名（上传时用的 bucket 域名；null 表示不兜底）
     */
    public byte[] downloadZip(String zipUrl, String fallbackHost) {
        if (zipUrl == null || zipUrl.isBlank()) {
            throw new IllegalStateException("zipUrl 不能为空");
        }
        byte[] body = downloadBytes(zipUrl, fallbackHost, "downloadZip");
        if (body == null || body.length == 0) {
            throw new IllegalStateException("MinerU downloadZip 响应体为空");
        }
        return body;
    }

    // ===================== Agent 轻量 API（免 Token）=====================

    /**
     * ★ 站 30：<b>Agent 轻量 API</b> —— 申请上传地址（免 Token，按 IP 限频）。
     *
     * <p>★ MinerU 官方有两套接口：精准解析 API（要 Token，ragent 用的那套）与
     * <b>Agent 轻量 API</b>（免登录，≤10MB / ≤20页 / 只出 Markdown）。
     * 没有 Key 时用这一套，<b>仍然不是 Tika</b>（拿回来的仍是 Markdown ⇒ 照样能切块）。</p>
     *
     * <p>请求：{@code POST {agentApiUrl}/parse/file}，body 含 {@code file_name} 与解析参数；
     * 返回 {@code data.task_id} + {@code data.file_url}。</p>
     */
    public AgentUploadTicket requestAgentUpload(String fileName, boolean isOcr, boolean enableTable,
                                                boolean enableFormula, String language) {
        ObjectNode body = mapper.createObjectNode();
        body.put("file_name", fileName);
        body.put("is_ocr", isOcr);
        body.put("enable_table", enableTable);
        body.put("enable_formula", enableFormula);
        body.put("language", language == null ? "ch" : language);

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(agentBaseUrl() + "/parse/file"))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();

        JsonNode root = executeAndParse(httpRequest, "requestAgentUpload");
        ensureSuccess(root, "requestAgentUpload");

        JsonNode data = root.path("data");
        String taskId = data.path("task_id").asText(null);
        String fileUrl = data.path("file_url").asText(null);
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalStateException("MinerU requestAgentUpload 返回缺少 task_id，body=" + root);
        }
        if (fileUrl == null || fileUrl.isBlank()) {
            throw new IllegalStateException("MinerU requestAgentUpload 返回缺少 file_url，body=" + root);
        }
        log.info("[knowledge] MinerU 轻量 API 申请上传地址成功 taskId={} fileName={}", taskId, fileName);
        return new AgentUploadTicket(taskId, fileUrl);
    }

    /** 查询 Agent 轻量 API 的任务状态（轮询用）。 */
    public MinerUAgentStatus queryAgentResult(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalStateException("taskId 不能为空");
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(agentBaseUrl() + "/parse/" + taskId))
                .timeout(REQUEST_TIMEOUT)
                .GET()
                .build();

        JsonNode root = executeAndParse(request, "queryAgentResult");
        ensureSuccess(root, "queryAgentResult");

        JsonNode data = root.path("data");
        String state = data.path("state").asText("pending");
        String markdownUrl = data.path("markdown_url").asText(null);
        String errMsg = data.path("err_msg").asText(null);
        return new MinerUAgentStatus(state, markdownUrl, errMsg);
    }

    /** 下载 Agent 轻量 API 产出的 Markdown（CDN 链接，免鉴权）。 */
    public String downloadMarkdown(String markdownUrl) {
        return downloadMarkdown(markdownUrl, null);
    }

    /** 下载 Agent 轻量 API 产出的 Markdown（带【同 bucket 兜底】）。 */
    public String downloadMarkdown(String markdownUrl, String fallbackHost) {
        if (markdownUrl == null || markdownUrl.isBlank()) {
            throw new IllegalStateException("markdownUrl 不能为空");
        }
        String markdown = new String(downloadBytes(markdownUrl, fallbackHost, "downloadMarkdown"),
                StandardCharsets.UTF_8);
        if (markdown.isBlank()) {
            throw new IllegalStateException("MinerU downloadMarkdown 响应体为空");
        }
        return markdown;
    }

    /**
     * ★ 站 30：<b>下载 + 同 bucket 兜底</b>。
     *
     * <p>★ 为什么需要兜底：MinerU 给的结果地址在 <b>CDN 域名</b>上
     * （{@code cdn-mineru.openxlab.org.cn}），而<b>上传</b>用的是 <b>bucket 域名</b>
     * （{@code mineru.oss-cn-shanghai.aliyuncs.com}）——
     * <b>两者指向同一个 bucket、路径结构完全一致</b>（{@code /pdf/<日期>/<uuid>/full.md}）。
     * 实测：某些网络环境（代理按域名分流）能连 bucket 却连不上 CDN 域名
     * ⇒ <b>把结果地址的 host 换成上传时用的 host，同一个对象照样取得到</b>。</p>
     *
     * <p>⇒ 兜底只在【原地址连不上】（网络异常）时启用；HTTP 4xx/5xx 不兜底
     * （那是"对象不存在/被拒"，换域名也一样）。</p>
     */
    private byte[] downloadBytes(String url, String fallbackHost, String opName) {
        try {
            return getBytes(url);
        } catch (IllegalStateException primary) {
            String swapped = swapHost(url, fallbackHost);
            if (swapped == null) {
                throw primary;
            }
            log.warn("[knowledge] MinerU {} 主地址不可达（{}）⇒ 改用同 bucket 域名重试：{}", opName,
                    primary.getMessage(), fallbackHost);
            return getBytes(swapped);
        }
    }

    /** GET 一个地址并返回字节（失败抛异常）。 */
    private byte[] getBytes(String url) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .GET()
                .build();
        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("MinerU GET 失败 code=" + response.statusCode()
                    + " url=" + url + " body=" + preview(response.body()));
        }
        return response.body();
    }

    /**
     * 把 url 的 host 换成给定的 host（路径与查询串不变）；不可换时返回 null。
     *
     * <p>兜底域名支持 {@code host} 或 {@code host:port} 两种写法
     * （自建/本地测试时端口不是 443）。</p>
     */
    private static String swapHost(String url, String fallbackHost) {
        if (fallbackHost == null || fallbackHost.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (host == null) {
                return null;
            }
            String target = fallbackHost.trim();
            int colon = target.lastIndexOf(':');
            int port = uri.getPort();
            if (colon > 0 && colon < target.length() - 1) {
                port = Integer.parseInt(target.substring(colon + 1));
                target = target.substring(0, colon);
            }
            // ★ 主机与端口都相同才叫"同一个地址"（只换端口也是换地址 —— 端口不通正是要兜底的原因）
            if (host.equalsIgnoreCase(target) && port == uri.getPort()) {
                return null;
            }
            return new URI(uri.getScheme(), null, target, port, uri.getPath(),
                    uri.getQuery(), uri.getFragment()).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private String agentBaseUrl() {
        String url = properties.getAgentApiUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("MinerU agentApiUrl 未配置");
        }
        String trimmed = url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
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

    /**
     * 检查 MinerU 业务码，非 0 抛错（带 msg）。
     *
     * <p>★ <b>两种失败信封</b>（实测踩到）：
     * <ul>
     *   <li>业务层：{@code {"code":-10002,"msg":"invalid task_id"}}；</li>
     *   <li>鉴权/网关层：{@code {"success":false,"msgCode":"A0202","msg":"user authenticate failed"}}
     *       —— <b>没有 {@code code} 字段</b>！只读 {@code code} 会读出 -1，
     *       报成「code=-1 msg=unknown」⇒ 把「Token 无效」说成了「未知错误」。</li>
     * </ul>
     */
    private void ensureSuccess(JsonNode root, String opName) {
        JsonNode codeNode = root.get("code");
        if (codeNode != null && !codeNode.isNull()) {
            int code = codeNode.asInt(-1);
            if (code != 0) {
                String msg = root.path("msg").asText("unknown");
                throw new IllegalStateException(String.format(
                        "MinerU %s 业务异常 code=%d msg=%s", opName, code, msg));
            }
            return;
        }
        // 鉴权/网关层的失败信封：没有 code，只有 success=false + msgCode
        boolean failed = root.has("msgCode") || (root.has("success") && !root.path("success").asBoolean(true));
        if (failed) {
            String msgCode = root.path("msgCode").asText("");
            String msg = root.path("msg").asText("unknown");
            throw new IllegalStateException(String.format(
                    "MinerU %s 业务异常 msgCode=%s msg=%s%s", opName, msgCode, msg, explainMsgCode(msgCode)));
        }
    }

    /** 把常见的 msgCode 翻译成人话（省得看到一串码还要查文档）。 */
    private static String explainMsgCode(String msgCode) {
        return switch (msgCode) {
            case "A0202" -> "（Token 无效或没配：检查 MVP_MINERU_API_KEY）";
            case "A0211" -> "（Token 已过期：换一个新的）";
            default -> "";
        };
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
