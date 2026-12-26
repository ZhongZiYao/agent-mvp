package com.example.mvp.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 候选规则（从知识缺口派生、待复评待发布）—— 站 70。
 *
 * <p>★ 站 70：{@code cs_knowledge_candidate}。</p>
 */
@TableName("cs_knowledge_candidate")
public class KnowledgeCandidateDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 来源缺口 id（可空：也可人工直接建候选） */
    private Long gapId;

    /** 发布后的 doc_id（kb-candidate-<id>） */
    private String docId;

    /** 规则标题 */
    private String title;

    /** 规则正文 */
    private String content;

    /** 分类（可空） */
    private String category;

    /** GAP / BADCASE / MANUAL */
    private String source;

    /** PENDING / APPROVED / REJECTED / PUBLISHED */
    private String status;

    /** 复评人 */
    private String reviewer;

    /** 复评意见 */
    private String reviewNote;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getGapId() {
        return gapId;
    }

    public void setGapId(Long gapId) {
        this.gapId = gapId;
    }

    public String getDocId() {
        return docId;
    }

    public void setDocId(String docId) {
        this.docId = docId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getReviewer() {
        return reviewer;
    }

    public void setReviewer(String reviewer) {
        this.reviewer = reviewer;
    }

    public String getReviewNote() {
        return reviewNote;
    }

    public void setReviewNote(String reviewNote) {
        this.reviewNote = reviewNote;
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
}
