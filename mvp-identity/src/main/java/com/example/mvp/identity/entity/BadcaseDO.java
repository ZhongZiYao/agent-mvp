package com.example.mvp.identity.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 差评 / 坏案例（站 68）。
 *
 * <p>★ 「问题 + 答复」两列由<b>服务端</b>从会话消息里取（不信前端传的内容）——
 * 否则用户可以把任何文本塞进 badcase 表。</p>
 */
@TableName("cs_badcase")
public class BadcaseDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sessionId;
    private String userId;

    /** 用户问的。 */
    private String question;

    /** 模型的答复。 */
    private String answer;

    /** 当时的评分。 */
    private Integer rating;

    /** 用户给的原因（答错了 / 查不到 / 态度差…）。 */
    private String reason;

    /** OPEN / REVIEWED / IGNORED。 */
    private String status;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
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

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getAnswer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public Integer getRating() {
        return rating;
    }

    public void setRating(Integer rating) {
        this.rating = rating;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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
