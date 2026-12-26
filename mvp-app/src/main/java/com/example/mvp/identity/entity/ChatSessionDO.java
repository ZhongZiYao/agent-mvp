package com.example.mvp.identity.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 会话 PO —— 对应 {@code cs_session} 表（站 11 阶段 B 接上）。
 *
 * <p><b>⚠️ 这张表站 9 就建好了，但一直到站 11 都没有任何代码写它</b> ——
 * 当时会话只以 {@code cs_message.session_id} 这个普通列的形式存在，
 * 于是「会话列表」「会话标题」「会话归属」都无从谈起。</p>
 *
 * <p><b>user_id 是归属判定的第一真相</b>：只要这张表里有行，
 * 会话就属于该用户，哪怕它一条消息都没有。</p>
 */
@TableName("cs_session")
public class ChatSessionDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 会话号（服务端生成，形如 {@code u-xxxx-yyyy}）。 */
    private String sessionId;

    /** 归属用户。 */
    private String userId;

    /** 会话标题（默认取首条用户消息的截断）。 */
    private String title;

    /** 渠道：web / ws。 */
    private String channel;

    /** ACTIVE / CLOSED。 */
    private String status;

    /** 本轮使用的 Agent 名。 */
    private String agentName;

    private LocalDateTime createTime;

    /** 最近活跃时间 —— 会话列表按它倒序。 */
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

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getChannel() {
        return channel;
    }

    public void setChannel(String channel) {
        this.channel = channel;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getAgentName() {
        return agentName;
    }

    public void setAgentName(String agentName) {
        this.agentName = agentName;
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
