package com.example.mvp.identity.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 上下文压缩留痕 PO —— 对应 {@code cs_agent_context_compaction} 表（站 11 阶段 B6）。
 *
 * <p>结构对齐参考实现的 {@code t_agent_context_compaction}，
 * 额外加了 {@code user_id}（本项目的隔离维度是用户）。</p>
 */
@TableName("cs_agent_context_compaction")
public class ChatCompactionDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sessionId;

    private String userId;

    /** 该会话的第几次压缩（从 1 开始）。 */
    private Integer generation;

    /** 压缩摘要（<b>已脱敏</b>）。 */
    private String summary;

    private Integer materialMsgCount;

    private Integer materialChars;

    private Integer summaryChars;

    private Integer contextCharsBefore;

    private Integer contextCharsAfter;

    private LocalDateTime createTime;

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

    public Integer getGeneration() {
        return generation;
    }

    public void setGeneration(Integer generation) {
        this.generation = generation;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public Integer getMaterialMsgCount() {
        return materialMsgCount;
    }

    public void setMaterialMsgCount(Integer materialMsgCount) {
        this.materialMsgCount = materialMsgCount;
    }

    public Integer getMaterialChars() {
        return materialChars;
    }

    public void setMaterialChars(Integer materialChars) {
        this.materialChars = materialChars;
    }

    public Integer getSummaryChars() {
        return summaryChars;
    }

    public void setSummaryChars(Integer summaryChars) {
        this.summaryChars = summaryChars;
    }

    public Integer getContextCharsBefore() {
        return contextCharsBefore;
    }

    public void setContextCharsBefore(Integer contextCharsBefore) {
        this.contextCharsBefore = contextCharsBefore;
    }

    public Integer getContextCharsAfter() {
        return contextCharsAfter;
    }

    public void setContextCharsAfter(Integer contextCharsAfter) {
        this.contextCharsAfter = contextCharsAfter;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
