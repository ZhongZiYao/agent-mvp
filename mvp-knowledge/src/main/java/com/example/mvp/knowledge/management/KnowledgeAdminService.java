package com.example.mvp.knowledge.management;

import com.example.mvp.knowledge.entity.KnowledgeDocumentDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.mapper.KnowledgeDocumentMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.config.KnowledgeProperties;
import com.example.mvp.identity.audit.ConfigChangeBizType;
import com.example.mvp.identity.audit.ConfigChangeLogService;
import com.example.mvp.identity.audit.ConfigChangeOperation;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.mq.KnowledgeDocumentEventBus;
import com.example.mvp.knowledge.parser.MimeDetector;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;
import com.example.mvp.core.storage.FileStorage;
import com.example.mvp.core.storage.MinioFileStorage;
import com.example.mvp.knowledge.vo.KnowledgeDeleteOutcome;
import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * ★ 站 28：<b>知识管理面</b>的上传 / 状态 / 重切 / 删除。
 *
 * <h3>★ 两阶段（照参考实现的形状）</h3>
 * <pre>
 *   ① 上传（同步、快）：校验 → MIME 识别 → 存对象存储 → 文档行落库 → 投递切块任务
 *   ② 切块（异步、慢）：消费消息 → 解析 → 抽规则 → 写规则 → 增量索引 → 更新状态
 * </pre>
 * ⇒ 上传接口<b>不等待解析与嵌入</b>（那是几百毫秒到几秒的事，放请求线程里会把上传变成慢接口）。
 *
 * <h3>★ 失败发生在【第一个副作用之前】</h3>
 * <p>「不支持的文件类型」「文件太大」这些校验<b>在存文件之前</b>做完 ⇒
 * 不会留下「存了文件但永远切不出块」的孤儿文档
 * （参考实现那边也是这个纪律：{@code canParse} 不通过 ⇒ 删掉刚落的文件 + 拒绝）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
