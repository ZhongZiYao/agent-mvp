package com.example.mvp.agent.entity;

import java.time.LocalDateTime;

/**
 * ★ 站 104：<b>提示词槽位</b>的一行。
 *
 * <p>★ 只有被<b>改过</b>的槽位才在表里有行 ⇒ 没有行 = 用代码里的内置值。</p>
 */
public class PromptSlotDO {

    private String slotKey;
    private String content;
    private String updatedBy;
    private LocalDateTime updateTime;

    public String getSlotKey() {
        return slotKey;
    }

    public void setSlotKey(String slotKey) {
        this.slotKey = slotKey;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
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
