package com.example.mvp.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 工具调用级留痕（站 72）。
 *
 * <p><b>为什么入参只留摘要</b>：工具入参里可能有订单号、手机号这类个人信息，
 * 而这张表的价值在「<b>调了什么、状态如何、耗时多少</b>」，
 * 不在参数原文 ⇒ 只留「键名 + 值长度」，排查时够用，又不新增一处隐私数据出口。</p>
 */
@TableName("cs_tool_call_trace")
public class ToolCallTraceDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 挂回哪一轮（cs_turn_trace.turn_id）。 */
    private String turnId;

    private String sessionId;

    private String userId;

    private String toolName;

    /** 入参摘要（键名 + 长度）。 */
    private String argsDigest;

    /** SUCCESS / ERROR / DENIED / ... */
    private String status;

    private Integer costMs;

    private String error;

    private LocalDateTime createTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTurnId() {
        return turnId;
    }

    public void setTurnId(String turnId) {
        this.turnId = turnId;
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

    public String getToolName() {
        return toolName;
    }

    public void setToolName(String toolName) {
        this.toolName = toolName;
    }

    public String getArgsDigest() {
        return argsDigest;
    }

    public void setArgsDigest(String argsDigest) {
        this.argsDigest = argsDigest;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getCostMs() {
        return costMs;
    }

    public void setCostMs(Integer costMs) {
        this.costMs = costMs;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
