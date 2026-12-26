package com.example.mvp.agent.skill;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 113（批次 C）：<b>技能（工具组）配置</b>的一行。
 *
 * <p>★ 表里<b>没有 user_id</b>：技能是全局配置，不属于任何用户。</p>
 */
@TableName("cs_tool_group_config")
public class ToolGroupConfigDO {

    private String groupName;
    private String label;
    /** 0 = 停用。 */
    private Integer enabled;
    /** 1 = 每轮开始时默认激活。 */
    private Integer defaultActive;
    /** 绑定的意图（jsonb 数组的原始 JSON 文本）。 */
    private String boundIntents;
    /** 组内工具清单（jsonb 数组的原始 JSON 文本）。 */
    private String tools;
    private String updatedBy;
    private LocalDateTime updateTime;

    public String getGroupName() {
        return groupName;
    }

    public void setGroupName(String groupName) {
        this.groupName = groupName;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public Integer getEnabled() {
        return enabled;
    }

    public void setEnabled(Integer enabled) {
        this.enabled = enabled;
    }

    public Integer getDefaultActive() {
        return defaultActive;
    }

    public void setDefaultActive(Integer defaultActive) {
        this.defaultActive = defaultActive;
    }

    public String getBoundIntents() {
        return boundIntents;
    }

    public void setBoundIntents(String boundIntents) {
        this.boundIntents = boundIntents;
    }

    public String getTools() {
        return tools;
    }

    public void setTools(String tools) {
        this.tools = tools;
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
