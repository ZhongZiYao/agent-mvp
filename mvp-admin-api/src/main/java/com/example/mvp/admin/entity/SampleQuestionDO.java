package com.example.mvp.admin.entity;

import java.time.LocalDateTime;

/** ★ 站 108：示例问题的一行。 */
public class SampleQuestionDO {

    private String question;
    private String category;
    private Integer enabled;
    private String updatedBy;
    private LocalDateTime updateTime;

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

    public Integer getEnabled() {
        return enabled == null ? 1 : enabled;
    }

    public void setEnabled(Integer enabled) {
        this.enabled = enabled;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }
}
