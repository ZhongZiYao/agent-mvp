package com.example.mvp.knowledge.parser.mineru;

import com.example.mvp.knowledge.parser.ParsedDocument;
import com.example.mvp.knowledge.parser.StructuredDocumentParser;
import com.example.mvp.knowledge.parser.registry.ParseProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * ★ 站 30：<b>MinerU 文档解析器</b>（PDF / Word / PPT ⇒ 版面解析 ⇒ 块）。
 *
 * <p>★ 参照 ragent 的
 * {@code rag/src/main/java/com/nageoffer/ai/ragent/core/parser/mineru/MinerUDocumentParser.java}。</p>
 *
 * <h3>★ 为什么 PDF / Word / PPT 只有这一条路</h3>
 * <p>站 29 实测：Tika 把 3 页政策 PDF 抽成 18 条碎片（按视觉行切，句子被拦腰截断）。
 * 那种「解析成功但内容是碎片」的结果<b>比解析失败更难发现</b>
 * ⇒ 版面类格式一律走 MinerU，<b>没有 API Key 就明确失败</b>。</p>
 *
 * <h3>★ 没有 API Key 时必须抛明确的异常，绝不允许退回 Tika</h3>
 * <p>退回 Tika 正是被否定的做法。这里抛的是带明确处置建议的异常
 * （「请设置环境变量 MVP_MINERU_API_KEY」），让人一眼知道该做什么。</p>
 *
 * <h3>档位</h3>
 * <p>★ 只在 FAST 档认领（与 ragent 一致）：PDF 只有版面解析一条路，
 * 请求 FIDELITY 档时会按注册表的四段查找顺序回落到 FAST ⇒ 仍然是 MinerU。
 * 「档位」在这里不是开关，是「同一个 MIME 在不同档位下可以走不同解析器」的通用机制。</p>
 *
 * <h3>接线</h3>
 * <p>本类不是 {@code @Component}，由接线方注册成 Bean：</p>
 * <pre>
 *   &#64;Bean
 *   MinerUDocumentParser minerUDocumentParser(MinerUProperties properties) {
 *       MinerUClient client = new MinerUClient(properties);
 *       return new MinerUDocumentParser(client, new MinerUPollingExecutor(client, properties),
 *               new MinerUResultUnpacker(), properties);
 *   }
 * </pre>
 */
public class MinerUDocumentParser implements StructuredDocumentParser {

    private static final Logger log = LoggerFactory.getLogger(MinerUDocumentParser.class);

    /**
     * 版面解析类：PDF / Word / PPT。
     *
     * <p>⚠️ 这里<b>没有</b> {@code application/vnd.ms-word}、
     * {@code application/vnd.openxmlformats-officedocument.presentationml.slideshow}
     * 这类 Office 变体：Tika 探测 {@code .doc} / {@code .ppt} 给的是上面这六个标准 MIME，
     * 变体（MIME 带宏启用后缀）只在外部 Content-Type 里出现；
     * 少认领几个变体不影响启动自检（自检按扩展名走），但为了让「Tika 探测什么就能解析什么」成立，
     * 这里只认领探测结果里的标准项。</p>
     */
    private static final Set<String> LAYOUT_MIME_TYPES = Set.of(
            "application/pdf",
            "application/x-pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "image/png",
            "image/jpeg",
            "image/gif",
            "image/webp",
            "image/bmp",
            "image/tiff");


    /** options 字段：文件名（写进 Provenance.sourceFile，也是上传给 MinerU 的名字）。 */
    public static final String OPT_SOURCE_FILE = "sourceFile";

    /** options 字段：文档 ID（作为 MinerU 的 data_id）。 */
    public static final String OPT_DOCUMENT_ID = "documentId";

    /** metadata 字段：MinerU 分配的 batchId（排障时凭它去 MinerU 侧查任务）。 */
    public static final String META_BATCH_ID = "minerU.batchId";

    /** metadata 字段：结果 zip 的下载 URL（排障用）。 */
    public static final String META_ZIP_URL = "minerU.zipUrl";

    /** ★ 站 30：metadata 字段：Agent 轻量 API 的任务 id（排障用）。 */
    public static final String META_TASK_ID = "minerU.taskId";

