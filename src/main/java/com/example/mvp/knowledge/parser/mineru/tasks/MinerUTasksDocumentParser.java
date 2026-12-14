package com.example.mvp.knowledge.parser.mineru.tasks;

import com.example.mvp.knowledge.parser.ParsedDocument;
import com.example.mvp.knowledge.parser.StructuredDocumentParser;
import com.example.mvp.knowledge.parser.mineru.MinerUProperties;
import com.example.mvp.knowledge.parser.mineru.MinerUResultUnpacker;
import com.example.mvp.knowledge.parser.registry.ParseProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 30：<b>自建 MinerU</b> 的解析器（官方 4.1.0 的 Tasks API）。
 *
 * <h3>★ 为什么需要第二个实现</h3>
 * <p>SaaS 走 {@code /api/v4/file-urls/batch}（要 Token）或 {@code /api/v1/agent/parse/file}（免登录），
 * 自建走 <b>{@code /v1/tasks}</b>（清单式 JSON + 任务/文件两级状态 + 每文件一个 {@code result_url}）——
 * <b>两者的路径、请求体、响应信封、状态模型全不一样</b> ⇒ 不能只改一个 base-url。</p>
 *
 * <p>★ 两条实现认领<b>同一批 MIME</b> ⇒ 解析器注册表会因「键冲突」拒绝同时存在
 * ⇒ 由 {@code mvp.mineru.self-hosted} 开关决定注册哪一条（见 {@code KnowledgeConfig}）。</p>
 *
 * <h3>★ 与 SaaS 版的共同点</h3>
 * <p>结果都要落到 Markdown ⇒ <b>复用同一个 visitor</b>
 * （{@code MinerUResultUnpacker} 的 zip 解包 / markdown 解包）⇒ 两条通路切出来的块一致。</p>
 */
public class MinerUTasksDocumentParser implements StructuredDocumentParser {

    private static final Logger log = LoggerFactory.getLogger(MinerUTasksDocumentParser.class);

    /** 版面解析类：PDF / Word / PPT（与 SaaS 版认领同一批 MIME）。 */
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


    /** options 字段：文件名（写进 Provenance.sourceFile，也是提交给 MinerU 的 file_name）。 */
    public static final String OPT_SOURCE_FILE = "sourceFile";

    /** metadata 字段：任务 id（排障用）。 */
    public static final String META_TASK_ID = "minerU.taskId";

    /** ★ 站 39：两次中断间隔小于这个值 ⇒ 算「连续中断」。 */
    private static final long INTERRUPT_GRACE_MILLIS = 10_000L;

    /** ★ 站 39：连续中断到这个次数 ⇒ 认定线程真被取消了 ⇒ 放弃（远端任务随之作废）。 */
    private static final int MAX_CONSECUTIVE_INTERRUPTS = 2;

    private final MinerUTasksClient client;
    private final MinerUResultUnpacker unpacker;
    private final MinerUProperties properties;

    public MinerUTasksDocumentParser(MinerUTasksClient client,
                                     MinerUResultUnpacker unpacker,
                                     MinerUProperties properties) {
        this.client = client;
        this.unpacker = unpacker;
        this.properties = properties;
    }

    @Override
    public String parserType() {
        return "mineru-self-hosted";
    }

    @Override
    public Map<ParseProfile, Set<String>> supportedMimeTypes() {
        return Map.of(ParseProfile.FAST, LAYOUT_MIME_TYPES);
    }

