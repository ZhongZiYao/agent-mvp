package com.example.mvp.knowledge.management;

import com.example.mvp.identity.audit.ConfigChangeBizType;
import com.example.mvp.identity.audit.ConfigChangeLogService;
import com.example.mvp.identity.audit.ConfigChangeOperation;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 100：<b>块级人工纠错</b>的规则。
 *
 * <h3>★ 钉的是四条容易出事的纪律</h3>
 * <ol>
 *   <li><b>改块必须同步改向量文本</b>（否则「改了不生效」——RAG 里最隐蔽的 bug）；</li>
 *   <li><b>停用的块不进向量</b>（停用不是「先留着」而是「立刻不生效」）；</li>
 *   <li><b>每一次人工改动都要留痕</b>（块变更日志 + 审计）；</li>
 *   <li><b>没有实质变化就不动</b>（不改内容、不重算索引、不刷审计）。</li>
 * </ol>
 */
class KnowledgeChunkAdminServiceTest {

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
        Mockito.when(changeLog.recordWithDiff(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(true);
    }

    /** 造一个块。 */
    private static KnowledgePO block(Long id, String docId, int index, String content, Integer enabled) {
        KnowledgePO po = new KnowledgePO();
        po.setId(id);
        po.setDocId(docId);
        po.setChunkIndex(index);
        po.setTitle("标题" + index);
        po.setContent(content);
        po.setEmbeddingText("章节" + "\n" + content);
        po.setOutlinePath("章节");
        po.setContentHash("hash-" + index);
        po.setCategory("退款");
        po.setEnabled(enabled);
        return po;
    }

    @Test
    @DisplayName("★ 站100-10：★ 改块后向量文本与内容哈希都要跟着改（改了不生效的根源）")
    void updateChunkRefreshesEmbeddingTextAndHash() {
        KnowledgePO existing = block(1L, "doc-1", 0, "7 天内到账", 1);
        Mockito.when(knowledgeMapper.selectById(1L)).thenReturn(existing);
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of(existing));

        service.updateChunk(1L, "退款时效", "15 天内到账", "退款", "u-1");

        ArgumentCaptor<KnowledgePO> updated = ArgumentCaptor.forClass(KnowledgePO.class);
        Mockito.verify(knowledgeMapper).updateById(updated.capture());
        assertEquals("15 天内到账", updated.getValue().getContent());
        assertTrue(updated.getValue().getEmbeddingText().contains("15 天内到账"),
                "向量文本必须含新正文（否则向量按旧文本、检索到旧口径）");
        assertNotEquals("hash-0", updated.getValue().getContentHash(), "内容哈希必须重算");
    }

    @Test
    @DisplayName("★ 站100-11：★ 停用的块不进向量（停用 = 立刻不生效）")
    void disabledChunkIsNotWrittenToVector() {
        KnowledgePO enabled = block(1L, "doc-1", 0, "保留的块", 1);
        KnowledgePO disabled = block(2L, "doc-1", 1, "要停用的块", 1);
        Mockito.when(knowledgeMapper.selectById(2L)).thenReturn(disabled);
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of(enabled));

        service.setEnabled(2L, false, "u-1");

