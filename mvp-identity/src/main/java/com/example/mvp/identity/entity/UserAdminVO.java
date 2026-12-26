package com.example.mvp.identity.entity;

import java.time.LocalDateTime;

/**
 * ★ 站 98：<b>管理台看到的账号</b>（一行）。
 *
 * <p>★ <b>刻意不含 {@code passwordHash}</b>：管理台要能列账号、
 * 但密码哈希<b>永远不进任何接口</b>（管理台是全量视角的入口，
 * 漏一列就是一处凭据泄漏面）。</p>
 */
public class UserAdminVO {

    private String userId;
    private String username;
    private String nickname;
    private String role;
    private String status;
    private LocalDateTime createTime;
    private LocalDateTime lastActiveTime;

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getLastActiveTime() {
        return lastActiveTime;
    }

    public void setLastActiveTime(LocalDateTime lastActiveTime) {
        this.lastActiveTime = lastActiveTime;
    }
}
