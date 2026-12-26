package com.example.mvp.identity.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 用户账户 PO —— 对应 {@code cs_user} 表。
 *
 * <p><b>⚠️ 密码只存 BCrypt 哈希</b>，实体里字段名就叫 {@code passwordHash}
 * —— 让「明文」这个词在代码里根本不存在，比写注释「不要存明文」更可靠。</p>
 *
 * <h3>★ sessionEpoch：让「踢人」成为可能</h3>
 * <p>JWT 是<b>无状态</b>的：服务端不存令牌，验签通过就算有效。
 * 这带来一个后果 —— <b>「让某个用户已签发的所有令牌立即失效」做不到</b>
 * （退出登录只能清客户端的 token，别人捡到旧 token 仍然能用）。</p>
 *
 * <p>解法（生产级客服系统的做法）：在 JWT 里带一个 {@code epoch} claim，
 * 验签时与库里的 {@code sessionEpoch} 比对；
 * 「踢人」就是把库里的 epoch 加一 ⇒ 所有旧令牌瞬间失效。</p>
 *
 * <p><b>代价</b>：每次验签要查一次库（破坏了「纯无状态」），
 * 换来的是「可强制失效」。对客服系统这种<b>安全优先</b>的场景值得。</p>
 */
@TableName("cs_user")
public class UserAccountPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 对外暴露的用户标识（框架按 userId+sessionId 落状态槽位）。 */
    private String userId;

    /** 登录名（唯一）。 */
    private String username;

    /** BCrypt 哈希 —— 绝不明文。 */
    private String passwordHash;

    private String nickname;

    /** 令牌纪元：递增即让该用户所有旧 JWT 失效。 */
    private Long sessionEpoch;

    /** ACTIVE / DISABLED。 */
    private String status;

    /**
     * ★ 站 28：用户角色。
     *
     * <p>{@code USER} = 普通用户（可用 search_policy 查政策）；
     * {@code ADMIN} = 可管理知识库（上传 / 重切 / 删除）。</p>
     */
    private String role;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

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

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public Long getSessionEpoch() {
        return sessionEpoch;
    }

    public void setSessionEpoch(Long sessionEpoch) {
        this.sessionEpoch = sessionEpoch;
    }

    public String getStatus() {
        return status;
    }

    /** 角色（USER / ADMIN）；空视为 USER。 */
    public String getRole() {
        return role == null || role.isBlank() ? com.example.mvp.identity.security.UserRole.USER : role;
    }

    public void setRole(String role) {
        this.role = role;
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

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }
}
