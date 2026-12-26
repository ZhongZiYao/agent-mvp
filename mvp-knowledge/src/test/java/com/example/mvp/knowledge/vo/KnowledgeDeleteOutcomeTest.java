package com.example.mvp.knowledge.vo;

import com.example.mvp.knowledge.entity.KnowledgeDocumentDO;
import com.example.mvp.knowledge.mapper.KnowledgeDocumentMapper;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.mq.KnowledgeDocumentEventBus;
import com.example.mvp.knowledge.parser.MimeDetector;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;
import com.example.mvp.core.storage.FileStorage;
import com.example.mvp.knowledge.management.KnowledgeAdminService;
import com.example.mvp.knowledge.management.KnowledgeIndexService;
import com.example.mvp.knowledge.vo.KnowledgeDeleteOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ★ 站 35：<b>删除文档时「原文件删除」的时机与失败可见性</b>。
 *
 * <h3>这两条为什么要有门禁</h3>
 * <ol>
 *   <li><b>文件删除必须在事务提交之后</b>：文件删除是不可回滚的副作用，
 *       放在事务里 ⇒ 文件删了但事务回滚 ⇒ 文档行还在、原文件没了
 *       ⇒ 之后「重新切块」必然失败（读不到源文件）⇒ <b>死文档</b>。</li>
 *   <li><b>文件删除失败不能被吞掉</b>：吞掉只打 WARN ⇒ 管理台显示「已移除」
 *       而对象还在桶里 ⇒ 管理员既看不见也清不掉 ⇒ 对象存储只增不减。</li>
 * </ol>
 */
class KnowledgeDeleteOutcomeTest {

    private final KnowledgeDocumentMapper documentMapper = mock(KnowledgeDocumentMapper.class);
    private final FileStorage storage = mock(FileStorage.class);
    private final MimeDetector mimeDetector = mock(MimeDetector.class);
    private final ParserRegistry parserRegistry = mock(ParserRegistry.class);
    private final ChunkTaskDispatcher dispatcher = mock(ChunkTaskDispatcher.class);
    private final KnowledgeIndexService indexService = mock(KnowledgeIndexService.class);
    private final KnowledgeDocumentEventBus eventBus = new KnowledgeDocumentEventBus();

    private KnowledgeAdminService service() {
        return new KnowledgeAdminService(documentMapper, storage, mimeDetector, parserRegistry, dispatcher,
                indexService, new com.example.mvp.core.config.KnowledgeProperties(
                        "minio", null, null, null, null, null, null, null, null, null),
                eventBus);
    }

    /** 造一行「已上传」的文档行。 */
    private KnowledgeDocumentDO uploadedDoc() {
        KnowledgeDocumentDO document = new KnowledgeDocumentDO();
        document.setId(7L);
        document.setDocId("doc-x");
        document.setDocName("a.md");
        document.setMimeType("text/markdown");
        document.setFileSize(10L);
        document.setStatus("READY");
        document.setFileUrl("minio://b/k");
        when(documentMapper.selectOne(any())).thenReturn(document);
        return document;
    }

    @Test
    @DisplayName("站35-01：事务提交【前】不删原文件（否则事务回滚 ⇒ 死文档）")
    void fileRemovalIsDeferredUntilAfterCommit() {
        uploadedDoc();
        TransactionSynchronizationManager.initSynchronization();
        try {
            KnowledgeAdminService service = service();

            KnowledgeDeleteOutcome outcome = service.delete("doc-x", "admin");

            verify(storage, never()).delete(anyString());
            assertTrue(outcome.isObjectCleaned(), "还没提交 ⇒ 还不知道清没清干净");

            // 模拟提交：跑 afterCommit 回调
            List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
            syncs.forEach(TransactionSynchronization::afterCommit);

            verify(storage).delete("minio://b/k");
            assertTrue(outcome.isObjectCleaned());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("站35-02：原文件删除失败 ⇒ 结果里必须带得出来（管理台可见，不能只进日志）")
    void fileRemovalFailureIsVisibleToCaller() {
        uploadedDoc();
        doThrow(new IllegalStateException("MinIO 不可用")).when(storage).delete(anyString());
        TransactionSynchronizationManager.initSynchronization();
        try {
            KnowledgeAdminService service = service();

            KnowledgeDeleteOutcome outcome = service.delete("doc-x", "admin");
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);

            assertFalse(outcome.isObjectCleaned(), "文件没删掉 ⇒ 必须如实标记");
            assertNotNull(outcome.getWarning(), "要有可展示的说明");
            assertTrue(outcome.getWarning().contains("MinIO 不可用"), "说明里要带上原因");
            // ★ DB 侧照常删除（不能因为对象存储抽风就删不掉文档）
            verify(documentMapper).deleteById(7L);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("站35-03：没有事务环境时直接删（单测/非事务调用不炸）")
    void withoutTransactionItDeletesImmediately() {
        uploadedDoc();
        KnowledgeAdminService service = service();

        KnowledgeDeleteOutcome outcome = service.delete("doc-x", "admin");

        verify(storage).delete("minio://b/k");
        assertTrue(outcome.isObjectCleaned());
    }
}
