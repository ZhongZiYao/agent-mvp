package com.example.mvp.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 28：<b>知识文档</b>（上传侧的管理记录）。
 *
 * <p>⚠️ 它<b>不是</b>知识本体：知识本体是 {@code cs_knowledge}（一条规则一行）。
 * 本表记的是「上传了哪个文件、解析成几条规则、索引建了没有、失败在哪一步」。</p>
 */
@TableName("cs_knowledge_document")
public class KnowledgeDocumentDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 文档 id（规则行以它为前缀：{@code <docId>-r0} / {@code <docId>-r1}…）。 */
    private String docId;

    /** 原始文件名。 */
    private String docName;

    /** 原始文件的对象存储 URL（{@code minio://bucket/key}）。 */
    private String fileUrl;

    /** 检测到的 MIME。 */
    private String mimeType;

    /** 文件字节数。 */
    private Long fileSize;

    /** 状态：PENDING / READY / FAILED。 */
    private String status;

    /** 解析出的块数。 */
    private Integer blockCount;

    /** 写进向量表的分块数。 */
    private Integer chunkCount;

    /** 最后一次失败原因。 */
    private String lastError;

    /** 谁上传的。 */
    private String createdBy;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /**
     * ★ 站 102：<b>文档级启停</b>（1 = 启用 / 0 = 停用）。
     *
     * <p>★ 停用的文档<b>整体不进召回</b>（它的块会被一起停用 + 向量被清掉）。</p>
     */
    private Integer enabled;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getDocId() {
        return docId;
    }

    public void setDocId(String docId) {
        this.docId = docId;
    }

    public String getDocName() {
        return docName;
    }

    public void setDocName(String docName) {
        this.docName = docName;
    }

    public String getFileUrl() {
        return fileUrl;
    }

    public void setFileUrl(String fileUrl) {
        this.fileUrl = fileUrl;
    }

    public String getMimeType() {
        return mimeType;
    }

    public void setMimeType(String mimeType) {
        this.mimeType = mimeType;
    }

    public Long getFileSize() {
        return fileSize;
    }

    public void setFileSize(Long fileSize) {
        this.fileSize = fileSize;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getBlockCount() {
        return blockCount;
    }

    public void setBlockCount(Integer blockCount) {
        this.blockCount = blockCount;
    }

    public Integer getChunkCount() {
        return chunkCount;
    }

    public void setChunkCount(Integer chunkCount) {
        this.chunkCount = chunkCount;
    }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }

    /** ★ 站 102：文档级启停（空 ⇒ 视为启用）。 */
    public Integer getEnabled() {
        return enabled == null ? 1 : enabled;
    }

    public void setEnabled(Integer enabled) {
        this.enabled = enabled;
    }

}