public class KnowledgeAdminService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeAdminService.class);

    /** 文档状态：待切块。 */
    public static final String STATUS_PENDING = "PENDING";
    /** 文档状态：就绪。 */
    public static final String STATUS_READY = "READY";
    /** 文档状态：失败。 */
    public static final String STATUS_FAILED = "FAILED";

    /**
     * 预览返回的最大字符数（★ 站 31）。
     *
     * <p>★ 为什么要上限：原来预览接口把原文件整个读出来当字符串返回，
     * 那份 PPTX 是 <b>372 万字符</b> ⇒ 前端 {@code <pre>} 直接把页面撑爆
     * （顺带把表格的溢出 tooltip 也搞失效了 —— 同一个 DOM 里塞了 372 万字符）。</p>
     */
    public static final int PREVIEW_MAX_CHARS = 200_000;

    private final KnowledgeDocumentMapper documentMapper;
    private final FileStorage storage;
    private final MimeDetector mimeDetector;
    private final ParserRegistry parserRegistry;
    private final ChunkTaskDispatcher dispatcher;
    private final KnowledgeIndexService indexService;
    private final KnowledgeProperties properties;
    /** ★ 站 29：状态变化推给 SSE 订阅者（前端不用轮询）。 */
    private final KnowledgeDocumentEventBus eventBus;

    /**
     * ★ 站 97：配置变更审计（★ 记在 service 层 ⇒ 任何入口的写操作都记得到）。
     *
     * <p>⚠️ <b>刻意用 setter 注入而不是构造参数</b>：
     * ★ 本项目记过的坑 —— 「加构造参数就是改一处、动全身」（三个既有测试都得改）。
     * ⇒ 审计是<b>旁路</b>（它挂了不该让知识管理起不来）⇒ 可选依赖 + setter 更合适。</p>
     */
    private ConfigChangeLogService changeLog;

    /** ★ 站 97：注入配置变更审计（可选；没装配时写操作仍可用，只是没有审计）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setChangeLog(ConfigChangeLogService changeLog) {
        this.changeLog = changeLog;
    }

    public KnowledgeAdminService(KnowledgeDocumentMapper documentMapper,
                                FileStorage storage,
                                MimeDetector mimeDetector,
                                ParserRegistry parserRegistry,
                                ChunkTaskDispatcher dispatcher,
                                KnowledgeIndexService indexService,
                                KnowledgeProperties properties,
                                KnowledgeDocumentEventBus eventBus) {
        this.documentMapper = documentMapper;
        this.storage = storage;
        this.mimeDetector = mimeDetector;
        this.parserRegistry = parserRegistry;
        this.dispatcher = dispatcher;
        this.indexService = indexService;
        this.properties = properties;
        this.eventBus = eventBus;
    }

    /**
     * 上传一个文档。
     *
     * @param file     上传的文件
     * @param category 默认分类（文档里没声明时用）
     * @param operator 操作人（登录用户名）
     * @return 文档视图（状态 = PENDING）
     */
    public KnowledgeDocumentVO upload(MultipartFile file, String category, String operator) {
        if (file == null || file.isEmpty()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "文件为空");
        }
        if (!storage.available()) {
            throw new ClientException(ErrorCode.INTERNAL_ERROR, "未接入对象存储（MinIO），上传功能不可用");
        }
        long max = properties.resolvedMaxFileBytes();
        if (file.getSize() > max) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "文件超过上限（" + (max / 1024 / 1024) + " MB）");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "读取上传文件失败：" + e.getMessage());
        }

        // ★ MIME 识别 + 能否解析 —— 必须在【存文件之前】判掉
        String mimeType = mimeDetector.detect(bytes, file.getOriginalFilename());
        // ★ 站 30：能不能解析由【解析器注册表】说了算（每个 MIME 都有专属解析器认领）
        if (!parserRegistry.canParse(mimeType)) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "暂不支持的文件类型：" + mimeType
                            + "（支持 txt / md / csv / html / pdf / doc / docx / ppt / pptx"
                            + " / png / jpg / gif / webp / bmp / tiff；"
                            + "其中 pdf / doc / docx / ppt / pptx 与图片走 MinerU 版面解析）");
        }

        String docId = "doc-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String docName = file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()
                ? "upload.bin" : file.getOriginalFilename();

        // ① 存对象存储
        String fileUrl;
        try (InputStream content = new ByteArrayInputStream(bytes)) {
            fileUrl = storage.put(MinioFileStorage.newObjectKey(docId, docName), content, mimeType);
        } catch (Exception e) {
            throw new ClientException(ErrorCode.INTERNAL_ERROR, "对象存储写入失败：" + e.getMessage());
        }

        // ② 文档行落库（PENDING）
        KnowledgeDocumentDO document = new KnowledgeDocumentDO();
        document.setDocId(docId);
        document.setDocName(docName);
        document.setFileUrl(fileUrl);
        document.setMimeType(mimeType);
        document.setFileSize((long) bytes.length);
        document.setStatus(STATUS_PENDING);
        document.setBlockCount(0);
        document.setChunkCount(0);
        document.setCreatedBy(operator);
        document.setCreateTime(LocalDateTime.now());
        document.setUpdateTime(LocalDateTime.now());
        documentMapper.insert(document);

        // ★ 站 29：先推一次 PENDING（前端立刻看到这一行，不用等列表刷新）
        eventBus.publish(toVo(document));
        // ③ 投递切块任务（失败 ⇒ 当场同步做，别把文档留在 PENDING 死等）
        if (!dispatcher.dispatch(docId, ChunkTaskDispatcher.Mode.ASYNC)) {
            log.info("[knowledge] 消息未受理（MQ 不可用？）—— 改为同步切块：docId={}", docId);
            runIndex(docId, operator);
        }

        log.info("[knowledge] 已上传：docId={} name={} mime={} size={}B", docId, docName, mimeType, bytes.length);
        // ★ 站 97：记一条配置变更（知识内容变了 ⇒ 检索结果会变 ⇒ 必须可归因）
        recordChange(operator, ConfigChangeBizType.KNOWLEDGE, ConfigChangeOperation.CREATE,
                "knowledge_document", docId,
                "上传文档《" + docName + "》（" + mimeType + "，" + bytes.length + " 字节）",
                "{\"docName\":\"" + docName + "\",\"mimeType\":\"" + mimeType
                        + "\",\"size\":" + bytes.length + "}");
        return toVo(document);
    }

    /**
     * 重新切块（重发任务）。
     *
     * @param docId    文档 id
     * @param mode     异步（发 MQ）还是同步（当场做）
     * @param operator 操作人
     */
    public KnowledgeDocumentVO reindex(String docId, ChunkTaskDispatcher.Mode mode, String operator) {
        KnowledgeDocumentDO document = require(docId);
        document.setStatus(STATUS_PENDING);
        document.setLastError(null);
        document.setUpdateTime(LocalDateTime.now());
        documentMapper.updateById(document);
        eventBus.publish(toVo(document));

        if (mode == ChunkTaskDispatcher.Mode.SYNC) {
            // 同步：当场做（dev / 单测 / MQ 不可用时的兜底）
            runIndex(docId, operator);
        } else {
            dispatcher.dispatch(docId, ChunkTaskDispatcher.Mode.ASYNC);
        }
        // ★ 站 97：重建索引单列一个操作类型（★ 原文没变，但检索结果变了 ⇒ 归因上不是一回事）
        recordChange(operator, ConfigChangeBizType.KNOWLEDGE, ConfigChangeOperation.REINDEX,
                "knowledge_document", docId,
                "重建索引：" + document.getDocName() + "（" + mode + "）", null);
        return toVo(require(docId));
    }

    /**
     * 执行一次索引（同步）。
     *
     * <p>★ 失败要<b>落到文档行上</b>（status=FAILED + last_error）——
     * 否则管理员看到的是「一直 PENDING」，不知道卡在哪一步。</p>
     *
     * @return 处理结果（失败时抛异常，但状态已经落库）
     */
    public KnowledgeIndexService.IndexResult runIndex(String docId, String operator) {
        KnowledgeDocumentDO document = require(docId);
        String category = defaultCategory(document);
        try {
            KnowledgeIndexService.IndexResult result = indexService.index(docId, category);
            document.setStatus(STATUS_READY);
            document.setBlockCount(result.blockCount());
            document.setChunkCount(result.chunkCount());
            document.setLastError(null);
            document.setUpdateTime(LocalDateTime.now());
            documentMapper.updateById(document);
            eventBus.publish(toVo(document));
            return result;
        } catch (RuntimeException e) {
            log.warn("[knowledge] 索引失败：docId={} —— {}", docId, e.getMessage());
            document.setStatus(STATUS_FAILED);
            document.setLastError(abbreviate(e.getMessage()));
            document.setUpdateTime(LocalDateTime.now());
            documentMapper.updateById(document);
            eventBus.publish(toVo(document));
            throw e;
        }
    }

    /** 文档列表（按创建时间倒序）。 */
    public List<KnowledgeDocumentVO> list(int limit) {
        List<KnowledgeDocumentDO> documents = documentMapper.selectList(
                new LambdaQueryWrapper<KnowledgeDocumentDO>()
                        .orderByDesc(KnowledgeDocumentDO::getCreateTime)
                        .last("limit " + Math.max(1, Math.min(limit, 200))));
        return documents.stream().map(this::toVo).toList();
    }

    /** 文档详情。 */
    public KnowledgeDocumentVO get(String docId) {
        return toVo(require(docId));
    }

    /**
     * 删一个文档：连带删它的块行、向量分块，以及原始文件。
     *
     * <p>★ 顺序：<b>先删索引与块，再删文件</b>——
     * 反过来的话，文件删了但索引还在 ⇒ 召回到的是「已经删掉的文档」。</p>
     *
     * <h3>★ 站 35：原文件删除挪到【事务提交之后】</h3>
     * <p>文件删除是<b>不可回滚的副作用</b>：放在事务里 ⇒ 文件删了但事务回滚
     * ⇒ 文档行还在、原文件没了 ⇒ 之后「重新切块」必然失败（读不到源文件）⇒ <b>死文档</b>。
     * <br>⇒ 改成：<b>事务内只删 DB</b>；文件删除注册成 {@code afterCommit} 回调。
     * <br>★ 这个顺序的代价也要认：<b>事务已提交、文件没删成功 ⇒ 对象残留在桶里</b>
     * ⇒ 所以失败必须<b>如实告诉管理员</b>（{@link KnowledgeDeleteOutcome}），不能只进日志。</p>
     *
     * @return 删除结果（含「原文件有没有真的删掉」）
     */
    @Transactional
    public KnowledgeDeleteOutcome delete(String docId, String operator) {
        KnowledgeDocumentDO document = require(docId);
        // 块行 + 向量分块
        indexService.deleteDocument(docId);
        // 文档行
        documentMapper.deleteById(document.getId());
        log.info("[knowledge] 已删除文档（DB）：docId={} by={}", docId, operator);
        // ★ 站 97：删除也要记（★ 删政策是影响面最大的一类变更）
        recordChange(operator, ConfigChangeBizType.KNOWLEDGE, ConfigChangeOperation.DELETE,
                "knowledge_document", docId,
                "删除文档《" + document.getDocName() + "》", null);

        // ★ 原文件删除：推迟到【事务提交之后】（★ 没有事务环境时直接删）
        KnowledgeDeleteOutcome outcome = new KnowledgeDeleteOutcome(docId);
        String fileUrl = document.getFileUrl();
        Runnable removeObject = () -> removeObject(docId, fileUrl, outcome);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    removeObject.run();
                }
            });
        } else {
            removeObject.run();
        }
        return outcome;
    }

    /**
     * 真去对象存储删原文件。
     *
     * <p>★ <b>失败不抛</b>：抛了也没用（事务已经提交，DB 侧改不回去了）⇒
     * 改成把失败写进 {@link KnowledgeDeleteOutcome}，由调用方如实告知管理员。
     * <br>⚠️ 同一个对象引用在提交后被补写，而调用方拿到返回值时提交已经完成
     * ⇒ 调用方拿到的就是补写后的状态。</p>
     */
    private void removeObject(String docId, String fileUrl, KnowledgeDeleteOutcome outcome) {
        if (fileUrl == null || fileUrl.isBlank()) {
            return;
        }
        try {
            storage.delete(fileUrl);
            log.info("[knowledge] 原文件已清理：docId={} url={}", docId, fileUrl);
        } catch (RuntimeException e) {
            outcome.markObjectFailed("文档已删除，但原文件清理失败（对象存储不可用）：" + e.getMessage()
                    + "；需运维手工清理对象：" + fileUrl);
            log.error("[knowledge] 删除文档时清理原文件失败：docId={} url={} err={}",
                    docId, fileUrl, e.getMessage());
        }
    }

    /**
     * ★ 站 30：某个文档切出的【块】（管理面核对用）。
     *
     * <p>★ 为什么要有它：切块是【按文档结构】决定的（管理员可能上传了格式很乱的文档）⇒
     * 管理员要能<b>看到切成了什么</b>并去改文档 ——
     * 没有这个视图，管理员就只能「上传完发现查不到」，却不知道切成了什么。</p>
     */
    public List<KnowledgePO> chunks(String docId) {
        require(docId);
        return indexService.chunksOf(docId);
    }

    /**
     * 预览内容。
     *
     * <h3>★ 站 31 修：原来这里把原文件字节【按 UTF-8 解成字符串】返回</h3>
     * <p>实测（2026-12-10）：预览那份上传的 PDF 返回了 <b>47 万字符</b>的二进制乱码
     * （{@code %PDF-1.7\n%³…}），预览 PPTX 返回 <b>372 万字符</b>的 zip 二进制
     * （{@code PK\x03\x04…}）⇒ 前端把些塞进 {@code <pre>} ⇒ <b>页面被撑爆</b>。</p>
     *
     * <h3>现在按 MIME 分流</h3>
     * <ul>
     *   <li><b>文本类</b>（md / txt / csv / json / xml / html…）⇒ 真的原文（带长度上限）；</li>
     *   <li><b>富文档</b>（pdf / doc / ppt…）⇒ 返回<b>解析后的文本</b>
     *       （把它切出的块按序拼起来）—— 原始二进制浏览器本来就看不下去，
     *       而管理员点「预览」真正想看的是「这份文档被解析成了什么」。</li>
     * </ul>
     *
     * <h3>★ 兜底护栏：可打印字符比例</h3>
     * <p>即使 MIME 说自己是文本，内容也可能其实是二进制 ⇒
     * 解码后按「可打印字符占比」再判一次，低于阈值就当二进制处理
     * ⇒ <b>永远不把二进制当文本返回</b>（这才是根治点，光按 MIME 分流还会漏）。</p>
     *
     * @return {@code content} + {@code mode}(text/parsed) + {@code truncated} + {@code note}
     */
    public java.util.Map<String, Object> preview(String docId) {
        KnowledgeDocumentDO document = require(docId);
        String mime = document.getMimeType() == null ? "" : document.getMimeType().toLowerCase(Locale.ROOT);

        // ① 文本类：给原文（截断到上限）
        if (isTextMime(mime)) {
            byte[] bytes;
            try (InputStream content = storage.get(document.getFileUrl())) {
                bytes = content.readAllBytes();
            } catch (Exception e) {
                throw new ClientException(ErrorCode.INTERNAL_ERROR, "读取原文失败：" + e.getMessage());
            }
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (!looksLikeText(text)) {
                // ★ MIME 说文本、实际是二进制 ⇒ 退回「解析后的文本」
                return parsedPreview(docId, "文件内容不是可读文本（已按二进制处理）");
            }
            boolean truncated = text.length() > PREVIEW_MAX_CHARS;
            if (truncated) {
                text = text.substring(0, PREVIEW_MAX_CHARS);
            }
            return previewResult(text, "text", truncated,
                    truncated ? "原文过长，已截断到 " + PREVIEW_MAX_CHARS + " 字符" : "");
        }

        // ② 富文档：给解析后的文本（块）
        return parsedPreview(docId, "原始文件是二进制（" + (mime.isBlank() ? "未知类型" : mime) + "），以下为解析后的文本");
    }

    /**
     * 「解析后的文本」预览：把它切出的块按序拼起来。
     *
     * <p>★ 为什么不用「重新解析一次」：解析一次要几秒到几十秒（MinerU 还要发云端），
     * 而块里就是解析后的文本 ⇒ 直接用，零成本、零副作用。</p>
     */
    private java.util.Map<String, Object> parsedPreview(String docId, String note) {
        StringBuilder sb = new StringBuilder();
        for (KnowledgePO chunk : indexService.chunksOf(docId)) {
            sb.append(chunk.getContent() == null ? "" : chunk.getContent()).append("\n\n");
        }
        String text = sb.toString().strip();
        if (text.isEmpty()) {
            text = "（这份文档还没有切出任何块 —— 可能仍在处理中，或解析失败。）";
        }
        boolean truncated = text.length() > PREVIEW_MAX_CHARS;
        if (truncated) {
            text = text.substring(0, PREVIEW_MAX_CHARS);
        }
        return previewResult(text, "parsed", truncated,
                (truncated ? note + "；已截断到 " + PREVIEW_MAX_CHARS + " 字符" : note));
    }

    /** 预览结果的统一形状（前端 {@code KnowledgePreview}）。 */
    private static java.util.Map<String, Object> previewResult(String content, String mode,
                                                                boolean truncated, String note) {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("content", content);
        result.put("mode", mode);
        result.put("truncated", truncated);
        result.put("note", note == null ? "" : note);
        return result;
    }

    /** 是不是「可以直接当文本读」的 MIME。 */
    private static boolean isTextMime(String mime) {
        return mime.startsWith("text/")
                || mime.equals("application/json")
                || mime.equals("application/xml")
                || mime.equals("application/javascript")
                || mime.equals("application/x-yaml")
                || mime.equals("application/yaml")
                || mime.endsWith("+json")
                || mime.endsWith("+xml");
    }

    /**
     * 解码后的文本是不是「像人写的文字」。
     *
     * <h3>★ 站 31：判据必须是【白名单】，不是黑名单</h3>
     * <p>第一版写的是「控制字符占比 < 15% 就算文本」⇒ <b>被二进制打穿了</b>：
     * {@code 0xFF} 在 Unicode 里是「ÿ」（可打印）⇒ 二进制里的高位字节全被算成正常字符
     * ⇒ 护栏形同虚设（实测：把 PDF 声明成 text/plain，预览照样返回乱码）。</p>
     * <p>现在改成白名单：只有 <b>ASCII 可打印</b>、<b>换行/制表</b>、
     * <b>CJK 与全角</b>、<b>常见中英标点</b> 才算「像文本」；
     * 其余（{@code 0x00–0x08}、{@code 0x0B}、{@code 0x0E–0x1F}、{@code 0x80–0xFF} 里的非全角部分…）都算二进制。
     * 真实中英文文本几乎 100% 命中白名单；二进制几乎 0%。</p>
     *
     * @param text 解码后的文本（只看前 8192 个字符就够判型）
     */
    private static boolean looksLikeText(String text) {
        if (text == null || text.isEmpty()) {
            return true;
        }
        int limit = Math.min(text.length(), 8192);
        int textLike = 0;
        for (int i = 0; i < limit; i++) {
            if (isTextLike(text.charAt(i))) {
                textLike++;
            }
        }
        return (double) textLike / limit >= 0.85;
    }

    /** 这个字符像「人写的文字」吗？（★ 白名单，见 {@link #looksLikeText(String)}） */
    private static boolean isTextLike(char c) {
        if (c == '\n' || c == '\r' || c == '\t') {
            return true;
        }
        if (c >= 0x20 && c <= 0x7E) {
            return true;                       // ASCII 可打印
        }
        if (c >= 0x4E00 && c <= 0x9FFF) {
            return true;                       // CJK 统一表意文字
        }
        if (c >= 0x3400 && c <= 0x4DBF) {
            return true;                       // CJK 扩展 A
        }
        if (c >= 0x3000 && c <= 0x303F) {
            return true;                       // CJK 标点
        }
        if (c >= 0xF900 && c <= 0xFAFF) {
            return true;                       // CJK 兼容表意文字
        }
        if (c >= 0xFF01 && c <= 0xFF60) {
            return true;                       // 全角字符
        }
        if (c >= 0xFFE0 && c <= 0xFFE6) {
            return true;                       // 全角符号
        }
        if (c >= 0x2010 && c <= 0x203A) {
            return true;                       // 常见标点（– — ‘ ’ “ ” … 等）
        }
        if (c == 0x00A0 || c == 0x2026 || c == 0x2190 || c == 0x2192) {
            return true;                       // 不换行空格 / 省略号 / 箭头
        }
        return false;
    }

    /** 文档是否存在（消费者用它判断「这消息是不是来晚了」）。 */
    public boolean exists(String docId) {
        return documentMapper.selectCount(new LambdaQueryWrapper<KnowledgeDocumentDO>()
                .eq(KnowledgeDocumentDO::getDocId, docId)) > 0;
    }

    /** 取文档行（不存在就抛 404 语义的客户端异常）。 */
    public KnowledgeDocumentDO require(String docId) {
        KnowledgeDocumentDO document = documentMapper.selectOne(
                new LambdaQueryWrapper<KnowledgeDocumentDO>()
                        .eq(KnowledgeDocumentDO::getDocId, docId));
        if (document == null) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "文档不存在：" + docId);
        }
        return document;
    }

    /** 默认分类：文档名里的分类词（否则用「其他」）。 */
    private String defaultCategory(KnowledgeDocumentDO document) {
        String name = document.getDocName() == null ? "" : document.getDocName();
        for (String category : List.of("退款", "退货", "物流", "换货", "发票", "价保", "优惠券", "账号")) {
            if (name.contains(category)) {
                return category;
            }
        }
        return "其他";
    }

    private KnowledgeDocumentVO toVo(KnowledgeDocumentDO document) {
        return new KnowledgeDocumentVO(document.getDocId(), document.getDocName(), document.getMimeType(),
                document.getFileSize(), document.getStatus(), document.getBlockCount(),
                document.getChunkCount(), document.getLastError(), document.getCreatedBy(),
                document.getCreateTime(), document.getEnabled());
    }

    private static String abbreviate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= 500 ? message : message.substring(0, 500) + "…";
    }

    /** ★ 站 97：记一条变更（审计没装配时只记一条 WARN，不影响知识管理）。 */
    private void recordChange(String operator, ConfigChangeBizType bizType,
                              ConfigChangeOperation operation, String targetType,
                              String targetId, String summary, String detail) {
        if (changeLog == null) {
            log.warn("[change-log] 配置变更审计未装配 ⇒ 这次变更不会被记录（target={}）", targetId);
            return;
        }
        changeLog.record(operator, bizType, operation, targetType, targetId, summary, detail);
    }
}
