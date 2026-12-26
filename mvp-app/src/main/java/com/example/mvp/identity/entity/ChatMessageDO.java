package com.example.mvp.identity.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 聊天消息 PO —— 对应 {@code cs_message} 表。
 *
 * <p><b>与领域对象 {@code ChatMessage} 的转换在 Store 实现里做</b>，
 * 业务层只见领域对象，不见 DO。</p>
 *
 * <p><b>★ id 既是主键也是游标</b>：历史翻页用
 * {@code WHERE session_id = ? AND id < ? ORDER BY id DESC LIMIT ?}，
 * 靠 {@code idx_session_cursor} 索引支撑。</p>
 */
@TableName("cs_message")
public class ChatMessageDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 业务消息号（幂等 / 归属校验）。 */
    private String messageId;

    private String sessionId;

    private String userId;

    /** USER / ASSISTANT。 */
    private String role;

    private String content;

    private String finishReason;

    private Integer promptTokens;

    private Integer completionTokens;

    /** 随正文同次保存的答复证据（引用来源等，RAG 落地时用）。 */
    private String answerEvidence;

    private LocalDateTime createTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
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

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getFinishReason() {
        return finishReason;
    }

    public void setFinishReason(String finishReason) {
        this.finishReason = finishReason;
    }

    public Integer getPromptTokens() {
        return promptTokens;
    }

    public void setPromptTokens(Integer promptTokens) {
        this.promptTokens = promptTokens;
    }

    public Integer getCompletionTokens() {
        return completionTokens;
    }

    public void setCompletionTokens(Integer completionTokens) {
        this.completionTokens = completionTokens;
    }

    public String getAnswerEvidence() {
        return answerEvidence;
    }

    public void setAnswerEvidence(String answerEvidence) {
        this.answerEvidence = answerEvidence;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
