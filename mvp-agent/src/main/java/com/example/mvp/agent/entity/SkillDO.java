package com.example.mvp.agent.entity;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 114（批次 C）：<b>技能（Skill）</b>的一行 —— 一份写给模型看的办事手册。
 *
 * <p>★ 三个字段各管一件事：</p>
 * <ul>
 *   <li>{@link #description}（适用场景）：<b>每轮</b>随技能清单给模型 ⇒ 模型靠它判断何时该加载；</li>
 *   <li>{@link #content}（正文）：<b>只在模型主动加载时</b>才进上下文；</li>
 *   <li>{@link #toolIds}（解锁工具）：加载后这些工具才对模型可见。</li>
 * </ul>
 */
@TableName("cs_skill")
public class SkillDO {

    /** 技能标识（小写字母开头 + 字母数字下划线；创建后不可改）。 */
    private String skillCode;
    /** 技能名称。 */
    private String name;
    /** 适用场景（模型靠它判断何时该加载）。 */
    private String description;
    /** 技能正文（Markdown 手册）。 */
    private String content;
    /** 加载后解锁的工具（jsonb 数组的原始文本）。 */
    private String toolIds;
    /** 排序。 */
    private Integer sortOrder;
    /** 是否启用。 */
    private Integer enabled;
    private String updatedBy;
    private LocalDateTime updateTime;

    public String getSkillCode() {
        return skillCode;
    }

    public void setSkillCode(String skillCode) {
        this.skillCode = skillCode;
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

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getToolIds() {
        return toolIds;
    }

    public void setToolIds(String toolIds) {
        this.toolIds = toolIds;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }

    public Integer getEnabled() {
        return enabled;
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
