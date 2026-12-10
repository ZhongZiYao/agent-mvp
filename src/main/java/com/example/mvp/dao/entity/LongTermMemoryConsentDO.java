package com.example.mvp.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 32 阶段四：长期记忆的用户开关 PO —— 对应 {@code cs_long_term_memory_consent} 表。
 *
 * <p>⚠️ 这张表<b>在</b> DAO 层用户过滤的白名单里吗？——
 * 它<b>不在</b>：主键就是 {@code user_id}，而拦截器补的也是 {@code user_id}
 * ⇒ 补了也不冲突（{@code WHERE user_id = ? AND user_id = ?}）⇒ <b>可以不过滤</b>，
 * 也不必加白名单（不像游标表那样「没有这一列」）。</p>
 */
@TableName("cs_long_term_memory_consent")
public class LongTermMemoryConsentDO {

    @TableId(value = "user_id", type = IdType.INPUT)
    private String userId;

    private Boolean enabled;

    private LocalDateTime updatedAt;

    private LocalDateTime createTime;

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