    private final MinerUClient client;
    private final MinerUPollingExecutor pollingExecutor;
    private final MinerUResultUnpacker resultUnpacker;
    private final MinerUProperties properties;

    public MinerUDocumentParser(MinerUClient client,
                                MinerUPollingExecutor pollingExecutor,
                                MinerUResultUnpacker resultUnpacker,
                                MinerUProperties properties) {
        this.client = client;
        this.pollingExecutor = pollingExecutor;
        this.resultUnpacker = resultUnpacker;
        this.properties = properties;
    }

    @Override
    public String parserType() {
        return "mineru";
    }

    @Override
    public Map<ParseProfile, Set<String>> supportedMimeTypes() {
        return Map.of(ParseProfile.FAST, LAYOUT_MIME_TYPES);
    }

    @Override
    public ParsedDocument parseStructured(byte[] content, String mimeType, Map<String, Object> options) {
        if (content == null || content.length == 0) {
            throw new IllegalStateException("MinerU 解析输入字节为空");
        }
        String sourceFile = extractString(options, OPT_SOURCE_FILE, "");
        String documentId = extractString(options, OPT_DOCUMENT_ID, UUID.randomUUID().toString());
        String uploadName = resolveUploadName(sourceFile, mimeType, documentId);

        // ★ 没有 Key ⇒ 走 MinerU 官方的【Agent 轻量 API】（免登录，按 IP 限频）
        //   —— 拿回来的仍然是 Markdown ⇒ 照样切得出结构化的块；
        //   ★ 绝不是退回 Tika（那会把 PDF 按视觉行碎成一片，比解析失败更难发现）。
        if (!properties.isApiKeyConfigured()) {
            if (!properties.isAgentApiEnabled()) {
                throw new IllegalStateException("MinerU 未配置 API Key，请设置环境变量 MVP_MINERU_API_KEY");
            }
            return parseWithAgentApi(content, mimeType, sourceFile, uploadName);
        }

        // 1. 申请上传链接（只提交元信息）
        BatchUploadTicket ticket = client.requestUpload(buildSubmitRequest(uploadName, documentId));

        // 2. 把源文件字节直接 PUT 上传到 MinerU OSS
        client.uploadFile(ticket.uploadUrl(), content);
        log.info("[knowledge] MinerU 源文件上传完毕 documentId={} batchId={}", documentId, ticket.batchId());

        // 3. 阻塞等待完成（上传动作本身就触发解析，无需再调提交接口）
        MinerUStatus status = pollingExecutor.awaitCompletion(ticket.batchId());

        // 4. 下载结果 zip（预签名链接有时效 ⇒ 拿到就立刻下）
        // ★ 同 bucket 兜底：CDN 域名连不上时，用上传时用的 bucket 域名取同一个对象
        byte[] zipBytes = client.downloadZip(status.zipUrl(), fallbackHost(ticket.uploadUrl()));

        // 5. 解包成块
        ParsedDocument parsed = resultUnpacker.unpack(zipBytes, sourceFile);

        // 6. batchId + zipUrl 注入 metadata，供排障
        Map<String, Object> metadata = new HashMap<>(parsed.metadata());
        metadata.put(META_BATCH_ID, ticket.batchId());
        metadata.put(META_ZIP_URL, status.zipUrl() == null ? "" : status.zipUrl());
        metadata.put("parser", parserType());
        metadata.put("mimeType", mimeType == null ? "" : mimeType);
        metadata.put("sourceFile", uploadName);

        return ParsedDocument.of(parsed.blocks(), metadata);
    }

