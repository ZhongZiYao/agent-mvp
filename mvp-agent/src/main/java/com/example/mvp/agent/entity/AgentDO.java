package com.example.mvp.agent.entity;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 112（批次 B）：<b>智能体</b>的一行。
 *
 * <p>★ 核心是 {@link #promptPrefix}：槽位键 = 前缀 + 基础键
 * （{@code refund.} + {@code system.core} = {@code refund.system.core}）
 * ⇒ 不同智能体的人设互不干扰，而槽位表只有一张。</p>
 */
@TableName("cs_agent")
public class AgentDO {

    private String id;
    private String name;
    private String description;
    /** 槽位前缀（空 = 默认智能体）。 */
    private String promptPrefix;
    /** 是否被新会话采用（0/1）。 */
    private Integer active;
    private String createdBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getPromptPrefix() {
        return promptPrefix;
    }

    public void setPromptPrefix(String promptPrefix) {
        this.promptPrefix = promptPrefix;
    }

    public Integer getActive() {
        return active;
    }

    public void setActive(Integer active) {
        this.active = active;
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
}
