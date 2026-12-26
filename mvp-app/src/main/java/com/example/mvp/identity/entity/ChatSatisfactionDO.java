package com.example.mvp.identity.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 会话满意度（站 68）。
 *
 * <p>★ 口径：这是<b>用户自己打的分</b>，不是系统的自评；
 * 低分（{@code rating <= 2}）会自动再写一条 {@link BadcaseDO}。</p>
 */
@TableName("cs_chat_satisfaction")
public class ChatSatisfactionDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 来源会话号。 */
    private String sessionId;

    /** 打分的用户。 */
    private String userId;

    /** 1~5 分。 */
    private Integer rating;

    /** 用户的文字意见。 */
    private String comment;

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

    public Integer getRating() {
        return rating;
    }

    public void setRating(Integer rating) {
        this.rating = rating;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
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
