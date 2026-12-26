package com.example.mvp.agent.entity;

import java.time.LocalDateTime;

/**
 * ★ 站 106：<b>意图规则</b>的一行（关键词 ⇒ 意图 ⇒ 分类）。
 */
public class IntentRuleDO {

    private String intent;
    private String keywords;
    private String category;
    private Integer enabled;
    private String updatedBy;
    private LocalDateTime updateTime;

    public String getIntent() {
        return intent;
    }

    public void setIntent(String intent) {
        this.intent = intent;
    }

    public String getKeywords() {
        return keywords;
    }

    public void setKeywords(String keywords) {
        this.keywords = keywords;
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
