package com.example.mvp.identity.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 14：审计日志 PO —— 对应 {@code cs_audit_log} 表。
 *
 * <p><b>这张表在站 10 就建好了，但一直没有人写</b>（站 12 把它列为已知缺口，
 * 站 14 补上了写入方）。</p>
 *
 * <p><b>⚠️ user_id 不由应用显式写入</b>：DAO 层的用户范围拦截器
 * （{@code TenantLineInnerInterceptor}）会在 INSERT 时自动补上
 * {@code user_id = <当前身份>} —— 与它对 SELECT/UPDATE 的处理是同一套机制。
 * 所以写入方必须<b>带着身份上下文</b>执行，否则拦截器会 fail-closed 地抛异常。</p>
 */
@TableName("cs_audit_log")
public class AuditLogDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 链路追踪 id（可空）。 */
    private String traceId;

    /** 会话号。 */
    private String sessionId;

    /** 用户标识（由拦截器自动补，不显式写）。 */
    private String userId;

    /** 动作：如 CHAT_REPLY / CHAT_REPLY_INTERRUPTED。 */
    private String action;

    /** 明细：<b>用户实际看到的（脱敏后）正文</b>。 */
    private String detail;

    private LocalDateTime createTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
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

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
