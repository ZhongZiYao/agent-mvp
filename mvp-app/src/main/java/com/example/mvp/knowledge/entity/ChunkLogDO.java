package com.example.mvp.knowledge.entity;

import java.time.LocalDateTime;

/**
 * ★ 站 100：<b>块级变更日志</b>的一行。
 *
 * <p>★ 为什么单独一张表（而不是塞进配置变更审计）：
 * 「人工改块」需要<b>留着改前正文</b>（改错了要能退回去），
 * 而配置审计是「谁改了什么」的<b>摘要账</b> ⇒ 两者粒度与用途不同。</p>
 */
public class ChunkLogDO {

    private Long id;

    /** 所属文档 id。 */
    private String docId;

    /** 块 id（{@code cs_knowledge.id}；删块后仍留痕）。 */
    private Long chunkId;

    /** 块序号（当时的）。 */
    private Integer chunkIndex;

    /** CREATE / UPDATE / DELETE / ENABLE / DISABLE。 */
    private String operation;

    /** 操作人。 */
    private String operator;

    /** 块标题（当时的）。 */
    private String title;

    /** 改动前的正文。 */
    private String beforeContent;

    /** 改动后的正文。 */
    private String afterContent;

    /** 改动前的内容哈希。 */
    private String beforeHash;

    /** 改动后的内容哈希。 */
    private String afterHash;

    /** 一句话摘要。 */
    private String summary;

    private LocalDateTime createTime;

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

    public Long getChunkId() {
        return chunkId;
    }

    public void setChunkId(Long chunkId) {
        this.chunkId = chunkId;
    }

    public Integer getChunkIndex() {
        return chunkIndex;
    }

    public void setChunkIndex(Integer chunkIndex) {
        this.chunkIndex = chunkIndex;
    }

    public String getOperation() {
        return operation;
    }

    public void setOperation(String operation) {
        this.operation = operation;
    }

    public String getOperator() {
        return operator;
    }

    public void setOperator(String operator) {
        this.operator = operator;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getBeforeContent() {
        return beforeContent;
    }

    public void setBeforeContent(String beforeContent) {
        this.beforeContent = beforeContent;
    }

    public String getAfterContent() {
        return afterContent;
    }

    public void setAfterContent(String afterContent) {
        this.afterContent = afterContent;
    }

    public String getBeforeHash() {
        return beforeHash;
    }

    public void setBeforeHash(String beforeHash) {
        this.beforeHash = beforeHash;
    }

    public String getAfterHash() {
        return afterHash;
    }

    public void setAfterHash(String afterHash) {
        this.afterHash = afterHash;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
