package com.example.mvp.knowledge.service;

import com.example.mvp.dao.entity.KnowledgeDocumentDO;
import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.dao.mapper.KnowledgeDocumentMapper;
import com.example.mvp.exception.ClientException;
import com.example.mvp.common.ErrorCode;
import com.example.mvp.knowledge.KnowledgeProperties;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.mq.KnowledgeDocumentEventBus;
import com.example.mvp.knowledge.parser.MimeDetector;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;
import com.example.mvp.knowledge.storage.FileStorage;
import com.example.mvp.knowledge.storage.MinioFileStorage;
import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * ★ 站 28：<b>知识管理面</b>的上传 / 状态 / 重切 / 删除。
 *
 * <h3>★ 两阶段（照 ragent 的形状）</h3>
 * <pre>
 *   ① 上传（同步、快）：校验 → MIME 识别 → 存对象存储 → 文档行落库 → 投递切块任务
 *   ② 切块（异步、慢）：消费消息 → 解析 → 抽规则 → 写规则 → 增量索引 → 更新状态
 * </pre>
 * ⇒ 上传接口<b>不等待解析与嵌入</b>（那是几百毫秒到几秒的事，放请求线程里会把上传变成慢接口）。
 *
 * <h3>★ 失败发生在【第一个副作用之前】</h3>
 * <p>「不支持的文件类型」「文件太大」这些校验<b>在存文件之前</b>做完 ⇒
 * 不会留下「存了文件但永远切不出块」的孤儿文档
 * （ragent 那边也是这个纪律：{@code canParse} 不通过 ⇒ 删掉刚落的文件 + 拒绝）。</p>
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

    private final KnowledgeDocumentMapper documentMapper;
    private final FileStorage storage;
    private final MimeDetector mimeDetector;
    private final ParserRegistry parserRegistry;
    private final ChunkTaskDispatcher dispatcher;
    private final KnowledgeIndexService indexService;
    private final KnowledgeProperties properties;
    /** ★ 站 29：状态变化推给 SSE 订阅者（前端不用轮询）。 */
    private final KnowledgeDocumentEventBus eventBus;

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
                            + "（支持 txt / md / csv / html / pdf / doc / docx / ppt / pptx；"
                            + "其中 pdf / doc / docx / ppt / pptx 走 MinerU 版面解析）");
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
     * 删一个文档：连带删它的规则行与向量分块，以及原始文件。
     *
     * <p>★ 顺序：<b>先删索引与块，再删文件</b>——
     * 反过来的话，文件删了但索引还在 ⇒ 召回到的是「已经删掉的文档」。</p>
     */
    @Transactional
    public void delete(String docId, String operator) {
        KnowledgeDocumentDO document = require(docId);
        // 块行 + 向量分块
        indexService.deleteDocument(docId);
        // 原始文件
        storage.delete(document.getFileUrl());
        // 文档行
        documentMapper.deleteById(document.getId());
        log.info("[knowledge] 已删除文档：docId={} by={}", docId, operator);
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

    /** 预览原文（从对象存储取）。 */
    public String preview(String docId) {
        KnowledgeDocumentDO document = require(docId);
        try (InputStream content = storage.get(document.getFileUrl())) {
            return new String(content.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new ClientException(ErrorCode.INTERNAL_ERROR, "读取原文失败：" + e.getMessage());
        }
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
                document.getCreateTime());
    }

    private static String abbreviate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= 500 ? message : message.substring(0, 500) + "…";
    }
}
