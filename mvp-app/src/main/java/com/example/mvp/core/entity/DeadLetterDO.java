package com.example.mvp.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 死信（站 68）：异步写侧失败的留痕。
 *
 * <p>★ 为什么需要：MQ 的重试次数是有限的 ⇒ 重试耗尽后消息<b>就没了</b>，
 * 而「文档上传了但没切块」这类故障如果没人知道，就永远是坏的。</p>
 */
@TableName("cs_dead_letter")
public class DeadLetterDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 来源（消费者 / 主题）。 */
    private String source;

    /** 原始载荷。 */
    private String payload;

    /** 失败原因。 */
    private String error;

    /** 累计失败次数。 */
    private Integer attempts;

    /** PENDING / REDONE / IGNORED。 */
    private String status;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getPayload() {
        return payload;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public Integer getAttempts() {
        return attempts;
    }

    public void setAttempts(Integer attempts) {
        this.attempts = attempts;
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

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }
}
