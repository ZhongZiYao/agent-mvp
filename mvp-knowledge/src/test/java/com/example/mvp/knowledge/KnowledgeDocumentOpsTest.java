package com.example.mvp.knowledge;

import com.example.mvp.identity.audit.ConfigChangeLogService;
import com.example.mvp.knowledge.entity.ChunkLogDO;
import com.example.mvp.knowledge.entity.KnowledgeDocumentDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.mapper.ChunkLogMapper;
import com.example.mvp.knowledge.mapper.KnowledgeDocumentMapper;
import com.example.mvp.knowledge.mapper.KnowledgeMapper;
import com.example.mvp.knowledge.management.KnowledgeChunkAdminService;
import com.example.mvp.knowledge.retrieval.KnowledgeIngestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 102：<b>文档级启停 / 块批量启停 / 跨文档搜索</b>。
 *
 * <h3>★ 钉的是「两条召回路都要失效」</h3>
 * <p>停用一个文档 ⇒ 关键词路（过滤块 enabled）与向量路（块不写进向量表）
 * <b>两条都必须失效</b> ⇒ 只做一边就是「停了但还能被召回到」。</p>
 */
class KnowledgeDocumentOpsTest {

    private KnowledgeMapper knowledgeMapper;
    private KnowledgeDocumentMapper documentMapper;
    private ChunkLogMapper chunkLogMapper;
    private KnowledgeIngestService ingestService;
    private ConfigChangeLogService changeLog;
    private KnowledgeChunkAdminService service;

    @BeforeEach
    void setUp() {
        knowledgeMapper = Mockito.mock(KnowledgeMapper.class);
        documentMapper = Mockito.mock(KnowledgeDocumentMapper.class);
        chunkLogMapper = Mockito.mock(ChunkLogMapper.class);
        ingestService = Mockito.mock(KnowledgeIngestService.class);
        changeLog = Mockito.mock(ConfigChangeLogService.class);
        service = new KnowledgeChunkAdminService(knowledgeMapper, documentMapper, chunkLogMapper, ingestService);
        service.setChangeLog(changeLog);
    }

    private static KnowledgeDocumentDO document() {
        KnowledgeDocumentDO doc = new KnowledgeDocumentDO();
        doc.setDocId("doc-1");
        doc.setDocName("policy.md");
        return doc;
    }

    private static KnowledgePO block(long id, int index) {
        KnowledgePO po = new KnowledgePO();
        po.setId(id);
        po.setDocId("doc-1");
        po.setChunkIndex(index);
        po.setTitle("块" + index);
        po.setContent("内容");
        po.setEnabled(1);
        return po;
    }

    @Test
    @DisplayName("★ 站102-01：★ 停用文档 ⇒ 它的块全部停用（关键词路立刻失效）")
    void disablingDocumentDisablesItsBlocks() {
        Mockito.when(documentMapper.selectOne(Mockito.any())).thenReturn(document());
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of());

        service.setDocumentEnabled("doc-1", false, "u-1");

        Mockito.verify(documentMapper).updateEnabled("doc-1", 0);
        Mockito.verify(knowledgeMapper).setEnabledForDoc("doc-1", 0);
    }

    @Test
    @DisplayName("★ 站102-02：★ 停用文档 ⇒ 向量分块要清掉（向量路也不能召回到）")
    void disablingDocumentRemovesVectors() {
        Mockito.when(documentMapper.selectOne(Mockito.any())).thenReturn(document());
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of());

        service.setDocumentEnabled("doc-1", false, "u-1");

        Mockito.verify(ingestService).deleteDoc("doc-1");
    }

    @Test
    @DisplayName("★ 站102-03：★ 启用文档 ⇒ 只把启用的块写回向量")
    void enablingDocumentReindexesEnabledBlocks() {
        Mockito.when(documentMapper.selectOne(Mockito.any())).thenReturn(document());
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of(block(1L, 0)));

        service.setDocumentEnabled("doc-1", true, "u-1");

        Mockito.verify(documentMapper).updateEnabled("doc-1", 1);
        Mockito.verify(knowledgeMapper).setEnabledForDoc("doc-1", 1);
        ArgumentCaptor<List<KnowledgePO>> written = ArgumentCaptor.forClass(List.class);
        Mockito.verify(ingestService).ingestDoc(Mockito.eq("doc-1"), written.capture());
        assertEquals(1, written.getValue().size());
    }

    @Test
    @DisplayName("★ 站102-04：★ 批量启停要逐块留日志（一次操作 = 一个对象）")
    void batchEnableWritesLogPerChunk() {
        Mockito.when(knowledgeMapper.selectById(1L)).thenReturn(block(1L, 0));
        Mockito.when(knowledgeMapper.selectById(2L)).thenReturn(block(2L, 1));
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of());
        Mockito.when(knowledgeMapper.setEnabledForChunks(Mockito.anyList(), Mockito.anyInt())).thenReturn(2);

        service.batchSetChunkEnabled(List.of(1L, 2L), false, "u-1");

        ArgumentCaptor<ChunkLogDO> logs = ArgumentCaptor.forClass(ChunkLogDO.class);
        Mockito.verify(chunkLogMapper, Mockito.times(2)).insertLog(logs.capture());
        assertEquals("DISABLE", logs.getAllValues().get(0).getOperation());
    }

    @Test
    @DisplayName("★ 站102-05：★ 批量启停后要重算受影响文档的向量")
    void batchEnableReindexesTouchedDocuments() {
        Mockito.when(knowledgeMapper.selectById(1L)).thenReturn(block(1L, 0));
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of());

        service.batchSetChunkEnabled(List.of(1L), true, "u-1");

        Mockito.verify(ingestService).ingestDoc(Mockito.eq("doc-1"), Mockito.anyList());
    }

    @Test
    @DisplayName("★ 站102-06：★ 跨文档搜索只搜启用中的文档（★ 端点语义在 SQL 里）")
    void searchPassesKeywordThrough() {
        Mockito.when(documentMapper.adminSearch(Mockito.anyString(), Mockito.anyInt()))
                .thenReturn(List.of(Map.of("doc_id", "doc-1", "doc_name", "policy.md")));

        Map<String, Object> page = service.searchDocuments(" policy ", 10);

        Mockito.verify(documentMapper).adminSearch(Mockito.eq("policy"), Mockito.eq(10));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) page.get("rows");
        assertEquals("doc-1", rows.get(0).get("docId"));
        assertTrue(String.valueOf(page.get("口径")).contains("启用"));
    }
}