        ArgumentCaptor<List<KnowledgePO>> written = ArgumentCaptor.forClass(List.class);
        Mockito.verify(ingestService).ingestDoc(Mockito.eq("doc-1"), written.capture());
        assertEquals(1, written.getValue().size());
        assertEquals(1L, written.getValue().get(0).getId().longValue(),
                "只有启用的块才进向量表");
    }

    @Test
    @DisplayName("★ 站100-12：★ 状态没变就不动（不重算索引、不刷审计）")
    void unchangedEnabledStateIsNoop() {
        KnowledgePO already = block(1L, "doc-1", 0, "内容", 1);
        Mockito.when(knowledgeMapper.selectById(1L)).thenReturn(already);

        service.setEnabled(1L, true, "u-1");

        Mockito.verify(knowledgeMapper, Mockito.never()).updateById(Mockito.any(KnowledgePO.class));
        Mockito.verify(ingestService, Mockito.never()).ingestDoc(Mockito.anyString(), Mockito.anyList());
        Mockito.verify(changeLog, Mockito.never()).recordWithDiff(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    @DisplayName("★ 站100-13：★ 每次人工改动都要留块变更日志（含改动前正文，可回滚）")
    void everyChangeWritesChunkLog() {
        KnowledgePO existing = block(1L, "doc-1", 0, "7 天内到账", 1);
        Mockito.when(knowledgeMapper.selectById(1L)).thenReturn(existing);
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of(existing));

        service.updateChunk(1L, "退款时效", "15 天内到账", "退款", "u-1");

        ArgumentCaptor<ChunkLogDO> log = ArgumentCaptor.forClass(ChunkLogDO.class);
        Mockito.verify(chunkLogMapper).insertLog(log.capture());
        assertEquals("UPDATE", log.getValue().getOperation());
        assertEquals("7 天内到账", log.getValue().getBeforeContent());
        assertEquals("15 天内到账", log.getValue().getAfterContent());
        assertEquals("u-1", log.getValue().getOperator());
    }

    @Test
    @DisplayName("★ 站100-14：★ 改块要记审计，且带上变更前后的快照（能回答「哪一句改了」）")
    void updateRecordsDiffAudit() {
        KnowledgePO existing = block(1L, "doc-1", 0, "7 天内到账", 1);
        Mockito.when(knowledgeMapper.selectById(1L)).thenReturn(existing);
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of(existing));

        service.updateChunk(1L, "退款时效", "15 天内到账", "退款", "u-1");

        ArgumentCaptor<Map<String, Object>> before = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Map<String, Object>> after = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(changeLog).recordWithDiff(Mockito.eq("u-1"), Mockito.eq(ConfigChangeBizType.KNOWLEDGE_CHUNK),
                Mockito.eq(ConfigChangeOperation.UPDATE), Mockito.eq("knowledge_chunk"), Mockito.eq("1"),
                Mockito.anyString(), Mockito.anyString(), before.capture(), after.capture());
        assertEquals("7 天内到账", before.getValue().get("content"));
        assertEquals("15 天内到账", after.getValue().get("content"));
    }

    @Test
    @DisplayName("★ 站100-15：★ 新增块接在最后一块之后（序号连续）")
    void createChunkAppendsAfterLast() {
        KnowledgeDocumentDO doc = new KnowledgeDocumentDO();
        doc.setDocId("doc-1");
        doc.setDocName("售后政策.md");
        Mockito.when(documentMapper.selectOne(Mockito.any())).thenReturn(doc);
        Mockito.when(knowledgeMapper.selectMaxChunkIndex("doc-1")).thenReturn(3);
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of());

        service.createChunk("doc-1", "补充条款", "正文内容", "退款", "u-1");

        ArgumentCaptor<KnowledgePO> inserted = ArgumentCaptor.forClass(KnowledgePO.class);
        Mockito.verify(knowledgeMapper).insert(inserted.capture());
        assertEquals(4, inserted.getValue().getChunkIndex());
        assertEquals(1, inserted.getValue().getEnabled());
        assertTrue(inserted.getValue().getEmbeddingText().contains("正文内容"));
    }

    @Test
    @DisplayName("★ 站100-16：★ 删块要留痕（改前正文进日志，可人工找回）")
    void deleteChunkKeepsBeforeContent() {
        KnowledgePO existing = block(2L, "doc-1", 1, "要被删的正文", 1);
        Mockito.when(knowledgeMapper.selectById(2L)).thenReturn(existing);
        Mockito.when(knowledgeMapper.selectEnabledBlocks("doc-1")).thenReturn(List.of());

        service.deleteChunk(2L, "u-1");

        Mockito.verify(knowledgeMapper).deleteById(2L);
        ArgumentCaptor<ChunkLogDO> log = ArgumentCaptor.forClass(ChunkLogDO.class);
        Mockito.verify(chunkLogMapper).insertLog(log.capture());
        assertEquals("DELETE", log.getValue().getOperation());
        assertEquals("要被删的正文", log.getValue().getBeforeContent());
        assertNull(log.getValue().getAfterContent());
    }

    @Test
    @DisplayName("★ 站100-17：★ 向量路关闭时只改块行，不失能（关键词路照样查得到）")
    void missingVectorServiceStillUpdatesChunk() {
        KnowledgeChunkAdminService noVector = new KnowledgeChunkAdminService(
                knowledgeMapper, documentMapper, chunkLogMapper, null);
        KnowledgePO existing = block(1L, "doc-1", 0, "旧正文", 1);
        Mockito.when(knowledgeMapper.selectById(1L)).thenReturn(existing);

        noVector.updateChunk(1L, "标题", "新正文", "退款", "u-1");

        Mockito.verify(knowledgeMapper).updateById(Mockito.any(KnowledgePO.class));
        Mockito.verify(ingestService, Mockito.never()).ingestDoc(Mockito.anyString(), Mockito.anyList());
    }
}
