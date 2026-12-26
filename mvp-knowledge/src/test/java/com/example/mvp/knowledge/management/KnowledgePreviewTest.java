package com.example.mvp.knowledge.management;

import com.example.mvp.knowledge.entity.KnowledgeDocumentDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.mapper.KnowledgeDocumentMapper;
import com.example.mvp.core.config.KnowledgeProperties;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.mq.KnowledgeDocumentEventBus;
import com.example.mvp.knowledge.parser.MimeDetector;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;
import com.example.mvp.core.storage.FileStorage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ★ 站 31：<b>预览不能再把二进制当文本返回</b>。
 *
 * <h3>★ 这条护栏拦的是什么（真踩过）</h3>
 * <p>原来的预览实现是 {@code new String(bytes, UTF_8)} ⇒ 预览那份上传的 PDF 返回
 * <b>47 万字符</b>的二进制乱码、那份 PPTX 返回 <b>372 万字符</b>的 zip 二进制
 * ⇒ 前端塞进 {@code <pre>} 把页面撑爆。</p>
 *
 * <h3>现在的契约</h3>
 * <ul>
 *   <li>文本类 MIME ⇒ {@code mode=text}，给原文；</li>
 *   <li>富文档（pdf/word/ppt…）⇒ {@code mode=parsed}，给<b>解析后的文本</b>（块拼起来）；</li>
 *   <li>★ MIME 说文本、实际是二进制 ⇒ 同样退回 {@code mode=parsed}
 *       （<b>不能只看 MIME</b> —— 那是本条护栏的核心）；</li>
 *   <li>超长 ⇒ {@code truncated=true} 且内容被截断。</li>
 * </ul>
 */
class KnowledgePreviewTest {

    private final KnowledgeDocumentMapper documentMapper = mock(KnowledgeDocumentMapper.class);
    private final FileStorage storage = mock(FileStorage.class);
    private final KnowledgeIndexService indexService = mock(KnowledgeIndexService.class);

    private KnowledgeAdminService service() {
        MimeDetector mimeDetector = mock(MimeDetector.class);
        ParserRegistry parserRegistry = mock(ParserRegistry.class);
        ChunkTaskDispatcher dispatcher = mock(ChunkTaskDispatcher.class);
        return new KnowledgeAdminService(documentMapper, storage, mimeDetector, parserRegistry, dispatcher,
                indexService, new KnowledgeProperties(
                        "minio", null, null, null, null, null, null, null, null, null),
                new KnowledgeDocumentEventBus());
    }

    private void givenDocument(String docId, String mimeType, byte[] content) {
        KnowledgeDocumentDO document = new KnowledgeDocumentDO();
        document.setDocId(docId);
        document.setMimeType(mimeType);
        document.setFileUrl("minio://b/" + docId);
        when(documentMapper.selectOne(any())).thenReturn(document);
        when(storage.get(anyString())).thenAnswer(inv -> {
            InputStream in = new ByteArrayInputStream(content);
            return in;
        });
    }

    private static KnowledgePO chunk(int index, String content) {
        KnowledgePO po = new KnowledgePO();
        po.setDocId("d1");
        po.setChunkIndex(index);
        po.setContent(content);
        return po;
    }

    @Test
    @DisplayName("站31-01：文本类文档 → mode=text，给的是原文")
    void textDocumentReturnsOriginal() {
        givenDocument("d1", "text/markdown", "# 标题\n正文内容。".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> result = service().preview("d1");

        assertEquals("text", result.get("mode"));
        assertTrue(((String) result.get("content")).contains("正文内容。"));
        assertFalse((Boolean) result.get("truncated"));
    }

    @Test
    @DisplayName("站31-02：富文档（PDF）→ mode=parsed，给的是解析后的文本，不是二进制")
    void binaryDocumentReturnsParsedText() {
        byte[] pdf = "%PDF-1.7\n%³\r\n3 0 obj".getBytes(StandardCharsets.ISO_8859_1);
        givenDocument("d1", "application/pdf", pdf);
        when(indexService.chunksOf("d1")).thenReturn(List.of(
                chunk(0, "候选人后端 / agent 开发实习生"),
                chunk(1, "教育背景")));

        Map<String, Object> result = service().preview("d1");

        assertEquals("parsed", result.get("mode"));
        String content = (String) result.get("content");
        assertTrue(content.contains("候选人后端"), "应给出解析后的文本");
        assertFalse(content.contains("%PDF"), "绝不能把二进制当文本返回");
        assertTrue(((String) result.get("note")).contains("二进制"));
    }

    @Test
    @DisplayName("站31-03：★ MIME 说文本、实际是二进制 ⇒ 仍然退回 parsed（不能只看 MIME）")
    void mimeSaysTextButContentIsBinary() {
        byte[] binary = new byte[512];
        for (int i = 0; i < binary.length; i++) {
            binary[i] = (byte) (i % 7 == 0 ? 0 : 0xFF);   // 大量不可打印字符
        }
        givenDocument("d1", "text/plain", binary);
        when(indexService.chunksOf("d1")).thenReturn(List.of(chunk(0, "解析后的正文")));

        Map<String, Object> result = service().preview("d1");

        assertEquals("parsed", result.get("mode"));
        assertTrue(((String) result.get("content")).contains("解析后的正文"));
    }

    @Test
    @DisplayName("站31-04：超长内容 → truncated=true 且被截断（前端不会被 372 万字符撑爆）")
    void longContentIsTruncated() {
        String huge = "行".repeat(KnowledgeAdminService.PREVIEW_MAX_CHARS + 1000);
        givenDocument("d1", "text/markdown", huge.getBytes(StandardCharsets.UTF_8));

        Map<String, Object> result = service().preview("d1");

        assertTrue((Boolean) result.get("truncated"));
        assertEquals(KnowledgeAdminService.PREVIEW_MAX_CHARS, ((String) result.get("content")).length());
    }
}