    @Override
    public ParsedDocument parseStructured(byte[] content, String mimeType, Map<String, Object> options) {
        if (content == null || content.length == 0) {
            throw new IllegalStateException("MinerU 自建解析输入字节为空");
        }
        String sourceFile = options == null ? "" : String.valueOf(options.getOrDefault(OPT_SOURCE_FILE, ""));
        // ★ file_name 只能是 basename（含 / \ : 会被官方拒）⇒ 自己做一次兜底截取
        String fileName = basename(sourceFile.isBlank() ? "upload" + extFromMime(mimeType) : sourceFile);

        // ① 提交清单
        MinerUTasksClient.TaskReceipt receipt =
                client.createTask(fileName, content.length, sha256(content));
        // ② PUT 字节（用回执里给的 headers）
        //    ★ 回执里没有 upload ⇒ 哈希缓存命中，服务端已有这份字节 ⇒ 【不用传】，直接轮询
        if (receipt.uploadUrl() != null && !receipt.uploadUrl().isBlank()) {
            client.upload(receipt.uploadUrl(), receipt.uploadHeaders(), content);
            log.info("[knowledge] MinerU 自建源文件上传完毕 taskId={} fileName={}", receipt.taskId(), fileName);
        } else {
            log.info("[knowledge] MinerU 自建命中哈希缓存，跳过上传 taskId={} fileName={}",
                    receipt.taskId(), fileName);
        }

        // ③ 轮询到该文件完成 / 失败 / 超时
        MinerUTasksClient.FileState state = awaitCompletion(receipt.taskId());

        // ④ 下载结果并解包（zip ⇒ 复用 SaaS 版解包；纯文本 ⇒ 当 Markdown 处理）
        byte[] result = client.downloadResult(state.resultUrl());
        ParsedDocument parsed = isZip(result)
                ? unpacker.unpack(result, sourceFile)
                : unpacker.unpackMarkdown(new String(result, StandardCharsets.UTF_8), sourceFile);

        Map<String, Object> metadata = new java.util.HashMap<>(parsed.metadata());
        metadata.put(META_TASK_ID, receipt.taskId());
        metadata.put("parser", parserType());
        metadata.put("mimeType", mimeType == null ? "" : mimeType);
        metadata.put("sourceFile", fileName);
        return ParsedDocument.of(parsed.blocks(), metadata);
    }

    /** 轮询到该文件终态（completed / failed）或超时。 */
    private MinerUTasksClient.FileState awaitCompletion(String taskId) {
        long timeoutMillis = Math.max(1, properties.getTimeoutSeconds()) * 1000L;
        long intervalMillis = Math.max(200L, properties.getPollIntervalSeconds() * 1000L);
        long deadline = System.currentTimeMillis() + timeoutMillis;
        // ★ 站 39：轮询期间被【中断】不再直接判死。
        //   【实测】20 份批量上传里有 3 份报「轮询被中断」⇒ 文档被标成 FAILED ⇒
        //   虽然 RocketMQ 之后重试又救回了 READY，但中间那次失败会：
        //     ① 让界面先闪一下「失败」；
        //     ② 触发一次无谓的 MQ 重投（同一份文件再解析一遍）。
        //   中断的来源是消费线程被 RocketMQ 取消（rebalance / 消费者重启），
        //   【与远端任务无关】—— 远端那个 MinerU 任务还在跑、还在出结果。
        //   ⇒ 中断只影响【本线程的等待】⇒ 记一笔、继续轮询，直到总超时。
        //   ★ 连续两次中断（间隔很短）才认定「这个线程真的被取消了」⇒ 退出。
        long lastInterruptAt = 0L;
        int interrupts = 0;
        while (true) {
            MinerUTasksClient.FileState state = client.queryTask(taskId);
            if (state.completed()) {
                return state;
            }
            if (state.failed()) {
                throw new IllegalStateException("MinerU 自建解析失败 taskId=" + taskId
                        + " code=" + state.errorCode() + " msg=" + state.errorMessage());
            }
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("MinerU 自建解析超时（>" + properties.getTimeoutSeconds()
                        + "s）taskId=" + taskId + " 末态=" + state.status());
            }
            try {
                Thread.sleep(intervalMillis);
            } catch (InterruptedException e) {
                long now = System.currentTimeMillis();
                interrupts = (now - lastInterruptAt < INTERRUPT_GRACE_MILLIS) ? interrupts + 1 : 1;
                lastInterruptAt = now;
                if (interrupts >= MAX_CONSECUTIVE_INTERRUPTS) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("MinerU 自建解析轮询被中断 taskId=" + taskId, e);
                }
                log.warn("[knowledge] MinerU 轮询被中断（继续等待，远端任务仍在跑）taskId={} 第 {} 次",
                        taskId, interrupts);
                // ★ 不重新置位中断标记：置位会让下一次 Thread.sleep 立刻再抛 ⇒ 变成空转。
                //   （异常抛出时中断标记已被 JVM 清掉，这里什么都不做即可。）
            }
        }
    }

    /** 结果是不是 zip（zip 的魔数是 PK）。 */
    private static boolean isZip(byte[] bytes) {
        return bytes.length >= 4 && bytes[0] == 0x50 && bytes[1] == 0x4B;
    }

    /** 取 basename（去掉目录成分）。 */
    private static String basename(String name) {
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String base = slash >= 0 ? name.substring(slash + 1) : name;
        return base.isBlank() ? "upload.pdf" : base;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (Exception e) {
            return null;
        }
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
}
