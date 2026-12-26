package com.example.mvp.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 知识缺口（检索没命中的问题）—— 站 70 的知识缺口闭环的入口。
 *
 * <p>★ 站 70：{@code cs_knowledge_gap}。</p>
 */
@TableName("cs_knowledge_gap")
public class KnowledgeGapDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户问的原话（全局缺口，不按用户分桶） */
    private String question;

    /** 检索时带的分类（可空） */
    private String category;

    /** NOT_HIT（检索没命中）/ BADCASE（低分反馈） */
    private String source;

    /** 来源会话（可空） */
    private String sessionId;

    /** 来源用户（可空） */
    private String userId;

    /** OPEN / CANDIDATED / DISMISSED */
    private String status;

    /** 派生出的候选规则 id */
    private Long candidateId;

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

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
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

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Long getCandidateId() {
        return candidateId;
    }

    public void setCandidateId(Long candidateId) {
        this.candidateId = candidateId;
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
