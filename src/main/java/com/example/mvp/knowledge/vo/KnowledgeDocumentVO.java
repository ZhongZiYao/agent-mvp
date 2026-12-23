package com.example.mvp.knowledge.vo;

import java.time.LocalDateTime;

/**
 * ★ 站 28：<b>知识文档视图</b>（给管理前端看的）。
 *
 * @param docId      文档 id
 * @param docName    原始文件名
 * @param mimeType   检测到的 MIME
 * @param fileSize   文件字节数
 * @param status     状态：PENDING / READY / FAILED
 * @param blockCount 解析出的块数（站 30：块，不是「规则行」）
 * @param chunkCount 写进向量表的分块数
 * @param lastError  最后一次失败原因
 * @param createdBy  上传人
 * @param createTime 上传时间
 */
public record KnowledgeDocumentVO(
        String docId,
        String docName,
        String mimeType,
        Long fileSize,
        String status,
        Integer blockCount,
        Integer chunkCount,
        String lastError,
        String createdBy,
        LocalDateTime createTime,
        /** ★ 站 102：文档级启停（1 = 启用 / 0 = 停用）。 */
        Integer enabled) {
}
