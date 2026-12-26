package com.example.mvp.knowledge.management;

import com.example.mvp.knowledge.entity.KnowledgeDocumentDO;
import com.example.mvp.knowledge.mapper.KnowledgeDocumentMapper;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.mq.KnowledgeDocumentEventBus;
import com.example.mvp.knowledge.parser.MimeDetector;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;
import com.example.mvp.core.storage.FileStorage;
import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import com.example.mvp.knowledge.retrieval.KnowledgeIngestService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ★ 站 29：<b>状态变化要真的被推出去</b>（管理员在前端就能看到 PENDING → READY）。
 *
 * <p>★ 这条链路上最容易出的错是「状态写进库了，但没人通知前端」——
 * 前端就永远停在 PENDING，而后台其实早就切完了。</p>
 */
class KnowledgeAdminServiceEventTest {

    private final KnowledgeDocumentMapper documentMapper = mock(KnowledgeDocumentMapper.class);
    private final FileStorage storage = mock(FileStorage.class);
    private final MimeDetector mimeDetector = mock(MimeDetector.class);
    private final ParserRegistry parserRegistry = mock(ParserRegistry.class);
    private final ChunkTaskDispatcher dispatcher = mock(ChunkTaskDispatcher.class);
    private final KnowledgeIndexService indexService = mock(KnowledgeIndexService.class);
    private final KnowledgeDocumentEventBus eventBus = new KnowledgeDocumentEventBus();

    private KnowledgeAdminService service() {
        when(storage.available()).thenReturn(true);
        when(storage.put(anyString(), any(InputStream.class), anyString())).thenReturn("minio://b/k");
        when(mimeDetector.detect(any(), anyString())).thenReturn("text/markdown");
        when(parserRegistry.canParse(anyString())).thenReturn(true);
        when(dispatcher.dispatch(anyString(), any())).thenReturn(true);
        when(indexService.index(anyString(), anyString()))
                .thenReturn(new KnowledgeIndexService.IndexResult(2, 2));
        return new KnowledgeAdminService(documentMapper, storage, mimeDetector, parserRegistry, dispatcher,
                indexService, new com.example.mvp.core.config.KnowledgeProperties(
                        "minio", null, null, null, null, null, null, null, null, null),
                eventBus);
    }

    private static MockMultipartFile file() {
        return new MockMultipartFile("file", "a.md", "text/markdown",
                "## 标题\n正文内容。".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("站29-05：上传后立即推 PENDING（前端不用等列表刷新）")
    void uploadPublishesPending() {
        List<KnowledgeDocumentVO> received = new ArrayList<>();
        eventBus.subscribe(received::add);

        service().upload(file(), "退款", "admin");

        assertEquals(1, received.size(), "上传后应当有一次状态推送");
        assertEquals("PENDING", received.get(0).status());
        assertTrue(received.get(0).docId().startsWith("doc-"), "文档 id 形如 doc-xxx");
    }

    @Test
    @DisplayName("站29-06：切块完成 ⇒ 推 READY（带块数与分块数）")
    void indexCompletionPublishesReady() {
        List<KnowledgeDocumentVO> received = new ArrayList<>();
        eventBus.subscribe(received::add);
        KnowledgeAdminService service = service();

        // 先造一行「待切块」的文档
        KnowledgeDocumentDO pending = new KnowledgeDocumentDO();
        pending.setId(1L);
        pending.setDocId("doc-x");
        pending.setDocName("a.md");
        pending.setMimeType("text/markdown");
        pending.setFileSize(10L);
        pending.setStatus("PENDING");
        pending.setBlockCount(0);
        pending.setChunkCount(0);
        when(documentMapper.selectOne(any())).thenReturn(pending);
        when(documentMapper.updateById(any(KnowledgeDocumentDO.class))).thenAnswer(invocation -> {
            KnowledgeDocumentDO updated = invocation.getArgument(0);
            pending.setStatus(updated.getStatus());
            pending.setBlockCount(updated.getBlockCount());
            pending.setChunkCount(updated.getChunkCount());
            return 1;
        });

        service.runIndex("doc-x", "mq");

        assertTrue(received.size() >= 1, "切块完成必须推一次状态");
        KnowledgeDocumentVO last = received.get(received.size() - 1);
        assertEquals("READY", last.status());
        assertEquals(2, last.blockCount());
        assertEquals(2, last.chunkCount());
    }

    @Test
    @DisplayName("站29-07：切块失败 ⇒ 推 FAILED 且带 lastError（前端能显示失败原因）")
    void indexFailurePublishesFailed() {
        List<KnowledgeDocumentVO> received = new ArrayList<>();
        eventBus.subscribe(received::add);
        KnowledgeAdminService service = service();

        KnowledgeDocumentDO pending = new KnowledgeDocumentDO();
        pending.setId(1L);
        pending.setDocId("doc-y");
        pending.setStatus("PENDING");
        pending.setBlockCount(0);
        pending.setChunkCount(0);
        when(documentMapper.selectOne(any())).thenReturn(pending);
        when(documentMapper.updateById(any(KnowledgeDocumentDO.class))).thenReturn(1);
        when(indexService.index(anyString(), anyString()))
                .thenThrow(new IllegalStateException("解析失败：文件损坏"));

        try {
            service.runIndex("doc-y", "mq");
        } catch (RuntimeException expected) {
            // 失败要抛出去（MQ 才会重试）
        }

        KnowledgeDocumentVO last = received.get(received.size() - 1);
        assertEquals("FAILED", last.status());
        assertTrue(last.lastError() != null && last.lastError().contains("解析失败"),
                "失败原因要带上（前端要能显示）：" + last.lastError());
        verify(documentMapper).updateById(any(KnowledgeDocumentDO.class));
    }

    @Test
    @DisplayName("站29-08：文档行确实落库了（状态推送的前提是状态真的写进去了）")
    void uploadPersistsDocumentRow() {
        service().upload(file(), "退款", "admin");

        ArgumentCaptor<KnowledgeDocumentDO> captor = ArgumentCaptor.forClass(KnowledgeDocumentDO.class);
        verify(documentMapper).insert(captor.capture());
        assertEquals("PENDING", captor.getValue().getStatus());
        assertEquals("a.md", captor.getValue().getDocName());
        assertEquals("minio://b/k", captor.getValue().getFileUrl());
    }
}