    /**
     * ★ 站 30：<b>Agent 轻量 API</b>流程（免 Token）。
     *
     * <p>官方文档：{@code POST /api/v1/agent/parse/file} ⇒ 拿 {@code file_url}
     * ⇒ PUT 字节 ⇒ {@code GET /api/v1/agent/parse/{task_id}} 轮询
     * ⇒ {@code GET markdown_url} 拿 Markdown（CDN 链接）。</p>
     *
     * <p>⚠️ 限制：<b>≤10MB / ≤20页 / 单文件</b>；输出只有 Markdown
     * （没有 zip 里的图片与版面 JSON）。本站的上传上限正好是 10 MB ⇒ 够用。</p>
     */
    private ParsedDocument parseWithAgentApi(byte[] content, String mimeType,
                                             String sourceFile, String uploadName) {
        AgentUploadTicket ticket = client.requestAgentUpload(uploadName, properties.isOcr(),
                properties.isEnableTable(), properties.isEnableFormula(), properties.getLanguage());
        client.uploadFile(ticket.uploadUrl(), content);
        log.info("[knowledge] MinerU 轻量 API 源文件上传完毕 documentId={} taskId={}", uploadName, ticket.taskId());

        MinerUAgentStatus status = pollingExecutor.awaitAgentCompletion(ticket.taskId());
        // ★ 同 bucket 兜底（见 MinerUClient#downloadBytes 的说明）
        String markdown = client.downloadMarkdown(status.markdownUrl(), fallbackHost(ticket.uploadUrl()));
        ParsedDocument parsed = resultUnpacker.unpackMarkdown(markdown, sourceFile);

        Map<String, Object> metadata = new HashMap<>(parsed.metadata());
        metadata.put(META_TASK_ID, ticket.taskId());
        metadata.put("parser", parserType());
        metadata.put("mode", "agent-lite");
        metadata.put("mimeType", mimeType == null ? "" : mimeType);
        metadata.put("sourceFile", uploadName);
        return ParsedDocument.of(parsed.blocks(), metadata);
    }

    /**
     * 计算上传给 MinerU 的文件名：<b>必须带扩展名</b>（MinerU 靠它识别格式），
     * 缺原始文件名时按 MIME 补一个。
     */
    private String resolveUploadName(String sourceFile, String mimeType, String documentId) {
        if (sourceFile != null && !sourceFile.isBlank()) {
            return sourceFile;
        }
        return "doc-" + documentId + extFromMime(mimeType);
    }

    private BatchSubmitRequest buildSubmitRequest(String fileName, String documentId) {
        return new BatchSubmitRequest(
                fileName,
                documentId,
                properties.isOcr(),
                properties.isEnableTable(),
                properties.isEnableFormula(),
                properties.getLanguage());
    }

    private static String extFromMime(String mimeType) {
        if (mimeType == null) {
            return ".bin";
        }
        String lower = mimeType.toLowerCase(Locale.ROOT);
        if (lower.contains("pdf")) {
            return ".pdf";
        }
        if (lower.contains("image/")) {
            // ★ 站 37：图片也要带对扩展名 —— MinerU 靠扩展名识别格式
            if (lower.contains("image/png")) {
                return ".png";
            }
            if (lower.contains("image/jpeg")) {
                return ".jpg";
            }
            if (lower.contains("image/gif")) {
                return ".gif";
            }
            if (lower.contains("image/webp")) {
                return ".webp";
            }
            if (lower.contains("image/bmp")) {
                return ".bmp";
            }
            if (lower.contains("image/tiff")) {
                return ".tiff";
            }
            return ".png";
        }
        if (lower.contains("wordprocessingml")) {
            return ".docx";
        }
        if (lower.contains("msword")) {
            return ".doc";
        }
        if (lower.contains("presentationml")) {
            return ".pptx";
        }
        if (lower.contains("powerpoint")) {
            return ".ppt";
        }
        return ".bin";
    }

    /**
     * 同 bucket 兜底用的 host（上传地址的 host）；开关关闭时返回 null。
     */
    private String fallbackHost(String uploadUrl) {
        return properties.isSameBucketFallback() ? hostOf(uploadUrl) : null;
    }

    /** 取 URL 的 host（用于同 bucket 兜底）。 */
    private static String hostOf(String url) {
        try {
            return url == null ? null : java.net.URI.create(url).getHost();
        } catch (Exception e) {
            return null;
        }
    }

    private static String extractString(Map<String, Object> options, String key, String defaultValue) {
        if (options == null) {
            return defaultValue;
        }
        Object value = options.get(key);
        return (value == null || value.toString().isBlank()) ? defaultValue : value.toString();
    }
}
